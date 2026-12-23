package io.github.jackotom.hongguo.android;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Unit tests for PlaybackFallbackPolicy and TvDownloadGroups (JDK 11+ compatible). */
public final class TvEnhancementsTest {
    private static int checks;

    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }

    private static void checkEq(Object expected, Object actual, String message) {
        checks++;
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(message + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }

    private static JSONObject row(long id, String seriesId, String title, String vid,
                                  int epIndex, String status, long downloaded, long total) throws Exception {
        JSONObject obj = new JSONObject()
            .put("id", id)
            .put("title", title)
            .put("index", epIndex)
            .put("status", status)
            .put("playable", "success".equals(status))
            .put("downloadedBytes", downloaded)
            .put("totalBytes", total);
        if (seriesId != null) {
            obj.put("series", new JSONObject().put("seriesId", seriesId).put("title", title));
        }
        if (vid != null) {
            obj.put("episode", new JSONObject().put("vid", vid).put("index", epIndex));
        }
        return obj;
    }

    private static void testPlaybackFallbackPolicy() {
        // Default prewarm policy
        check(!PlaybackFallbackPolicy.defaultPrewarmEnabled(true, 28), "native TV Android 9 defaults prewarm off");
        check(!PlaybackFallbackPolicy.defaultPrewarmEnabled(true, 23), "native TV Android 6 defaults prewarm off");
        check(!PlaybackFallbackPolicy.defaultPrewarmEnabled(true, 21), "native TV Android 5 defaults prewarm off");
        check(PlaybackFallbackPolicy.defaultPrewarmEnabled(true, 29), "native TV Android 10+ keeps prewarm on");
        check(PlaybackFallbackPolicy.defaultPrewarmEnabled(false, 26), "phone/WebView keeps prewarm on");

        // Fallback ladder
        checkEq("media3", PlaybackFallbackPolicy.nextFallbackMode("auto", true, true, false, false), "auto prefers media3 first");
        checkEq("sw", PlaybackFallbackPolicy.nextFallbackMode("auto", true, true, true, false), "auto cascades from media3 to vlc");
        checkEq(null, PlaybackFallbackPolicy.nextFallbackMode("auto", true, true, true, true), "auto stops after both tried");
        checkEq("sw", PlaybackFallbackPolicy.nextFallbackMode("auto", false, true, false, false), "auto uses vlc when media3 absent");
        checkEq(null, PlaybackFallbackPolicy.nextFallbackMode("auto", false, false, false, false), "auto returns null if none available");
        checkEq(null, PlaybackFallbackPolicy.nextFallbackMode("hw", true, true, false, false), "hw never falls back");
        checkEq("media3", PlaybackFallbackPolicy.nextFallbackMode("media3", true, true, false, false), "media3 starts with media3");
        checkEq("sw", PlaybackFallbackPolicy.nextFallbackMode("media3", true, true, true, false), "media3 cascades to vlc");
        checkEq("sw", PlaybackFallbackPolicy.nextFallbackMode("sw", true, true, false, false), "sw uses vlc");
        checkEq(null, PlaybackFallbackPolicy.nextFallbackMode("sw", true, true, false, true), "sw stops after vlc tried");

        // Black-screen detection
        check(!PlaybackFallbackPolicy.isVideoViewBlackScreen(true, true, false, false, false, true, false, false, 720, 1280, 10_000L, false), "rendered frame is never black screen");
        check(!PlaybackFallbackPolicy.isVideoViewBlackScreen(true, false, true, false, false, true, false, false, 720, 1280, 10_000L, false), "buffering is never black screen");
        check(!PlaybackFallbackPolicy.isVideoViewBlackScreen(true, false, false, false, true, true, false, false, 720, 1280, 10_000L, false), "paused is never black screen");
        check(!PlaybackFallbackPolicy.isVideoViewBlackScreen(true, false, false, false, false, false, false, false, 720, 1280, 10_000L, false), "background is never black screen");
        check(!PlaybackFallbackPolicy.isVideoViewBlackScreen(false, false, false, false, false, true, false, false, 720, 1280, 10_000L, false), "unprepared is never black screen");
        check(!PlaybackFallbackPolicy.isVideoViewBlackScreen(true, false, false, false, false, true, true, false, 720, 1280, 10_000L, false), "softActive skips VideoView watchdog");
        check(!PlaybackFallbackPolicy.isVideoViewBlackScreen(true, false, false, false, false, true, false, true, 720, 1280, 10_000L, false), "audioOnly skips VideoView watchdog");

        check(!PlaybackFallbackPolicy.isVideoViewBlackScreen(true, false, false, false, false, true, false, false, 0, 0, 2499L, false), "zero-dim before 2500ms not timed out");
        check(PlaybackFallbackPolicy.isVideoViewBlackScreen(true, false, false, false, false, true, false, false, 0, 0, 2500L, false), "zero-dim at 2500ms triggers fallback");
        check(!PlaybackFallbackPolicy.isVideoViewBlackScreen(true, false, false, false, false, true, false, false, 720, 1280, 2999L, true), "prewarm before 3000ms not timed out");
        check(PlaybackFallbackPolicy.isVideoViewBlackScreen(true, false, false, false, false, true, false, false, 720, 1280, 3000L, true), "prewarm at 3000ms triggers fallback");
        check(!PlaybackFallbackPolicy.isVideoViewBlackScreen(true, false, false, false, false, true, false, false, 720, 1280, 4499L, false), "normal before 4500ms not timed out");
        check(PlaybackFallbackPolicy.isVideoViewBlackScreen(true, false, false, false, false, true, false, false, 720, 1280, 4500L, false), "normal at 4500ms triggers fallback");
    }

    private static void testTvDownloadGroups() throws Exception {
        JSONArray rows = new JSONArray()
            .put(row(101, "100001", "剧A", "vid_a10", 10, "success", 1000, 1000))
            .put(row(201, "200002", "剧B", "vid_b2", 2, "running", 300, 1200))
            .put(row(102, "100001", "剧A", "vid_a2", 2, "success", 800, 800))
            .put(row(301, null, "旧记录无ID", null, 1, "failed", 100, -1))
            .put(row(103, "100001", "剧A", "vid_a1", 1, "success", 700, 700))
            .put(row(202, "200002", "剧B", "vid_b1", 1, "deleting", 0, 500));

        List<TvDownloadGroups.SeriesGroup> groups = TvDownloadGroups.group(rows);
        checkEq(3, groups.size(), "grouped into 3 series");
        // Recency order preserved (剧A first seen, then 剧B, then 旧记录无ID)
        checkEq("100001", groups.get(0).key, "first group key preserves recency");
        checkEq("200002", groups.get(1).key, "second group key preserves recency");
        checkEq("__title__:旧记录无ID", groups.get(2).key, "missing seriesId falls back to title key");

        // Group A counts and numeric episode sorting (1, 2, 10)
        TvDownloadGroups.SeriesGroup groupA = groups.get(0);
        checkEq(3, groupA.totalCount, "groupA totalCount");
        checkEq(3, groupA.playableCount, "groupA playableCount");
        checkEq(0, groupA.activeCount, "groupA activeCount");
        checkEq(0, groupA.failedCount, "groupA failedCount");
        checkEq(2500L, groupA.totalBytes, "groupA totalBytes");
        checkEq(1, groupA.minIndex, "groupA minIndex");
        checkEq(10, groupA.maxIndex, "groupA maxIndex");
        checkEq(1, TvDownloadGroups.episodeIndex(groupA.episodes.get(0)), "numeric sort ep 1 first");
        checkEq(2, TvDownloadGroups.episodeIndex(groupA.episodes.get(1)), "numeric sort ep 2 second");
        checkEq(10, TvDownloadGroups.episodeIndex(groupA.episodes.get(2)), "numeric sort ep 10 third");

        // Group B counts
        TvDownloadGroups.SeriesGroup groupB = groups.get(1);
        checkEq(2, groupB.totalCount, "groupB totalCount");
        checkEq(0, groupB.playableCount, "groupB playableCount");
        checkEq(1, groupB.activeCount, "groupB activeCount");
        checkEq(1, groupB.failedCount, "groupB failedCount");
        checkEq(1700L, groupB.totalBytes, "groupB totalBytes uses totalBytes when known");

        // pickResumeEpisode
        checkEq(103L, TvDownloadGroups.pickResumeEpisode(groupA, null).getLong("id"), "no history picks first playable");
        JSONObject histExact = new JSONObject().put("vid", "vid_a10").put("index", 10);
        checkEq(101L, TvDownloadGroups.pickResumeEpisode(groupA, histExact).getLong("id"), "exact vid match");
        JSONObject histIndex = new JSONObject().put("vid", "missing_vid").put("index", 2);
        checkEq(102L, TvDownloadGroups.pickResumeEpisode(groupA, histIndex).getLong("id"), "index >= history match");
        JSONObject histBeyond = new JSONObject().put("vid", "missing_vid").put("index", 99);
        checkEq(103L, TvDownloadGroups.pickResumeEpisode(groupA, histBeyond).getLong("id"), "history beyond max falls back to first playable");
        checkEq(null, TvDownloadGroups.pickResumeEpisode(groupB, null), "unplayable group returns null resume episode");

        // idsUpTo
        checkEq(Arrays.asList(103L, 102L), TvDownloadGroups.idsUpTo(groupA, 102L), "idsUpTo ep 2 returns [ep1, ep2]");
        checkEq(Collections.emptyList(), TvDownloadGroups.idsUpTo(groupA, 999L), "idsUpTo missing id returns empty");

        // failedOrStaleIds & allIds
        checkEq(Arrays.asList(301L, 202L), TvDownloadGroups.failedOrStaleIds(rows), "failedOrStaleIds returns failed and deleting rows");
        checkEq(Arrays.asList(101L, 201L, 102L, 301L, 103L, 202L), TvDownloadGroups.allIds(rows), "allIds returns all non-zero IDs");

        // Legacy negative IDs created by older BatchDownloadQueue builds must remain selectable/deletable
        JSONArray legacyRows = new JSONArray()
            .put(row(-987654321L, "900001", "一剑飞仙定江湖", "vid_1", 1, "success", 500, 500))
            .put(row(-987654322L, "900001", "一剑飞仙定江湖", "vid_2", 2, "failed", 0, -1));
        List<TvDownloadGroups.SeriesGroup> legacyGroups = TvDownloadGroups.group(legacyRows);
        checkEq(Arrays.asList(-987654321L, -987654322L), TvDownloadGroups.idsOf(legacyGroups.get(0).episodes), "negative IDs preserved in idsOf");
        checkEq(Arrays.asList(-987654321L, -987654322L), TvDownloadGroups.idsUpTo(legacyGroups.get(0), -987654322L), "negative IDs preserved in idsUpTo");
        checkEq(Collections.singletonList(-987654322L), TvDownloadGroups.failedOrStaleIds(legacyRows), "negative failed IDs selectable");
        checkEq(Arrays.asList(-987654321L, -987654322L), TvDownloadGroups.allIds(legacyRows), "negative IDs included in allIds");

        // Large series (390 episodes, exceeding legacy 200 cap)
        JSONArray large = new JSONArray();
        for (int i = 1; i <= 390; i++) {
            large.put(row(1000L + i, "700001", "长剧测试", "vid_" + i, i, "success", 1000, 1000));
        }
        List<TvDownloadGroups.SeriesGroup> largeGroups = TvDownloadGroups.group(large);
        checkEq(1, largeGroups.size(), "390 episodes grouped into 1 series");
        checkEq(390, largeGroups.get(0).totalCount, "390 episodes totalCount preserved");
        checkEq(390, largeGroups.get(0).maxIndex, "390 episodes maxIndex preserved");
        checkEq(390L * 1000L, largeGroups.get(0).totalBytes, "390 episodes bytes summed");

        // Export filename helpers
        checkEq("一剑飞仙_定江湖", TvDownloadGroups.sanitizeFileName("一剑飞仙/定江湖"), "sanitize strips slash");
        checkEq("video", TvDownloadGroups.sanitizeFileName("..."), "sanitize defaults empty/dots to video");
        checkEq("一剑飞仙定江湖_合并_第1–200集.mp4",
            TvDownloadGroups.buildMergedExportName("一剑飞仙定江湖", "第 1–200 集", 200),
            "merged export filename includes range");
        checkEq("一剑飞仙定江湖_合并_12集.mp4",
            TvDownloadGroups.buildMergedExportName("一剑飞仙定江湖", "", 12),
            "merged export filename falls back to count");
        checkEq("一剑飞仙定江湖_第007集.mp4",
            TvDownloadGroups.buildEpisodeExportName("一剑飞仙定江湖", 7),
            "episode export filename zero-pads index");
    }

    private static void testTvNativeUpdateIsolation() {
        String pkg = "io.github.jackotom.hongguo.android.tvnative";
        String hash = String.join("", Collections.nCopies(64, "a"));
        checkEq("https://raw.githubusercontent.com/Chan-plus/hongguo-android-cast/ota/android/update-tvnative.json",
            UpdatePolicy.manifestUrl("tvnative"), "tvNative manifest points to Chan-plus ota branch");
        checkEq("https://raw.githubusercontent.com/skydeadpeng/hongguo-android-cast/main/android/update-phone.json",
            UpdatePolicy.manifestUrl("phone"), "phone manifest stays on upstream main");

        String base = "https://github.com/Chan-plus/hongguo-android-cast/releases/download/v1.0.1/CaimiaoHongguo-1.0.1-tvNative-release";
        String[] accepted = {
            base + ".apk",
            base + "-armeabi-v7a.apk",
            base + "-arm64-v8a.apk",
            base + "-compatible-armeabi-v7a.apk"
        };
        for (String url : accepted) {
            UpdatePolicy.validate(1, "android-compatible", "tvnative", pkg, 101, "1.0.1", 21, 28_000_000L, hash, url, pkg, 100, "1.0.0", 28);
            checks++;
            checkEq(5, UpdatePolicy.downloadSources(url).size(), "5 routes returned for " + url);
        }

        String upstream = "https://github.com/skydeadpeng/hongguo-android-cast/releases/download/v0.1.59/HongguoNative-0.1.59-tvNative-release-compatible-armeabi-v7a.apk";
        boolean rejectedValidate = false;
        try {
            UpdatePolicy.validate(1, "android-compatible", "tvnative", pkg, 101, "0.1.59", 21, 28_000_000L, hash, upstream, pkg, 100, "1.0.0", 28);
        } catch (IllegalArgumentException expected) {
            rejectedValidate = true;
        }
        check(rejectedValidate, "validate rejects upstream skydeadpeng HongguoNative asset");

        boolean rejectedSources = false;
        try {
            UpdatePolicy.downloadSources(upstream);
        } catch (IllegalArgumentException expected) {
            rejectedSources = true;
        }
        check(rejectedSources, "downloadSources rejects upstream skydeadpeng HongguoNative asset");
    }

    public static void main(String[] args) throws Exception {
        testPlaybackFallbackPolicy();
        testTvDownloadGroups();
        testTvNativeUpdateIsolation();
        System.out.println("PASS TvEnhancementsTest checks=" + checks + " networkRequests=0 deviceOperations=0");
    }
}
