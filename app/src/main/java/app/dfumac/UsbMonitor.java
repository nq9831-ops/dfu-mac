package app.dfumac;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.VibrationEffect;
import android.os.Vibrator;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * 轮询 USB 设备（Android 不会通知 libusb，因此每 400 毫秒对比一次设备列表），
 * 申请 USB 权限，并维护处于 DFU/恢复模式的设备信息。
 */
final class UsbMonitor {
    static final int APPLE_VID = 0x05AC;
    /** 请求 USB 权限前的延迟：Android 可能会先弹出自带的“打开方式”提示。 */
    private static final long PERMISSION_DELAY_MS = 2000;
    private static final String ACTION_USB_PERMISSION = "app.dfumac.USB_PERMISSION";

    private final Context ctx;
    private final UsbManager usb;
    private final LogStore log;
    private final BooleanSupplier isRestoring;

    // 共享状态（由 "this" 守护）
    private final Map<String, Boolean> devices = new HashMap<>();   // 设备名 -> 是否已授权
    private final Set<String> attached = new HashSet<>();           // 已上报给 libusb 的设备
    private final Set<String> permissionAsked = new HashSet<>();
    private final Map<String, Long> firstSeen = new HashMap<>();
    private JSONObject device;

    UsbMonitor(Context ctx, UsbManager usb, LogStore log, BooleanSupplier isRestoring) {
        this.ctx = ctx;
        this.usb = usb;
        this.log = log;
        this.isRestoring = isRestoring;
    }

    void start() {
        Util.startThread("usb-monitor", this::monitorLoop);
        Util.startThread("device-poller", this::pollerLoop);
    }

    /** 供 Web UI 构建 /api/state 用的 USB 列表快照。 */
    synchronized JSONArray usbJson() throws JSONException {
        JSONArray arr = new JSONArray();
        for (Map.Entry<String, Boolean> e : devices.entrySet()) {
            JSONObject o = new JSONObject();
            Util.put(o, "name", e.getKey());
            Util.put(o, "permission", e.getValue());
            arr.put(o);
        }
        return arr;
    }

    /** 处于 DFU/恢复模式的设备信息；没有则返回 null。 */
    synchronized JSONObject deviceCopy() throws JSONException {
        return device == null ? null : new JSONObject(device.toString());
    }

    synchronized boolean hasDevice() {
        return device != null;
    }

    /** 用户在界面点“再次请求权限”：清空记录，轮询线程会重新申请。 */
    synchronized void requestPermissionAgain() {
        permissionAsked.clear();
    }

    private void monitorLoop() {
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
                        log.add(String.format("[USB] 已连接 %s（PID 0x%04x）", name, d.getProductId()));
                        Engine.nativeDeviceAttached(ba[0], ba[1]);
                        attached.add(name);
                    }
                } else if (!perm) {
                    // permissionAsked / firstSeen 也会被 JS 线程（“再次请求权限”）访问，统一加锁
                    boolean ask = false;
                    synchronized (this) {
                        if (!permissionAsked.contains(name)) {
                            Long seen = firstSeen.get(name);
                            if (seen == null) {
                                firstSeen.put(name, System.currentTimeMillis());
                            } else if (System.currentTimeMillis() - seen >= PERMISSION_DELAY_MS) {
                                permissionAsked.add(name);
                                ask = true;
                            }
                        }
                    }
                    if (ask) requestPermission(d);
                }
            }
            for (String name : new HashSet<>(attached)) {
                if (!now.containsKey(name) || !Boolean.TRUE.equals(status.get(name))) {
                    int[] ba = busAddr(name);
                    if (ba != null) Engine.nativeDeviceDetached(ba[0], ba[1]);
                    attached.remove(name);
                    log.add("[USB] 已断开 " + name);
                }
            }
            synchronized (this) {
                permissionAsked.retainAll(now.keySet());
                firstSeen.keySet().retainAll(now.keySet());
                devices.clear();
                devices.putAll(status);
            }
            Util.sleep(400);
        }
    }

    private void requestPermission(UsbDevice d) {
        if (isRestoring.getAsBoolean()) {
            log.add("[USB] Android 正在请求使用 Mac 的权限：请同意该请求");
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

    private void pollerLoop() {
        while (true) {
            boolean busy = isRestoring.getAsBoolean();
            boolean anyAttached;
            synchronized (this) {
                anyAttached = devices.containsValue(true);
            }
            if (!busy) {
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
            Util.sleep(1500);
        }
    }
}
