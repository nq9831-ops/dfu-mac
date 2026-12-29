package app.dfumac;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.VibrationEffect;
import android.os.Vibrator;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * 申请 USB 权限：设备被看见 2 秒后弹第一次申请（先让 Android 自带“打开方式”提示出现），
 * 恢复进行中每 10 秒重试一次并震动提醒——设备每次重新枚举都会换成未授权的新实例，
 * 用户很容易错过弹窗。权限结果写进日志。
 */
final class UsbPermissionPrompter {
    /** 请求 USB 权限前的延迟：Android 可能会先弹出自带的“打开方式”提示。 */
    private static final long DELAY_MS = 2000;
    /** 恢复进行中重复申请权限的间隔。 */
    private static final long RETRY_MS = 10000;
    private static final String ACTION_USB_PERMISSION = "app.dfumac.USB_PERMISSION";

    private final Context ctx;
    private final UsbManager usb;
    private final LogStore log;
    private final BooleanSupplier isRestoring;

    // 按设备名记录：看见的时间、上次申请的时间（由 this 守护）
    private final Map<String, Long> firstSeen = new HashMap<>();
    private final Map<String, Long> lastAsk = new HashMap<>();

    private final BroadcastReceiver permissionResult = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            UsbDevice d = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
            boolean granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
            log.add("[USB] 权限" + (granted ? "已授予 " : "被拒绝 ") + (d == null ? "未知设备" : d.getDeviceName()));
        }
    };

    UsbPermissionPrompter(Context ctx, UsbManager usb, LogStore log, BooleanSupplier isRestoring) {
        this.ctx = ctx;
        this.usb = usb;
        this.log = log;
        this.isRestoring = isRestoring;
    }

    // RECEIVER_NOT_EXPORTED 是 API 33 才有的参数；30–32 上只能用两参数版本
    @SuppressWarnings("UnspecifiedRegisterReceiverFlag")
    void register() {
        IntentFilter f = new IntentFilter(ACTION_USB_PERMISSION);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ctx.registerReceiver(permissionResult, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            ctx.registerReceiver(permissionResult, f);
        }
    }

    /** 用户在界面点“再次请求权限”：清空记录，下一轮轮询会立刻重新申请。 */
    synchronized void reset() {
        firstSeen.clear();
        lastAsk.clear();
    }

    /** 设备已移除：清掉它们的计时记录。 */
    synchronized void retainOnly(Set<String> names) {
        firstSeen.keySet().retainAll(names);
        lastAsk.keySet().retainAll(names);
    }

    /** 每轮轮询对每个未授权设备调用：满足时间条件就发起申请。 */
    void maybeRequest(UsbDevice d) {
        String name = d.getDeviceName();
        long nowMs = System.currentTimeMillis();
        // 在锁外取：isRestoring 会进 RestoreManager.running()（拿 jobLock），避免持有本锁时跨锁
        boolean restoring = isRestoring.getAsBoolean();
        boolean ask = false;
        boolean retry = false;
        synchronized (this) {
            Long seen = firstSeen.get(name);
            if (seen == null) {
                firstSeen.put(name, nowMs);
            } else if (nowMs - seen >= DELAY_MS) {
                Long prev = lastAsk.get(name);
                // 恢复过程中设备会被反复重新枚举，用户很容易错过弹窗，因此持续重试
                if (prev == null || (restoring && nowMs - prev >= RETRY_MS)) {
                    retry = prev != null;
                    lastAsk.put(name, nowMs);
                    ask = true;
                }
            }
        }
        if (ask) request(d, retry);
    }

    private void request(UsbDevice d, boolean retry) {
        log.add(String.format("[USB] 申请 %s（%04x:%04x）的权限：请在弹窗中勾选“一律允许”%s",
                d.getDeviceName(), d.getVendorId(), d.getProductId(), retry ? "（重试）" : ""));
        if (isRestoring.getAsBoolean()) {
            Vibrator v = ctx.getSystemService(Vibrator.class);
            if (v != null) v.vibrate(VibrationEffect.createWaveform(new long[] {0, 400, 200, 400}, -1));
        }
        Intent i = new Intent(ACTION_USB_PERMISSION).setPackage(ctx.getPackageName());
        PendingIntent pi = PendingIntent.getBroadcast(ctx, 0, i,
                PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        usb.requestPermission(d, pi);
    }
}
