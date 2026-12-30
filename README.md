# DFU Mac

**用一部 Android 手机，让处于 DFU 模式的 Apple silicon Mac 复活或重装系统。**
不需要第二台 Mac，不需要 PC，不需要 Apple Configurator：只要一部手机和一根 USB‑C 数据线。

<p align="center"><img src="docs/screenshot.png" alt="DFU Mac 截图" width="320"></p>

```
Android 手机 ──USB‑C 转 USB‑C 数据线──▶ Mac（DFU 口）
      │
      └─ 联网：下载 macOS IPSW 固件，并向 Apple 申请签名
```

> [!WARNING]
> 刷机固件本质上存在风险。**抹掉并恢复**会清空 Mac 磁盘；**恢复（保留数据）**虽然保留数据但无法保证。
> 请提前尽量备份。本项目按"现状"提供，不作任何担保（见 LICENSE）。本项目与 Apple 公司无关联，也未获其认可。

当前版本 **1.1.2**（versionCode 13），只提供 `arm64-v8a` 一个 ABI。

## 硬件与网络要求

- Android 11 及以上、64 位 ARM（近几年绝大多数手机），带支持主机模式（OTG）的 USB‑C 口。
- 手机上约 **60 GB 可用空间**：macOS IPSW 约 20–25 GB；开始恢复前应用会检查可用空间是否够解包。
- 一根 USB‑C 转 USB‑C **数据线**。仅充电的线不行；不要用雷雳线。
- 一台 Apple silicon（M1 及以后）的 Mac。
- 手机能上网，最好走 Wi‑Fi（要下载固件并向 Apple 申请签名）。

## 安装

1. 打开仓库的 **Actions** 页面（[Actions](../../actions)），进入最近一次成功的运行，在页面底部 **Artifacts** 区域下载 **DFU-Mac-apk**，解压得到 `DFU-Mac.apk`。
2. 在手机上打开它，按提示允许浏览器或文件管理器"安装未知应用"。
3. 如弹出 Play Protect 警告，选择"仍要安装"。本应用不在 Play 商店上架。

> [!NOTE]
> 推送 `v*` tag 的构建会自动发布到 [GitHub Releases](../../releases)
> （目前最新的 Release 是 v1.0.7，1.1.0 尚未发布）；平时的构建走 Actions Artifacts。

也可用 USB 调试安装：

```bash
adb install DFU-Mac.apk
```

> [!NOTE]
> **覆盖安装**：**1.0.1 – 1.0.9** 共用同一签名密钥，可互相覆盖升级；**1.1.0 起换成新的签名密钥**
> （旧密钥曾随公开仓库分发，已作废）。从 1.0.9 及更早版本升级到 1.1.0 需要先卸载一次；
> 1.0.0 与 1.0.1 也不是同一签名。

## 使用

1. 打开 **DFU Mac**，下载推荐固件（也可以先下载、再连接 Mac）。已有 `.ipsw` 文件时，点"导入已下载的 IPSW"。
2. 把数据线接到 Mac 的 **DFU 口**。它外观和普通 USB‑C 一样，位置见 Apple 官方
   [如何识别 Mac 上的 DFU 端口](https://support.apple.com/zh-cn/120694)（页面更新于 2026‑11）：
   - **MacBook Air**（Apple 芯片）：2025 年及之后 → 面向左侧**最右**的 USB‑C；更早 → 最左；
   - **MacBook Pro**（Apple 芯片）：M4 / M5 / M6 的 14 英寸（非 Pro / Max）→ 面向左侧**最右**；其它 → 最左；
   - **MacBook Neo**：面向左侧最左的 USB‑C；
   - **iMac / Mac Studio**：背面最右；
   - **Mac mini**：2025 年及之后 → 背面中间；更早 → 最左；
   - **Mac Pro**：塔式 → 顶部离电源键最远；机架式 → 正面离电源键最近。
3. 让 Mac 进入 DFU 模式：
   - **MacBook Air / Pro**：关机后按住 **电源 + 左 Control + 左 Option + 右 Shift** 约 10 秒；松开三颗键、继续按住电源，直到应用显示"DFU"。
   - **Mac mini / iMac / Mac Studio / Mac Pro**：拔掉电源 10 秒，按住 **电源键**的同时插回电源并保持按住，直到应用显示"DFU"。

   进入 DFU 后 Mac 屏幕保持黑屏，这是正常现象。
4. 当 Android 询问是否打开 **DFU Mac** 或授予 USB 权限时，勾选"一律允许"并点"确定"。如果错过了，点应用里的"再次请求权限"。
5. 先点**"仅测试（不做任何更改）"**：只通过 USB 读取 Mac 信息、校验固件并向 Apple 申请签名，不会向 Mac 写入任何内容。
6. 选择**「恢复（保留数据）」**并点**开始**。若恢复失败，再改用**「抹掉并恢复」**。
7. **头几分钟请盯着手机。** Mac 会重连 2–3 次，Android 每次都可能再弹一次 USB 权限请求，手机会震动提醒，需在 3 分钟内点允许。

一次完整恢复通常需要 15–40 分钟。期间保持应用打开、线缆连接；**不要在恢复进行中关闭应用**
（返回键在忙碌时只会把应用退到后台）。

### 界面上有什么

- **Mac 卡**：设备状态点与名称、模式、型号标识（PRODUCT / MODEL）、CPID、ECID；未授权时显示提示和"再次请求权限"。
- **固件**：按机型向 ipsw.me 查询 Apple 当前仍在签名的固件，列出 macOS 版本（第一条标"推荐"，可展开旧版本）。
- **本机**：已下载 / 导入的 `.ipsw` 列表与删除、剩余空间。
- **下载**：进度、速度、"暂停"（之后重新点下载会从断点继续）；完成后自动核对 SHA1。
- **恢复**：选择 IPSW、两种模式、仅测试 / 开始、当前步骤、进度条与已用时间。
- **日志**：实时滚动，可"复制"（走系统分享面板）或"清空"。页脚显示应用版本。

## 故障排除

| 问题 | 处理建议 |
|---|---|
| "已连接 Apple 设备，但未处于 DFU 模式" | 重试按键组合。Mac 屏幕必须全程保持黑屏。 |
| 完全检测不到设备 | 换一根（数据）线并确认插的是 DFU 口。三星手机请关闭"自动拦截器"（设置 → 安全与隐私）。若出现"USB 用途"通知，把"USB 由谁控制"设为"此手机"。 |
| "等待设备…"之后恢复失败 | 多数是没及时同意 USB 权限弹窗。重试并每次都点允许。 |
| "开始"按钮点不了 | 需要同时满足：处于 DFU 模式的 Mac、已下载/导入的 IPSW、没有进行中的下载或恢复。 |
| "存储空间不足：解包固件至少需要…" | 清理手机存储——恢复要把 IPSW 解包到应用的 cache 目录。 |
| "当前电量 xx%。开始前请先充电到 30% 以上" | 插上充电器或充到 30% 以上再开始。 |
| 其他问题 | 点日志区的"复制"，然后[提交 issue](../../issues) 并附上日志。 |

恢复中途失败时，Mac 通常会自己回到 DFU 或恢复模式，直接重试即可（已下载的 IPSW 会保留，
不会重新下载）。

### 已知限制（上游 idevicerestore issue 与社区结论）

几款 Apple silicon 机型会在 `RestoreKernelCache` 之后进不了恢复模式（idevicerestore 报
`Device failed to enter restore mode.`，随后 `Device reconnected in Recovery mode`）：
MacBook Pro M1 [#769](https://github.com/libimobiledevice/idevicerestore/issues/769)、
MacBook M2 Pro 14" [#746](https://github.com/libimobiledevice/idevicerestore/issues/746)、
Mac mini M4 [#755](https://github.com/libimobiledevice/idevicerestore/issues/755)、
MacBook Air M3 [#782](https://github.com/libimobiledevice/idevicerestore/issues/782)。这些 issue 至今 open。

社区（[#782 里 adeci 的评论](https://github.com/libimobiledevice/idevicerestore/issues/782#issuecomment-4887168734)、
#755、#769）定位的根因与解法：

- **根因**：usbmuxd 的「lockdownd preflight」——设备以恢复模式重新出现时它会去连 lockdownd 配对，
  失败（`lockdown error -8`）会把恢复模式的交接搅乱。
- **解法**：usbmuxd 用 `-p` 禁用 lockdownd preflight；用独立 usbmuxd 的 UNIX socket，并让
  idevicerestore 通过 `USBMUXD_SOCKET_ADDRESS=UNIX:<socket>` 指向它；再放宽重连等待。

**本项目已经按这套配置运行**：usbmuxd 以 `--without-preflight` 编译（preflight 代码不编入，
等价于 `-p`），启动参数再由 `native/engine/dfuengine.c` 显式带上 `-p`；用私有 socket
（`USBMUXD_SOCKET_ADDRESS=UNIX:<filesDir>/usbmuxd.sock`）；重连等待放宽到 3 分钟 / 进入恢复模式
8 分钟；`05ac:12ac` 的 mux 帧上限 32 KiB、KIS 隧道等见上。个别机型（如 #782 的 Mac15,13）
即使按这套配置仍被报告会在 2–3 秒后重启回恢复模式——那是上游尚未解决的问题；遇到时请对照上述 issue，
或带日志提 issue。

- 只发布 `arm64-v8a` / Android 11+；其它 ABI 与平板未测试。

## 工作原理

Android 允许应用通过 [USB 主机 API](https://developer.android.com/develop/connectivity/usb/host)
直接与任意 USB 设备通信。DFU Mac 把 idevicerestore
和 libimobiledevice 工具链交叉编译到 Android，并做了这些适配：

- **libusb**（[补丁](native/patches/libusb-android-inject.patch)）：应用打不开 `/dev/bus/usb`，也收不到
  udev 事件，所以每次打开设备都委托给 Java 层（`UsbManager.openDevice`），插入/拔出事件由 Java 层注入。
- **usbmuxd**：作为应用内的线程运行，监听私有 UNIX socket（`--without-preflight` 构建，并传 `-p`
  禁用 lockdownd preflight）；另加了 **KIS RSM type‑3 隧道**
  （[补丁](native/patches/usbmuxd-kis-tunnel.patch)）——USB2 链路的 Apple silicon Mac 在恢复模式下
  不在总线上枚举 `05ac:12ac`，它藏在 KIS/Debug USB（`05ac:1881`）的 type‑3 通道后面，隧道用虚拟
  主机控制器把它呈现为普通 usbmuxd 设备；隧道内 mux 帧上限压到 32 KiB（Neo 固件对 48 KiB 帧报
  read overrun，与 restorekit 的发现一致）。
- **idevicerestore**（[超时补丁](native/patches/idevicerestore-android-timeouts.patch)）：放宽各阶段的
  重连等待（10–60 秒 → 3 分钟，进入恢复模式 8 分钟），给用户留出点允许 USB 权限弹窗的时间；
  iBSS 之后 3 分钟内没有任何 USB 事件时按"同一连接切换到恢复模式"继续。另有
  [打开重试补丁](native/patches/idevicerestore-dfu-open-retry.patch)：修复 iBSS 之后设备短暂转换期间
  `irecv_open_with_ecid` 失败重试时的双重释放。
- **libirecovery**：上游 `d767ca5`，含 KIS `kis_watch` 轮询，用来看到 iBSS 之后的模式切换。

UI 是 [`app/src/main/assets/`](app/src/main/assets) 下的三个静态文件（`index.html` + `styles.css` +
`app.js`），运行在 WebView 中。页面通过 `window.DFU`（[`MainActivity.Bridge`](app/src/main/java/app/dfumac/MainActivity.java)）
调用 Java 层的小型 JSON API：[`Core.java`](app/src/main/java/app/dfumac/Core.java) 负责 `/api/state`
一致性快照，[`Api.java`](app/src/main/java/app/dfumac/Api.java) 负责其余路由；页面每秒轮询一次状态与日志。
JNI 桥在 [`native/engine/dfuengine.c`](native/engine/dfuengine.c)：它把 libusb 的 open 回调接到 Java、
在进程里起 usbmuxd 线程、把原生 stdout/stderr 转发成日志行，并暴露设备查询与恢复两个出入口。

安全边界：WebView 只放行 `file:///android_asset/`（外链交给系统浏览器），并显式关闭跨源文件访问；
下载只允许 `https` 且域名以 `.apple.com` / `.cdn-apple.com` 结尾。应用没有遥测：日志只在本地，
固件列表查询会带机型标识访问 ipsw.me，固件本体直接从 Apple 服务器下载。

## 项目结构

```
app/                           Android 应用
  src/main/java/app/dfumac/
    MainActivity.java          WebView 容器与 window.DFU 桥接（JS ↔ Java）
    Core.java                  门面：装配子系统、/api/state 快照、日志转发
    Api.java                   JSON API 路由（method/path/body → 各子系统）
    UsbMonitor.java            USB 轮询、attach/detach 注入
    UsbPermissionPrompter.java USB 权限申请（延迟、重试、震动、结果日志）
    DevicePoller.java          DFU/恢复设备信息轮询（模式、型号、CPID、ECID）
    FirmwareApi.java           ipsw.me 固件查询与本机 IPSW 管理
    DownloadManager.java       IPSW 下载（断点续传）与导入
    RestoreManager.java        恢复流程与进度
    Engine.java                libdfuengine.so 的 JNI 声明
    EngineService.java         前台服务，保持进程存活
    LogStore.java              Web UI 增量拉取用的日志缓冲
    Util.java                  各子系统共用的小工具
  src/main/assets/             UI 静态文件：index.html + styles.css + app.js（外加 cacert.pem）
  src/main/res/                图标、主题、字符串、USB 设备过滤（xml/device_filter.xml）
  src/test/java/app/dfumac/    JVM 单元测试（LogStore / Util / FirmwareApi）
native/
  build.sh                     交叉编译全部原生依赖（arm64-v8a）
  engine/dfuengine.c           JNI 桥：libusb 注入、usbmuxd 线程、日志转发
  patches/                     Android 补丁：libusb 注入、usbmuxd KIS 隧道、idevicerestore 两枚
signing/                       发布签名（自 1.1.0 起不再入库）
docs/                          截图
.github/workflows/             CI：交叉编译 + 打包 APK + lint + 单元测试
```

## 从源码构建

环境要求：JDK 17+，Android SDK（NDK r30、platform 36、build-tools 36），以及
`git autoconf automake libtool pkg-config cmake ninja perl`。Linux 与 macOS 均可
（CI 就是 ubuntu-latest）。macOS（Homebrew）：

```bash
brew install openjdk@21 autoconf automake libtool pkg-config cmake ninja
brew install --cask android-commandlinetools
sdkmanager "ndk;30.0.16248370" "platforms;android-36" "build-tools;36.0.0"
```

然后：

```bash
export ANDROID_HOME=/path/to/android/sdk
./native/build.sh          # 12 个固定版本依赖全部交叉编译（约 15 分钟）
./gradlew assembleRelease  # → app/build/outputs/apk/release/app-release.apk
./gradlew test             # 单元测试（LogStore / Util / FirmwareApi）
```

`native/build.sh` 的 `repo()` 里钉着每个依赖的确切 commit（与
THIRD_PARTY_NOTICES.md 一致）：OpenSSL、curl、libzip、libusb、
libplist、libimobiledevice‑glue、libusbmuxd、libtatsu、libimobiledevice、libirecovery、usbmuxd、
idevicerestore。源码放在 `native/build/src/<name>/`，每个组件有 `.pin-<name>` / `.done-<name>`
标记：pin 变了会自动重取该组件并让旧构建标记失效；想整体重编删掉 `native/build/.done-*` 即可。
构建期下载的 `cacert.pem` 会核对 `SHA-256`（`CACERT_SHA256`）。

**签名**：`keystore.properties` 与 `signing/*.p12` 自 1.1.0 起不再随仓库分发（旧密钥曾公开泄露）。
本地构建自行准备即可（`keystore.properties` 四项：`storeFile` / `storePassword` / `keyAlias` /
`keyPassword`）；CI 从仓库 Secrets 注入：`RELEASE_KEYSTORE_BASE64`（PKCS12 的 base64）、
`RELEASE_KEYSTORE_PASSWORD`、`RELEASE_KEYSTORE_ALIAS`。没有可用密钥时 `assembleRelease` 会退回
debug 签名，tag 构建则直接失败。tag `vX.Y.Z` 必须与 `app/build.gradle.kts` 的 `versionName`
一致，CI 会校验。

## 许可证

[GPL-3.0](LICENSE)。捆绑组件及其许可证见 THIRD_PARTY_NOTICES.md。
Mac、macOS 和 Apple silicon 是 Apple Inc. 的商标。本项目是在原版
[DFU Mac 1.0.0](https://github.com/sirdankdabs/dfu-mac) 基础上维护的版本，
仓库地址：https://github.com/nq9831-ops/dfu-mac
