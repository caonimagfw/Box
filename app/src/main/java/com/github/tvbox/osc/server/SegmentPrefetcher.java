package com.github.tvbox.osc.server;

import com.github.tvbox.osc.BuildConfig;
import com.github.tvbox.osc.util.LOG;
import com.github.tvbox.osc.util.OkGoHelper;
import com.github.tvbox.osc.util.PlaybackLog;

import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import fi.iki.elonen.NanoHTTPD;
import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Concurrent HLS segment prefetcher backed purely by SlabPool (zero disk writes).
 */
public class SegmentPrefetcher {
    private static final int MAX_SINGLE_SEGMENT_BYTES = 24 * 1024 * 1024;
    private static final int IO_BUF_SIZE = 64 * 1024;
    private static final int MAX_ATTEMPTS = 3;
    private static final long[] RETRY_DELAYS_MS = {300, 800};
    private static final long SEGMENT_IDLE_TIMEOUT_SECONDS = 5;

    private final String sid;
    private final int threads;
    private final SlabPool slabPool;
    private final Map<String, String> headers;
    private final List<String> segmentUrls;
    private final ExecutorService executor;
    private final OkHttpClient client;

    private final ConcurrentHashMap<Integer, SlabPool.SlabBuffer> cachedSegments = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Integer, Future<SlabPool.SlabBuffer>> inflight = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Integer, Call> activeCalls = new ConcurrentHashMap<>();
    private volatile int lastRequestedIndex = -1;
    private volatile boolean closed = false;
    private final AtomicLong cacheHits = new AtomicLong(0);
    private final AtomicLong waitCount = new AtomicLong(0);
    private final AtomicLong totalWaitMs = new AtomicLong(0);
    private final AtomicLong maxWaitMs = new AtomicLong(0);
    private final AtomicLong passthroughCount = new AtomicLong(0);

    public SegmentPrefetcher(String sid, int threads, SlabPool slabPool,
                             Map<String, String> headers, List<String> segmentUrls) {
        this(sid, threads, slabPool, headers, segmentUrls, null);
    }

    SegmentPrefetcher(String sid, int threads, SlabPool slabPool,
                      Map<String, String> headers, List<String> segmentUrls, OkHttpClient client) {
        this.sid = sid;
        this.threads = Math.min(8, Math.max(1, threads));
        this.slabPool = slabPool;
        this.headers = headers != null ? headers : Collections.emptyMap();
        this.segmentUrls = segmentUrls;
        OkHttpClient base = client != null ? client : OkGoHelper.getDefaultClient();
        this.client = client != null ? client
                : (base != null ? base.newBuilder().readTimeout(SEGMENT_IDLE_TIMEOUT_SECONDS, TimeUnit.SECONDS).build() : null);
        this.executor = Executors.newFixedThreadPool(this.threads, task -> {
            Thread thread = new Thread(task, "buffer-hls-prefetch-" + sid);
            thread.setDaemon(true);
            return thread;
        });
    }

    private OkHttpClient client() {
        if (client != null) return client;
        OkHttpClient base = OkGoHelper.getDefaultClient();
        return base != null ? base : new OkHttpClient();
    }

    public NanoHTTPD.Response serveSegment(int index) {
        if (closed || index < 0 || index >= segmentUrls.size()) {
            return NanoHTTPD.newFixedLengthResponse(
                    NanoHTTPD.Response.Status.NOT_FOUND, NanoHTTPD.MIME_PLAINTEXT, "Segment not found");
        }

        int prev = lastRequestedIndex;
        lastRequestedIndex = index;

        // Detect seek outside prefetch window: cancel stale inflight tasks & reclaim old slabs.
        if (prev >= 0 && (index < prev || index > prev + threads + 2)) {
            cancelOutsideWindow(index, index + threads);
        }
        evictBefore(index - 1);

        SlabPool.SlabBuffer cached = cachedSegments.get(index);
        if (cached != null) {
            NanoHTTPD.Response response = buildSlabResponse(cached);
            if (response != null) {
                cacheHits.incrementAndGet();
                scheduleUpcoming(index);
                return response;
            }
            cachedSegments.remove(index, cached);
        }

        Future<SlabPool.SlabBuffer> inflightTask = inflight.remove(index);
        if (inflightTask != null) {
            Call active = activeCalls.remove(index);
            if (active != null) active.cancel();
            inflightTask.cancel(true);
            if (PlaybackLog.isEnabled()) {
                PlaybackLog.info("tMs=" + System.nanoTime() + " event=hls_legacy_promote index=" + index);
            }
        }

        // Fetch the requested segment on the request thread instead of waiting up to 20 seconds for
        // a background prefetch that may be stuck behind other segments.
        long urgentStart = System.currentTimeMillis();
        SlabPool.SlabBuffer fetched = fetchIntoSlabs(index, true);
        recordWait(System.currentTimeMillis() - urgentStart);
        if (fetched != null && !fetched.isReleased()) {
            SlabPool.SlabBuffer old = cachedSegments.put(index, fetched);
            if (old != null && old != fetched) {
                old.release();
            }
            NanoHTTPD.Response buffered = buildSlabResponse(fetched);
            if (buffered != null) {
                scheduleUpcoming(index);
                return buffered;
            }
        }

        passthroughCount.incrementAndGet();
        scheduleUpcoming(index);
        return passthroughStream(index);
    }

    private void scheduleUpcoming(int index) {
        int prefetchEnd = Math.min(segmentUrls.size() - 1, index + threads);
        for (int next = index + 1; next <= prefetchEnd; next++) {
            schedulePrefetch(next);
        }
    }

    private NanoHTTPD.Response buildSlabResponse(SlabPool.SlabBuffer buf) {
        InputStream stream = buf == null ? null : buf.tryOpenStream();
        if (stream == null) return null;
        NanoHTTPD.Response resp = NanoHTTPD.newFixedLengthResponse(
                NanoHTTPD.Response.Status.OK, "video/MP2T", stream, buf.size());
        resp.addHeader("Accept-Ranges", "none");
        return resp;
    }

    private void schedulePrefetch(final int index) {
        if (closed || cachedSegments.containsKey(index) || inflight.containsKey(index)) {
            return;
        }
        Future<SlabPool.SlabBuffer> task = executor.submit(new Callable<SlabPool.SlabBuffer>() {
            @Override
            public SlabPool.SlabBuffer call() {
                try {
                    if (closed || index < lastRequestedIndex - 1) {
                        return null;
                    }
                    SlabPool.SlabBuffer buf = fetchIntoSlabs(index, false);
                    if (buf != null) {
                        if (closed || index < lastRequestedIndex - 1) {
                            buf.release();
                            return null;
                        }
                        SlabPool.SlabBuffer prev = cachedSegments.put(index, buf);
                        if (prev != null && prev != buf) {
                            prev.release();
                        }
                    }
                    return buf;
                } finally {
                    inflight.remove(index);
                }
            }
        });
        inflight.put(index, task);
    }

    private SlabPool.SlabBuffer fetchIntoSlabs(int index, boolean urgent) {
        String url = segmentUrls.get(index);
        int idleRetries = 0;
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            if (closed) return null;
            if (attempt > 0 && !waitBeforeRetry(RETRY_DELAYS_MS[Math.min(attempt - 1, RETRY_DELAYS_MS.length - 1)])) return null;
            Call call = null;
            try (SlabPool.BufferWriter writer = new SlabPool.BufferWriter(slabPool, MAX_SINGLE_SEGMENT_BYTES,
                    () -> acquireSlabForSegment(index, urgent))) {
                Request req = buildRequest(url);
                call = client().newCall(req);
                activeCalls.put(index, call);
                Response resp = call.execute();
                try {
                    if (!resp.isSuccessful() || resp.body() == null) {
                        LOG.e("BufferProxy[" + sid + "] seg=" + index + " HTTP " + resp.code() + " url=" + url);
                        if (attempt + 1 < MAX_ATTEMPTS && isRetryableStatus(resp.code())) continue;
                        return null;
                    }
                    ResponseBody body = resp.body();
                    long contentLength = body.contentLength();
                    if (contentLength > MAX_SINGLE_SEGMENT_BYTES) {
                        return null; // Caller will fallback to direct passthrough stream
                    }
                    InputStream is = body.byteStream();
                    byte[] ioBuf = new byte[IO_BUF_SIZE];
                    for (int read; (read = is.read(ioBuf)) != -1; ) {
                        if (closed || !writer.append(ioBuf, 0, read)) return null;
                    }
                    return writer.finish();
                } finally {
                    resp.close();
                }
            } catch (Throwable t) {
                if (!closed) {
                    LOG.e("BufferProxy[" + sid + "] seg=" + index + " attempt=" + (attempt + 1)
                            + " url=" + url + " err=" + t.getMessage());
                }
                if (t instanceof SocketTimeoutException) {
                    if (idleRetries >= 1) return null;
                    idleRetries++;
                    if (PlaybackLog.isEnabled()) {
                        PlaybackLog.info("tMs=" + System.nanoTime() + " event=hls_legacy_idle_retry index=" + index);
                    }
                }
            } finally {
                if (call != null) {
                    activeCalls.remove(index, call);
                }
            }
        }
        return null;
    }

    private static boolean isRetryableStatus(int code) {
        return code >= 500 || code == 408 || code == 429;
    }

    private boolean waitBeforeRetry(long delayMs) {
        if (closed) return false;
        try {
            Thread.sleep(delayMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        return !closed;
    }

    private byte[] acquireSlabForSegment(int index, boolean urgent) throws InterruptedException {
        if (urgent) {
            byte[] slab = slabPool.tryAcquire(true);
            if (slab != null) return slab;
            evictFarthestPrefetch(index);
            slab = slabPool.tryAcquire(true);
            if (slab != null) return slab;
            return slabPool.acquire(1000, true);
        }
        return slabPool.tryAcquire(false);
    }

    private NanoHTTPD.Response passthroughStream(int index) {
        String url = segmentUrls.get(index);
        try {
            Response resp = client().newCall(buildRequest(url)).execute();
            if (!resp.isSuccessful() || resp.body() == null) {
                int code = resp.code();
                resp.close();
                LOG.e("BufferProxy[" + sid + "] passthrough seg=" + index + " HTTP " + code + " url=" + url);
                return NanoHTTPD.newFixedLengthResponse(
                        NanoHTTPD.Response.Status.INTERNAL_ERROR, NanoHTTPD.MIME_PLAINTEXT, "Upstream HTTP " + code);
            }
            long len = resp.body().contentLength();
            InputStream stream = resp.body().byteStream();
            if (len > 0) {
                return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, "video/MP2T", stream, len);
            }
            return NanoHTTPD.newChunkedResponse(NanoHTTPD.Response.Status.OK, "video/MP2T", stream);
        } catch (IOException e) {
            LOG.e("BufferProxy[" + sid + "] passthrough seg=" + index + " url=" + url + " err=" + e.getMessage());
            return NanoHTTPD.newFixedLengthResponse(
                    NanoHTTPD.Response.Status.SERVICE_UNAVAILABLE, NanoHTTPD.MIME_PLAINTEXT, "Bad Gateway");
        }
    }

    private Request buildRequest(String url) {
        Request.Builder builder = new Request.Builder().url(url);
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                builder.header(entry.getKey(), entry.getValue());
            }
        }
        return builder.build();
    }

    private void evictBefore(int threshold) {
        for (Integer key : new ArrayList<>(cachedSegments.keySet())) {
            if (key < threshold) {
                SlabPool.SlabBuffer removed = cachedSegments.remove(key);
                if (removed != null) {
                    removed.release();
                }
            }
        }
    }

    private void evictFarthestPrefetch(int currentIndex) {
        int farthestKey = -1;
        for (Integer key : cachedSegments.keySet()) {
            if (key > currentIndex && key > farthestKey) {
                farthestKey = key;
            }
        }
        if (farthestKey >= 0) {
            SlabPool.SlabBuffer removed = cachedSegments.remove(farthestKey);
            if (removed != null) {
                removed.release();
            }
        }
    }

    private void cancelOutsideWindow(int windowStart, int windowEnd) {
        for (Integer key : new ArrayList<>(inflight.keySet())) {
            if (key < windowStart || key > windowEnd) {
                Future<SlabPool.SlabBuffer> f = inflight.remove(key);
                if (f != null) f.cancel(true);
                Call c = activeCalls.remove(key);
                if (c != null) c.cancel();
            }
        }
        for (Integer key : new ArrayList<>(cachedSegments.keySet())) {
            if (key < windowStart - 1 || key > windowEnd) {
                SlabPool.SlabBuffer buf = cachedSegments.remove(key);
                if (buf != null) buf.release();
            }
        }
    }

    private void recordWait(long elapsedMs) {
        long safe = Math.max(0L, elapsedMs);
        waitCount.incrementAndGet();
        totalWaitMs.addAndGet(safe);
        long prev;
        while (safe > (prev = maxWaitMs.get())) {
            if (maxWaitMs.compareAndSet(prev, safe)) break;
        }
    }

    public void close() {
        if (closed) return;
        closed = true;
        if (PlaybackLog.isEnabled()) {
            PlaybackLog.info("tMs=" + System.nanoTime() + " event=hls_legacy_close threads=" + threads
                    + " hits=" + cacheHits.get() + " waits=" + waitCount.get()
                    + " waitMaxMs=" + maxWaitMs.get() + " passthrough=" + passthroughCount.get());
        }
        if (BuildConfig.DEBUG) {
            try {
                LOG.i("BufferProxy[" + sid + "] path=HLS_PREFETCH threads=" + threads
                        + " hits=" + cacheHits.get()
                        + " waits=" + waitCount.get()
                        + " waitTotalMs=" + totalWaitMs.get()
                        + " waitMaxMs=" + maxWaitMs.get()
                        + " passthrough=" + passthroughCount.get());
            } catch (Throwable ignored) {
            }
        }
        for (Call c : activeCalls.values()) {
            try {
                c.cancel();
            } catch (Throwable ignored) {
            }
        }
        activeCalls.clear();
        for (Future<?> f : inflight.values()) {
            f.cancel(true);
        }
        inflight.clear();
        executor.shutdownNow();
        for (SlabPool.SlabBuffer buf : cachedSegments.values()) {
            buf.release();
        }
        cachedSegments.clear();
    }
}
