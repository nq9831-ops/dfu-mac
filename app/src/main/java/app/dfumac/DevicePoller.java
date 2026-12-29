package app.dfumac;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.function.BooleanSupplier;

/**
 * 设备信息轮询：每 1.5 秒用 libirecovery 查询 DFU/恢复模式中的 Mac
 * （型号、模式、CPID、ECID…），只在信息变化时写一行日志。
 * 恢复进行中不查询——USB 由 idevicerestore 独占。
 */
final class DevicePoller {
    private static final long INTERVAL_MS = 1500;

    private final LogStore log;
    private final BooleanSupplier isRestoring;
    private final BooleanSupplier anyAttached;

    private JSONObject device;
    /** 上次写进日志的设备摘要，用于只在设备信息变化时输出一行。 */
    private String deviceSummary;

    DevicePoller(LogStore log, BooleanSupplier isRestoring, BooleanSupplier anyAttached) {
        this.log = log;
        this.isRestoring = isRestoring;
        this.anyAttached = anyAttached;
    }

    void start() {
        Util.startThread("device-poller", this::loop);
    }

    /** 处于 DFU/恢复模式的设备信息；没有则返回 null。 */
    synchronized JSONObject copy() throws JSONException {
        return device == null ? null : new JSONObject(device.toString());
    }

    synchronized boolean hasDevice() {
        return device != null;
    }

    /** 恢复开始后 USB 被 idevicerestore 独占，清掉过期信息，避免界面继续显示旧状态。 */
    synchronized void reset() {
        device = null;
        deviceSummary = null;
    }

    private void loop() {
        while (true) {
            if (!isRestoring.getAsBoolean()) pollOnce();
            Util.sleep(INTERVAL_MS);
        }
    }

    private void pollOnce() {
        JSONObject info = null;
        if (anyAttached.getAsBoolean()) {
            String json = Engine.nativeQueryDevice();
            if (json != null) {
                try {
                    info = new JSONObject(json);
                } catch (JSONException ignored) {
                }
            }
        }
        // 查询期间恢复可能刚好开始（USB 已归 idevicerestore）：别把旧设备又写回去
        if (isRestoring.getAsBoolean()) return;
        String summary = null;
        boolean gone = false;
        synchronized (this) {
            device = info;
            if (info == null) {
                if (deviceSummary != null) {
                    deviceSummary = null;
                    gone = true;
                }
            } else {
                String s = describe(info);
                if (!s.equals(deviceSummary)) {
                    deviceSummary = s;
                    summary = s;
                }
            }
        }
        if (summary != null) log.add("[USB] 设备信息：" + summary);
        else if (gone) log.add("[USB] 设备已不在 DFU/恢复模式");
    }

    /** 设备模式/型号/标识的一行摘要，用于判断设备是否换了模式重新出现。 */
    private static String describe(JSONObject info) {
        StringBuilder sb = new StringBuilder();
        sb.append(info.optString("NAME", info.optString("PRODUCT", "?")))
          .append("（").append(info.optString("MODE", "?")).append("）");
        String product = info.optString("PRODUCT");
        if (!product.isEmpty()) sb.append(" · ").append(product);
        String cpid = info.optString("CPID");
        if (!cpid.isEmpty()) sb.append(" · CPID ").append(cpid);
        String ecid = info.optString("ECID");
        if (!ecid.isEmpty()) sb.append(" · ECID ").append(ecid);
        return sb.toString();
    }
}
