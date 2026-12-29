package app.dfumac;

import android.net.Uri;

import org.json.JSONObject;

import java.io.IOException;

/**
 * Web UI 的 JSON API 路由：把 (method, path, body) 派发给各子系统，
 * 并把异常收敛成 {"error": …} 返回。
 *
 * GET /api/state 需要跨子系统的一致性快照，仍在 Core 里处理。
 */
final class Api {
    private final FirmwareApi firmwares;
    private final DownloadManager downloads;
    private final RestoreManager restores;
    private final UsbMonitor usb;
    private final LogStore log;

    Api(FirmwareApi firmwares, DownloadManager downloads, RestoreManager restores, UsbMonitor usb, LogStore log) {
        this.firmwares = firmwares;
        this.downloads = downloads;
        this.restores = restores;
        this.usb = usb;
        this.log = log;
    }

    String handle(String method, String path, String body) {
        try {
            Uri uri = Uri.parse("app://x" + path);
            JSONObject b = body == null || body.isEmpty() ? new JSONObject() : new JSONObject(body);
            switch (method + " " + uri.getPath()) {
                case "GET /api/firmwares":
                    return firmwares.firmwares(uri.getQueryParameter("id")).toString();
                case "GET /api/ipsws":
                    return firmwares.localIpsws().toString();
                case "POST /api/download":
                    downloads.start(b.getString("url"), b.optString("sha1", null), b.optLong("size", 0));
                    break;
                case "POST /api/download/cancel":
                    downloads.cancel();
                    break;
                case "POST /api/restore":
                    restores.start(b.getString("file"), b.optBoolean("erase"), b.optBoolean("dry_run"),
                            b.optBoolean("debug_force"));
                    break;
                case "POST /api/ipsws/delete":
                    if (!firmwares.resolve(b.getString("file")).delete()) throw new IOException("无法删除该文件");
                    break;
                case "POST /api/log/clear":
                    log.clear();
                    break;
                case "POST /api/usb/request":
                    usb.requestPermissionAgain();
                    break;
                default:
                    return error("未找到");
            }
            return "{\"ok\":true}";
        } catch (Exception e) {
            return error(e.getMessage() != null ? e.getMessage() : e.toString());
        }
    }

    /** 构造 {"error": msg}。 */
    static String error(String msg) {
        JSONObject o = new JSONObject();
        Util.put(o, "error", msg);
        return o.toString();
    }
}
