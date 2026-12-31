package com.github.tvbox.osc.server;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import fi.iki.elonen.NanoHTTPD;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class PlaybackHttpProxyTest {
    private static final byte[] TS = transportStream();
    private static final String MEDIA_TYPE = "application/vnd.apple.mpegurl";
    private static final String TS_TYPE = "video/MP2T";

    @Test public void selectedVariantKeepsBoundariesAndBytesAcrossSeeksAndSessions() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.routes.put("/master.m3u8", request -> manifest("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=10\nlow.m3u8\n"
                    + "#EXT-X-STREAM-INF:BANDWIDTH=20\nhigh.m3u8\n"));
            String raw = "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXT-X-MEDIA-SEQUENCE:41\n"
                    + "#EXT-X-DISCONTINUITY-SEQUENCE:7\n#EXTINF:4,\na.ts\n"
                    + "#EXT-X-DISCONTINUITY\n#EXTINF:5,\nb.ts\n#EXTINF:6,\nc.ts\n#EXT-X-ENDLIST\n";
            fixture.routes.put("/high.m3u8", request -> manifest(raw));
            for (int version = 0; version < 3; version++) {
                int threads = version == 0 ? 0 : 2;
                byte[][] bodies = markedSegments(version);
                CountDownLatch next = new CountDownLatch(1);
                fixture.routes.put("/a.ts", request -> segment(bodies[0]));
                fixture.routes.put("/b.ts", request -> {
                    next.countDown();
                    return segment(bodies[1]);
                });
                fixture.routes.put("/c.ts", request -> segment(bodies[2]));
                String child = fixture.links(fixture.wrap("/master.m3u8", threads, -1)).get(1);
                List<String> links = fixture.checkedPlaylist(child, raw);
                assertArrayEquals(bodies[0], fixture.get(links.get(0)));
                if (threads > 0) assertTrue(next.await(3, TimeUnit.SECONDS));
                else assertEquals(0, fixture.count("/b.ts"));
                assertArrayEquals(bodies[1], fixture.get(links.get(1)));
                int beforeRepeat = fixture.count("/b.ts");
                assertArrayEquals(bodies[1], fixture.get(links.get(1)));
                assertEquals(beforeRepeat + (threads == 0 ? 1 : 0), fixture.count("/b.ts"));
                for (int index : new int[]{2, 0, 2, 1}) {
                    assertArrayEquals(bodies[index], fixture.get(links.get(index)));
                }
            }
            assertEquals(0, fixture.count("/low.m3u8"));
        }
    }

    @Test public void incompatibleTagsStayInPlaceWithoutSpeculativeReads() throws Exception {
        for (String tag : new String[]{"#EXT-X-GAP", "#EXT-X-BYTERANGE:188@0",
                "#EXT-X-MAP:URI=\"init.mp4\"", "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\""}) {
            try (Fixture fixture = new Fixture()) {
                String raw = media("", "first.ts", tag + "\nnext.ts");
                fixture.routes.put("/playlist.m3u8", request -> manifest(raw));
                fixture.routes.put("/first.ts", request -> segment(TS));
                fixture.routes.put("/next.ts", request -> segment(TS));
                String first = fixture.checkedPlaylist(fixture.wrap("/playlist.m3u8", 2, -1), raw).get(0);
                assertArrayEquals(TS, fixture.get(first));
                assertArrayEquals(TS, fixture.get(first));
                assertEquals(tag, 2, fixture.count("/first.ts"));
                assertEquals(tag, 0, fixture.count("/next.ts"));
                assertEquals(tag, 0, fixture.count("/init.mp4"));
                assertEquals(tag, 0, fixture.count("/key.bin"));
            }
        }
    }

    @Test public void followsOnlyRequestedVariantAndPreservesProtocol() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.routes.put("/entry", request -> {
                NanoHTTPD.Response redirect = NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.REDIRECT, "text/plain", "");
                redirect.addHeader("Location", fixture.url("/master/index.m3u8").replace("127.0.0.1", "localhost"));
                return redirect;
            });
            fixture.routes.put("/master/index.m3u8", request -> {
                assertFalse(request.getHeaders().containsKey("x-source-token"));
                return manifest("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=10\nlow.m3u8\n"
                        + "#EXT-X-STREAM-INF:BANDWIDTH=20\nhigh.m3u8\n");
            });
            fixture.routes.put("/master/high.m3u8", request -> manifest(media("", "../segments/one.ts", "../segments/two.ts")));
            fixture.routes.put("/segments/one.ts", request -> {
                assertFalse(request.getHeaders().containsKey("x-source-token"));
                if (request.getMethod() == NanoHTTPD.Method.HEAD) {
                    // NanoHTTPD 2.3.1 does not suppress HEAD bodies, which would corrupt the next response.
                    // https://github.com/NanoHttpd/nanohttpd/blob/nanohttpd-project-2.3.1/core/src/main/java/fi/iki/elonen/NanoHTTPD.java#L1648
                    return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK,
                            TS_TYPE, new ByteArrayInputStream(new byte[0]), TS.length);
                }
                if ("\"segment-v1\"".equals(request.getHeaders().get("if-none-match"))) {
                    return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.NOT_MODIFIED, TS_TYPE, "");
                }
                if (request.getHeaders().containsKey("range")) {
                    assertEquals("\"segment-v1\"", request.getHeaders().get("if-range"));
                    NanoHTTPD.Response part = NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.PARTIAL_CONTENT,
                            TS_TYPE, new ByteArrayInputStream(TS, 0, 3), 3);
                    part.addHeader("Content-Range", "bytes 0-2/" + TS.length);
                    return part;
                }
                return segment(TS);
            });
            fixture.routes.put("/segments/two.ts", request -> segment(TS));
            List<String> variants = fixture.links(fixture.wrap("/entry", 2, -1));
            assertEquals(1, fixture.count("/entry"));
            assertEquals(1, fixture.count("/master/index.m3u8"));
            assertEquals(0, fixture.count("/master/low.m3u8"));
            assertEquals(0, fixture.count("/master/high.m3u8"));
            List<String> segments = fixture.links(variants.get(1));
            assertEquals(1, fixture.count("/master/high.m3u8"));
            assertEquals(0, fixture.count("/segments/two.ts"));
            assertArrayEquals(TS, fixture.get(segments.get(0)));
            fixture.awaitRequests("/segments/two.ts", 1);
            assertEquals(0, fixture.count("/master/low.m3u8"));
            try (Response response = fixture.execute(new Request.Builder().url(segments.get(0)).head())) {
                assertEquals(200, response.code());
                assertEquals(Integer.toString(TS.length), response.header("Content-Length"));
            }
            try (Response response = fixture.execute(new Request.Builder().url(segments.get(0))
                    .header("Range", "bytes=0-2").header("If-Range", "\"segment-v1\""))) {
                assertEquals(206, response.code());
                assertEquals("bytes 0-2/" + TS.length, response.header("Content-Range"));
                assertArrayEquals(new byte[]{0x47, 0, 0}, response.body().bytes());
            }
            assertEquals(3, fixture.count("/segments/one.ts"));
            try (Response response = fixture.execute(new Request.Builder().url(segments.get(0))
                    .header("If-None-Match", "\"segment-v1\""))) {
                assertEquals(304, response.code());
            }
            assertArrayEquals(TS, fixture.get(segments.get(0)));
            assertEquals(4, fixture.count("/segments/one.ts"));
        }
    }

    @Test public void incompatibleManifestsAndOptOutUseOriginalTransport() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.routes.put("/next.ts", request -> segment(TS));
            fixture.routes.put("/first.ts", request -> NanoHTTPD.newFixedLengthResponse(
                    NanoHTTPD.Response.Status.SERVICE_UNAVAILABLE, "text/plain", "unavailable"));
            String complete = media("", "first.ts", "next.ts");
            String[] fallback = {
                    complete.replace("#EXT-X-ENDLIST\n", ""),
                    media("#EXT-X-KEY:METHOD=AES-128,URI=\"key\"\n", "first.ts", "next.ts"),
                    media("#EXT-X-MAP:URI=\"init.mp4\"\n", "first.ts", "next.ts"),
                    media("#EXT-X-BYTERANGE:3@0\n", "first.ts", "next.ts"),
                    media("", "first.ts", "unknown.mp4")
            };
            fixture.routes.put("/off.m3u8", request -> manifest(complete));
            fixture.assertStatus(fixture.links(fixture.wrap("/off.m3u8", 0, -1)).get(0), 503);
            for (int i = 0; i < fallback.length; i++) {
                String path = "/fallback" + i + ".m3u8";
                String raw = fallback[i];
                fixture.routes.put(path, request -> manifest(raw));
                fixture.assertStatus(fixture.links(fixture.wrap(path, 2, -1)).get(0), 503);
            }
            fixture.routes.put("/audio-master.m3u8", request -> manifest("#EXTM3U\n"
                    + "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"audio\",NAME=\"Audio\",URI=\"audio.m3u8\"\n"
                    + "#EXT-X-STREAM-INF:BANDWIDTH=100,AUDIO=\"audio\"\nv.m3u8\n"));
            fixture.routes.put("/v.m3u8", request -> manifest(complete));
            String variant = fixture.links(fixture.wrap("/audio-master.m3u8", 2, -1)).get(0);
            fixture.assertStatus(fixture.links(variant).get(0), 503);
            assertEquals(0, fixture.count("/audio.m3u8"));
            assertEquals(0, fixture.count("/next.ts"));
            assertEquals(fallback.length + 2, fixture.count("/first.ts"));
        }
    }

    @Test public void unknownSegmentPayloadPassesThroughWithoutStartingPrefetch() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.routes.put("/playlist.m3u8", request -> manifest(media("", "first.ts", "next.ts")));
            byte[] otherType = new byte[TS.length];
            fixture.routes.put("/first.ts", request -> segment(otherType));
            fixture.routes.put("/next.ts", request -> segment(TS));
            String first = fixture.links(fixture.wrap("/playlist.m3u8", 2, -1)).get(0);
            assertArrayEquals(otherType, fixture.get(first));
            assertArrayEquals(otherType, fixture.get(first));
            assertEquals(2, fixture.count("/first.ts"));
            assertEquals(0, fixture.count("/next.ts"));
        }
    }

    @Test public void returnsFirstBytesBeforeCompletionAndJoinsSameSegment() throws Exception {
        try (Fixture fixture = new Fixture()) {
            CountDownLatch tail = new CountDownLatch(1);
            fixture.routes.put("/playlist.m3u8", request -> manifest(media("", "first.ts", "next.ts")));
            fixture.routes.put("/first.ts", request -> NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK,
                    TS_TYPE, gated(tail, 188 * 256), TS.length));
            fixture.routes.put("/next.ts", request -> segment(TS));
            String url = fixture.links(fixture.wrap("/playlist.m3u8", 2, -1)).get(0);
            ExecutorService callers = Executors.newCachedThreadPool();
            try (Response first = fixture.execute(new Request.Builder().url(url))) {
                assertEquals(200, first.code());
                InputStream firstStream = first.body().byteStream();
                assertEquals(0x47, firstStream.read());
                assertEquals(1, tail.getCount());
                fixture.awaitRequests("/next.ts", 1);
                Future<byte[]> joined = callers.submit(() -> fixture.get(url));
                tail.countDown();
                byte[] rest = okio.Okio.buffer(okio.Okio.source(firstStream)).readByteArray();
                assertEquals(TS.length - 1, rest.length);
                assertArrayEquals(TS, joined.get(3, TimeUnit.SECONDS));
                assertEquals(1, fixture.count("/first.ts"));
            } finally {
                tail.countDown();
                callers.shutdownNow();
            }
        }
    }

    @Test public void limitsRetriesBeforeHeadersAndDoesNotRetryCommittedShortRead() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.routes.put("/retry.m3u8", request -> manifest(media("", "retry.ts")));
            AtomicInteger attempts = new AtomicInteger();
            fixture.routes.put("/retry.ts", request -> {
                if (attempts.incrementAndGet() == 2) return segment(TS);
                NanoHTTPD.Response unavailable = NanoHTTPD.newFixedLengthResponse(
                        NanoHTTPD.Response.Status.SERVICE_UNAVAILABLE, "text/plain", "unavailable");
                unavailable.addHeader("Retry-After", "0");
                return unavailable;
            });
            assertArrayEquals(TS, fixture.get(fixture.links(fixture.wrap("/retry.m3u8", 2, -1)).get(0)));
            assertEquals(2, fixture.count("/retry.ts"));

            fixture.routes.put("/denied.m3u8", request -> manifest(media("", "denied.ts")));
            fixture.routes.put("/denied.ts", request -> NanoHTTPD.newFixedLengthResponse(
                    NanoHTTPD.Response.Status.FORBIDDEN, "text/plain", "denied"));
            fixture.assertStatus(fixture.links(fixture.wrap("/denied.m3u8", 2, -1)).get(0), 403);
            assertEquals(1, fixture.count("/denied.ts"));

            fixture.routes.put("/short.m3u8", request -> manifest(media("", "short.ts")));
            fixture.routes.put("/short.ts", request -> {
                NanoHTTPD.Response shortBody = NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK,
                        TS_TYPE, new ByteArrayInputStream(TS), TS.length + 188);
                shortBody.closeConnection(true);
                return shortBody;
            });
            String url = fixture.links(fixture.wrap("/short.m3u8", 2, -1)).get(0);
            try (Response response = fixture.execute(new Request.Builder().url(url))) {
                assertEquals(200, response.code());
                try {
                    response.body().bytes();
                    fail("Expected a truncated response");
                } catch (IOException expected) {
                    assertEquals(1, fixture.count("/short.ts"));
                    assertEquals(0, fixture.pool.getInUseCount());
                }
            }
            byte[] complete = java.util.Arrays.copyOf(markedSegments(1)[0], TS.length + 188);
            complete[TS.length] = 0x47;
            fixture.routes.put("/short.ts", request -> segment(complete));
            assertArrayEquals(complete, fixture.get(url));
            assertArrayEquals(complete, fixture.get(url));
            assertEquals(2, fixture.count("/short.ts"));
        }
    }

    @Test public void retriesTransientFailureBeforeUpstreamHeadersWithBackoffBudget() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.routes.put("/playlist.m3u8", request -> manifest(media("", "transient.ts", "always.ts")));
            fixture.routes.put("/transient.ts", request -> segment(TS));
            AtomicInteger transientAttempts = new AtomicInteger();
            AtomicInteger alwaysAttempts = new AtomicInteger();
            fixture.upstreamClient = fixture.upstreamClient.newBuilder().addInterceptor(chain -> {
                String path = chain.request().url().encodedPath();
                if (path.equals("/transient.ts") && transientAttempts.incrementAndGet() == 1) {
                    throw new java.net.SocketException("Test disconnect before headers");
                }
                if (path.equals("/always.ts")) {
                    alwaysAttempts.incrementAndGet();
                    throw new java.net.SocketException("Test repeated disconnect before headers");
                }
                return chain.proceed(chain.request());
            }).build();
            List<String> links = fixture.links(fixture.wrap("/playlist.m3u8", 2, -1));
            fixture.assertStatus(links.get(1), 502);
            assertEquals(4, alwaysAttempts.get());
            assertArrayEquals(TS, fixture.get(links.get(0)));
            assertEquals(2, transientAttempts.get());
            assertEquals(1, fixture.count("/transient.ts"));
        }
    }

    @Test public void foregroundRetriesAfterBackgroundPrefetchFailure() throws Exception {
        try (Fixture fixture = new Fixture()) {
            AtomicInteger nextAttempts = new AtomicInteger();
            fixture.upstreamClient = fixture.upstreamClient.newBuilder().addInterceptor(chain -> {
                if (chain.request().url().encodedPath().equals("/next.ts")
                        && nextAttempts.incrementAndGet() <= 2) {
                    throw new java.net.SocketException("Test repeated disconnect before headers");
                }
                return chain.proceed(chain.request());
            }).build();
            fixture.routes.put("/playlist.m3u8", request -> manifest(media("", "first.ts", "next.ts")));
            fixture.routes.put("/first.ts", request -> segment(TS));
            fixture.routes.put("/next.ts", request -> segment(TS));
            List<String> links = fixture.links(fixture.wrap("/playlist.m3u8", 2, -1));
            assertArrayEquals(TS, fixture.get(links.get(0)));
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (nextAttempts.get() < 1 && System.nanoTime() < until) Thread.sleep(5);
            assertEquals(1, nextAttempts.get());
            assertArrayEquals(TS, fixture.get(links.get(1)));
            assertEquals(3, nextAttempts.get());
            assertEquals(1, fixture.count("/next.ts"));
        }
    }

    @Test public void directRequestsRetryTransientConnectionFailureOnce() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.routes.put("/direct.m3u8", request -> manifest(media("", "first.ts")));
            AtomicInteger attempts = new AtomicInteger();
            fixture.upstreamClient = fixture.upstreamClient.newBuilder().addInterceptor(chain -> {
                if (chain.request().url().encodedPath().equals("/direct.m3u8") && attempts.incrementAndGet() == 1) {
                    throw new java.net.SocketException("Test disconnect before headers");
                }
                return chain.proceed(chain.request());
            }).build();
            List<String> links = fixture.links(fixture.wrap("/direct.m3u8", 0, -1));
            assertEquals(1, links.size());
            assertEquals(2, attempts.get());
        }
    }

    @Test public void seeksCancelSpeculationAndPlaylistChangesRetireOldCache() throws Exception {
        try (Fixture fixture = new Fixture()) {
            AtomicInteger version = new AtomicInteger();
            CountDownLatch release = new CountDownLatch(1);
            fixture.routes.put("/playlist.m3u8", request -> manifest(media("#EXT-X-MEDIA-SEQUENCE:" + version.get() + "\n",
                    "first.ts", "blocked.ts", "third.ts", "seek.ts")));
            fixture.routes.put("/first.ts", request -> segment(TS));
            fixture.routes.put("/blocked.ts", request -> NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK,
                    TS_TYPE, gated(release, 0), TS.length));
            fixture.routes.put("/seek.ts", request -> segment(TS));
            List<HttpUrl> cancelled = Collections.synchronizedList(new ArrayList<>());
            CountDownLatch cancelledBlocked = new CountDownLatch(1);
            fixture.upstreamClient = fixture.upstreamClient.newBuilder().eventListener(new okhttp3.EventListener() {
                @Override public void callFailed(okhttp3.Call call, IOException failure) {
                    if (call.isCanceled()) {
                        cancelled.add(call.request().url());
                        if (call.request().url().encodedPath().equals("/blocked.ts")) cancelledBlocked.countDown();
                    }
                }
            }).build();
            try {
                String playlist = fixture.wrap("/playlist.m3u8", 1, -1);
                List<String> links = fixture.links(playlist);
                assertArrayEquals(TS, fixture.get(links.get(0)));
                fixture.awaitRequests("/blocked.ts", 1);
                assertArrayEquals(TS, fixture.get(links.get(3)));
                assertTrue(cancelledBlocked.await(3, TimeUnit.SECONDS));
                assertEquals(1, cancelled.size());
                assertEquals(0, fixture.count("/third.ts"));
                version.incrementAndGet();
                String nextVersion = fixture.links(playlist).get(3);
                assertNotEquals(links.get(3), nextVersion);
                assertArrayEquals(TS, fixture.get(nextVersion));
                assertEquals(2, fixture.count("/seek.ts"));
                fixture.session.close();
                fixture.assertStatus(nextVersion, 404);
                assertEquals(0, fixture.pool.getInUseCount());
            } finally {
                release.countDown();
            }
        }
    }

    @Test public void foregroundRequestJoinsSlowSpeculationInsteadOfCancellingIt() throws Exception {
        try (Fixture fixture = new Fixture()) {
            CountDownLatch release = new CountDownLatch(1);
            CountDownLatch cancelled = new CountDownLatch(1);
            AtomicInteger upstreamAttempts = new AtomicInteger();
            fixture.upstreamClient = fixture.upstreamClient.newBuilder().eventListener(new okhttp3.EventListener() {
                @Override public void callFailed(okhttp3.Call call, IOException failure) {
                    if (call.isCanceled() && call.request().url().encodedPath().equals("/next.ts")) cancelled.countDown();
                }
            }).build();
            fixture.routes.put("/playlist.m3u8", request -> manifest(media("", "first.ts", "next.ts")));
            fixture.routes.put("/first.ts", request -> segment(TS));
            fixture.routes.put("/next.ts", request -> {
                if (upstreamAttempts.incrementAndGet() == 1) {
                    return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, TS_TYPE, gated(release, 0), TS.length);
                }
                return segment(TS);
            });
            ExecutorService callers = Executors.newSingleThreadExecutor();
            try {
                List<String> links = fixture.links(fixture.wrap("/playlist.m3u8", 1, -1));
                assertArrayEquals(TS, fixture.get(links.get(0)));
                fixture.awaitRequests("/next.ts", 1);
                Future<byte[]> joined = callers.submit(() -> fixture.get(links.get(1)));
                Thread.sleep(200);
                assertEquals(1, fixture.count("/next.ts"));
                assertEquals(1, cancelled.getCount());
                release.countDown();
                assertArrayEquals(TS, joined.get(3, TimeUnit.SECONDS));
                assertEquals(1, fixture.count("/next.ts"));
                assertEquals(1, upstreamAttempts.get());
            } finally {
                release.countDown();
                callers.shutdownNow();
            }
        }
    }

    @Test public void closingSessionWakesRetryBackoffPromptly() throws Exception {
        try (Fixture fixture = new Fixture()) {
            AtomicInteger attempts = new AtomicInteger();
            fixture.upstreamClient = fixture.upstreamClient.newBuilder().addInterceptor(chain -> {
                if (chain.request().url().encodedPath().equals("/slow.ts")) {
                    attempts.incrementAndGet();
                    throw new java.net.SocketException("Test disconnect before headers");
                }
                return chain.proceed(chain.request());
            }).build();
            fixture.routes.put("/slow.m3u8", request -> manifest(media("", "slow.ts")));
            String url = fixture.links(fixture.wrap("/slow.m3u8", 1, -1)).get(0);
            ExecutorService callers = Executors.newSingleThreadExecutor();
            try {
                Future<Integer> status = callers.submit(() -> {
                    try (Response response = fixture.execute(new Request.Builder().url(url))) {
                        return response.code();
                    }
                });
                long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
                while (attempts.get() < 3 && System.nanoTime() < until) Thread.sleep(5);
                assertEquals(3, attempts.get());
                long closedAt = System.nanoTime();
                fixture.session.close();
                int code = status.get(3, TimeUnit.SECONDS);
                long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - closedAt);
                assertTrue("close should wake the retry backoff, took " + elapsedMs + "ms", elapsedMs < 1_000);
                assertEquals(502, code);
            } finally {
                callers.shutdownNow();
            }
        }
    }

    @Test public void expiredRecoveryDoesNotFetchSegmentAndCanBeCleared() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.routes.put("/playlist.m3u8", request -> manifest(media("", "first.ts")));
            fixture.routes.put("/first.ts", request -> segment(TS));
            String local = "http://127.0.0.1:" + fixture.upstream.getListeningPort() + "/buffer/1/video.mp4";
            assertEquals(local, fixture.session.wrap(local, null, 2));
            String first = fixture.links(fixture.wrap("/playlist.m3u8", 2, 0)).get(0);
            fixture.assertStatus(first, 502);
            assertEquals(0, fixture.count("/first.ts"));
            fixture.session.clearHlsRecoveryDeadline();
            assertArrayEquals(TS, fixture.get(first));
        }
    }

    @Test public void smoothingRejectsOnlyUncommittedDamagedPrefetches() throws Exception {
        for (boolean enabled : new boolean[]{false, true}) {
            try (Fixture fixture = new Fixture()) {
                if (enabled) fixture.session.enableSegmentValidation();
                byte[] good = continuousPackets();
                byte[] damaged = good.clone();
                damaged[188 * 3] = 0;
                CountDownLatch started = new CountDownLatch(1);
                AtomicInteger attempts = new AtomicInteger();
                fixture.routes.put("/index.m3u8", request -> manifest(media("", "first.ts", "second.ts")));
                fixture.routes.put("/first.ts", request -> segment(good));
                fixture.routes.put("/second.ts", request -> {
                    int attempt = attempts.incrementAndGet();
                    started.countDown();
                    return segment(attempt == 1 ? damaged : good);
                });
                List<String> links = fixture.links(fixture.wrap("/index.m3u8", 2, -1));
                assertArrayEquals(good, fixture.get(links.get(0)));
                assertTrue(started.await(3, TimeUnit.SECONDS));
                assertArrayEquals(enabled ? good : damaged, fixture.get(links.get(1)));
                assertEquals(enabled ? 2 : 1, attempts.get());
            }
        }
    }

    @Test public void smoothingNeverReplacesBytesAlreadyStreamingToPlayer() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.session.enableSegmentValidation();
            byte[] good = continuousPackets();
            byte[] shortPacket = java.util.Arrays.copyOf(good, good.length - 1);
            fixture.routes.put("/index.m3u8", request -> manifest(media("", "first.ts")));
            fixture.routes.put("/first.ts", request -> segment(shortPacket));
            String link = fixture.links(fixture.wrap("/index.m3u8", 2, -1)).get(0);
            assertArrayEquals(shortPacket, fixture.get(link));
            assertEquals(1, fixture.count("/first.ts"));
            fixture.routes.put("/first.ts", request -> segment(good));
            assertArrayEquals(good, fixture.get(link));
            assertEquals(2, fixture.count("/first.ts"));
            assertEquals(0, fixture.pool.getInUseCount());
        }
    }

    private static byte[] continuousPackets() {
        byte[] bytes = TS.clone();
        for (int offset = 0; offset < bytes.length; offset += 188) {
            bytes[offset + 1] = 1;
            bytes[offset + 3] = (byte) (0x10 | ((offset / 188) & 15));
        }
        return bytes;
    }

    static byte[][] markedSegments(int version) {
        byte[][] bodies = {TS.clone(), TS.clone(), TS.clone()};
        for (int index = 0; index < bodies.length; index++) {
            for (int offset = 0; offset < TS.length; offset += 188) {
                bodies[index][offset + 4] = (byte) ('A' + index);
                bodies[index][offset + 5] = (byte) version;
            }
        }
        return bodies;
    }

    private static byte[] transportStream() {
        byte[] bytes = new byte[188 * 512];
        for (int i = 0; i < bytes.length; i += 188) bytes[i] = 0x47;
        return bytes;
    }

    private static InputStream gated(CountDownLatch latch, int head) {
        return new InputStream() {
            int offset;

            @Override public int read() throws IOException {
                byte[] one = new byte[1];
                return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
            }

            @Override public int read(byte[] bytes, int start, int length) throws IOException {
                if (offset == TS.length) return -1;
                if (offset >= head) {
                    try {
                        if (!latch.await(5, TimeUnit.SECONDS)) throw new IOException("Test did not release segment");
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IOException(e);
                    }
                }
                int end = offset < head ? head : TS.length;
                int size = Math.min(length, end - offset);
                System.arraycopy(TS, offset, bytes, start, size);
                offset += size;
                return size;
            }
        };
    }

    private static String media(String tags, String... segments) {
        StringBuilder raw = new StringBuilder("#EXTM3U\n#EXT-X-TARGETDURATION:4\n").append(tags);
        for (String segment : segments) raw.append("#EXTINF:4,\n").append(segment).append('\n');
        return raw.append("#EXT-X-ENDLIST\n").toString();
    }

    private static NanoHTTPD.Response manifest(String raw) {
        return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, MEDIA_TYPE, raw);
    }

    private static NanoHTTPD.Response segment(byte[] bytes) {
        return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, TS_TYPE,
                new ByteArrayInputStream(bytes), bytes.length);
    }

    private interface Route {
        NanoHTTPD.Response respond(NanoHTTPD.IHTTPSession request);
    }

    private static final class Fixture implements AutoCloseable {
        final Map<String, Route> routes = new ConcurrentHashMap<>();
        final Map<String, AtomicInteger> requests = new ConcurrentHashMap<>();
        final PlaybackHttpProxy proxy = new PlaybackHttpProxy();
        final PlaybackHttpProxy.Session session = new PlaybackHttpProxy.Session();
        final SlabPool pool = new SlabPool(4096, 128);
        final OkHttpClient player = new OkHttpClient.Builder().retryOnConnectionFailure(false)
                .readTimeout(10, TimeUnit.SECONDS).build();
        OkHttpClient upstreamClient = new OkHttpClient.Builder().build();
        final NanoHTTPD upstream = new NanoHTTPD("127.0.0.1", 0) {
            @Override public NanoHTTPD.Response serve(IHTTPSession request) {
                AtomicInteger count = requests.get(request.getUri());
                if (count == null) {
                    AtomicInteger initial = new AtomicInteger();
                    AtomicInteger existing = requests.putIfAbsent(request.getUri(), initial);
                    count = existing == null ? initial : existing;
                }
                count.incrementAndGet();
                Route route = routes.get(request.getUri());
                return route == null ? newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "missing")
                        : route.respond(request);
            }
        };

        Fixture() throws IOException {
            proxy.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true);
            upstream.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true);
        }

        String url(String path) {
            return "http://127.0.0.1:" + upstream.getListeningPort() + path;
        }

        String wrap(String path, int threads, long budget) throws IOException {
            return session.wrap(proxy, HttpUrl.parse(url(path)), Collections.singletonMap("X-Source-Token", "source-only"),
                    upstreamClient, threads, budget, pool, (raw, base) -> {});
        }

        Response execute(Request.Builder request) throws IOException {
            return player.newCall(request.build()).execute();
        }

        byte[] get(String url) throws IOException {
            try (Response response = execute(new Request.Builder().url(url))) {
                assertEquals(200, response.code());
                return response.body().bytes();
            }
        }

        void assertStatus(String url, int status) throws IOException {
            try (Response response = execute(new Request.Builder().url(url))) {
                assertEquals(status, response.code());
            }
        }

        List<String> links(String url) throws IOException {
            return checkedPlaylist(url, null);
        }

        List<String> checkedPlaylist(String url, String expected) throws IOException {
            try (Response response = execute(new Request.Builder().url(url))) {
                assertEquals(200, response.code());
                String rewritten = response.body().string();
                if (expected != null) {
                    String prefix = "http://127.0.0.1:" + proxy.getListeningPort() + "/";
                    assertEquals(expected.trim(), rewritten.replaceAll(java.util.regex.Pattern.quote(prefix)
                            + "[^/\\s]+/[^/\\s]+/", "").trim());
                }
                List<String> links = new ArrayList<>();
                for (String line : rewritten.split("\n")) {
                    if (line.startsWith("http://")) links.add(line);
                }
                return links;
            }
        }

        int count(String path) {
            AtomicInteger count = requests.get(path);
            return count == null ? 0 : count.get();
        }

        void awaitRequests(String path, int expected) throws InterruptedException {
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (count(path) < expected && System.nanoTime() - until < 0) Thread.sleep(5);
            assertEquals(expected, count(path));
        }

        @Override public void close() {
            session.close();
            proxy.stop();
            upstream.stop();
            player.connectionPool().evictAll();
            upstreamClient.connectionPool().evictAll();
        }
    }
}
