package com.github.tvbox.osc.util;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AdSkipDetectorTest {

    private static String vod(String body) {
        return "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n" + body + "#EXT-X-ENDLIST\n";
    }

    private static String inf(String uri) {
        return "#EXTINF:6.000,\n" + uri + "\n";
    }

    @Test
    public void cueOutInMidRollIsSkippable() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 20; i++) b.append(inf("c" + i + ".ts"));
        b.append("#EXT-X-CUE-OUT:DURATION=18.000\n");
        b.append(inf("ad0.ts")).append(inf("ad1.ts")).append(inf("ad2.ts"));
        b.append("#EXT-X-CUE-IN\n");
        for (int i = 0; i < 20; i++) b.append(inf("d" + i + ".ts"));
        AdSkipDetector.Result r = AdSkipDetector.analyze(vod(b.toString()), "https://vod.example.com/index.m3u8");
        assertFalse(r.passthrough);
        assertEquals(1, r.skippable.size());
        assertEquals(120_000L, r.skippable.get(0).startMs);
        assertEquals(138_000L, r.skippable.get(0).endMs);
        assertEquals(258_000L, r.playlistDurationMs);
    }

    @Test
    public void missingCueInPassesThrough() {
        StringBuilder b = new StringBuilder();
        b.append(inf("a.ts"));
        b.append("#EXT-X-CUE-OUT:18.0\n");
        b.append(inf("ad.ts"));
        b.append(inf("b.ts"));
        AdSkipDetector.Result r = AdSkipDetector.analyze(vod(b.toString()), "https://vod.example.com/index.m3u8");
        assertTrue(r.passthrough);
        assertTrue(r.skippable.isEmpty());
    }

    @Test
    public void cueOutContPassesThrough() {
        String body = inf("a.ts")
                + "#EXT-X-CUE-OUT:6.0\n"
                + "#EXT-X-CUE-OUT-CONT:2/6\n"
                + inf("ad.ts")
                + "#EXT-X-CUE-IN\n"
                + inf("b.ts");
        AdSkipDetector.Result r = AdSkipDetector.analyze(vod(body), "https://vod.example.com/index.m3u8");
        assertTrue(r.passthrough);
    }

    @Test
    public void prerollAndPostrollAreCandidatesOnly() {
        String body = "#EXT-X-CUE-OUT:6.0\n" + inf("ad.ts") + "#EXT-X-CUE-IN\n"
                + inf("c.ts") + inf("d.ts")
                + "#EXT-X-CUE-OUT:6.0\n" + inf("end.ts") + "#EXT-X-CUE-IN\n";
        AdSkipDetector.Result r = AdSkipDetector.analyze(vod(body), "https://vod.example.com/index.m3u8");
        assertTrue(r.skippable.isEmpty());
        assertEquals(2, r.candidates.size());
    }

    @Test
    public void durationMismatchIsNotSkippable() {
        String body = inf("a.ts") + inf("b.ts")
                + "#EXT-X-CUE-OUT:30.0\n" + inf("ad.ts") + "#EXT-X-CUE-IN\n"
                + inf("c.ts") + inf("d.ts");
        AdSkipDetector.Result r = AdSkipDetector.analyze(vod(body), "https://vod.example.com/index.m3u8");
        assertTrue(r.skippable.isEmpty());
        assertEquals(1, r.candidates.size());
    }

    @Test
    public void dualCdnDiscontinuityWithoutCueDoesNotSkip() {
        String body = inf("https://cdn-a.example/seg0.ts")
                + "#EXT-X-DISCONTINUITY\n"
                + inf("https://cdn-b.example/seg1.ts")
                + inf("https://cdn-b.example/seg2.ts")
                + "#EXT-X-DISCONTINUITY\n"
                + inf("https://cdn-a.example/seg3.ts");
        AdSkipDetector.Result r = AdSkipDetector.analyze(vod(body), "https://vod.example.com/index.m3u8");
        assertTrue(r.skippable.isEmpty());
    }

    @Test
    public void signedQueryAndSameLengthSegmentsDoNotSkip() {
        String body = inf("seg0.ts?token=abc")
                + inf("seg1.ts?token=abc")
                + inf("seg2.ts?token=abc");
        AdSkipDetector.Result r = AdSkipDetector.analyze(vod(body), "https://vod.example.com/index.m3u8");
        assertTrue(r.skippable.isEmpty());
        assertFalse(r.passthrough);
    }

    @Test
    public void masterLiveEncryptedMapByteRangePassThrough() {
        assertTrue(AdSkipDetector.analyze("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nv.m3u8\n",
                "https://x/m.m3u8").passthrough);
        assertTrue(AdSkipDetector.analyze("#EXTM3U\n#EXTINF:4.0,\n1.ts\n", "https://x/l.m3u8").passthrough);
        String key = vod("#EXT-X-KEY:METHOD=AES-128,URI=\"k.bin\"\n" + inf("a.ts"));
        assertTrue(AdSkipDetector.analyze(key, "https://x/i.m3u8").passthrough);
        String map = vod("#EXT-X-MAP:URI=\"init.mp4\"\n" + inf("a.ts"));
        assertTrue(AdSkipDetector.analyze(map, "https://x/i.m3u8").passthrough);
        String br = vod("#EXTINF:6.0,\n#EXT-X-BYTERANGE:1000@0\na.ts\n");
        assertTrue(AdSkipDetector.analyze(br, "https://x/i.m3u8").passthrough);
    }

    @Test
    public void pathRulesCanRejectOtherwiseValidCue() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 10; i++) b.append(inf("c" + i + ".ts"));
        b.append("#EXT-X-CUE-OUT:6.000\n").append(inf("ad.ts")).append("#EXT-X-CUE-IN\n");
        for (int i = 0; i < 10; i++) b.append(inf("d" + i + ".ts"));
        AdSkipDetector.Result ok = AdSkipDetector.analyze(vod(b.toString()),
                "https://vod.example.com/index.m3u8", Collections.singletonList("/ad"));
        assertEquals(1, ok.skippable.size());
        AdSkipDetector.Result no = AdSkipDetector.analyze(vod(b.toString()),
                "https://vod.example.com/index.m3u8", Collections.singletonList("verified-ad-path"));
        assertTrue(no.skippable.isEmpty());
        assertEquals(1, no.candidates.size());
    }

    @Test
    public void adRatioCapDropsSkip() {
        StringBuilder b = new StringBuilder();
        b.append(inf("a.ts"));
        b.append("#EXT-X-CUE-OUT:12.000\n").append(inf("ad0.ts")).append(inf("ad1.ts")).append("#EXT-X-CUE-IN\n");
        b.append(inf("b.ts"));
        AdSkipDetector.Result r = AdSkipDetector.analyze(vod(b.toString()), "https://vod.example.com/index.m3u8");
        assertTrue(r.passthrough);
        assertTrue(r.skippable.isEmpty());
    }

    @Test
    public void unusedPathRuleListIsNotRequiredForCue() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 12; i++) b.append(inf("a" + i + ".ts"));
        b.append("#EXT-X-CUE-OUT:6.000\n").append(inf("ad.ts")).append("#EXT-X-CUE-IN\n");
        for (int i = 0; i < 12; i++) b.append(inf("b" + i + ".ts"));
        AdSkipDetector.Result r = AdSkipDetector.analyze(vod(b.toString()),
                "https://vod.example.com/index.m3u8",
                Arrays.asList());
        assertEquals(1, r.skippable.size());
    }
}
