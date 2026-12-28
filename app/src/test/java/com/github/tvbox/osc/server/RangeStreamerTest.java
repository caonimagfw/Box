package com.github.tvbox.osc.server;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import fi.iki.elonen.NanoHTTPD;
import okhttp3.OkHttpClient;
import okhttp3.Request;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class RangeStreamerTest {
    private static final byte[] BODY = body(64 * 1024);
    private static final OkHttpClient PLAYER = new OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build();

    @Test
    public void testParseRangeHeader() {
        RangeStreamer.ByteRange r1 = RangeStreamer.parseRangeHeader("bytes=0-99", 1000);
        assertNotNull(r1);
        assertEquals(0, r1.start);
        assertEquals(99, r1.end);
        assertEquals(100, r1.length());

        RangeStreamer.ByteRange r2 = RangeStreamer.parseRangeHeader("bytes=500-", 1000);
        assertNotNull(r2);
        assertEquals(500, r2.start);
        assertEquals(999, r2.end);

        RangeStreamer.ByteRange r3 = RangeStreamer.parseRangeHeader("bytes=-200", 1000);
        assertNotNull(r3);
        assertEquals(800, r3.start);
        assertEquals(999, r3.end);

        RangeStreamer.ByteRange r4 = RangeStreamer.parseRangeHeader("bytes=0-9999", 1000);
        assertNotNull(r4);
        assertEquals(999, r4.end);

        assertNull(RangeStreamer.parseRangeHeader("bytes=1000-1200", 1000));
        assertNull(RangeStreamer.parseRangeHeader("bytes=500-400", 1000));
    }

    @Test
    public void testPlanChunks() {
        List<RangeStreamer.ByteRange> chunks = RangeStreamer.planChunks(0, 250, 100);
        assertEquals(3, chunks.size());
        assertEquals(0, chunks.get(0).start);
        assertEquals(99, chunks.get(0).end);
        assertEquals(100, chunks.get(1).start);
        assertEquals(199, chunks.get(1).end);
        assertEquals(200, chunks.get(2).start);
        assertEquals(250, chunks.get(2).end);
    }

    @Test
    public void testParseTotalLength() {
        assertEquals(123456L, RangeStreamer.parseTotalLengthFromContentRange("bytes 0-0/123456"));
        assertEquals(-1L, RangeStreamer.parseTotalLengthFromContentRange("bytes 0-0/*"));
        assertEquals(-1L, RangeStreamer.parseTotalLengthFromContentRange(null));
    }

    @Test public void slowButSteadyChunkCompletesWithoutTotalTimeout() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.handler = session -> {
                String range = session.getHeaders().get("range");
                if ("bytes=0-0".equals(range)) {
                    return partial(0, 0, BODY.length, new ByteArrayInputStream(BODY, 0, 1));
                }
                fixture.chunkRequests.incrementAndGet();
                return partial(0, BODY.length - 1, BODY.length, trickle(BODY, 4096, 100));
            };
            OkHttpClient upstreamClient = new OkHttpClient.Builder()
                    .connectTimeout(1, TimeUnit.SECONDS)
                    .readTimeout(300, TimeUnit.MILLISECONDS)
                    .retryOnConnectionFailure(false)
                    .build();
            fixture.streamer = new RangeStreamer("s1", fixture.upstreamUrl("/video.mp4"), null, 1,
                    new SlabPool(4096, 128), upstreamClient);
            try (okhttp3.Response response = PLAYER.newCall(new Request.Builder().url(fixture.localUrl())
                    .header("Range", "bytes=0-" + (BODY.length - 1)).build()).execute()) {
                assertEquals(206, response.code());
                assertArrayEquals(BODY, response.body().bytes());
            }
            assertEquals(1, fixture.chunkRequests.get());
        }
    }

    @Test public void idleTimeoutRetriesOnceThenFails() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        try (Fixture fixture = new Fixture()) {
            fixture.handler = session -> {
                String range = session.getHeaders().get("range");
                if ("bytes=0-0".equals(range)) {
                    return partial(0, 0, BODY.length, new ByteArrayInputStream(BODY, 0, 1));
                }
                fixture.chunkRequests.incrementAndGet();
                return partial(0, BODY.length - 1, BODY.length, stalled(release));
            };
            OkHttpClient upstreamClient = new OkHttpClient.Builder()
                    .connectTimeout(1, TimeUnit.SECONDS)
                    .readTimeout(200, TimeUnit.MILLISECONDS)
                    .retryOnConnectionFailure(false)
                    .build();
            fixture.streamer = new RangeStreamer("s1", fixture.upstreamUrl("/video.mp4"), null, 1,
                    new SlabPool(4096, 128), upstreamClient);
            long startedAt = System.nanoTime();
            try (okhttp3.Response response = PLAYER.newCall(new Request.Builder().url(fixture.localUrl())
                    .header("Range", "bytes=0-" + (BODY.length - 1)).build()).execute()) {
                assertEquals(206, response.code());
                try {
                    response.body().bytes();
                    fail("Expected the stalled chunk to fail");
                } catch (IOException expected) {
                }
            } finally {
                release.countDown();
            }
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);
            assertEquals(2, fixture.chunkRequests.get());
            assertTrue("stalled chunk should fail after one retry, took " + elapsedMs + "ms", elapsedMs < 3_000);
        }
    }

    @Test public void idleTimeoutRetriesOnceThenSucceeds() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        try (Fixture fixture = new Fixture()) {
            fixture.handler = session -> {
                String range = session.getHeaders().get("range");
                if ("bytes=0-0".equals(range)) {
                    return partial(0, 0, BODY.length, new ByteArrayInputStream(BODY, 0, 1));
                }
                if (fixture.chunkRequests.incrementAndGet() == 1) {
                    return partial(0, BODY.length - 1, BODY.length, stalled(release));
                }
                return partial(0, BODY.length - 1, BODY.length, new ByteArrayInputStream(BODY));
            };
            OkHttpClient upstreamClient = new OkHttpClient.Builder()
                    .connectTimeout(1, TimeUnit.SECONDS)
                    .readTimeout(200, TimeUnit.MILLISECONDS)
                    .retryOnConnectionFailure(false)
                    .build();
            fixture.streamer = new RangeStreamer("s1", fixture.upstreamUrl("/video.mp4"), null, 1,
                    new SlabPool(4096, 128), upstreamClient);
            try (okhttp3.Response response = PLAYER.newCall(new Request.Builder().url(fixture.localUrl())
                    .header("Range", "bytes=0-" + (BODY.length - 1)).build()).execute()) {
                assertEquals(206, response.code());
                assertArrayEquals(BODY, response.body().bytes());
            } finally {
                release.countDown();
            }
            assertEquals(2, fixture.chunkRequests.get());
        }
    }

    @Test public void rangeRequestsReuseAlignedChunk() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.handler = session -> {
                String range = session.getHeaders().get("range");
                if ("bytes=0-0".equals(range)) {
                    return partial(0, 0, BODY.length, new ByteArrayInputStream(BODY, 0, 1));
                }
                fixture.chunkRequests.incrementAndGet();
                return partial(0, BODY.length - 1, BODY.length, new ByteArrayInputStream(BODY));
            };
            OkHttpClient upstreamClient = new OkHttpClient.Builder()
                    .connectTimeout(1, TimeUnit.SECONDS)
                    .readTimeout(1, TimeUnit.SECONDS)
                    .retryOnConnectionFailure(false)
                    .build();
            fixture.streamer = new RangeStreamer("s1", fixture.upstreamUrl("/video.mp4"), null, 1,
                    new SlabPool(4096, 128), upstreamClient);
            try (okhttp3.Response full = PLAYER.newCall(new Request.Builder().url(fixture.localUrl())
                    .header("Range", "bytes=0-" + (BODY.length - 1)).build()).execute()) {
                assertArrayEquals(BODY, full.body().bytes());
            }
            try (okhttp3.Response slice = PLAYER.newCall(new Request.Builder().url(fixture.localUrl())
                    .header("Range", "bytes=1000-1999").build()).execute()) {
                assertEquals(206, slice.code());
                byte[] expected = new byte[1000];
                System.arraycopy(BODY, 1000, expected, 0, expected.length);
                assertArrayEquals(expected, slice.body().bytes());
            }
            assertEquals(1, fixture.chunkRequests.get());
        }
    }

    @Test public void concurrentRangeRequestsShareOneChunkDownload() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        try (Fixture fixture = new Fixture()) {
            fixture.handler = session -> {
                String range = session.getHeaders().get("range");
                if ("bytes=0-0".equals(range)) {
                    return partial(0, 0, BODY.length, new ByteArrayInputStream(BODY, 0, 1));
                }
                fixture.chunkRequests.incrementAndGet();
                return partial(0, BODY.length - 1, BODY.length, gatedBody(release));
            };
            OkHttpClient upstreamClient = new OkHttpClient.Builder()
                    .connectTimeout(1, TimeUnit.SECONDS)
                    .readTimeout(2, TimeUnit.SECONDS)
                    .retryOnConnectionFailure(false)
                    .build();
            fixture.streamer = new RangeStreamer("s1", fixture.upstreamUrl("/video.mp4"), null, 2,
                    new SlabPool(4096, 128), upstreamClient);
            java.util.concurrent.ExecutorService callers = java.util.concurrent.Executors.newFixedThreadPool(2);
            try {
                java.util.concurrent.Future<byte[]> first = callers.submit(
                        () -> fetch(fixture, "bytes=0-" + (BODY.length - 1)));
                long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
                while (fixture.chunkRequests.get() < 1 && System.nanoTime() < until) Thread.sleep(5);
                java.util.concurrent.Future<byte[]> second = callers.submit(
                        () -> fetch(fixture, "bytes=0-" + (BODY.length - 1)));
                Thread.sleep(100);
                release.countDown();
                assertArrayEquals(BODY, first.get(3, TimeUnit.SECONDS));
                assertArrayEquals(BODY, second.get(3, TimeUnit.SECONDS));
                assertEquals(1, fixture.chunkRequests.get());
            } finally {
                release.countDown();
                callers.shutdownNow();
            }
        }
    }

    @Test public void fastConnectionFailureIsRetriedWithinBudget() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.handler = session -> {
                String range = session.getHeaders().get("range");
                if ("bytes=0-0".equals(range)) {
                    return partial(0, 0, BODY.length, new ByteArrayInputStream(BODY, 0, 1));
                }
                fixture.chunkRequests.incrementAndGet();
                return partial(0, BODY.length - 1, BODY.length, new ByteArrayInputStream(BODY));
            };
            AtomicInteger attempts = new AtomicInteger();
            OkHttpClient upstreamClient = new OkHttpClient.Builder()
                    .connectTimeout(1, TimeUnit.SECONDS)
                    .readTimeout(1, TimeUnit.SECONDS)
                    .retryOnConnectionFailure(false)
                    .addInterceptor(chain -> {
                        String range = chain.request().header("Range");
                        if (range != null && !"bytes=0-0".equals(range) && attempts.getAndIncrement() == 0) {
                            throw new SocketException("Test disconnect before headers");
                        }
                        return chain.proceed(chain.request());
                    })
                    .build();
            fixture.streamer = new RangeStreamer("s1", fixture.upstreamUrl("/video.mp4"), null, 1,
                    new SlabPool(4096, 128), upstreamClient);
            try (okhttp3.Response response = PLAYER.newCall(new Request.Builder().url(fixture.localUrl())
                    .header("Range", "bytes=0-" + (BODY.length - 1)).build()).execute()) {
                assertEquals(206, response.code());
                assertArrayEquals(BODY, response.body().bytes());
            }
            assertEquals(2, attempts.get());
            assertEquals(1, fixture.chunkRequests.get());
        }
    }

    @Test public void passthroughRetriesFastConnectionFailure() throws Exception {
        try (Fixture fixture = new Fixture()) {
            // Upstream ignores Range, so the streamer falls back to a plain passthrough response.
            fixture.handler = session -> NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK,
                    "video/mp4", new ByteArrayInputStream(BODY), BODY.length);
            AtomicInteger attempts = new AtomicInteger();
            OkHttpClient upstreamClient = new OkHttpClient.Builder()
                    .connectTimeout(1, TimeUnit.SECONDS)
                    .readTimeout(1, TimeUnit.SECONDS)
                    .retryOnConnectionFailure(false)
                    .addInterceptor(chain -> {
                        String range = chain.request().header("Range");
                        if (range != null && !"bytes=0-0".equals(range) && attempts.getAndIncrement() == 0) {
                            throw new SocketException("Test disconnect before headers");
                        }
                        return chain.proceed(chain.request());
                    })
                    .build();
            fixture.streamer = new RangeStreamer("s1", fixture.upstreamUrl("/video.mp4"), null, 1,
                    new SlabPool(4096, 128), upstreamClient);
            try (okhttp3.Response response = PLAYER.newCall(new Request.Builder().url(fixture.localUrl())
                    .header("Range", "bytes=0-" + (BODY.length - 1)).build()).execute()) {
                assertEquals(200, response.code());
                assertArrayEquals(BODY, response.body().bytes());
            }
            assertEquals(2, attempts.get());
        }
    }

    private static byte[] body(int size) {
        byte[] bytes = new byte[size];
        for (int i = 0; i < size; i++) bytes[i] = (byte) (i * 31);
        return bytes;
    }

    private static NanoHTTPD.Response partial(long start, long end, long total, InputStream stream) {
        NanoHTTPD.Response response = NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.PARTIAL_CONTENT,
                "video/mp4", stream, end - start + 1);
        response.addHeader("Content-Range", "bytes " + start + "-" + end + "/" + total);
        return response;
    }

    private static InputStream trickle(byte[] data, int piece, long gapMs) {
        return new InputStream() {
            private int pos;

            @Override public int read() {
                byte[] one = new byte[1];
                return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
            }

            @Override public int read(byte[] bytes, int offset, int length) {
                if (length == 0) return 0;
                if (pos >= data.length) return -1;
                if (pos > 0) {
                    try {
                        Thread.sleep(gapMs);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                int count = Math.min(Math.min(piece, length), data.length - pos);
                System.arraycopy(data, pos, bytes, offset, count);
                pos += count;
                return count;
            }
        };
    }

    @Test public void closeReleasesInFlightChunkAndStream() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        try (Fixture fixture = new Fixture()) {
            fixture.handler = session -> {
                String range = session.getHeaders().get("range");
                if ("bytes=0-0".equals(range)) {
                    return partial(0, 0, BODY.length, new ByteArrayInputStream(BODY, 0, 1));
                }
                fixture.chunkRequests.incrementAndGet();
                return partial(0, BODY.length - 1, BODY.length, gatedBody(release));
            };
            OkHttpClient upstreamClient = new OkHttpClient.Builder()
                    .connectTimeout(1, TimeUnit.SECONDS)
                    .readTimeout(2, TimeUnit.SECONDS)
                    .retryOnConnectionFailure(false)
                    .build();
            SlabPool pool = new SlabPool(4096, 128);
            fixture.streamer = new RangeStreamer("s1", fixture.upstreamUrl("/video.mp4"), null, 1, pool, upstreamClient);
            java.util.concurrent.ExecutorService callers = java.util.concurrent.Executors.newSingleThreadExecutor();
            try {
                java.util.concurrent.Future<?> request = callers.submit(() -> {
                    try {
                        fetch(fixture, "bytes=0-" + (BODY.length - 1));
                    } catch (IOException ignored) {
                    }
                });
                long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
                while (fixture.chunkRequests.get() < 1 && System.nanoTime() < until) Thread.sleep(5);
                fixture.streamer.close();
                release.countDown();
                request.get(3, TimeUnit.SECONDS);
                until = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
                while (pool.getInUseCount() > 0 && System.nanoTime() < until) Thread.sleep(10);
                assertEquals(0, pool.getInUseCount());
            } finally {
                release.countDown();
                callers.shutdownNow();
            }
        }
    }

    private static byte[] fetch(Fixture fixture, String range) throws IOException {
        try (okhttp3.Response response = PLAYER.newCall(new Request.Builder().url(fixture.localUrl())
                .header("Range", range).build()).execute()) {
            return response.body().bytes();
        }
    }

    private static InputStream gatedBody(CountDownLatch release) {
        return new InputStream() {
            private int pos;

            @Override public int read() throws IOException {
                byte[] one = new byte[1];
                return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
            }

            @Override public int read(byte[] bytes, int offset, int length) throws IOException {
                if (length == 0) return 0;
                if (pos >= BODY.length) return -1;
                if (pos == 0) {
                    try {
                        if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("Test did not release chunk");
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IOException(e);
                    }
                }
                int count = Math.min(length, BODY.length - pos);
                System.arraycopy(BODY, pos, bytes, offset, count);
                pos += count;
                return count;
            }
        };
    }

    private static InputStream stalled(CountDownLatch release) {
        return new InputStream() {
            @Override public int read() {
                byte[] one = new byte[1];
                return read(one, 0, 1);
            }

            @Override public int read(byte[] bytes, int offset, int length) {
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return -1;
            }
        };
    }

    private static final class Fixture implements AutoCloseable {
        interface Handler {
            NanoHTTPD.Response handle(NanoHTTPD.IHTTPSession session);
        }

        final AtomicInteger chunkRequests = new AtomicInteger();
        final NanoHTTPD upstream;
        final NanoHTTPD local;
        volatile Handler handler;
        volatile RangeStreamer streamer;

        Fixture() throws IOException {
            upstream = new NanoHTTPD("127.0.0.1", 0) {
                @Override public NanoHTTPD.Response serve(IHTTPSession session) {
                    return handler.handle(session);
                }
            };
            upstream.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true);
            local = new NanoHTTPD("127.0.0.1", 0) {
                @Override public NanoHTTPD.Response serve(IHTTPSession session) {
                    return streamer.serve(session);
                }
            };
            local.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true);
        }

        String upstreamUrl(String path) {
            return "http://127.0.0.1:" + upstream.getListeningPort() + path;
        }

        String localUrl() {
            return "http://127.0.0.1:" + local.getListeningPort() + "/video.mp4";
        }

        @Override public void close() {
            local.stop();
            upstream.stop();
        }
    }
}
