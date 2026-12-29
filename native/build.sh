#!/usr/bin/env bash
# Cross-compiles idevicerestore and all of its dependencies for Android arm64 and places
# the resulting .so libraries in app/src/main/jniLibs/arm64-v8a.
#
# Requirements: Android NDK, git, autoconf, automake, libtool, pkg-config, cmake, ninja, perl.
# Usage:        ANDROID_HOME=/path/to/android/sdk ./native/build.sh
set -euo pipefail

# ================================================================ 路径与常量
HERE="$(cd "$(dirname "$0")" && pwd)"
APP_DIR="$HERE/../app"
OUT="$APP_DIR/src/main/jniLibs/arm64-v8a"
CA="$APP_DIR/src/main/assets/cacert.pem"
API=30
HOST=aarch64-linux-android
JOBS=$(sysctl -n hw.ncpu 2>/dev/null || nproc)

# Compiler flags (-I/-L) can't cope with spaces in the project path, and build paths end up
# embedded in some binaries. Build through a short, neutral symlink instead.
WORK=/tmp/dfu-mac-build
SRC="$WORK/src"
PREFIX="$WORK/prefix"
OBJ="$WORK/obj"

LIBS_COMMON=(-limobiledevice-glue-1.0 -lplist-2.0)

# Mozilla 更新根证书集后此哈希会变：同步更新这里（官方值在 curl.se/ca/cacert.pem.sha256）。
CACERT_SHA256=e356a5219f234da64b8589947e3a6f1ed9fc0906358c8d354d804bf3c0ff2f12

# ================================================================ 小工具
step() { echo; echo "==> $*"; }
die() { echo "$*" >&2; exit 1; }

done_marker() { [[ -f "$WORK/.done-$1" ]]; }
mark_done() { touch "$WORK/.done-$1"; }

require_grep() { grep -q "$1" "$2" || die "${3:-$1 not found in $2}"; }
require_file() { [[ -f "$1" ]] || die "${2:-$1 is missing}"; }

# ================================================================ 固定版本的上游仓库
# prints "<url> <ref>" (macOS ships bash 3.2, which has no associative arrays)
repo() {
  local L=https://github.com/libimobiledevice
  case $1 in
    openssl) echo "https://github.com/openssl/openssl.git 938b2b47eb2a7c2d12fd0f23aa14b560249883ca" ;;
    curl) echo "https://github.com/curl/curl.git e84766b621302deca6061aa5687a24e73bfaabbe" ;;
    libzip) echo "https://github.com/nih-at/libzip.git 6f8a0cdd24a0dc6cce9dac4a7679da784ab124ea" ;;
    libusb) echo "https://github.com/libusb/libusb.git b8e24e79a9775ded9ecda03d0d843651725640ab" ;;
    libplist) echo "$L/libplist.git 4a8eb5303856a4fadd651733d4553cd82e51ac8f" ;;
    libimobiledevice-glue) echo "$L/libimobiledevice-glue.git 7d99a4d752caa6e3554d8337b010ca959256dce1" ;;
    libusbmuxd) echo "$L/libusbmuxd.git 9e277ffea2f43d95e1c39af5a181958547b88592" ;;
    libtatsu) echo "$L/libtatsu.git a4b1627ad28e5e959af438fe5b85f9591141ba85" ;;
    libimobiledevice) echo "$L/libimobiledevice.git d575e482df84eab43d84cbd8670e63892992bd20" ;;
    libirecovery) echo "$L/libirecovery.git d767ca577ad4bc365570a7ef079c8d9a8ab03baa" ;;
    usbmuxd) echo "$L/usbmuxd.git 78a75a31a6c016782a7aeb82cc14b331a7adbc83" ;;
    idevicerestore) echo "$L/idevicerestore.git 1e04e19a4d3832cfadd3aaaefdba1531fa212b27" ;;
    *) echo "unknown repo: $1" >&2; exit 1 ;;
  esac
}

fetch() {
  local name=$1 url ref
  read -r url ref <<<"$(repo "$name")"
  # 只有 pin 与上次一致时才复用已有源码；旧实现只看目录是否存在，
  # 升级 pin 后会继续拿旧版本的源码构建。
  if [[ -d "$SRC/$name/.git" && -f "$WORK/.pin-$name" ]] \
     && [[ "$(cat "$WORK/.pin-$name")" == "$ref" ]]; then
    return
  fi
  step "Fetching $name ($ref)"
  if [[ -d "$SRC/$name/.git" ]]; then
    # pin 已变：让该组件之前的构建标记失效，避免沿用旧源码编出的产物
    rm -f "$WORK/.done-$name"
  else
    git init -q "$SRC/$name"
  fi
  git -C "$SRC/$name" fetch -q --depth 1 "$url" "$ref"
  # 旧版本上可能已打过本项目补丁（工作树有改动），换版本时强制覆盖回去
  git -C "$SRC/$name" checkout -q -f FETCH_HEAD
  git -C "$SRC/$name" clean -fdq   # 旧版本上打过补丁的新增文件（如 usb_kis.c）也要清掉
  echo "$ref" > "$WORK/.pin-$name"
}

apply_patch() {  # apply_patch <repo dir> <patch>; skips it if already applied
  if git -C "$1" apply --check "$2" 2>/dev/null; then
    git -C "$1" apply "$2"
  elif ! git -C "$1" apply --reverse --check "$2" 2>/dev/null; then
    echo "Patch $(basename "$2") doesn't apply to $1" >&2
    exit 1
  fi
}

autotools() {  # autotools <name> [configure args...]
  local name=$1; shift
  done_marker "$name" && return
  fetch "$name"
  step "Building $name"
  cd "$SRC/$name"
  NOCONFIGURE=1 ./autogen.sh >/dev/null 2>&1 || autoreconf -fi
  ./configure --host=$HOST --prefix="$PREFIX" --enable-static --disable-shared "$@"
  make -j"$JOBS"
  make install
  mark_done "$name"
}

configure_only() {  # configure_only <name> [configure args...]; sources are compiled below
  local name=$1; shift
  done_marker "$name" && return
  fetch "$name"
  step "Configuring $name"
  cd "$SRC/$name"
  NOCONFIGURE=1 ./autogen.sh >/dev/null 2>&1 || autoreconf -fi
  ./configure --host=$HOST --prefix="$PREFIX" "$@"
  mark_done "$name"
}

# ================================================================ 工作区与工具链
setup_workspace() {
  mkdir -p "$HERE/build"
  ln -sfn "$HERE/build" "$WORK"
  mkdir -p "$SRC" "$PREFIX/lib/pkgconfig" "$OBJ" "$OUT"
}

setup_toolchain() {
  if [[ -z "${ANDROID_HOME:-}" ]]; then
    for d in "$HOME/Library/Android/sdk" "$HOME/Android/Sdk" /opt/homebrew/share/android-commandlinetools; do
      [[ -d "$d/ndk" ]] && ANDROID_HOME="$d" && break
    done
  fi
  [[ -n "${ANDROID_HOME:-}" ]] || { echo "Set ANDROID_HOME to your Android SDK (with an NDK installed)" >&2; exit 1; }
  NDK="${ANDROID_NDK_HOME:-$(ls -d "$ANDROID_HOME"/ndk/* | sort -V | tail -1)}"
  TC="$NDK/toolchains/llvm/prebuilt/$(ls "$NDK/toolchains/llvm/prebuilt" | head -1)"

  # Homebrew's libtool is installed as glibtool; its gnubin dir provides plain "libtool"
  for d in /opt/homebrew/opt/libtool/libexec/gnubin /usr/local/opt/libtool/libexec/gnubin; do
    [[ -d "$d" ]] && PATH="$d:$PATH"
  done
  export PATH="$TC/bin:$PATH"
  export CC="$TC/bin/$HOST$API-clang"
  export CXX="$TC/bin/$HOST$API-clang++"
  export AR="$TC/bin/llvm-ar" RANLIB="$TC/bin/llvm-ranlib" STRIP="$TC/bin/llvm-strip"
  export CFLAGS="-fPIC -O2 -ffunction-sections -fdata-sections -ffile-prefix-map=$WORK=."
  export CPPFLAGS="-I$PREFIX/include"
  export LDFLAGS="-L$PREFIX/lib"
  # Only use .pc files from our prefix, never the host's
  export PKG_CONFIG_LIBDIR="$PREFIX/lib/pkgconfig" PKG_CONFIG_PATH=""
  export ANDROID_NDK_ROOT="$NDK"
}

prepare_prefix() {
  # On Android, pthread and rt live in libc; some configure scripts still look for -lpthread/-lrt
  for l in pthread rt; do
    [[ -f "$PREFIX/lib/lib$l.a" ]] || "$AR" rcs "$PREFIX/lib/lib$l.a"
  done
  # zlib comes with the NDK sysroot, but without a .pc file
  cat > "$PREFIX/lib/pkgconfig/zlib.pc" <<'EOF'
Name: zlib
Description: zlib from the Android NDK
Version: 1.3.1
Libs: -lz
Cflags:
EOF
}

# ================================================================ 各组件
build_openssl() {
  done_marker openssl && return
  fetch openssl
  step "Building OpenSSL"
  cd "$SRC/openssl"
  ./Configure android-arm64 -D__ANDROID_API__=$API no-shared no-tests no-docs no-apps \
    --prefix="$PREFIX" --libdir=lib
  make -j"$JOBS" build_libs
  make install_dev
  mark_done openssl
}

# No built-in CA bundle: OpenSSL honours SSL_CERT_FILE, which the engine points at cacert.pem
build_curl() {
  autotools curl --with-openssl="$PREFIX" --with-zlib --without-ca-bundle --without-ca-path \
    --with-ca-fallback --without-libpsl --without-brotli --without-zstd --without-nghttp2 \
    --without-libidn2 --without-librtmp --without-libssh2 --disable-ldap --disable-ldaps \
    --disable-manual --disable-docs --disable-dict --disable-gopher --disable-imap \
    --disable-mqtt --disable-pop3 --disable-rtsp --disable-smtp --disable-telnet \
    --disable-tftp --disable-smb --disable-ftp --disable-file
}

build_libzip() {
  done_marker libzip && return
  fetch libzip
  step "Building libzip"
  cmake -S "$SRC/libzip" -B "$SRC/libzip/out" -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-$API \
    -DCMAKE_INSTALL_PREFIX="$PREFIX" -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF \
    -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
    -DENABLE_BZIP2=OFF -DENABLE_LZMA=OFF -DENABLE_ZSTD=OFF -DENABLE_OPENSSL=OFF \
    -DENABLE_GNUTLS=OFF -DENABLE_MBEDTLS=OFF -DENABLE_COMMONCRYPTO=OFF -DENABLE_WINDOWS_CRYPTO=OFF \
    -DBUILD_TOOLS=OFF -DBUILD_REGRESS=OFF -DBUILD_OSSFUZZ=OFF -DBUILD_EXAMPLES=OFF -DBUILD_DOC=OFF
  cmake --build "$SRC/libzip/out"
  cmake --install "$SRC/libzip/out"
  mark_done libzip
}

build_libusb() {
  done_marker libusb && return
  fetch libusb
  step "Building libusb with the Android patch"
  apply_patch "$SRC/libusb" "$HERE/patches/libusb-android-inject.patch"
  cd "$SRC/libusb"
  ./bootstrap.sh >/dev/null 2>&1 || autoreconf -fi
  CFLAGS="$CFLAGS -DLIBUSB_ANDROID_INJECT" ./configure --host=$HOST --prefix="$PREFIX" \
    --enable-static --disable-shared --disable-udev --disable-examples-build --disable-tests-build
  make -j"$JOBS"
  make install
  mark_done libusb
}

build_imobiledevice_stack() {
  autotools libplist --without-cython --without-tools --without-tests
  autotools libimobiledevice-glue
  autotools libusbmuxd --without-inotify
  autotools libtatsu
  autotools libimobiledevice --without-cython --with-openssl
  autotools libirecovery --without-tools --without-udev
}

# ================================================================ 补丁
# usbmuxd runs as a thread inside the app: no signal handlers (they clash with ART's) and
# no unmasking of signals in ppoll (a SIGQUIT would otherwise kill the app).
patch_usbmuxd_signals() {
  cd "$SRC/usbmuxd/src"
  if ! grep -q "DFU_ANDROID" main.c; then
    perl -0pi -e 's/\n\tset_signal_handlers\(\);/\n\t\/\* DFU_ANDROID: signal handlers disabled \*\//' main.c
    perl -0pi -e 's/sigemptyset\(&empty_sigset\); \/\/ unmask all signals/pthread_sigmask(SIG_SETMASK, NULL, &empty_sigset); \/\/ DFU_ANDROID: keep current mask/' main.c
    require_grep "DFU_ANDROID: signal handlers disabled" main.c "Couldn't patch usbmuxd/src/main.c"
    require_grep "DFU_ANDROID: keep current mask" main.c "Couldn't patch usbmuxd/src/main.c"
  fi
}

# 2026 款 Mac（A18 Pro，如 Mac17,5 "Neo"）在 USB2 链路上把恢复模式设备 05ac:12ac 藏在
# KIS/Debug USB（05ac:1881）的 RSM type-3 通道后面，总线上永远不枚举。此补丁为内置
# usbmuxd 加上该隧道（新增 src/usb_kis.c）：发现 1881 → 探测 type-3 通道 → 打开虚拟主机
# 控制器 → 把通道后面的 12ac 当作普通 usbmuxd 设备服务（idevicerestore 经 libusbmuxd
# 无感使用）；阶段切换后自动重新发现。KIS/RSM 移植自 libirecovery（LGPL-2.1），通道协议
# 参照 hydazz/iasis（Apache-2.0），隧道内 12ac 的 mux 帧上限压到 32 KiB（Neo 固件对
# 48 KiB 帧报 read overrun，同 restorekit 对 AppleKIS 的发现）。libirecovery 在 DFU/
# recovery 阶段持有 1881 的 interface claim，本线程只在门铃显示 type-3 时才接管。
patch_usbmuxd_kis() {
  apply_patch "$SRC/usbmuxd" "$HERE/patches/usbmuxd-kis-tunnel.patch"
  require_grep "usb_kis_dispatch" "$SRC/usbmuxd/src/usb.c" "Couldn't patch usbmuxd/src/usb.c"
  require_file "$SRC/usbmuxd/src/usb_kis.c" "usbmuxd/src/usb_kis.c is missing"
}

# idevicerestore: on Android every time the Mac re-enumerates the user may have to accept a
# USB permission prompt, so the reconnect timeouts (10–60 s) are raised to 3 minutes.
# 2026 款 Mac（A18 Pro，如 Mac17,5 "Neo"）在 iBSS 之后不重新枚举 USB，恢复模式改走
# KIS/Debug USB 的 RSM 隧道——需要 libirecovery 的 kis_watch 轮询（2529f28，已随
# d767ca5 pin 引入）才能看到模式切换。iBSS 后设备短暂转换期间 irecv 打开可能失败，
# 而 irecv_open_with_ecid_and_attempts 在失败重试时会对同一指针 free 两次（直接崩溃），
# 这里改由 dfu.c 驱动重试并清空指针（补丁移植自 Apache-2.0 的 restorekit）。
patch_idevicerestore() {
  apply_patch "$SRC/idevicerestore" "$HERE/patches/idevicerestore-android-timeouts.patch"
  apply_patch "$SRC/idevicerestore" "$HERE/patches/idevicerestore-dfu-open-retry.patch"
  require_grep "DFU_ANDROID: KIS" "$SRC/idevicerestore/src/dfu.c" "Couldn't patch idevicerestore"
  require_grep "dfu_open_with_ecid_retry" "$SRC/idevicerestore/src/dfu.c" "Couldn't patch idevicerestore"
}

# ================================================================ 链接产物
link_libusb1() {
  step "Linking libusb1.so"
  "$CC" -shared -Wl,--no-undefined -o "$OUT/libusb1.so" -Wl,-soname,libusb1.so \
    -Wl,--whole-archive "$PREFIX/lib/libusb-1.0.a" -Wl,--no-whole-archive -llog
}

build_usbmuxd_lib() {
  step "Building usbmuxd as a library"
  rm -rf "$OBJ/usbmuxd" && mkdir -p "$OBJ/usbmuxd"
  for f in "$SRC"/usbmuxd/src/*.c; do
    "$CC" $CFLAGS $CPPFLAGS -DHAVE_CONFIG_H -Dmain=usbmuxd_main -I"$SRC/usbmuxd" -I"$SRC/usbmuxd/src" \
      -I"$PREFIX/include/libusb-1.0" -c "$f" -o "$OBJ/usbmuxd/$(basename "${f%.c}").o"
  done
  cat > "$OBJ/usbmuxd.map" <<'EOF'
{ global: usbmuxd_main; local: *; };
EOF
  "$CC" -shared -Wl,--no-undefined -o "$OUT/libusbmuxdd.so" -Wl,-soname,libusbmuxdd.so "$OBJ"/usbmuxd/*.o \
    -Wl,--version-script="$OBJ/usbmuxd.map" -Wl,--gc-sections -Wl,--exclude-libs,ALL \
    $LDFLAGS "${LIBS_COMMON[@]}" -L"$OUT" -lusb1 -lm -llog
}

build_engine() {
  step "Building idevicerestore + JNI engine"
  rm -rf "$OBJ/idr" && mkdir -p "$OBJ/idr"
  for f in "$SRC"/idevicerestore/src/*.c; do
    "$CC" $CFLAGS $CPPFLAGS -DHAVE_CONFIG_H -Dmain=idevicerestore_main -I"$SRC/idevicerestore" \
      -I"$SRC/idevicerestore/src" -fvisibility=hidden -c "$f" -o "$OBJ/idr/$(basename "${f%.c}").o"
  done
  cp "$HERE/engine/dfuengine.c" "$OBJ/dfuengine.c"
  "$CC" $CFLAGS $CPPFLAGS -I"$SRC/idevicerestore/src" -I"$SRC/idevicerestore" -DHAVE_CONFIG_H \
    -fvisibility=hidden -c "$OBJ/dfuengine.c" -o "$OBJ/dfuengine.o"
  "$CC" -shared -Wl,--no-undefined -o "$OUT/libdfuengine.so" -Wl,-soname,libdfuengine.so \
    "$OBJ/dfuengine.o" "$OBJ"/idr/*.o -Wl,--gc-sections -Wl,--exclude-libs,ALL \
    $LDFLAGS -lirecovery-1.0 -limobiledevice-1.0 -lusbmuxd-2.0 -ltatsu "${LIBS_COMMON[@]}" \
    -lzip -lcurl -lssl -lcrypto -lz -L"$OUT" -lusb1 -lusbmuxdd -lm -ldl -llog
}

# ================================================================ CA 证书
ensure_cacert() {
  [[ -f "$CA" ]] && return
  step "Downloading cacert.pem (Mozilla root certificates, for HTTPS)"
  mkdir -p "$(dirname "$CA")"
  local tmp="$CA.download" got
  curl -fsSL https://curl.se/ca/cacert.pem -o "$tmp"
  if command -v sha256sum >/dev/null 2>&1; then
    got=$(sha256sum "$tmp" | awk '{print $1}')
  else
    got=$(shasum -a 256 "$tmp" | awk '{print $1}')
  fi
  if [[ "$got" != "$CACERT_SHA256" ]]; then
    rm -f "$tmp"
    die "cacert.pem sha256 不匹配（实际 $got，期望 $CACERT_SHA256）。Mozilla 可能更新了根证书集：核对后更新 native/build.sh 的 CACERT_SHA256。"
  fi
  mv "$tmp" "$CA"
}

# ================================================================ 主流程
main() {
  setup_workspace
  setup_toolchain
  prepare_prefix

  build_openssl
  build_curl
  build_libzip
  build_libusb
  build_imobiledevice_stack

  # ---------------------------------------------------------------- usbmuxd and idevicerestore
  configure_only usbmuxd --without-preflight --without-systemd --with-udevrulesdir=no
  configure_only idevicerestore
  patch_usbmuxd_signals
  patch_usbmuxd_kis
  patch_idevicerestore

  link_libusb1
  build_usbmuxd_lib
  build_engine

  "$STRIP" --strip-unneeded "$OUT"/*.so

  ensure_cacert
  step "Done:"
  ls -lh "$OUT"
}

main "$@"
