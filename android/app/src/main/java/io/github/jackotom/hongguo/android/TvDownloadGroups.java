package io.github.jackotom.hongguo.android;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/** Pure grouping, ordering, and batch-selection helpers for TV downloads.
 *  Keeps the underlying LibraryStore JSON schema unchanged while presenting
 *  two-level series -> episode management. Free of Android UI types (JDK 11+ testable). */
final class TvDownloadGroups {
    private TvDownloadGroups() { }

    static final class SeriesGroup {
        final String key;
        final String seriesId;
        final String title;
        final JSONObject series;
        final List<JSONObject> episodes;
        final int totalCount;
        final int playableCount;
        final int activeCount;
        final int failedCount;
        final long totalBytes;
        final int minIndex;
        final int maxIndex;

        SeriesGroup(String key, String seriesId, String title, JSONObject series,
                    List<JSONObject> episodes, int playableCount, int activeCount,
                    int failedCount, long totalBytes, int minIndex, int maxIndex) {
            this.key = key;
            this.seriesId = seriesId;
            this.title = title;
            this.series = series;
            this.episodes = episodes;
            this.totalCount = episodes.size();
            this.playableCount = playableCount;
            this.activeCount = activeCount;
            this.failedCount = failedCount;
            this.totalBytes = totalBytes;
            this.minIndex = minIndex;
            this.maxIndex = maxIndex;
        }
    }

    private static final class MutableGroup {
        final String key;
        final String seriesId;
        final String title;
        final JSONObject series;
        final List<JSONObject> episodes = new ArrayList<>();
        int playableCount;
        int activeCount;
        int failedCount;
        long totalBytes;
        int minIndex = Integer.MAX_VALUE;
        int maxIndex = Integer.MIN_VALUE;

        MutableGroup(String key, String seriesId, String title, JSONObject series) {
            this.key = key;
            this.seriesId = seriesId;
            this.title = title;
            this.series = series;
        }

        SeriesGroup freeze() {
            episodes.sort(Comparator
                .comparingInt(TvDownloadGroups::episodeIndex)
                .thenComparingLong(row -> row.optLong("id", 0L)));
            int min = minIndex == Integer.MAX_VALUE ? 1 : minIndex;
            int max = maxIndex == Integer.MIN_VALUE ? min : maxIndex;
            return new SeriesGroup(key, seriesId, title, series, episodes,
                playableCount, activeCount, failedCount, totalBytes, min, max);
        }
    }

    static int episodeIndex(JSONObject row) {
        if (row == null) return 1;
        JSONObject ep = row.optJSONObject("episode");
        int idx = ep == null ? row.optInt("index", 1) : ep.optInt("index", row.optInt("index", 1));
        return Math.max(1, idx);
    }

    static boolean isPlayable(JSONObject row) {
        if (row == null) return false;
        return row.optBoolean("playable", false) || "success".equals(row.optString("status", ""));
    }

    static long rowBytes(JSONObject row) {
        if (row == null) return 0L;
        long downloaded = Math.max(0L, row.optLong("downloadedBytes", 0L));
        long total = row.optLong("totalBytes", -1L);
        return total > 0L ? Math.max(downloaded, total) : downloaded;
    }

    static List<SeriesGroup> group(JSONArray rows) {
        List<SeriesGroup> out = new ArrayList<>();
        if (rows == null || rows.length() == 0) return out;
        Map<String, MutableGroup> map = new LinkedHashMap<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            JSONObject series = row.optJSONObject("series");
            String seriesId = series == null ? "" : series.optString("seriesId", "").trim();
            String rawTitle = series == null ? "" : series.optString("title", "").trim();
            if (rawTitle.isEmpty()) rawTitle = row.optString("title", "").trim();
            if (rawTitle.isEmpty()) rawTitle = "未命名短剧";
            String key = !seriesId.isEmpty() ? seriesId : ("__title__:" + rawTitle);
            MutableGroup bucket = map.get(key);
            if (bucket == null) {
                bucket = new MutableGroup(key, seriesId, rawTitle, series);
                map.put(key, bucket);
            }
            bucket.episodes.add(row);
            int idx = episodeIndex(row);
            if (idx < bucket.minIndex) bucket.minIndex = idx;
            if (idx > bucket.maxIndex) bucket.maxIndex = idx;

            String status = row.optString("status", "");
            if (isPlayable(row)) {
                bucket.playableCount++;
            } else if ("pending".equals(status) || "running".equals(status) || "paused".equals(status)) {
                bucket.activeCount++;
            } else if ("failed".equals(status) || "deleting".equals(status)) {
                bucket.failedCount++;
            }
            bucket.totalBytes += rowBytes(row);
        }
        for (MutableGroup bucket : map.values()) {
            out.add(bucket.freeze());
        }
        return out;
    }

    static JSONObject pickResumeEpisode(SeriesGroup group, JSONObject historyRow) {
        if (group == null || group.episodes.isEmpty()) return null;
        JSONObject firstPlayable = null;
        JSONObject firstAtOrAfter = null;
        String historyVid = historyRow == null ? "" : historyRow.optString("vid", "").trim();
        int historyIndex = historyRow == null ? -1 : historyRow.optInt("index", -1);
        for (JSONObject row : group.episodes) {
            if (!isPlayable(row)) continue;
            if (firstPlayable == null) firstPlayable = row;
            if (!historyVid.isEmpty()) {
                JSONObject ep = row.optJSONObject("episode");
                String vid = ep == null ? row.optString("vid", "") : ep.optString("vid", "");
                if (historyVid.equals(vid)) return row;
            }
            if (historyIndex > 0 && firstAtOrAfter == null && episodeIndex(row) >= historyIndex) {
                firstAtOrAfter = row;
            }
        }
        return firstAtOrAfter != null ? firstAtOrAfter : firstPlayable;
    }

    static List<Long> idsOf(List<JSONObject> rows) {
        List<Long> ids = new ArrayList<>();
        if (rows == null) return ids;
        for (JSONObject row : rows) {
            if (row == null) continue;
            long id = row.optLong("id", 0L);
            if (id != 0L) ids.add(id);
        }
        return ids;
    }

    static List<Long> idsUpTo(SeriesGroup group, long targetId) {
        List<Long> ids = new ArrayList<>();
        if (group == null || targetId == 0L) return ids;
        boolean found = false;
        for (JSONObject row : group.episodes) {
            if (row == null) continue;
            long id = row.optLong("id", 0L);
            if (id != 0L) ids.add(id);
            if (id == targetId) {
                found = true;
                break;
            }
        }
        return found ? ids : new ArrayList<>();
    }

    static List<Long> failedOrStaleIds(JSONArray rows) {
        List<Long> ids = new ArrayList<>();
        if (rows == null) return ids;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            String status = row.optString("status", "");
            if ("failed".equals(status) || "deleting".equals(status)) {
                long id = row.optLong("id", 0L);
                if (id != 0L) ids.add(id);
            }
        }
        return ids;
    }

    static List<Long> allIds(JSONArray rows) {
        List<Long> ids = new ArrayList<>();
        if (rows == null) return ids;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            long id = row.optLong("id", 0L);
            if (id != 0L) ids.add(id);
        }
        return ids;
    }

    static String sanitizeFileName(String raw) {
        if (raw == null) return "video";
        String cleaned = raw.replaceAll("[\\\\/:*?\"<>|\\p{Cc}]", "_").trim();
        while (cleaned.startsWith(".") || cleaned.startsWith("_")) {
            cleaned = cleaned.substring(1).trim();
        }
        while (cleaned.endsWith(".") || cleaned.endsWith(" ")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1);
        }
        if (cleaned.length() > 60) {
            cleaned = cleaned.substring(0, 60).trim();
        }
        return cleaned.isEmpty() ? "video" : cleaned;
    }

    static String buildMergedExportName(String title, String rangeLabel, int episodes) {
        String safeTitle = sanitizeFileName(title);
        String suffix = (rangeLabel != null && !rangeLabel.trim().isEmpty())
            ? sanitizeFileName(rangeLabel.trim().replace(" ", ""))
            : (Math.max(1, episodes) + "集");
        return safeTitle + "_合并_" + suffix + ".mp4";
    }

    static String buildEpisodeExportName(String title, int epIndex) {
        return String.format(java.util.Locale.ROOT, "%s_第%03d集.mp4",
            sanitizeFileName(title), Math.max(1, epIndex));
    }
}
