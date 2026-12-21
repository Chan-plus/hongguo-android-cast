package io.github.jackotom.hongguo.android;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;

/** Storage-path diagnostics and export helpers to copy app-private MP4s to a user-accessible
 *  public folder (Movies/菜喵红果) without requiring root or ADB. */
final class TvDownloadExport {
    static final String PUBLIC_FOLDER_NAME = "菜喵红果";

    private TvDownloadExport() { }

    static String sanitizeFileName(String raw) {
        return TvDownloadGroups.sanitizeFileName(raw);
    }

    static String buildMergedExportName(String title, String rangeLabel, int episodes) {
        return TvDownloadGroups.buildMergedExportName(title, rangeLabel, episodes);
    }

    static String buildEpisodeExportName(String title, int epIndex) {
        return TvDownloadGroups.buildEpisodeExportName(title, epIndex);
    }

    static String formatBytes(long value) {
        if (value >= 1024L * 1024L * 1024L) {
            return String.format(Locale.ROOT, "%.2f GB", value / (1024d * 1024d * 1024d));
        }
        if (value >= 1024L * 1024L) {
            return String.format(Locale.ROOT, "%.1f MB", value / (1024d * 1024d));
        }
        return Math.max(0L, value / 1024L) + " KB";
    }

    private static long[] scanMp4Dir(File dir) {
        long count = 0L;
        long bytes = 0L;
        if (dir != null && dir.isDirectory()) {
            File[] files = dir.listFiles();
            if (files != null) {
                for (File f : files) {
                    if (f != null && f.isFile() && f.getName().toLowerCase(Locale.ROOT).endsWith(".mp4")) {
                        count++;
                        bytes += Math.max(0L, f.length());
                    }
                }
            }
        }
        return new long[] { count, bytes };
    }

    static String storageSummary(Context context) {
        File extDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        File intDir = TvDownloads.internalDownloadsDir(context);
        long[] extStats = scanMp4Dir(extDir);
        long[] intStats = scanMp4Dir(intDir);

        StringBuilder sb = new StringBuilder();
        sb.append("【1. 外部应用专属目录（文件管理器通常可见）】\n");
        sb.append(extDir == null ? "（当前设备未挂载）" : extDir.getAbsolutePath()).append('\n');
        sb.append("MP4 文件：").append(extStats[0]).append(" 个 · ").append(formatBytes(extStats[1]));
        if (extDir != null && extDir.exists()) {
            sb.append(" · 剩余空间 ").append(formatBytes(extDir.getUsableSpace()));
        }
        sb.append("\n\n");

        sb.append("【2. 内部私有目录（外部不可写时回退使用）】\n");
        sb.append(intDir.getAbsolutePath()).append('\n');
        sb.append("MP4 文件：").append(intStats[0]).append(" 个 · ").append(formatBytes(intStats[1]));
        if (intDir.exists()) {
            sb.append(" · 剩余空间 ").append(formatBytes(intDir.getUsableSpace()));
        }
        sb.append("\n\n");

        sb.append("【3. 公共导出目录（电视/手机/U盘可直接复制）】\n");
        if (Build.VERSION.SDK_INT >= 29) {
            sb.append("Movies/").append(PUBLIC_FOLDER_NAME).append('/');
        } else {
            File pub = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), PUBLIC_FOLDER_NAME);
            sb.append(pub.getAbsolutePath());
        }
        sb.append("\n\n");
        sb.append("提示：\n");
        sb.append("• 在下载页使用「局域网导出」，电脑或手机浏览器打开网址即可直接把 MP4 下载出来；\n");
        sb.append("• 也可点单集/合并视频 →「导出到公共目录」，复制后即可在电视「高清播放器 / 文件管理」里看到。");
        return sb.toString();
    }

    static String exportToPublicFolder(Context context, File source, String displayName) throws IOException {
        if (source == null || !source.isFile() || !source.canRead()) {
            throw new IOException("源视频文件不存在或不可读取");
        }
        String safeName = sanitizeFileName(displayName == null ? "video.mp4" : displayName.replaceFirst("(?i)\\.mp4$", "")) + ".mp4";
        if (Build.VERSION.SDK_INT >= 29) {
            ContentResolver resolver = context.getContentResolver();
            ContentValues values = new ContentValues();
            values.put(MediaStore.Video.Media.DISPLAY_NAME, safeName);
            values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
            values.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/" + PUBLIC_FOLDER_NAME);
            values.put(MediaStore.Video.Media.IS_PENDING, 1);
            Uri uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
            if (uri == null) {
                throw new IOException("无法在系统媒体库创建导出文件");
            }
            try (InputStream in = new FileInputStream(source);
                 OutputStream out = resolver.openOutputStream(uri)) {
                if (out == null) throw new IOException("无法写入系统媒体库输出流");
                copyStream(in, out);
            } catch (Exception error) {
                try { resolver.delete(uri, null, null); } catch (Exception ignored) { }
                throw (error instanceof IOException) ? (IOException) error : new IOException("导出失败：" + error.getMessage(), error);
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.Video.Media.IS_PENDING, 0);
            resolver.update(uri, done, null, null);
            return "Movies/" + PUBLIC_FOLDER_NAME + "/" + safeName;
        }

        File targetDir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), PUBLIC_FOLDER_NAME);
        if (!targetDir.isDirectory() && !targetDir.mkdirs()) {
            targetDir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), PUBLIC_FOLDER_NAME);
            if (!targetDir.isDirectory() && !targetDir.mkdirs()) {
                throw new IOException("无法创建公共导出目录（请确认电视已授予存储权限，或改用「局域网导出」）");
            }
        }
        File dest = uniqueFile(targetDir, safeName);
        try (InputStream in = new FileInputStream(source);
             OutputStream out = new FileOutputStream(dest)) {
            copyStream(in, out);
        } catch (IOException error) {
            if (dest.exists()) dest.delete();
            throw new IOException("导出到公共目录失败（请改用「局域网导出」）：" + error.getMessage(), error);
        }
        try {
            MediaScannerConnection.scanFile(context, new String[] { dest.getAbsolutePath() }, new String[] { "video/mp4" }, null);
        } catch (Throwable ignored) { }
        return dest.getAbsolutePath();
    }

    private static File uniqueFile(File dir, String name) {
        File candidate = new File(dir, name);
        if (!candidate.exists()) return candidate;
        String base = name.endsWith(".mp4") ? name.substring(0, name.length() - 4) : name;
        for (int i = 1; i <= 999; i++) {
            File alt = new File(dir, base + "_" + i + ".mp4");
            if (!alt.exists()) return alt;
        }
        return new File(dir, base + "_" + System.currentTimeMillis() + ".mp4");
    }

    private static void copyStream(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
        }
        out.flush();
    }
}
