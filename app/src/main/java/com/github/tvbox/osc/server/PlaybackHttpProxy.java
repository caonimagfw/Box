package com.github.tvbox.osc.server;

import com.github.tvbox.osc.util.AdSkipCoordinator;
import com.github.tvbox.osc.util.OkGoHelper;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.net.ssl.SSLException;

import fi.iki.elonen.NanoHTTPD;
import okhttp3.Call;
import okhttp3.Headers;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.ResponseBody;

/** Routes native HTTP playback through the app's address-family policy. */
public final class PlaybackHttpProxy extends NanoHTTPD {
    private static final Pattern URI_ATTRIBUTE = Pattern.compile("(?<![A-Z0-9-])URI=\"([^\"]+)\"");
    private static final int MAX_MANIFEST_BYTES = 4 * 1024 * 1024;
    private static final String[] CONDITIONAL_HEADERS = {"If-Range", "If-Match", "If-None-Match",
            "If-Modified-Since", "If-Unmodified-Since"};
    private static final int MAX_RESOURCES = 32768;
    private static final long UPSTREAM_READ_TIMEOUT_SECONDS = 20;
    // Segment downloads fail only after this idle gap without bytes, so slow-but-steady segments can finish.
    private static final long SEGMENT_IDLE_TIMEOUT_SECONDS = 10;
    private static final long SEGMENT_FOREGROUND_IDLE_TIMEOUT_SECONDS = 4;
    private static final long SEGMENT_CONNECT_TIMEOUT_SECONDS = 10;
    private static final long DIRECT_RETRY_DELAY_MS = 300;
    private static PlaybackHttpProxy server;
    private final Map<String, Source> sources = new ConcurrentHashMap<>();

    PlaybackHttpProxy() {
        super("127.0.0.1", 0);
    }

    private static synchronized PlaybackHttpProxy server() throws IOException {
        if (server == null) {
            PlaybackHttpProxy next = new PlaybackHttpProxy();
            next.start(SOCKET_READ_TIMEOUT, true);
            server = next;
        }
        return server;
    }

    public static final class Session {
        private Source source;
        private boolean validateSegments;

        public synchronized void enableSegmentValidation() {
            validateSegments = true;
        }

        public String wrap(String path, Map<String, String> headers) throws IOException {
            return wrap(path, headers, 0);
        }

        public String wrap(String path, Map<String, String> headers, int hlsPrefetchThreads) throws IOException {
            return wrap(path, headers, hlsPrefetchThreads, -1);
        }

        /** A negative recovery budget leaves segment requests on their normal deadline. */
        public synchronized String wrap(String path, Map<String, String> headers, int hlsPrefetchThreads,
                                        long recoveryRemainingMillis) throws IOException {
            close();
            if (path == null || path.isEmpty()) return path;
            HttpUrl url = HttpUrl.parse(path);
            if (url == null || (isLocal(url) && !isPurifiedPlaylist(url) && !isLocalDash(url))) return path;
            return wrap(server(), url, headers, OkGoHelper.getDefaultClient(), hlsPrefetchThreads,
                    recoveryRemainingMillis, BufferProxy.sharedSlabPool(), AdSkipCoordinator::onPlaylist);
        }

        synchronized String wrap(PlaybackHttpProxy proxy, HttpUrl url, Map<String, String> headers, OkHttpClient client,
                                 int hlsPrefetchThreads, long recoveryRemainingMillis, SlabPool pool,
                                 PlaylistObserver observer) throws IOException {
            close();
            source = proxy.register(url, headers, client, hlsPrefetchThreads, recoveryRemainingMillis, pool, observer);
            if (validateSegments && source.prefetcher != null) source.prefetcher.enableSegmentValidation();
            return source.localUrl(url);
        }

        public synchronized void clearHlsRecoveryDeadline() {
            if (source != null && source.prefetcher != null) source.prefetcher.clearRecoveryDeadline();
        }

        public synchronized void close() {
            if (source == null) return;
            source.proxy.sources.remove(source.id, source);
            source.close();
            source = null;
        }
    }

    interface PlaylistObserver {
        void onPlaylist(String raw, String url);
    }

    Source register(HttpUrl url, Map<String, String> headers, OkHttpClient client, int hlsPrefetchThreads,
                    long recoveryRemainingMillis, SlabPool pool, PlaylistObserver observer) {
        String id = UUID.randomUUID().toString();
        Source source = new Source(this, id, url, headers, client, hlsPrefetchThreads,
                recoveryRemainingMillis, pool, observer);
        sources.put(id, source);
        return source;
    }

    private static boolean isLocal(HttpUrl url) {
        String host = url.host();
        return "127.0.0.1".equals(host) || "localhost".equals(host) || "::1".equals(host);
    }

    private static boolean isPurifiedPlaylist(HttpUrl url) {
        return isLocal(url) && url.port() == RemoteServer.serverPort && "/m3u8".equals(url.encodedPath());
    }

    private static boolean isLocalDash(HttpUrl url) {
        return isLocal(url) && url.port() == RemoteServer.serverPort && "/dash/proxy.mpd".equals(url.encodedPath());
    }

    private static boolean isDash(HttpUrl url) {
        return url.encodedPath().toLowerCase(Locale.ROOT).endsWith(".mpd")
                || "mpd".equalsIgnoreCase(url.queryParameter("type"));
    }

    @Override
    public Response serve(IHTTPSession request) {
        if (!("127.0.0.1:" + getListeningPort()).equals(request.getHeaders().get("host"))) {
            return newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "Forbidden");
        }
        if (request.getMethod() != Method.GET && request.getMethod() != Method.HEAD) {
            return newFixedLengthResponse(Response.Status.METHOD_NOT_ALLOWED, MIME_PLAINTEXT, "Method not allowed");
        }
        String[] path = request.getUri().split("/", 4);
        Source source = path.length == 4 ? sources.get(path[1]) : null;
        if (source == null) {
            return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Playback resource not found");
        }
        PrefetchPlaylist.Segment segment = source.segments.get(path[2]);
        if (segment != null && Source.resourceFileName(segment.url).equals(path[3])) {
            return source.serveSegment(segment, request);
        }
        List<HttpUrl> urls = null;
        try {
            urls = source.resolveResource(path[2], path[3]);
        } catch (IOException ignored) {
            // Only registered resources and valid template substitutions may be fetched.
        }
        return urls == null ? newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Playback resource not found")
                : source.serve(urls, request);
    }

    static final class Source {
        final PlaybackHttpProxy proxy;
        final String id;
        final HttpUrl origin;
        final Map<String, String> headers;
        final OkHttpClient client;
        final PlaybackSegmentPrefetcher prefetcher;
        final PlaylistObserver observer;
        final Map<HttpUrl, PrefetchPlaylist> playlists = new HashMap<>();
        final Set<HttpUrl> eligiblePlaylists = new java.util.HashSet<>();
        final Map<String, PrefetchPlaylist.Segment> segments = new ConcurrentHashMap<>();
        final Map<String, List<HttpUrl>> resources = new ConcurrentHashMap<>();
        final Map<List<HttpUrl>, String> resourceIds = new HashMap<>();
        final Map<String, DashManifestRewriter.Template> templates = new ConcurrentHashMap<>();
        final Map<List<String>, String> templateIds = new HashMap<>();
        final Set<Call> calls = Collections.newSetFromMap(new ConcurrentHashMap<Call, Boolean>());
        volatile boolean closed;

        Source(PlaybackHttpProxy proxy, String id, HttpUrl origin, Map<String, String> headers, OkHttpClient client,
               int hlsPrefetchThreads, long recoveryRemainingMillis, SlabPool pool, PlaylistObserver observer) {
            this.proxy = proxy;
            this.id = id;
            this.origin = origin;
            this.observer = observer;
            this.headers = headers == null ? Collections.emptyMap() : new HashMap<>(headers);
            this.client = client.newBuilder()
                    .readTimeout(UPSTREAM_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .addNetworkInterceptor(chain -> {
                Request request = chain.request();
                if (sameOrigin(origin, request.url())) return chain.proceed(request);
                Request.Builder sanitized = request.newBuilder();
                for (String name : this.headers.keySet()) {
                    if (name != null && isForwardable(name)) sanitized.removeHeader(name);
                }
                return chain.proceed(sanitized.build());
            }).build();
            if (hlsPrefetchThreads <= 0 || isDash(origin) || isLocalDash(origin) || hasConditionalHeader(this.headers)) {
                prefetcher = null;
            } else {
                OkHttpClient.Builder segmentBuilder = this.client.newBuilder().retryOnConnectionFailure(false)
                        .connectTimeout(SEGMENT_CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                        .readTimeout(SEGMENT_IDLE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                java.util.Iterator<okhttp3.Interceptor> interceptors = segmentBuilder.interceptors().iterator();
                while (interceptors.hasNext()) {
                    if (interceptors.next() instanceof com.lzy.okgo.interceptor.HttpLoggingInterceptor) interceptors.remove();
                }
                String retryHeader = "X-Playback-Retry-After-" + id;
                segmentBuilder.addInterceptor(chain -> {
                    okhttp3.Response response = chain.proceed(chain.request());
                    String retryAfter = response.header(retryHeader);
                    return retryAfter == null ? response : response.newBuilder().removeHeader(retryHeader)
                            .header("Retry-After", retryAfter).build();
                });
                segmentBuilder.addNetworkInterceptor(chain -> {
                    okhttp3.Response response = chain.proceed(chain.request());
                    String retryAfter = response.header("Retry-After");
                    // Retry-After: 0 bypasses retryOnConnectionFailure in OkHttp 3.12.11; keep one shared retry budget.
                    // https://github.com/square/okhttp/blob/parent-3.12.11/okhttp/src/main/java/okhttp3/internal/http/RetryAndFollowUpInterceptor.java
                    if (response.code() == 503 && retryAfter != null && retryAfter.matches("0+")) {
                        return response.newBuilder().removeHeader("Retry-After").header(retryHeader, retryAfter).build();
                    }
                    return response;
                });
                OkHttpClient segmentClient = segmentBuilder.build();
                OkHttpClient foregroundSegmentClient = segmentClient.newBuilder()
                        .readTimeout(SEGMENT_FOREGROUND_IDLE_TIMEOUT_SECONDS, TimeUnit.SECONDS).build();
                prefetcher = new PlaybackSegmentPrefetcher(pool,
                        (url, foreground) -> (foreground ? foregroundSegmentClient : segmentClient)
                                .newCall(upstreamRequest(url, Method.GET, null).build()),
                        hlsPrefetchThreads, recoveryRemainingMillis);
            }
        }

        String localUrl(HttpUrl url) throws IOException {
            return localUrls(Collections.singletonList(url));
        }

        private synchronized String localUrls(List<HttpUrl> urls) throws IOException {
            String key = resourceIds.get(urls);
            if (key == null) {
                if (resourceCount() >= MAX_RESOURCES) throw new IOException("Too many playback resources");
                key = Integer.toString(resourceIds.size());
                List<HttpUrl> registered = Collections.unmodifiableList(new ArrayList<>(urls));
                resourceIds.put(registered, key);
                resources.put(key, registered);
            }
            return localPrefix(key) + resourceFileName(urls.get(0));
        }

        private int resourceCount() {
            return resourceIds.size() + templates.size();
        }

        private static String resourceFileName(HttpUrl url) {
            String filename = url.pathSegments().get(url.pathSize() - 1);
            if (isDash(url)) return "manifest.mpd";
            if (filename.matches("[a-zA-Z0-9_.-]+")) return filename;
            int extension = filename.lastIndexOf('.');
            String suffix = extension >= 0 ? filename.substring(extension) : "";
            return suffix.matches("\\.[a-zA-Z0-9]+") ? "resource" + suffix : "resource";
        }

        private String localPrefix(String key) {
            return "http://127.0.0.1:" + proxy.getListeningPort() + "/" + id + "/" + key + "/";
        }

        private synchronized String localTemplate(DashManifestRewriter.Template template) throws IOException {
            List<String> identity = new ArrayList<>(template.bases.size() + 1);
            identity.add(template.reference);
            for (HttpUrl base : template.bases) identity.add(base.toString());
            String key = templateIds.get(identity);
            if (key == null) {
                if (resourceCount() >= MAX_RESOURCES) throw new IOException("Too many playback resources");
                key = "t" + templates.size();
                templateIds.put(identity, key);
                templates.put(key, template);
            }
            return localPrefix(key) + template.path();
        }

        private List<HttpUrl> resolveResource(String key, String path) throws IOException {
            DashManifestRewriter.Template template = templates.get(key);
            if (template == null) {
                List<HttpUrl> urls = resources.get(key);
                return urls != null && resourceFileName(urls.get(0)).equals(path) ? urls : null;
            }
            return template.resolveRequestPath(path);
        }

        private String rewriteDash(String xml, HttpUrl base) throws IOException {
            return DashManifestRewriter.rewrite(xml, base, new DashManifestRewriter.Mapper() {
                @Override public String url(List<HttpUrl> urls) throws IOException { return localUrls(urls); }
                @Override public String template(DashManifestRewriter.Template template) throws IOException {
                    return localTemplate(template);
                }
            });
        }

        Response serve(List<HttpUrl> urls, IHTTPSession request) {
            for (int i = 0; i < urls.size(); i++) {
                Response response = serveCandidate(urls.get(i), request, i + 1 < urls.size());
                if (response != null) return response;
            }
            return newFixedLengthResponse(status(502, "Bad Gateway"), MIME_PLAINTEXT, "Playback upstream unavailable");
        }

        private Request.Builder upstreamRequest(HttpUrl url, Method method, String range) {
            Request.Builder out = new Request.Builder().url(url).method(method.name(), null);
            if (sameOrigin(origin, url)) {
                for (Map.Entry<String, String> entry : headers.entrySet()) {
                    String name = entry.getKey();
                    if (name != null && entry.getValue() != null && isForwardable(name)) {
                        out.header(name, entry.getValue());
                    }
                }
            }
            if (range != null) out.header("Range", range);
            return out;
        }

        private Response serveSegment(PrefetchPlaylist.Segment segment, IHTTPSession request) {
            if (request.getMethod() == Method.GET && request.getHeaders().get("range") == null
                    && !hasConditionalHeader(request.getHeaders())) {
                try {
                    PlaybackSegmentPrefetcher.Result result = prefetcher.serve(segment);
                    if (result != null) {
                        String type = result.headers.get("Content-Type");
                        if (type == null) type = "application/octet-stream";
                        if (result.code == 200 && result.effectiveUrl != null && isPlaylist(type, result.effectiveUrl)) {
                            return hlsResponse(readManifest(result.stream), segment.url, result.effectiveUrl);
                        }
                        Response.IStatus status = status(result.code, result.message);
                        Response response = result.length < 0 ? newChunkedResponse(status, type, result.stream)
                                : newFixedLengthResponse(status, type, result.stream, result.length);
                        copyHeaders(result.headers, response);
                        // NanoHTTPD catches send errors; close the socket so short reads end without waiting for keep-alive.
                        // https://github.com/NanoHttpd/nanohttpd/tree/nanohttpd-project-2.3.1/core
                        if (result.effectiveUrl != null) response.closeConnection(true);
                        return response;
                    }
                } catch (IOException | IllegalArgumentException e) {
                    return newFixedLengthResponse(status(502, "Bad Gateway"), MIME_PLAINTEXT, "Playback upstream unavailable");
                }
            }
            return serve(Collections.singletonList(segment.url), request);
        }

        private Response serveCandidate(HttpUrl url, IHTTPSession request, boolean hasBackup) {
            okhttp3.Response upstream = null;
            Call call = null;
            try {
                String range = request.getHeaders().get("range");
                Request.Builder out = upstreamRequest(url, request.getMethod(), range);
                for (String name : CONDITIONAL_HEADERS) {
                    String value = request.getHeaders().get(name.toLowerCase(Locale.ROOT));
                    if (value != null) out.header(name, value);
                }
                call = client.newCall(out.build());
                calls.add(call);
                if (closed) {
                    call.cancel();
                    throw new IOException("Playback session expired");
                }
                try {
                    upstream = call.execute();
                } catch (IOException e) {
                    calls.remove(call);
                    if (hasBackup && !closed && !call.isCanceled() && !(e instanceof SSLException)) return null;
                    if (hasBackup || closed || call.isCanceled() || !isTransientUpstreamError(e)) throw e;
                    sleepBeforeDirectRetry();
                    call = client.newCall(out.build());
                    calls.add(call);
                    if (closed) {
                        call.cancel();
                        throw new IOException("Playback session expired");
                    }
                    upstream = call.execute();
                }
                int code = upstream.code();
                if (hasBackup && (code == 404 || code == 408 || code == 410 || code == 429 || code >= 500)) return null;
                ResponseBody body = upstream.body();
                String type = upstream.header("Content-Type", "application/octet-stream");
                HttpUrl effectiveUrl = upstream.request().url();
                if (upstream.isSuccessful() && request.getMethod() == Method.GET && body != null
                        && isDashResponse(upstream, url, effectiveUrl, type)) {
                    try {
                        String manifest = rewriteDash(readManifest(body.byteStream()), effectiveUrl);
                        Response response = newFixedLengthResponse(Response.Status.OK, "application/dash+xml", manifest);
                        response.addHeader("Cache-Control", "no-store");
                        return response;
                    } catch (IOException e) {
                        return newFixedLengthResponse(status(502, "Bad Gateway"), MIME_PLAINTEXT,
                                "DASH manifest could not be proxied: " + e.getMessage());
                    }
                }
                if (code == 200 && range == null && request.getMethod() == Method.GET && body != null
                        && (isPlaylist(type, effectiveUrl) || isPurifiedPlaylist(effectiveUrl))) {
                    return hlsResponse(readManifest(body.byteStream()), url, effectiveUrl);
                }
                Response.IStatus status = status(upstream.code(), upstream.message());
                if (body == null || request.getMethod() == Method.HEAD || upstream.code() == 204 || upstream.code() == 304) {
                    Response response = newFixedLengthResponse(status, type, (InputStream) null, 0);
                    if (request.getMethod() == Method.HEAD && upstream.header("Content-Length") != null) {
                        response.addHeader("Content-Length", upstream.header("Content-Length"));
                    }
                    copyHeaders(upstream, response);
                    return response;
                }
                final okhttp3.Response responseToClose = upstream;
                final Call callToRemove = call;
                InputStream stream = new java.io.FilterInputStream(body.byteStream()) {
                    @Override public void close() throws IOException {
                        try {
                            responseToClose.close();
                        } finally {
                            calls.remove(callToRemove);
                        }
                    }
                };
                Response response = body.contentLength() < 0 ? newChunkedResponse(status, type, stream)
                        : newFixedLengthResponse(status, type, stream, body.contentLength());
                copyHeaders(upstream, response);
                upstream = null;
                call = null;
                return response;
            } catch (IOException | IllegalArgumentException e) {
                return newFixedLengthResponse(status(502, "Bad Gateway"), MIME_PLAINTEXT, "Playback upstream unavailable");
            } finally {
                if (upstream != null) upstream.close();
                if (call != null) calls.remove(call);
            }
        }

        private Response hlsResponse(String raw, HttpUrl requested, HttpUrl effective) throws IOException {
            if (!raw.replaceFirst("^\uFEFF", "").trim().startsWith("#EXTM3U")) throw new IOException("Invalid HLS playlist");
            if (origin.equals(requested)) observer.onPlaylist(raw, effective.toString());
            return newFixedLengthResponse(Response.Status.OK, "application/vnd.apple.mpegurl",
                    rewrite(raw, effective, registerPlaylist(raw, requested, effective)));
        }

        private static boolean isTransientUpstreamError(IOException error) {
            if (error instanceof SSLException) return false;
            return error instanceof SocketTimeoutException || error instanceof SocketException
                    || error instanceof EOFException || error.getCause() instanceof EOFException;
        }

        private static void sleepBeforeDirectRetry() throws IOException {
            try {
                Thread.sleep(DIRECT_RETRY_DELAY_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Playback retry interrupted", e);
            }
        }

        private synchronized PrefetchPlaylist registerPlaylist(String raw, HttpUrl requested, HttpUrl base) {
            boolean root = origin.equals(requested);
            if (closed || prefetcher == null || (!root && !eligiblePlaylists.contains(requested))) return null;
            if (root) {
                Set<HttpUrl> variants = PrefetchPlaylist.masterVariants(raw, base);
                for (HttpUrl child : eligiblePlaylists) {
                    if (variants != null && variants.contains(child)) continue;
                    PrefetchPlaylist removed = playlists.remove(child);
                    if (removed != null) prefetcher.retire(removed);
                }
                eligiblePlaylists.clear();
                if (variants != null) {
                    eligiblePlaylists.addAll(variants);
                    PrefetchPlaylist removed = playlists.remove(requested);
                    if (removed != null) prefetcher.retire(removed);
                    return null;
                }
            }
            PrefetchPlaylist next = PrefetchPlaylist.parse(raw, base);
            PrefetchPlaylist previous = playlists.get(requested);
            if (previous != null && next != null && previous.sameVersion(next)) return previous;
            if (previous != null) {
                playlists.remove(requested);
                prefetcher.retire(previous);
            }
            if (next != null && next.segments.size() <= MAX_RESOURCES / 2 - segments.size()) {
                playlists.put(requested, next);
                for (PrefetchPlaylist.Segment segment : next.segments) {
                    segment.localKey = "p" + segments.size();
                    segments.put(segment.localKey, segment);
                }
                return next;
            }
            return null;
        }

        private synchronized String rewrite(String raw, HttpUrl base, PrefetchPlaylist playlist) throws IOException {
            StringBuilder result = new StringBuilder(raw.length());
            int segmentIndex = 0;
            for (String line : raw.split("\r?\n", -1)) {
                String text = line.trim().replaceFirst("^\uFEFF", "");
                if (text.isEmpty()) {
                    result.append(line);
                } else if (!text.startsWith("#")) {
                    if (playlist == null) {
                        result.append(rewriteReference(base, text));
                    } else {
                        PrefetchPlaylist.Segment segment = playlist.segments.get(segmentIndex++);
                        result.append(localPrefix(segment.localKey)).append(resourceFileName(segment.url));
                    }
                } else {
                    Matcher matcher = URI_ATTRIBUTE.matcher(line);
                    StringBuffer rewritten = new StringBuffer();
                    while (matcher.find()) {
                        matcher.appendReplacement(rewritten, Matcher.quoteReplacement(
                                "URI=\"" + rewriteReference(base, matcher.group(1)) + "\""));
                    }
                    matcher.appendTail(rewritten);
                    result.append(rewritten);
                }
                result.append('\n');
            }
            return result.toString();
        }

        private String rewriteReference(HttpUrl base, String reference) throws IOException {
            HttpUrl target = base.resolve(reference);
            return target == null ? reference : localUrl(target);
        }

        void close() {
            closed = true;
            if (prefetcher != null) prefetcher.close();
            for (Call call : new ArrayList<>(calls)) call.cancel();
        }
    }

    private static boolean hasConditionalHeader(Map<String, String> headers) {
        for (String header : headers.keySet()) {
            for (String name : CONDITIONAL_HEADERS) {
                if (name.equalsIgnoreCase(header)) return true;
            }
        }
        return false;
    }

    private static boolean isForwardable(String name) {
        return !"host".equalsIgnoreCase(name) && !"connection".equalsIgnoreCase(name)
                && !"range".equalsIgnoreCase(name) && !"accept-encoding".equalsIgnoreCase(name);
    }

    private static boolean sameOrigin(HttpUrl first, HttpUrl second) {
        return first.host().equals(second.host()) && first.port() == second.port() && first.scheme().equals(second.scheme());
    }

    private static boolean isDashResponse(okhttp3.Response response, HttpUrl url, HttpUrl effectiveUrl,
                                          String type) throws IOException {
        if (isDash(url) || isDash(effectiveUrl)) return true;
        String mime = type.toLowerCase(Locale.ROOT);
        if (mime.contains("dash+xml")) return true;
        if (!mime.contains("xml")) return false;
        String prefix = response.peekBody(2048).string();
        return prefix.matches("(?s).*<(?:[a-zA-Z0-9_.-]+:)?MPD(?:\\s|>).*?");
    }

    private static boolean isPlaylist(String type, HttpUrl url) {
        return type.toLowerCase(Locale.ROOT).contains("mpegurl")
                || url.encodedPath().toLowerCase(Locale.ROOT).endsWith(".m3u8");
    }

    private static String readManifest(InputStream stream) throws IOException {
        try (InputStream in = stream; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            for (int count; (count = in.read(buffer)) != -1; ) {
                if (out.size() + count > MAX_MANIFEST_BYTES) throw new IOException("Playback manifest too large");
                out.write(buffer, 0, count);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static Response.IStatus status(int code, String message) {
        return new Response.IStatus() {
            @Override public int getRequestStatus() { return code; }
            @Override public String getDescription() { return code + " " + message; }
        };
    }

    private static void copyHeaders(okhttp3.Response upstream, Response downstream) {
        copyHeaders(upstream.headers(), downstream);
    }

    private static void copyHeaders(Headers upstream, Response downstream) {
        for (String name : new String[]{"Accept-Ranges", "Content-Range", "Cache-Control", "ETag", "Last-Modified",
                "Date", "Content-Encoding", "Retry-After"}) {
            String value = upstream.get(name);
            if (value != null) downstream.addHeader(name, value);
        }
    }
}
