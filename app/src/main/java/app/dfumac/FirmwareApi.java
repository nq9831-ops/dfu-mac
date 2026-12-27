package app.dfumac;

import android.os.StatFs;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;
import java.util.regex.Pattern;

/** 固件列表查询（ipsw.me）与本机 IPSW 文件管理。 */
final class FirmwareApi {
    private static final String IPSW_API = "https://api.ipsw.me/v4/device/";
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z]+\\d+,\\d+");
    private static final String[] FIRMWARE_KEYS =
            {"version", "buildid", "url", "filesize", "sha1sum", "releasedate", "signed"};

    private final File ipswDir;

    FirmwareApi(File ipswDir) {
        this.ipswDir = ipswDir;
    }

    /** 查询某机型 Apple 仍在签名的固件（失败重试 3 次，递增退避）。 */
    JSONObject query(String id) throws Exception {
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
                    data = new JSONObject(new String(Util.readAll(in), "UTF-8"));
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
        for (int i = 0; fws != null && i < fws.length(); i++) {
            JSONObject f = fws.getJSONObject(i);
            JSONObject o = new JSONObject();
            for (String k : FIRMWARE_KEYS) {
                Util.put(o, k, f.opt(k));
            }
            out.put(o);
        }
        return new JSONObject().put("name", data.optString("name")).put("identifier", id).put("firmwares", out);
    }

    /** 本机已下载的 IPSW 及磁盘剩余空间。 */
    JSONObject localIpsws() throws JSONException {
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

    /** 把用户传来的文件名解析为 ipsw 目录下的真实文件，拒绝目录穿越与非 .ipsw。 */
    File resolve(String name) throws IOException {
        File f = new File(ipswDir, new File(name).getName());
        if (!f.getName().endsWith(".ipsw") || !f.isFile()) throw new IOException("文件不存在");
        return f;
    }
}
