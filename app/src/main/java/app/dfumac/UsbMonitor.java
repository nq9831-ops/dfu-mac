package app.dfumac;

import android.content.Context;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * 轮询 USB 设备（Android 不会通知 libusb，因此每 400 毫秒对比一次设备列表），
 * 把设备的出现/消失/重新枚举翻译成 libusb 的 attach/detach 事件。
 *
 * 权限申请交给 {@link UsbPermissionPrompter}，设备信息查询交给 {@link DevicePoller}。
 */
final class UsbMonitor {
    static final int APPLE_VID = 0x05AC;

    private final UsbManager usb;
    private final LogStore log;
    private final BooleanSupplier isRestoring;
    private final UsbPermissionPrompter permission;
    private final DevicePoller poller;

    // 共享状态（由 "this" 守护）
    private final Map<String, Boolean> devices = new HashMap<>();   // 设备名 -> 是否已授权
    private final Set<String> attached = new HashSet<>();           // 已上报给 libusb 的设备
    /** 上一次轮询看到的 PID：同一 bus/addr 被重新枚举时 PID 会变（f014 → 1881 → 1281）。 */
    private final Map<String, Integer> pids = new HashMap<>();

    UsbMonitor(Context ctx, UsbManager usb, LogStore log, BooleanSupplier isRestoring) {
        this.usb = usb;
        this.log = log;
        this.isRestoring = isRestoring;
        this.permission = new UsbPermissionPrompter(ctx, usb, log, isRestoring);
        this.poller = new DevicePoller(log, isRestoring, this::hasAttachedDevice);
    }

    void start() {
        permission.register();
        Util.startThread("usb-monitor", this::monitorLoop);
        poller.start();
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
    JSONObject deviceCopy() throws JSONException {
        return poller.copy();
    }

    boolean hasDevice() {
        return poller.hasDevice();
    }

    /** 用户在界面点“再次请求权限”：清空记录，轮询线程会重新申请。 */
    void requestPermissionAgain() {
        permission.reset();
    }

    /** 恢复开始后 USB 被 idevicerestore 独占，清掉过期信息，避免界面继续显示旧状态。 */
    void onRestoreStarted() {
        poller.reset();
    }

    private synchronized boolean hasAttachedDevice() {
        return devices.containsValue(true);
    }

    private void monitorLoop() {
        while (true) {
            Map<String, UsbDevice> now = new HashMap<>();
            for (UsbDevice d : usb.getDeviceList().values()) {
                if (d.getVendorId() == APPLE_VID) now.put(d.getDeviceName(), d);
            }
            // 设备可能在同一 bus/addr 上重新枚举（Port DFU → DFU → Recovery），这时名字不变、
            // 只有 PID 会变。注意 UsbManager.getDeviceList() 每次调用都会新建 UsbDevice 对象，
            // 不能用对象身份比较（那会每个轮询周期都误判一次重新枚举）。
            List<String> replaced = new ArrayList<>();
            List<String> discovered = new ArrayList<>();
            synchronized (this) {
                for (Map.Entry<String, UsbDevice> e : now.entrySet()) {
                    Integer oldPid = pids.get(e.getKey());
                    if (oldPid == null) {
                        discovered.add(e.getKey());
                    } else if (oldPid != e.getValue().getProductId()) {
                        replaced.add(e.getKey());
                    }
                }
                pids.clear();
                for (Map.Entry<String, UsbDevice> e : now.entrySet()) {
                    pids.put(e.getKey(), e.getValue().getProductId());
                }
            }
            for (String name : replaced) {
                if (!attached.remove(name)) continue;
                int[] ba = busAddr(name);
                if (ba != null) Engine.nativeDeviceDetached(ba[0], ba[1]);
                UsbDevice d = now.get(name);
                log.add(String.format("[USB] 重新枚举 %s（PID 变为 %04x）", name,
                        d == null ? 0 : d.getProductId()));
            }
            for (String name : discovered) {
                UsbDevice d = now.get(name);
                if (d != null) {
                    log.add(String.format("[USB] 发现 %s（%04x:%04x）%s", name, d.getVendorId(),
                            d.getProductId(), usb.hasPermission(d) ? "已授权" : "未授权"));
                }
            }
            Map<String, Boolean> status = new HashMap<>();
            for (UsbDevice d : now.values()) {
                String name = d.getDeviceName();
                boolean perm = usb.hasPermission(d);
                status.put(name, perm);
                if (perm && !attached.contains(name)) {
                    int[] ba = busAddr(name);
                    if (ba != null) {
                        log.add(String.format("[USB] 已连接 %s（%04x:%04x）", name, d.getVendorId(), d.getProductId()));
                        int rc = Engine.nativeDeviceAttached(ba[0], ba[1]);
                        if (rc != 0) log.add(String.format("[USB] 无法向 libusb 注入设备 %s（rc=%d）", name, rc));
                        attached.add(name);
                    }
                } else if (!perm) {
                    permission.maybeRequest(d);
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
            permission.retainOnly(now.keySet());
            synchronized (this) {
                devices.clear();
                devices.putAll(status);
            }
            Util.sleep(400);
        }
    }

    private static int[] busAddr(String name) {
        String[] p = name.split("/");  // /dev/bus/usb/001/002
        try {
            return new int[] {Integer.parseInt(p[p.length - 2]), Integer.parseInt(p[p.length - 1])};
        } catch (RuntimeException e) {
            return null;
        }
    }
}
