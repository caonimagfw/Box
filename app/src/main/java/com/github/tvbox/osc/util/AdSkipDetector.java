package com.github.tvbox.osc.util;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Conservative HLS VOD ad-range detector. Never mutates playlists.
 * Auto-skip requires a complete CUE-OUT/CUE-IN pair; URL heuristics never skip alone.
 */
public final class AdSkipDetector {
    public static final int MAX_BYTES = 2 * 1024 * 1024;
    public static final int MAX_LINES = 20000;
    public static final long MIN_AD_MS = 5_000L;
    public static final long MAX_AD_MS = 90_000L;
    public static final double MAX_AD_RATIO = 0.10d;
    public static final long CUE_DURATION_SLACK_MS = 500L;

    private AdSkipDetector() {
    }

    public static final class Range {
        public final long startMs;
        public final long endMs;

        public Range(long startMs, long endMs) {
            this.startMs = startMs;
            this.endMs = endMs;
        }
    }

    public static final class Result {
        public final boolean passthrough;
        public final long playlistDurationMs;
        public final List<Range> skippable;
        public final List<Range> candidates;

        public Result(boolean passthrough, long playlistDurationMs, List<Range> skippable, List<Range> candidates) {
            this.passthrough = passthrough;
            this.playlistDurationMs = playlistDurationMs;
            this.skippable = skippable;
            this.candidates = candidates;
        }

        public static Result pass() {
            return new Result(true, 0L, Collections.<Range>emptyList(), Collections.<Range>emptyList());
        }
    }

    public static Result analyze(String raw, String baseUrl) {
        return analyze(raw, baseUrl, Collections.<String>emptyList());
    }

    /**
     * @param verifiedPathRules optional host/path substrings that corroborate CUE ranges.
     *                          Empty means CUE-OUT/IN structural match is sufficient.
     *                          Non-empty requires every ad URI in the pair to match at least one rule.
     */
    public static Result analyze(String raw, String baseUrl, List<String> verifiedPathRules) {
        if (raw == null || raw.isEmpty() || raw.length() > MAX_BYTES) {
            return Result.pass();
        }
        String[] lines = raw.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        if (lines.length > MAX_LINES) {
            return Result.pass();
        }
        boolean hasEndlist = false;
        boolean inCue = false;
        boolean complex = false;
        long timelineMs = 0L;
        long cueStartMs = -1L;
        Double cueDeclaredSec = null;
        List<String> cueUris = new ArrayList<String>();
        List<PendingCue> pending = new ArrayList<PendingCue>();
        boolean expectUri = false;

        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) {
                continue;
            }
            String upper = line.toUpperCase(Locale.US);
            if (upper.startsWith("#EXT-X-STREAM-INF")) {
                return Result.pass();
            }
            if (upper.startsWith("#EXT-X-I-FRAME-STREAM-INF")
                    || upper.startsWith("#EXT-X-MEDIA:")
                    || upper.startsWith("#EXT-X-KEY")
                    || upper.startsWith("#EXT-X-MAP")
                    || upper.startsWith("#EXT-X-BYTERANGE")
                    || upper.contains("CUE-OUT-CONT")) {
                complex = true;
                break;
            }
            if (upper.startsWith("#EXT-X-ENDLIST")) {
                hasEndlist = true;
                continue;
            }
            if (upper.startsWith("#EXT-X-CUE-OUT")) {
                if (inCue) {
                    complex = true;
                    break;
                }
                cueDeclaredSec = parseCueOutDuration(line);
                if (cueDeclaredSec == null) {
                    complex = true;
                    break;
                }
                inCue = true;
                cueStartMs = timelineMs;
                cueUris.clear();
                expectUri = false;
                continue;
            }
            if (upper.startsWith("#EXT-X-CUE-IN")) {
                if (!inCue) {
                    complex = true;
                    break;
                }
                pending.add(new PendingCue(cueStartMs, timelineMs, cueDeclaredSec, new ArrayList<String>(cueUris)));
                inCue = false;
                cueStartMs = -1L;
                cueDeclaredSec = null;
                cueUris.clear();
                expectUri = false;
                continue;
            }
            if (upper.startsWith("#EXTINF:")) {
                Double dur = parseExtInfSeconds(line);
                if (dur == null) {
                    complex = true;
                    break;
                }
                timelineMs += Math.round(dur * 1000.0d);
                expectUri = true;
                continue;
            }
            if (line.charAt(0) == '#') {
                continue;
            }
            if (expectUri && inCue) {
                cueUris.add(resolveUri(baseUrl, line));
            }
            expectUri = false;
        }

        if (complex || !hasEndlist || inCue || timelineMs <= 0L) {
            return Result.pass();
        }

        List<Range> skippable = new ArrayList<Range>();
        List<Range> candidates = new ArrayList<Range>();
        long totalAdMs = 0L;
        for (PendingCue cue : pending) {
            long adMs = cue.endMs - cue.startMs;
            long declaredMs = Math.round(cue.declaredSec * 1000.0d);
            Range range = new Range(cue.startMs, cue.endMs);
            boolean durationMatch = Math.abs(adMs - declaredMs) <= CUE_DURATION_SLACK_MS;
            boolean midRoll = cue.startMs > 0L && cue.endMs < timelineMs;
            boolean lengthOk = adMs >= MIN_AD_MS && adMs <= MAX_AD_MS;
            boolean pathOk = pathCorroborated(cue.uris, verifiedPathRules);
            if (durationMatch && midRoll && lengthOk && pathOk) {
                skippable.add(range);
                totalAdMs += adMs;
            } else {
                candidates.add(range);
            }
        }
        if (totalAdMs > timelineMs * MAX_AD_RATIO) {
            return new Result(true, timelineMs, Collections.<Range>emptyList(),
                    Collections.unmodifiableList(concat(skippable, candidates)));
        }
        if (!skippable.isEmpty() && hasOverlap(skippable)) {
            return Result.pass();
        }
        return new Result(false, timelineMs,
                Collections.unmodifiableList(skippable),
                Collections.unmodifiableList(candidates));
    }

    private static boolean pathCorroborated(List<String> uris, List<String> rules) {
        if (rules == null || rules.isEmpty()) {
            return true;
        }
        if (uris.isEmpty()) {
            return false;
        }
        for (String uri : uris) {
            String lower = uri.toLowerCase(Locale.US);
            boolean hit = false;
            for (String rule : rules) {
                if (rule != null && !rule.isEmpty() && lower.contains(rule.toLowerCase(Locale.US))) {
                    hit = true;
                    break;
                }
            }
            if (!hit) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasOverlap(List<Range> ranges) {
        for (int i = 1; i < ranges.size(); i++) {
            if (ranges.get(i).startMs < ranges.get(i - 1).endMs) {
                return true;
            }
        }
        return false;
    }

    private static List<Range> concat(List<Range> a, List<Range> b) {
        List<Range> out = new ArrayList<Range>(a.size() + b.size());
        out.addAll(a);
        out.addAll(b);
        return out;
    }

    static Double parseCueOutDuration(String line) {
        int colon = line.indexOf(':');
        if (colon < 0 || colon == line.length() - 1) {
            return null;
        }
        String rest = line.substring(colon + 1).trim();
        int comma = rest.indexOf(',');
        if (comma >= 0) {
            rest = rest.substring(0, comma).trim();
        }
        String upper = rest.toUpperCase(Locale.US);
        if (upper.startsWith("DURATION=")) {
            rest = rest.substring("DURATION=".length()).trim();
        }
        return parsePositiveDouble(rest);
    }

    static Double parseExtInfSeconds(String line) {
        int colon = line.indexOf(':');
        if (colon < 0 || colon == line.length() - 1) {
            return null;
        }
        String rest = line.substring(colon + 1).trim();
        int comma = rest.indexOf(',');
        if (comma >= 0) {
            rest = rest.substring(0, comma).trim();
        }
        return parsePositiveDouble(rest);
    }

    private static Double parsePositiveDouble(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        try {
            double v = Double.parseDouble(raw);
            if (v < 0d || Double.isNaN(v) || Double.isInfinite(v)) {
                return null;
            }
            return v;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static String resolveUri(String baseUrl, String ref) {
        if (ref == null) {
            return "";
        }
        if (ref.startsWith("http://") || ref.startsWith("https://")) {
            return ref;
        }
        if (baseUrl == null || baseUrl.isEmpty()) {
            return ref;
        }
        if (ref.startsWith("//")) {
            int scheme = baseUrl.indexOf("://");
            return scheme > 0 ? baseUrl.substring(0, scheme) + ":" + ref : ref;
        }
        if (ref.startsWith("/")) {
            int scheme = baseUrl.indexOf("://");
            if (scheme < 0) {
                return ref;
            }
            int slash = baseUrl.indexOf('/', scheme + 3);
            return slash < 0 ? baseUrl + ref : baseUrl.substring(0, slash) + ref;
        }
        int q = baseUrl.indexOf('?');
        String path = q >= 0 ? baseUrl.substring(0, q) : baseUrl;
        int slash = path.lastIndexOf('/');
        return slash >= 0 ? path.substring(0, slash + 1) + ref : ref;
    }

    private static final class PendingCue {
        final long startMs;
        final long endMs;
        final double declaredSec;
        final List<String> uris;

        PendingCue(long startMs, long endMs, double declaredSec, List<String> uris) {
            this.startMs = startMs;
            this.endMs = endMs;
            this.declaredSec = declaredSec;
            this.uris = uris;
        }
    }
}
