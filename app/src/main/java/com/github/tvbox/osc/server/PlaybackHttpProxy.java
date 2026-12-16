package com.github.tvbox.osc.server;

import com.github.tvbox.osc.util.AdSkipCoordinator;
import com.github.tvbox.osc.util.OkGoHelper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import fi.iki.elonen.NanoHTTPD;
import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.ResponseBody;

/** Routes native HTTP playback through the app's address-family policy. */
public final class PlaybackHttpProxy extends NanoHTTPD {
    private static final Pattern URI_ATTRIBUTE = Pattern.compile("(?<![A-Z0-9-])URI=\"([^\"]+)\"");
    private static final int MAX_MANIFEST_BYTES = 4 * 1024 * 1024;
    private static final int MAX_RESOURCES = 32768;
    private static PlaybackHttpProxy server;
    private final Map<String, Source> sources = new ConcurrentHashMap<>();

    private PlaybackHttpProxy() {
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

        public String wrap(String path, Map<String, String> headers) throws IOException {
            close();
            if (path == null || path.isEmpty()) return path;
            HttpUrl url = HttpUrl.parse(path);
            if (url == null || (isLocal(url) && !isPurifiedPlaylist(url) && !isLocalDash(url))) return path;
            PlaybackHttpProxy proxy = server();
            String id = UUID.randomUUID().toString();
            source = new Source(proxy, id, url, headers, OkGoHelper.getDefaultClient());
            proxy.sources.put(id, source);
            return source.localUrl(url);
        }

        public void close() {
            if (source == null) return;
            source.proxy.sources.remove(source.id, source);
            source.close();
            source = null;
        }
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
        List<HttpUrl> urls = null;
        if (source != null) {
            try {
                urls = source.resolveResource(path[2], path[3]);
            } catch (IOException ignored) {
                // Only registered resources and valid template substitutions may be fetched.
            }
        }
        if (urls == null) {
            return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Playback resource not found");
        }
        return source.serve(urls, request);
    }

    private static final class Source {
        final PlaybackHttpProxy proxy;
        final String id;
        final HttpUrl origin;
        final Map<String, String> headers;
        final OkHttpClient client;
        final Map<String, List<HttpUrl>> resources = new ConcurrentHashMap<>();
        final Map<List<HttpUrl>, String> resourceIds = new HashMap<>();
        final Map<String, DashManifestRewriter.Template> templates = new ConcurrentHashMap<>();
        final Map<List<String>, String> templateIds = new HashMap<>();
        final Set<Call> calls = Collections.newSetFromMap(new ConcurrentHashMap<Call, Boolean>());
        volatile boolean closed;

        Source(PlaybackHttpProxy proxy, String id, HttpUrl origin, Map<String, String> headers, OkHttpClient client) {
            this.proxy = proxy;
            this.id = id;
            this.origin = origin;
            this.headers = headers == null ? Collections.emptyMap() : new HashMap<>(headers);
            this.client = client.newBuilder().addNetworkInterceptor(chain -> {
                Request request = chain.request();
                if (sameOrigin(origin, request.url())) return chain.proceed(request);
                Request.Builder sanitized = request.newBuilder();
                for (String name : this.headers.keySet()) {
                    if (name != null && isForwardable(name)) sanitized.removeHeader(name);
                }
                return chain.proceed(sanitized.build());
            }).build();
        }

        String localUrl(HttpUrl url) throws IOException {
            return localUrls(Collections.singletonList(url));
        }

        private synchronized String localUrls(List<HttpUrl> urls) throws IOException {
            String key = resourceIds.get(urls);
            if (key == null) {
                if (resourceIds.size() + templates.size() >= MAX_RESOURCES) throw new IOException("Too many playback resources");
                key = Integer.toString(resourceIds.size());
                List<HttpUrl> registered = Collections.unmodifiableList(new ArrayList<>(urls));
                resourceIds.put(registered, key);
                resources.put(key, registered);
            }
            return localPrefix(key) + resourceFileName(urls.get(0));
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
                if (resourceIds.size() + templates.size() >= MAX_RESOURCES) throw new IOException("Too many playback resources");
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

        private Response serveCandidate(HttpUrl url, IHTTPSession request, boolean hasBackup) {
            okhttp3.Response upstream = null;
            Call call = null;
            try {
                Request.Builder out = new Request.Builder().url(url).method(request.getMethod().name(), null);
                if (sameOrigin(origin, url)) {
                    for (Map.Entry<String, String> entry : headers.entrySet()) {
                        String name = entry.getKey();
                        if (name != null && entry.getValue() != null && isForwardable(name)) {
                            out.header(name, entry.getValue());
                        }
                    }
                }
                String range = request.getHeaders().get("range");
                if (range != null) out.header("Range", range);
                call = client.newCall(out.build());
                calls.add(call);
                if (closed) {
                    call.cancel();
                    throw new IOException("Playback session expired");
                }
                try {
                    upstream = call.execute();
                } catch (IOException e) {
                    if (hasBackup && !closed && !call.isCanceled() && !(e instanceof javax.net.ssl.SSLException)) return null;
                    throw e;
                }
                int code = upstream.code();
                if (hasBackup && (code == 404 || code == 408 || code == 410 || code == 429 || code >= 500)) return null;
                ResponseBody body = upstream.body();
                String type = upstream.header("Content-Type", "application/octet-stream");
                HttpUrl effectiveUrl = upstream.request().url();
                if (upstream.isSuccessful() && request.getMethod() == Method.GET && body != null
                        && isDashResponse(upstream, url, effectiveUrl, type)) {
                    try {
                        String manifest = rewriteDash(readManifest(body), effectiveUrl);
                        Response response = newFixedLengthResponse(Response.Status.OK, "application/dash+xml", manifest);
                        response.addHeader("Cache-Control", "no-store");
                        return response;
                    } catch (IOException e) {
                        return newFixedLengthResponse(status(502, "Bad Gateway"), MIME_PLAINTEXT,
                                "DASH manifest could not be proxied: " + e.getMessage());
                    }
                }
                if (upstream.isSuccessful() && request.getMethod() == Method.GET && body != null && (isPlaylist(type, effectiveUrl) || isPurifiedPlaylist(effectiveUrl))) {
                    String raw = readManifest(body);
                    if (!raw.replaceFirst("^\uFEFF", "").trim().startsWith("#EXTM3U")) throw new IOException("Invalid HLS playlist");
                    if (origin.equals(url)) AdSkipCoordinator.onPlaylist(raw, effectiveUrl.toString());
                    return newFixedLengthResponse(Response.Status.OK, "application/vnd.apple.mpegurl", rewrite(raw, effectiveUrl));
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

        private String rewrite(String raw, HttpUrl base) throws IOException {
            StringBuilder result = new StringBuilder(raw.length());
            for (String line : raw.split("\r?\n", -1)) {
                String text = line.trim().replaceFirst("^\uFEFF", "");
                if (text.isEmpty()) {
                    result.append(line);
                } else if (!text.startsWith("#")) {
                    result.append(rewriteReference(base, text));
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
            for (Call call : new ArrayList<>(calls)) call.cancel();
        }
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

    private static String readManifest(ResponseBody body) throws IOException {
        try (InputStream in = body.byteStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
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
        for (String name : new String[]{"Accept-Ranges", "Content-Range", "Cache-Control", "ETag", "Last-Modified", "Date"}) {
            String value = upstream.header(name);
            if (value != null) downstream.addHeader(name, value);
        }
    }
}
