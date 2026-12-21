package io.github.jackotom.hongguo.android;

import android.content.Context;
import android.graphics.Bitmap;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONObject;

/** Lightweight LAN HTTP file-export server for TV downloads and merged MP4s.
 *  Open the displayed http://<TV_IP>:<PORT>/ URL from a PC or phone browser on the same Wi-Fi
 *  to inspect file paths and download videos with full HTTP Range support. */
final class TvDownloadShareServer {
    private static final int DEFAULT_PORT = 9981;
    private static volatile TvDownloadShareServer instance;

    private final Context appContext;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private ServerSocket server;
    private ExecutorService workers;
    private Thread acceptor;
    private String bindIp = "";
    private int port;

    private TvDownloadShareServer(Context appContext) {
        this.appContext = appContext;
    }

    static synchronized TvDownloadShareServer start(Context context) throws IOException {
        if (instance == null) {
            Context app = context.getApplicationContext();
            instance = new TvDownloadShareServer(app == null ? context : app);
        }
        instance.startInternal();
        return instance;
    }

    static synchronized void stop() {
        if (instance != null) instance.stopInternal();
    }

    static boolean isRunning() {
        TvDownloadShareServer cur = instance;
        return cur != null && cur.running.get() && cur.server != null && !cur.server.isClosed();
    }

    static String currentUrl() {
        TvDownloadShareServer cur = instance;
        return cur == null ? "" : cur.url();
    }

    String url() {
        return (!running.get() || bindIp.isEmpty() || port <= 0) ? "" : ("http://" + bindIp + ":" + port + "/");
    }

    static Bitmap renderQrBitmap(String text, int sizePx) {
        if (text == null || text.isEmpty()) return null;
        try {
            Class<?> qr = Class.forName("io.github.jackotom.hongguo.android.TvBoxQr");
            Object bmp = qr.getMethod("renderBitmap", String.class, int.class).invoke(null, text, sizePx);
            return bmp instanceof Bitmap ? (Bitmap) bmp : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private synchronized void startInternal() throws IOException {
        if (running.get() && server != null && !server.isClosed() && port > 0) return;
        String ip = detectLanIpv4();
        if (ip == null || ip.isEmpty()) {
            throw new IOException("未检测到可用局域网 IPv4 地址，请确认电视已连接 Wi-Fi 或有线网络");
        }
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        try {
            ss.bind(new InetSocketAddress(InetAddress.getByName("0.0.0.0"), DEFAULT_PORT), 16);
        } catch (IOException busy) {
            ss.bind(new InetSocketAddress(InetAddress.getByName("0.0.0.0"), 0), 16);
        }
        this.server = ss;
        this.bindIp = ip;
        this.port = ss.getLocalPort();
        this.running.set(true);
        this.workers = Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "caimiao-export-worker");
            t.setDaemon(true);
            return t;
        });
        this.acceptor = new Thread(this::acceptLoop, "caimiao-export-accept");
        this.acceptor.setDaemon(true);
        this.acceptor.start();
    }

    private synchronized void stopInternal() {
        running.set(false);
        if (server != null) {
            try { server.close(); } catch (IOException ignored) { }
            server = null;
        }
        if (workers != null) {
            workers.shutdownNow();
            workers = null;
        }
        acceptor = null;
        bindIp = "";
        port = 0;
    }

    private void acceptLoop() {
        while (running.get()) {
            try {
                ServerSocket ss = server;
                if (ss == null || ss.isClosed()) break;
                final Socket client = ss.accept();
                ExecutorService pool = workers;
                if (pool == null || pool.isShutdown()) {
                    try { client.close(); } catch (IOException ignored) { }
                    break;
                }
                pool.execute(() -> handleClient(client));
            } catch (IOException ignored) {
                if (!running.get()) break;
            }
        }
    }

    private void handleClient(Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(30_000);
            BufferedReader reader = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
            OutputStream out = s.getOutputStream();
            String requestLine = reader.readLine();
            if (requestLine == null || requestLine.isEmpty()) return;
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                sendText(out, 400, "Bad Request", "text/plain; charset=utf-8", "请求格式无效");
                return;
            }
            String method = parts[0].toUpperCase(Locale.ROOT);
            String rawPath = parts[1];
            int qIdx = rawPath.indexOf('?');
            String path = qIdx >= 0 ? rawPath.substring(0, qIdx) : rawPath;
            String rangeHeader = null;
            String line;
            while ((line = reader.readLine()) != null && !line.isEmpty()) {
                if (line.regionMatches(true, 0, "Range:", 0, 6)) {
                    rangeHeader = line.substring(6).trim();
                }
            }
            if (!"GET".equals(method) && !"HEAD".equals(method)) {
                sendText(out, 405, "Method Not Allowed", "text/plain; charset=utf-8", "仅支持 GET/HEAD");
                return;
            }
            boolean headOnly = "HEAD".equals(method);
            if ("/".equals(path) || "/index.html".equals(path)) {
                sendHtml(out, buildIndexHtml(), headOnly);
                return;
            }
            if (path.startsWith("/file/merged/")) {
                long id = parseLongStrict(path.substring("/file/merged/".length()));
                serveMerged(out, id, rangeHeader, headOnly);
                return;
            }
            if (path.startsWith("/file/ep/")) {
                long id = parseLongStrict(path.substring("/file/ep/".length()));
                serveEpisode(out, id, rangeHeader, headOnly);
                return;
            }
            sendText(out, 404, "Not Found", "text/plain; charset=utf-8", "未找到对应文件");
        } catch (Exception ignored) {
        }
    }

    private void serveMerged(OutputStream out, long id, String rangeHeader, boolean headOnly) throws IOException {
        try {
            LibraryStore store = new LibraryStore(appContext);
            JSONObject row = store.mergedVideo(id);
            if (row == null) {
                sendText(out, 404, "Not Found", "text/plain; charset=utf-8", "合并记录不存在");
                return;
            }
            File file = TvDownloads.mergedFile(appContext, row);
            if (file == null || !file.isFile()) {
                sendText(out, 404, "Not Found", "text/plain; charset=utf-8", "合并视频文件不存在");
                return;
            }
            String exportName = TvDownloadExport.buildMergedExportName(
                row.optString("title", "短剧"),
                row.optString("rangeLabel", ""),
                row.optInt("episodes", 0));
            streamMp4(out, file, exportName, rangeHeader, headOnly);
        } catch (Exception error) {
            sendText(out, 500, "Internal Server Error", "text/plain; charset=utf-8", "读取合并视频失败");
        }
    }

    private void serveEpisode(OutputStream out, long id, String rangeHeader, boolean headOnly) throws IOException {
        if (id == 0L) {
            sendText(out, 400, "Bad Request", "text/plain; charset=utf-8", "无效分集编号");
            return;
        }
        try {
            LibraryStore store = new LibraryStore(appContext);
            JSONObject row = store.download(id);
            if (row == null || row.optBoolean("deleting")) {
                sendText(out, 404, "Not Found", "text/plain; charset=utf-8", "下载记录不存在");
                return;
            }
            File file = TvDownloads.resolveDownloadFile(appContext, row);
            if (file == null || !file.isFile()) {
                sendText(out, 404, "Not Found", "text/plain; charset=utf-8", "视频文件不存在");
                return;
            }
            JSONObject series = row.optJSONObject("series");
            String title = series == null ? row.optString("title", "短剧") : series.optString("title", "短剧");
            String exportName = TvDownloadExport.buildEpisodeExportName(title, TvDownloadGroups.episodeIndex(row));
            streamMp4(out, file, exportName, rangeHeader, headOnly);
        } catch (Exception error) {
            sendText(out, 500, "Internal Server Error", "text/plain; charset=utf-8", "读取分集视频失败");
        }
    }

    private static void streamMp4(OutputStream out, File file, String downloadName, String rangeHeader, boolean headOnly) throws IOException {
        long fileLen = file.length();
        long start = 0L;
        long end = fileLen - 1L;
        boolean partial = false;
        if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
            String spec = rangeHeader.substring(6).trim();
            int comma = spec.indexOf(',');
            if (comma >= 0) spec = spec.substring(0, comma).trim();
            int dash = spec.indexOf('-');
            if (dash >= 0) {
                String a = spec.substring(0, dash).trim();
                String b = spec.substring(dash + 1).trim();
                try {
                    if (!a.isEmpty()) start = Long.parseLong(a);
                    if (!b.isEmpty()) end = Long.parseLong(b);
                    else end = fileLen - 1L;
                    if (a.isEmpty() && !b.isEmpty()) {
                        long suffix = Long.parseLong(b);
                        start = Math.max(0L, fileLen - suffix);
                        end = fileLen - 1L;
                    }
                    if (start < 0L || start >= fileLen || end < start) {
                        String hdr = "HTTP/1.1 416 Range Not Satisfiable\r\n"
                            + "Content-Range: bytes */" + fileLen + "\r\nConnection: close\r\n\r\n";
                        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
                        out.flush();
                        return;
                    }
                    if (end >= fileLen) end = fileLen - 1L;
                    partial = true;
                } catch (NumberFormatException ignored) {
                    partial = false;
                    start = 0L;
                    end = fileLen - 1L;
                }
            }
        }
        long contentLen = Math.max(0L, end - start + 1L);
        String encoded = URLEncoder.encode(downloadName, "UTF-8").replace("+", "%20");
        StringBuilder hdr = new StringBuilder();
        hdr.append(partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
        hdr.append("Content-Type: video/mp4\r\n");
        hdr.append("Accept-Ranges: bytes\r\n");
        hdr.append("Content-Length: ").append(contentLen).append("\r\n");
        if (partial) {
            hdr.append("Content-Range: bytes ").append(start).append('-').append(end).append('/').append(fileLen).append("\r\n");
        }
        hdr.append("Content-Disposition: attachment; filename=\"video.mp4\"; filename*=UTF-8''").append(encoded).append("\r\n");
        hdr.append("Cache-Control: no-store\r\n");
        hdr.append("Connection: close\r\n\r\n");
        out.write(hdr.toString().getBytes(StandardCharsets.US_ASCII));
        if (headOnly || contentLen <= 0L) {
            out.flush();
            return;
        }
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            raf.seek(start);
            byte[] buf = new byte[65536];
            long remaining = contentLen;
            while (remaining > 0L) {
                int toRead = (int) Math.min(buf.length, remaining);
                int read = raf.read(buf, 0, toRead);
                if (read <= 0) break;
                out.write(buf, 0, read);
                remaining -= read;
            }
            out.flush();
        }
    }

    private String buildIndexHtml() {
        StringBuilder sb = new StringBuilder();
        sb.append("<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\"/>")
          .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"/>")
          .append("<title>菜喵红果 · 电视视频导出中心</title>")
          .append("<style>")
          .append("body{font-family:system-ui,-apple-system,sans-serif;background:#11141a;color:#eef1f6;margin:0;padding:20px;line-height:1.5}")
          .append("h1{font-size:20px;margin:0 0 8px}h2{font-size:16px;margin:20px 0 10px;color:#ff8a65}")
          .append(".card{background:#1b2029;border:1px solid #2b3240;border-radius:10px;padding:12px 14px;margin-bottom:10px}")
          .append(".meta{font-size:12px;color:#9aa4b2;word-break:break-all;margin-top:4px}")
          .append(".btn{display:inline-block;margin-top:8px;padding:6px 12px;background:#e55343;color:#fff;text-decoration:none;border-radius:6px;font-size:13px}")
          .append("summary{cursor:pointer;font-weight:600;font-size:15px}li{margin:6px 0}")
          .append("pre{white-space:pre-wrap;font-size:12px;color:#b8c2d1;margin:0}")
          .append("</style></head><body>");
        sb.append("<h1>菜喵红果 · 电视视频导出中心</h1>");
        sb.append("<div class=\"card\"><pre>").append(esc(TvDownloadExport.storageSummary(appContext))).append("</pre></div>");

        JSONArray merged = TvDownloads.mergedRows(appContext);
        sb.append("<h2>已合并完整视频（").append(merged.length()).append(" 个）</h2>");
        if (merged.length() == 0) {
            sb.append("<div class=\"card\"><span class=\"meta\">暂无合并视频，可在电视端下载页选择某部剧执行「合并本剧」。</span></div>");
        } else {
            for (int i = 0; i < merged.length(); i++) {
                JSONObject r = merged.optJSONObject(i);
                if (r == null) continue;
                boolean ok = r.optBoolean("playable");
                sb.append("<div class=\"card\"><strong>").append(esc(r.optString("title", "合并视频"))).append("</strong>");
                String range = r.optString("rangeLabel", "");
                sb.append(" · 共 ").append(r.optInt("episodes")).append(" 集");
                if (!range.isEmpty()) sb.append("（").append(esc(range)).append("）");
                sb.append(" · ").append(esc(TvDownloadExport.formatBytes(r.optLong("bytes"))));
                if (ok) {
                    sb.append("<div class=\"meta\">").append(esc(r.optString("filePath"))).append("</div>")
                      .append("<a class=\"btn\" href=\"/file/merged/").append(r.optLong("id")).append("\">下载合并 MP4</a>");
                } else {
                    sb.append("<div class=\"meta\">文件缺失</div>");
                }
                sb.append("</div>");
            }
        }

        LibraryStore store = new LibraryStore(appContext);
        JSONArray rows = store.downloads();
        List<TvDownloadGroups.SeriesGroup> groups = TvDownloadGroups.group(rows);
        sb.append("<h2>已下载分集（").append(groups.size()).append(" 部剧）</h2>");
        for (TvDownloadGroups.SeriesGroup g : groups) {
            sb.append("<details class=\"card\"><summary>")
              .append(esc(g.title)).append(" · ").append(g.totalCount).append(" 集 · ")
              .append(esc(TvDownloadExport.formatBytes(g.totalBytes)))
              .append("</summary><ul>");
            for (JSONObject ep : g.episodes) {
                File f = TvDownloads.resolveDownloadFile(appContext, ep);
                long id = ep.optLong("id", 0L);
                int idx = TvDownloadGroups.episodeIndex(ep);
                if (f != null && f.isFile()) {
                    sb.append("<li>第 ").append(idx).append(" 集 · ")
                      .append(esc(TvDownloadExport.formatBytes(f.length()))).append(" ")
                      .append("<a class=\"btn\" href=\"/file/ep/").append(id).append("\">下载</a></li>");
                } else {
                    sb.append("<li>第 ").append(idx).append(" 集 · <span class=\"meta\">文件未就绪</span></li>");
                }
            }
            sb.append("</ul></details>");
        }
        sb.append("</body></html>");
        return sb.toString();
    }

    private static void sendHtml(OutputStream out, String html, boolean headOnly) throws IOException {
        byte[] body = html.getBytes(StandardCharsets.UTF_8);
        String hdr = "HTTP/1.1 200 OK\r\n"
            + "Content-Type: text/html; charset=utf-8\r\n"
            + "Content-Length: " + body.length + "\r\n"
            + "Cache-Control: no-store\r\nConnection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        if (!headOnly) out.write(body);
        out.flush();
    }

    private static void sendText(OutputStream out, int code, String reason, String mime, String text) throws IOException {
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        String hdr = "HTTP/1.1 " + code + " " + reason + "\r\n"
            + "Content-Type: " + mime + "\r\n"
            + "Content-Length: " + body.length + "\r\n"
            + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
    }

    private static long parseLongStrict(String raw) {
        if (raw == null || raw.isEmpty()) return 0L;
        try { return Long.parseLong(raw.trim()); }
        catch (NumberFormatException ignored) { return 0L; }
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static String detectLanIpv4() {
        String fallback = "";
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface iface = ifaces.nextElement();
                if (!iface.isUp() || iface.isLoopback() || iface.isVirtual()) continue;
                Enumeration<InetAddress> addrs = iface.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (!(addr instanceof Inet4Address) || addr.isLoopbackAddress() || addr.isLinkLocalAddress()) continue;
                    String ip = addr.getHostAddress();
                    if (ip == null) continue;
                    if (ip.startsWith("192.168.") || ip.startsWith("10.") || ip.matches("^172\\.(1[6-9]|2[0-9]|3[0-1])\\..*")) {
                        return ip;
                    }
                    if (fallback.isEmpty()) fallback = ip;
                }
            }
        } catch (Exception ignored) { }
        return fallback;
    }
}
