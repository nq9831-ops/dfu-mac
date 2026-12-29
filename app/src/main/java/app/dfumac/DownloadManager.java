package app.dfumac;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.PowerManager;
import android.os.StatFs;
import android.provider.OpenableColumns;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Locale;

/** 从 Apple 服务器下载 IPSW（支持断点续传），或把用户选中的 .ipsw 复制进应用目录。 */
final class DownloadManager {
    private final Context ctx;
    private final File ipswDir;
    private final PowerManager.WakeLock wakeLock;
    private final LogStore log;
    private final Object lock;   // 与 RestoreManager 共用：下载与恢复互斥

    // 共享状态（由 lock 守护）
    private JSONObject download;
    private volatile boolean cancelDownload;

    DownloadManager(Context ctx, File ipswDir, PowerManager.WakeLock wakeLock, LogStore log, Object lock) {
        this.ctx = ctx;
        this.ipswDir = ipswDir;
        this.wakeLock = wakeLock;
        this.log = log;
        this.lock = lock;
    }

    JSONObject copy() throws JSONException {
        synchronized (lock) {
            return download == null ? null : new JSONObject(download.toString());
        }
    }

    /** 下载或导入进行中（二者共用同一条进度条）。 */
    boolean active() {
        synchronized (lock) {
            if (download == null) return false;
            String st = download.optString("status");
            return "running".equals(st) || "checking".equals(st) || "copying".equals(st);
        }
    }

    void cancel() {
        cancelDownload = true;
    }

    void start(String url, String sha1, long size) throws IOException {
        Uri u = Uri.parse(url);
        String host = u.getHost() == null ? "" : u.getHost();
        if (!"https".equals(u.getScheme()) || !(host.endsWith(".apple.com") || host.endsWith(".cdn-apple.com"))) {
            throw new IOException("仅允许从 Apple 服务器下载");
        }
        String raw = new File(u.getPath()).getName();
        final String name = raw.isEmpty() ? "firmware.ipsw" : raw;
        synchronized (lock) {
            if (active()) {
                throw new IOException("已有下载或导入正在进行");
            }
            File part = new File(ipswDir, name + ".part");
            long have = part.exists() ? part.length() : 0;
            long free = new StatFs(ipswDir.getAbsolutePath()).getAvailableBytes();
            if (size > 0 && free < size - have) {
                throw new IOException("空间不足：需要 " + Util.fmt(size - have) + "，可用 " + Util.fmt(free));
            }
            download = new JSONObject();
            Util.put(download, "file", name);
            Util.put(download, "total", size);
            Util.put(download, "done", have);
            Util.put(download, "speed", 0);
            Util.put(download, "status", "running");
            Util.put(download, "error", JSONObject.NULL);
        }
        cancelDownload = false;
        try {
            EngineService.start(ctx);
            Util.startThread("download", () -> downloadWorker(url, name, sha1));
        } catch (Throwable t) {
            Exception e = new IOException("无法启动下载：" + (t.getMessage() != null ? t.getMessage() : t));
            log.add("[download] " + e.getMessage());
            fail(e);
            throw (IOException) e;
        }
    }

    private void downloadWorker(String url, String name, String sha1) {
        File fin = new File(ipswDir, name);
        File part = new File(ipswDir, name + ".part");
        wakeLock.acquire(12 * 60 * 60 * 1000L);
        try {
            MessageDigest h = MessageDigest.getInstance("SHA-1");
            long have = part.exists() ? part.length() : 0;
            if (have > 0) {
                set("status", "checking");  // 重新计算已下载部分的哈希，以便断点续传
                try (InputStream in = new FileInputStream(part)) {
                    byte[] buf = new byte[4 << 20];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        if (cancelDownload) {
                            set("status", "cancelled");
                            return;
                        }
                        h.update(buf, 0, n);
                    }
                }
                set("status", "running");
            }
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(20000);
            c.setReadTimeout(60000);
            c.setRequestProperty("User-Agent", "dfu-mac-android");
            if (have > 0) c.setRequestProperty("Range", "bytes=" + have + "-");
            int code = c.getResponseCode();
            if (code == 416 && have > 0) {
                // 本地 .part 与服务器上的文件对不上（被替换/截断过）：删掉分片，从头重下一次
                log.add("断点续传的位置不被服务器接受（HTTP 416），删除分片后重新下载");
                c.disconnect();
                if (!part.delete()) throw new IOException("无法删除旧的下载分片");
                h.reset();
                have = 0;
                c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(20000);
                c.setReadTimeout(60000);
                c.setRequestProperty("User-Agent", "dfu-mac-android");
                code = c.getResponseCode();
            }
            if (code >= 400) throw new IOException("HTTP " + code + "：" + c.getResponseMessage());
            boolean append = have > 0 && code == 206;
            if (!append) {
                h.reset();
                have = 0;
            }
            long len = c.getContentLengthLong();
            if (len > 0) set("total", have + len);
            set("done", have);
            try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(part, append)) {
                byte[] buf = new byte[1 << 20];
                long done = have, t0 = System.nanoTime(), b0 = have;
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (cancelDownload) {
                        set("status", "cancelled");
                        return;
                    }
                    out.write(buf, 0, n);
                    h.update(buf, 0, n);
                    done += n;
                    long now = System.nanoTime();
                    if (now - t0 >= 1_000_000_000L) {
                        set("speed", (done - b0) * 1e9 / (now - t0));
                        t0 = now;
                        b0 = done;
                    }
                    set("done", done);
                }
            }
            if (sha1 != null && !sha1.isEmpty() && !Util.hex(h.digest()).equalsIgnoreCase(sha1)) {
                part.delete();
                throw new IOException("SHA1 不一致：文件已损坏，请重新下载。");
            }
            if (!part.renameTo(fin)) throw new IOException("无法重命名该文件");
            set("status", "done");
        } catch (Exception e) {
            fail(e);
        } finally {
            wakeLock.release();
        }
    }

    /**
     * 把用户选中的 .ipsw（来自“下载”文件夹、U 盘、云端等）复制到应用目录。
     * 之所以复制而不是原地使用，是因为 idevicerestore 需要一个常规的文件路径。
     */
    void importFrom(Uri uri) {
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
            log.add("无法读取文件名：" + e);
        }
        if (name == null) name = "imported.ipsw";
        name = new File(name).getName();
        String fname = name;
        synchronized (lock) {
            if (active()) {
                log.add("已有下载或导入正在进行");
                return;
            }
            download = new JSONObject();
            Util.put(download, "file", fname);
            Util.put(download, "total", size > 0 ? size : JSONObject.NULL);
            Util.put(download, "done", 0);
            Util.put(download, "speed", 0);
            Util.put(download, "status", "copying");
            Util.put(download, "error", JSONObject.NULL);
            if (!fname.toLowerCase(Locale.ROOT).endsWith(".ipsw")) {
                Util.put(download, "status", "error");
                Util.put(download, "error", "“" + fname + "” 不是 .ipsw 文件");
                return;
            }
            long free = new StatFs(ipswDir.getAbsolutePath()).getAvailableBytes();
            if (size > 0 && free < size) {
                Util.put(download, "status", "error");
                Util.put(download, "error", "空间不足：需要 " + Util.fmt(size) + "，可用 " + Util.fmt(free));
                return;
            }
        }
        cancelDownload = false;
        try {
            EngineService.start(ctx);
            Util.startThread("import", () -> importWorker(uri, fname));
        } catch (Throwable t) {
            Exception e = new IOException("无法启动导入：" + (t.getMessage() != null ? t.getMessage() : t));
            log.add("[import] " + e.getMessage());
            fail(e);
        }
    }

    private void importWorker(Uri uri, String fname) {
        File part = new File(ipswDir, fname + ".part");
        wakeLock.acquire(2 * 60 * 60 * 1000L);
        try (InputStream in = ctx.getContentResolver().openInputStream(uri);
             OutputStream out = new FileOutputStream(part)) {
            if (in == null) throw new IOException("无法打开该文件");
            // IPSW 是 zip 归档：检查文件头，避免把任意文件当固件导入
            byte[] magic = new byte[4];
            int m = 0;
            while (m < 4) {
                int r = in.read(magic, m, 4 - m);
                if (r < 0) break;
                m += r;
            }
            if (m < 4 || magic[0] != 'P' || magic[1] != 'K' || magic[2] != 3 || magic[3] != 4) {
                throw new IOException("不是有效的 IPSW：缺少 zip 文件头");
            }
            out.write(magic);
            byte[] buf = new byte[4 << 20];
            long done = 4, t0 = System.nanoTime(), b0 = 4;
            int n;
            while ((n = in.read(buf)) > 0) {
                if (cancelDownload) {
                    out.close();
                    part.delete();
                    set("status", "cancelled_import");   // 导入不能续传，和下载的“暂停”区分开
                    return;
                }
                out.write(buf, 0, n);
                done += n;
                long now = System.nanoTime();
                if (now - t0 >= 1_000_000_000L) {
                    set("speed", (done - b0) * 1e9 / (now - t0));
                    t0 = now;
                    b0 = done;
                }
                set("done", done);
            }
            out.close();
            if (!part.renameTo(new File(ipswDir, fname))) throw new IOException("无法重命名该文件");
            set("total", done);
            set("status", "imported");
            log.add("已导入 " + fname + "（" + Util.fmt(done) + "）");
        } catch (Exception e) {
            part.delete();
            fail(e);
        } finally {
            wakeLock.release();
        }
    }

    private void set(String k, Object v) {
        synchronized (lock) {
            Util.put(download, k, v);
        }
    }

    private void fail(Exception e) {
        synchronized (lock) {
            Util.put(download, "status", "error");
            Util.put(download, "error", e.getMessage() != null ? e.getMessage() : e.toString());
        }
    }
}
