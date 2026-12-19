package com.github.tvbox.osc.server;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import okhttp3.HttpUrl;

final class PrefetchPlaylist {
    private static final Pattern DURATION = Pattern.compile("[0-9]+(?:\\.[0-9]+)?");
    private static final Pattern EXTERNAL_TRACK = Pattern.compile("(?:[:,])\\s*(?:AUDIO|VIDEO|SUBTITLES)\\s*=");
    private static final Pattern CLOSED_CAPTIONS = Pattern.compile("(?:[:,])\\s*CLOSED-CAPTIONS\\s*=\\s*+(?!NONE\\s*(?:,|$))");

    final List<Segment> segments = new ArrayList<>();
    volatile boolean retired;
    private final byte[] version;

    private PrefetchPlaylist(String raw, HttpUrl base) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(base.toString().getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            version = digest.digest(raw.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    static final class Segment {
        final PrefetchPlaylist playlist;
        final HttpUrl url;
        final int index;
        volatile boolean skipPrefetch;
        String localKey;
        final double seconds;

        Segment(PrefetchPlaylist playlist, HttpUrl url, double seconds) {
            this.playlist = playlist;
            this.url = url;
            this.index = playlist.segments.size();
            this.seconds = seconds;
        }
    }

    static Set<HttpUrl> masterVariants(String raw, HttpUrl base) {
        Set<HttpUrl> variants = new HashSet<>();
        boolean expectUri = false;
        for (String line : raw.split("\r?\n")) {
            String text = line.trim().replaceFirst("^\uFEFF", "");
            if (text.isEmpty() || (text.startsWith("#") && !text.startsWith("#EXT"))) continue;
            if (text.startsWith("#EXT-X-STREAM-INF:")) {
                if (expectUri || EXTERNAL_TRACK.matcher(text).find() || CLOSED_CAPTIONS.matcher(text).find()) return null;
                expectUri = true;
            } else if (text.startsWith("#")) {
                if (expectUri || (!text.equals("#EXTM3U") && !text.startsWith("#EXT-X-VERSION:")
                        && !text.equals("#EXT-X-INDEPENDENT-SEGMENTS"))) return null;
            } else {
                HttpUrl variant = base.resolve(text);
                if (!expectUri || variant == null || text.contains("{$") || variant.fragment() != null) return null;
                variants.add(variant);
                expectUri = false;
            }
        }
        return expectUri || variants.isEmpty() ? null : variants;
    }

    static PrefetchPlaylist parse(String raw, HttpUrl base) {
        PrefetchPlaylist playlist = new PrefetchPlaylist(raw, base);
        Set<HttpUrl> urls = new HashSet<>();
        double duration = 0;
        boolean hasEnd = false;
        for (String line : raw.split("\r?\n")) {
            String text = line.trim().replaceFirst("^\uFEFF", "");
            if (text.isEmpty() || (text.startsWith("#") && !text.startsWith("#EXT"))) continue;
            if (hasEnd) return null;
            if (text.startsWith("#EXTINF:")) {
                int comma = text.indexOf(',');
                String seconds = comma < 0 ? "" : text.substring(8, comma);
                if (duration > 0 || !DURATION.matcher(seconds).matches()) return null;
                duration = Double.parseDouble(seconds);
                if (!(duration > 0) || Double.isInfinite(duration)) return null;
            } else if (text.equals("#EXT-X-ENDLIST")) {
                hasEnd = true;
            } else if (text.startsWith("#")) {
                if (!isCompatibleTag(text)) return null;
            } else {
                HttpUrl url = base.resolve(text);
                if (duration <= 0 || url == null || text.contains("{$") || url.fragment() != null
                        || !url.encodedPath().toLowerCase(Locale.ROOT).endsWith(".ts") || !urls.add(url)) return null;
                playlist.segments.add(new Segment(playlist, url, duration));
                duration = 0;
            }
        }
        return hasEnd && duration == 0 && !playlist.segments.isEmpty() ? playlist : null;
    }

    boolean sameVersion(PrefetchPlaylist other) {
        return Arrays.equals(version, other.version);
    }

    private static boolean isCompatibleTag(String text) {
        return text.equals("#EXTM3U") || text.equals("#EXT-X-PLAYLIST-TYPE:VOD")
                || text.equals("#EXT-X-INDEPENDENT-SEGMENTS") || text.equals("#EXT-X-DISCONTINUITY")
                || text.startsWith("#EXT-X-VERSION:") || text.startsWith("#EXT-X-TARGETDURATION:")
                || text.startsWith("#EXT-X-MEDIA-SEQUENCE:") || text.startsWith("#EXT-X-DISCONTINUITY-SEQUENCE:")
                || text.startsWith("#EXT-X-PROGRAM-DATE-TIME:");
    }
}
