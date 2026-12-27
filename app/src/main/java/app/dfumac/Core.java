package app.dfumac;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.database.Cursor;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.PowerManager;
import android.os.StatFs;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.OpenableColumns;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 应用状态与核心逻辑：监听 USB、查询 Mac、下载固件并执行恢复。
 * Web UI（assets/index.html）通过 {@link #handle} 这个小型 JSON API 与它通信。
 */
final class Core implements Engine.Listener {
    static final int APPLE_VID = 0x05AC;
    private static final String IPSW_API = "https://api.ipsw.me/v4/device/";
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z]+\\d+,\\d+");
    // 进程中其他部分（WebView/Chromium、GPU）也会向 stderr 写入的噪音日志
    private static final Pattern NOISE_LOG = Pattern.compile(
            "^(\\[(\\d+/\\d+\\.\\d+:)?(INFO|WARNING|ERROR|VERBOSE\\d*):|s_gl|eglMakeCurrent|EGL )");
    /** 请求 USB 权限前的延迟：Android 可能会先弹出自带的“打开方式”提示。 */
    private static final long PERMISSION_DELAY_MS = 2000;
    private static final int LOG_MAX = 3000;
    private static final String ACTION_USB_PERMISSION = "app.dfumac.USB_PERMISSION";
    private static final String[] STEP_LABELS = {
            "正在检测", "正在准备", "正在发送文件系统", "正在校验文件系统",
            "正在更新固件", "正在更新基带", "正在更新组件固件",
            "正在发送镜像",
    };

    private static Core instance;

    static synchronized Core get(Context context) {
        if (instance == null) instance = new Core(context.getApplicationContext());
        return instance;
    }

    private final Context ctx;
    private final UsbManager usb;
    private final File ipswDir, cacheDir;
    private final PowerManager.WakeLock wakeLock;

    // 共享状态（由 "this" 守护）
    private JSONObject device;
    private JSONObject download;
    private JSONObject restore = idleRestore();
    private final ArrayDeque<String> log = new ArrayDeque<>();
    private long logSeq;
    private final Map<String, Boolean> usbDevices = new HashMap<>();   // 设备名 -> 是否已授权
    private final Set<String> attached = new HashSet<>();              // 已上报给 libusb 的设备
    private final Set<String> permissionAsked = new HashSet<>();
    private final Map<String, Long> firstSeen = new HashMap<>();
    private volatile boolean cancelDownload;
    private volatile boolean forceForTests;   // 仅调试构建生效，见 startRestore

    private Core(Context ctx) {
        this.ctx = ctx;
        usb = (UsbManager) ctx.getSystemService(Context.USB_SERVICE);
        ipswDir = new File(ctx.getExternalFilesDir(null), "ipsw");
        cacheDir = new File(ctx.getExternalFilesDir(null), "cache");
        ipswDir.mkdirs();
        cacheDir.mkdirs();
        wakeLock = ((PowerManager) ctx.getSystemService(Context.POWER_SERVICE))
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "dfumac:work");
        wakeLock.setReferenceCounted(true);

        copyAsset("cacert.pem", new File(ctx.getFilesDir(), "cacert.pem"));
        Engine.usbManager = usb;
        Engine.listener = this;
        Engine.nativeInit(ctx.getFilesDir().getAbsolutePath(), cacheDir.getAbsolutePath());

        startThread("usb-monitor", this::usbMonitorLoop);
        startThread("device-poller", this::devicePollerLoop);
    }

    synchronized boolean isBusy() {
        return "running".equals(restore.optString("status"))
                || downloadActive();
    }

    /** 下载或导入进行中（二者共用同一条进度条）。 */
    private synchronized boolean downloadActive() {
        if (download == null) return false;
        String st = download.optString("status");
        return "running".equals(st) || "checking".equals(st) || "copying".equals(st);
    }

    // ------------------------------------------------------------------ USB

    /** Android 不会通知 libusb，因此每 400 毫秒对比一次 USB 设备列表。 */
    private void usbMonitorLoop() {
        while (true) {
            Map<String, UsbDevice> now = new HashMap<>();
            for (UsbDevice d : usb.getDeviceList().values()) {
                if (d.getVendorId() == APPLE_VID) now.put(d.getDeviceName(), d);
            }
            Map<String, Boolean> status = new HashMap<>();
            for (UsbDevice d : now.values()) {
                String name = d.getDeviceName();
                boolean perm = usb.hasPermission(d);
                status.put(name, perm);
                if (perm && !attached.contains(name)) {
                    int[] ba = busAddr(name);
                    if (ba != null) {
                        addLog(String.format("[USB] 已连接 %s（PID 0x%04x）", name, d.getProductId()));
                        Engine.nativeDeviceAttached(ba[0], ba[1]);
                        attached.add(name);
                    }
                } else if (!perm && !permissionAsked.contains(name)) {
                    Long seen = firstSeen.get(name);
                    if (seen == null) {
                        firstSeen.put(name, System.currentTimeMillis());
                    } else if (System.currentTimeMillis() - seen >= PERMISSION_DELAY_MS) {
                        permissionAsked.add(name);
                        requestPermission(d);
                    }
                }
            }
            for (String name : new HashSet<>(attached)) {
                if (!now.containsKey(name) || !Boolean.TRUE.equals(status.get(name))) {
                    int[] ba = busAddr(name);
                    if (ba != null) Engine.nativeDeviceDetached(ba[0], ba[1]);
                    attached.remove(name);
                    addLog("[USB] 已断开 " + name);
                }
            }
            permissionAsked.retainAll(now.keySet());
            firstSeen.keySet().retainAll(now.keySet());
            synchronized (this) {
                usbDevices.clear();
                usbDevices.putAll(status);
            }
            sleep(400);
        }
    }

    private void requestPermission(UsbDevice d) {
        boolean restoring;
        synchronized (this) {
            restoring = "running".equals(restore.optString("status"));
        }
        if (restoring) {
            addLog("[USB] Android 正在请求使用 Mac 的权限：请同意该请求");
            Vibrator v = ctx.getSystemService(Vibrator.class);
            if (v != null) v.vibrate(VibrationEffect.createWaveform(new long[] {0, 400, 200, 400}, -1));
        }
        Intent i = new Intent(ACTION_USB_PERMISSION).setPackage(ctx.getPackageName());
        PendingIntent pi = PendingIntent.getBroadcast(ctx, 0, i,
                PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        usb.requestPermission(d, pi);
    }

    private static int[] busAddr(String name) {
        String[] p = name.split("/");  // /dev/bus/usb/001/002
        try {
            return new int[] {Integer.parseInt(p[p.length - 2]), Integer.parseInt(p[p.length - 1])};
        } catch (RuntimeException e) {
            return null;
        }
    }

    private void devicePollerLoop() {
        while (true) {
            boolean restoring;
            boolean anyAttached;
            synchronized (this) {
                restoring = "running".equals(restore.optString("status"));
                anyAttached = usbDevices.containsValue(true);
            }
            if (!restoring) {
                JSONObject info = null;
                if (anyAttached) {
                    String json = Engine.nativeQueryDevice();
                    if (json != null) {
                        try {
                            info = new JSONObject(json);
                        } catch (JSONException ignored) {
                        }
                    }
                }
                synchronized (this) {
                    device = info;
                }
            }
            sleep(1500);
        }
    }

    // ------------------------------------------------------------------ 日志与进度

    private synchronized void addLog(String line) {
        log.addLast(line);
        logSeq++;
        while (log.size() > LOG_MAX) log.removeFirst();
    }

    @Override
    public void onLog(String line) {
        if (NOISE_LOG.matcher(line).find()) return;
        addLog(line);
        synchronized (this) {
            // 恢复进行时，idevicerestore 的输出行就是当前“步骤”
            if ("running".equals(restore.optString("status")) && !line.startsWith("[")
                    && !line.startsWith("DEBUG")) {
                put(restore, "step", line);
            }
        }
    }

    @Override
    public synchronized void onProgress(int step, double progress) {
        if (!"running".equals(restore.optString("status"))) return;
        put(restore, "progress", Math.max(0, Math.min(1, progress)));
        if (step >= 0 && step < STEP_LABELS.length) put(restore, "step", STEP_LABELS[step]);
    }

    // ------------------------------------------------------------------ 供 Web UI 使用的 API

    String handle(String method, String path, String body) {
        try {
            Uri uri = Uri.parse("app://x" + path);
            JSONObject b = body == null || body.isEmpty() ? new JSONObject() : new JSONObject(body);
            switch (method + " " + uri.getPath()) {
                case "GET /api/state":
                    return state(parseLong(uri.getQueryParameter("since"))).toString();
                case "GET /api/firmwares":
                    return firmwares(uri.getQueryParameter("id")).toString();
                case "GET /api/ipsws":
                    return localIpsws().toString();
                case "POST /api/download":
                    startDownload(b.getString("url"), b.optString("sha1", null), b.optLong("size", 0));
                    break;
                case "POST /api/download/cancel":
                    cancelDownload = true;
                    break;
                case "POST /api/restore":
                    forceForTests = b.optBoolean("debug_force");
                    startRestore(b.getString("file"), b.optBoolean("erase"), b.optBoolean("dry_run"));
                    break;
                case "POST /api/ipsws/delete":
                    if (!safeIpsw(b.getString("file")).delete()) throw new IOException("无法删除该文件");
                    break;
                case "POST /api/log/clear":
                    synchronized (this) {
                        log.clear();
                    }
                    break;
                case "POST /api/usb/request":
                    synchronized (this) {
                        permissionAsked.clear();  // 监视线程会再次请求权限
                    }
                    break;
                default:
                    return error("未找到");
            }
            return "{\"ok\":true}";
        } catch (Exception e) {
            return error(e.getMessage() != null ? e.getMessage() : e.toString());
        }
    }

    private static String error(String msg) {
        JSONObject o = new JSONObject();
        put(o, "error", msg);
        return o.toString();
    }

    private synchronized JSONObject state(long since) throws JSONException {
        JSONObject s = new JSONObject();
        s.put("device", device == null ? JSONObject.NULL : new JSONObject(device.toString()));
        s.put("device_error", JSONObject.NULL);
        s.put("download", download == null ? JSONObject.NULL : new JSONObject(download.toString()));
        s.put("restore", new JSONObject(restore.toString()));
        JSONArray usbArr = new JSONArray();
        for (Map.Entry<String, Boolean> e : usbDevices.entrySet()) {
            usbArr.put(new JSONObject().put("name", e.getKey()).put("permission", e.getValue()));
        }
        s.put("usb", usbArr);
        long first = logSeq - log.size();
        JSONArray lines = new JSONArray();
        long i = first;
        for (String l : log) {
            if (i++ >= since) lines.put(l);
        }
        s.put("log", lines);
        s.put("log_next", logSeq);
        return s;
    }

    private JSONObject firmwares(String id) throws Exception {
        if (id == null || !IDENTIFIER.matcher(id).matches()) throw new IllegalArgumentException("无效的标识符");
        JSONObject data = null;
        Exception last = null;
        for (int attempt = 1; attempt <= 3 && data == null; attempt++) {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(IPSW_API + id + "?type=ipsw").openConnection();
                c.setConnectTimeout(15000);
                c.setReadTimeout(20000);
                c.setRequestProperty("User-Agent", "dfu-mac-android");
                try (InputStream in = c.getInputStream()) {
                    data = new JSONObject(new String(readAll(in), "UTF-8"));
                }
            } catch (Exception e) {
                last = e;
                if (attempt < 3) {
                    try {
                        Thread.sleep(1500L * attempt);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new Exception("固件列表查询已中断");
                    }
                }
            }
        }
        if (data == null) throw new Exception("无法获取固件列表（已重试 3 次）："
                + (last != null && last.getMessage() != null ? last.getMessage() : String.valueOf(last))
                + "。请检查手机网络后重试，或在电脑上自行下载 IPSW 后通过“导入已下载的 IPSW”使用。");
        JSONArray out = new JSONArray();
        JSONArray fws = data.optJSONArray("firmwares");
        String[] keys = {"version", "buildid", "url", "filesize", "sha1sum", "releasedate", "signed"};
        for (int i = 0; fws != null && i < fws.length(); i++) {
            JSONObject f = fws.getJSONObject(i);
            JSONObject o = new JSONObject();
            for (String k : keys) {
                o.put(k, f.opt(k));
            }
            out.put(o);
        }
        return new JSONObject().put("name", data.optString("name")).put("identifier", id).put("firmwares", out);
    }

    private JSONObject localIpsws() throws JSONException {
        JSONArray files = new JSONArray();
        File[] list = ipswDir.listFiles();
        if (list != null) {
            Arrays.sort(list);
            for (File f : list) {
                if (f.getName().endsWith(".ipsw")) {
                    files.put(new JSONObject().put("file", f.getName()).put("size", f.length()));
                }
            }
        }
        StatFs st = new StatFs(ipswDir.getAbsolutePath());
        return new JSONObject()
                .put("files", files)
                .put("free", st.getAvailableBytes())
                .put("total", st.getTotalBytes());
    }

    private File safeIpsw(String name) throws IOException {
        File f = new File(ipswDir, new File(name).getName());
        if (!f.getName().endsWith(".ipsw") || !f.isFile()) throw new IOException("文件不存在");
        return f;
    }

    // ------------------------------------------------------------------ 下载

    private void startDownload(String url, String sha1, long size) throws IOException {
        Uri u = Uri.parse(url);
        String host = u.getHost() == null ? "" : u.getHost();
        if (!"https".equals(u.getScheme()) || !(host.endsWith(".apple.com") || host.endsWith(".cdn-apple.com"))) {
            throw new IOException("仅允许从 Apple 服务器下载");
        }
        String name = new File(u.getPath()).getName();
        File part = new File(ipswDir, name + ".part");
        long have = part.exists() ? part.length() : 0;
        long free = new StatFs(ipswDir.getAbsolutePath()).getAvailableBytes();
        if (size > 0 && free < size - have) {
            throw new IOException("空间不足：需要 " + fmt(size - have) + "，可用 " + fmt(free));
        }
        synchronized (this) {
            if (downloadActive()) {
                throw new IOException("已有下载或导入正在进行");
            }
            download = new JSONObject();
            put(download, "file", name);
            put(download, "total", size);
            put(download, "done", have);
            put(download, "speed", 0);
            put(download, "status", "running");
            put(download, "error", JSONObject.NULL);
        }
        cancelDownload = false;
        EngineService.start(ctx);
        startThread("download", () -> downloadWorker(url, name, sha1));
    }

    private void downloadWorker(String url, String name, String sha1) {
        File fin = new File(ipswDir, name);
        File part = new File(ipswDir, name + ".part");
        wakeLock.acquire(12 * 60 * 60 * 1000L);
        try {
            MessageDigest h = MessageDigest.getInstance("SHA-1");
            long have = part.exists() ? part.length() : 0;
            if (have > 0) {
                setDl("status", "checking");  // 重新计算已下载部分的哈希，以便断点续传
                try (InputStream in = new FileInputStream(part)) {
                    byte[] buf = new byte[4 << 20];
                    int n;
                    while ((n = in.read(buf)) > 0) h.update(buf, 0, n);
                }
                setDl("status", "running");
            }
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(20000);
            c.setReadTimeout(60000);
            c.setRequestProperty("User-Agent", "dfu-mac-android");
            if (have > 0) c.setRequestProperty("Range", "bytes=" + have + "-");
            int code = c.getResponseCode();
            boolean append = have > 0 && code == 206;
            if (!append) {
                h.reset();
                have = 0;
            }
            long len = c.getContentLengthLong();
            if (len > 0) setDl("total", have + len);
            setDl("done", have);
            try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(part, append)) {
                byte[] buf = new byte[1 << 20];
                long done = have, t0 = System.nanoTime(), b0 = have;
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (cancelDownload) {
                        setDl("status", "cancelled");
                        return;
                    }
                    out.write(buf, 0, n);
                    h.update(buf, 0, n);
                    done += n;
                    long now = System.nanoTime();
                    if (now - t0 >= 1_000_000_000L) {
                        setDl("speed", (done - b0) * 1e9 / (now - t0));
                        t0 = now;
                        b0 = done;
                    }
                    setDl("done", done);
                }
            }
            if (sha1 != null && !sha1.isEmpty() && !hex(h.digest()).equalsIgnoreCase(sha1)) {
                part.delete();
                throw new IOException("SHA1 不一致：文件已损坏，请重新下载。");
            }
            if (!part.renameTo(fin)) throw new IOException("无法重命名该文件");
            setDl("status", "done");
        } catch (Exception e) {
            synchronized (this) {
                put(download, "status", "error");
                put(download, "error", e.getMessage() != null ? e.getMessage() : e.toString());
            }
        } finally {
            wakeLock.release();
        }
    }

    // ------------------------------------------------------------------ 导入已下载的 IPSW

    /**
     * 把用户选中的 .ipsw（来自“下载”文件夹、U 盘、云端等）复制到应用目录。
     * 之所以复制而不是原地使用，是因为 idevicerestore 需要一个常规的文件路径。
     */
    void importIpsw(Uri uri) {
        String name = null;
        long size = -1;
        try (Cursor c = ctx.getContentResolver().query(uri,
                new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE},
                null, null, null)) {
            if (c != null && c.moveToFirst()) {
                name = c.getString(0);
                if (!c.isNull(1)) size = c.getLong(1);
            }
        } catch (RuntimeException e) {
            addLog("无法读取文件名：" + e);
        }
        if (name == null) name = "imported.ipsw";
        name = new File(name).getName();
        String fname = name;
        synchronized (this) {
            if (downloadActive()) {
                addLog("已有下载或导入正在进行");
                return;
            }
            download = new JSONObject();
            put(download, "file", fname);
            put(download, "total", size > 0 ? size : JSONObject.NULL);
            put(download, "done", 0);
            put(download, "speed", 0);
            put(download, "status", "copying");
            put(download, "error", JSONObject.NULL);
            if (!fname.toLowerCase(Locale.ROOT).endsWith(".ipsw")) {
                put(download, "status", "error");
                put(download, "error", "“" + fname + "” 不是 .ipsw 文件");
                return;
            }
            long free = new StatFs(ipswDir.getAbsolutePath()).getAvailableBytes();
            if (size > 0 && free < size) {
                put(download, "status", "error");
                put(download, "error", "空间不足：需要 " + fmt(size) + "，可用 " + fmt(free));
                return;
            }
        }
        cancelDownload = false;
        EngineService.start(ctx);
        startThread("import", () -> {
            File part = new File(ipswDir, fname + ".part");
            wakeLock.acquire(2 * 60 * 60 * 1000L);
            try (InputStream in = ctx.getContentResolver().openInputStream(uri);
                 OutputStream out = new FileOutputStream(part)) {
                if (in == null) throw new IOException("无法打开该文件");
                byte[] buf = new byte[4 << 20];
                long done = 0, t0 = System.nanoTime(), b0 = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (cancelDownload) {
                        out.close();
                        part.delete();
                        setDl("status", "cancelled");
                        return;
                    }
                    out.write(buf, 0, n);
                    done += n;
                    long now = System.nanoTime();
                    if (now - t0 >= 1_000_000_000L) {
                        setDl("speed", (done - b0) * 1e9 / (now - t0));
                        t0 = now;
                        b0 = done;
                    }
                    setDl("done", done);
                }
                out.close();
                if (!part.renameTo(new File(ipswDir, fname))) throw new IOException("无法重命名该文件");
                setDl("total", done);
                setDl("status", "imported");
                addLog("已导入 " + fname + "（" + fmt(done) + "）");
            } catch (Exception e) {
                part.delete();
                synchronized (this) {
                    put(download, "status", "error");
                    put(download, "error", e.getMessage() != null ? e.getMessage() : e.toString());
                }
            } finally {
                wakeLock.release();
            }
        });
    }

    private synchronized void setDl(String k, Object v) {
        put(download, k, v);
    }

    // ------------------------------------------------------------------ 恢复

    private void startRestore(String fileName, boolean erase, boolean dryRun) throws IOException {
        File ipsw = safeIpsw(fileName);
        if (!dryRun) checkBattery();
        synchronized (this) {
            if ("running".equals(restore.optString("status"))) throw new IOException("已有恢复正在进行");
            if (downloadActive()) throw new IOException("请等待下载或导入完成");
            // 仅调试构建：让测试在没有连接 Mac 的情况下也能驱动引擎
            boolean debugForce = forceForTests
                    && (ctx.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
            if (device == null && !debugForce) throw new IOException("未连接处于 DFU 模式的 Mac");
            restore = idleRestore();
            put(restore, "status", "running");
            put(restore, "step", dryRun ? "正在测试…" : "正在启动…");
            put(restore, "file", ipsw.getName());
            put(restore, "erase", erase);
            put(restore, "dry_run", dryRun);
            put(restore, "started", System.currentTimeMillis() / 1000.0);
        }
        EngineService.start(ctx);
        startThread("restore", () -> {
            wakeLock.acquire(3 * 60 * 60 * 1000L);
            addLog("$ idevicerestore " + (erase ? "-e " : "") + (dryRun ? "-t " : "") + ipsw.getName());
            int code;
            try {
                code = Engine.nativeRestore(ipsw.getAbsolutePath(), cacheDir.getAbsolutePath(), erase, dryRun);
            } finally {
                wakeLock.release();
            }
            addLog("[idevicerestore 已退出，退出码 " + code + "]");
            synchronized (this) {
                put(restore, "exit_code", code);
                if (code == 0) {
                    put(restore, "status", "done");
                    put(restore, "progress", 1.0);
                    put(restore, "step", dryRun
                            ? "测试通过：Mac、固件和 Apple 签名均正常。"
                            : "恢复完成！");
                } else {
                    put(restore, "status", "error");
                    put(restore, "step", (dryRun ? "测试失败" : "失败") + "（退出码 " + code + "）。"
                            + "Mac 通常会自动回到 DFU/恢复模式，等它重新连接后可直接重试"
                            + "（IPSW 已保留，无需重新下载）。请查看日志。");
                }
            }
        });
    }

    /** Mac 可能通过数据线从手机取电；电量过低时不要开始恢复。 */
    private void checkBattery() throws IOException {
        BatteryManager bm = (BatteryManager) ctx.getSystemService(Context.BATTERY_SERVICE);
        int level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        if (level > 0 && level < 30 && !bm.isCharging()) {
            throw new IOException("当前电量 " + level + "%。开始前请先充电到 30% 以上。");
        }
    }

    private static JSONObject idleRestore() {
        JSONObject r = new JSONObject();
        put(r, "status", "idle");
        put(r, "progress", JSONObject.NULL);
        put(r, "step", JSONObject.NULL);
        put(r, "file", JSONObject.NULL);
        put(r, "erase", false);
        put(r, "dry_run", false);
        put(r, "exit_code", JSONObject.NULL);
        put(r, "started", JSONObject.NULL);
        return r;
    }

    // ------------------------------------------------------------------ 辅助方法

    private static void put(JSONObject o, String k, Object v) {
        try {
            o.put(k, v);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void startThread(String name, Runnable r) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        t.start();
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    private static long parseLong(String s) {
        try {
            return s == null ? 0 : Long.parseLong(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    private static String fmt(long n) {
        double v = n;
        String[] u = {"B", "KB", "MB", "GB", "TB"};
        int i = 0;
        while (v >= 1024 && i < u.length - 1) {
            v /= 1024;
            i++;
        }
        return String.format(Locale.US, "%.1f %s", v, u[i]);
    }

    private void copyAsset(String asset, File dest) {
        try (InputStream in = ctx.getAssets().open(asset); OutputStream out = new FileOutputStream(dest)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } catch (IOException e) {
            addLog("无法复制 " + asset + "：" + e);
        }
    }
}
