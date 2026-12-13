package com.github.tvbox.osc.util;

import android.webkit.WebResourceResponse;

import java.io.ByteArrayInputStream;
import java.util.Collection;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.atomic.AtomicInteger;

public class AdBlocker {
    private static final Set<String> AD_HOSTS = new CopyOnWriteArraySet<String>();
    private static final AtomicInteger REVISION = new AtomicInteger(0);

    public static boolean isEmpty() {
        return AD_HOSTS.isEmpty();
    }

    public static boolean hasHost(String host) {
        return host != null && AD_HOSTS.contains(normalizeHost(host));
    }

    public static void addAdHost(String host) {
        String n = normalizeHost(host);
        if (n.isEmpty() || isPublicCdn(n)) {
            return;
        }
        if (AD_HOSTS.add(n)) {
            REVISION.incrementAndGet();
        }
    }

    public static void replaceHosts(Collection<String> hosts) {
        AD_HOSTS.clear();
        if (hosts != null) {
            for (String host : hosts) {
                String n = normalizeHost(host);
                if (!n.isEmpty() && !isPublicCdn(n)) {
                    AD_HOSTS.add(n);
                }
            }
        }
        REVISION.incrementAndGet();
    }

    public static int getRevision() {
        return REVISION.get();
    }

    public static boolean isAd(String url) {
        if (url == null || url.isEmpty()) {
            return false;
        }
        if (isMediaUrl(url)) {
            return false;
        }
        String host = parseHost(url);
        if (host.isEmpty() || isPublicCdn(host)) {
            return false;
        }
        for (String adHost : AD_HOSTS) {
            if (host.equals(adHost) || host.endsWith("." + adHost)) {
                return true;
            }
        }
        return false;
    }

    static String parseHost(String url) {
        int scheme = url.indexOf("://");
        if (scheme < 0) {
            return "";
        }
        int start = scheme + 3;
        int end = url.length();
        int slash = url.indexOf('/', start);
        int q = url.indexOf('?', start);
        int hash = url.indexOf('#', start);
        if (slash >= 0) {
            end = Math.min(end, slash);
        }
        if (q >= 0) {
            end = Math.min(end, q);
        }
        if (hash >= 0) {
            end = Math.min(end, hash);
        }
        if (end <= start) {
            return "";
        }
        String host = url.substring(start, end);
        int at = host.lastIndexOf('@');
        if (at >= 0) {
            host = host.substring(at + 1);
        }
        int colon = host.indexOf(':');
        if (colon >= 0) {
            host = host.substring(0, colon);
        }
        if (host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }
        return host.toLowerCase(Locale.US);
    }

    static boolean isMediaUrl(String url) {
        String path = url;
        int q = path.indexOf('?');
        if (q >= 0) {
            path = path.substring(0, q);
        }
        int hash = path.indexOf('#');
        if (hash >= 0) {
            path = path.substring(0, hash);
        }
        String lower = path.toLowerCase(Locale.US);
        return lower.endsWith(".m3u8") || lower.endsWith(".mp4") || lower.endsWith(".mpd")
                || lower.endsWith(".ts") || lower.endsWith(".m4s") || lower.endsWith(".mkv")
                || lower.endsWith(".flv") || lower.endsWith(".avi");
    }

    public static boolean isPublicCdn(String host) {
        if (host == null || host.isEmpty()) {
            return false;
        }
        String h = host.toLowerCase(Locale.US);
        return h.equals("cdn.bootcss.com") || h.endsWith(".alicdn.com") || h.equals("alicdn.com")
                || h.equals("cdnjs.hnfenxun.com") || h.endsWith(".googleapis.com")
                || h.equals("googleapis.com") || h.endsWith(".gstatic.com") || h.equals("gstatic.com")
                || h.endsWith(".jsdelivr.net") || h.equals("jsdelivr.net")
                || h.endsWith(".unpkg.com") || h.equals("unpkg.com")
                || h.endsWith(".cloudflare.com") || h.equals("cloudflare.com");
    }

    private static String normalizeHost(String host) {
        if (host == null) {
            return "";
        }
        String h = host.trim().toLowerCase(Locale.US);
        if (h.startsWith("http://") || h.startsWith("https://")) {
            h = parseHost(h);
        }
        while (h.startsWith(".")) {
            h = h.substring(1);
        }
        if (h.endsWith(".")) {
            h = h.substring(0, h.length() - 1);
        }
        return h;
    }

    public static WebResourceResponse createEmptyResource() {
        return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream("".getBytes()));
    }
}
