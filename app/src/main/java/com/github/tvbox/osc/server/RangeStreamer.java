package com.github.tvbox.osc.server;

import com.github.tvbox.osc.BuildConfig;
import com.github.tvbox.osc.util.LOG;
import com.github.tvbox.osc.util.OkGoHelper;
import com.github.tvbox.osc.util.PlaybackLog;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import fi.iki.elonen.NanoHTTPD;
import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Concurrent HTTP Range streamer for direct video files (mp4/mkv/etc.) backed by SlabPool.
 */
public class RangeStreamer {
    public static final int CHUNK_SIZE = 1024 * 1024; // 1 MB per concurrent Range chunk
    private static final int IO_BUF_SIZE = 64 * 1024;
    private static final int MAX_CHUNK_ATTEMPTS = 3;
    private static final long[] CHUNK_RETRY_DELAYS_MS = {300, 800};
    private static final long CHUNK_BUDGET_MS = 15_000;
    private static final long SLAB_WAIT_MS = 1_000;
    private static final long CHUNK_IDLE_TIMEOUT_SECONDS = 5;
    private static final int MAX_CACHED_CHUNKS = 4;
    private static final int PASSTHROUGH_RETRIES = 1;
    private static final long PASSTHROUGH_RETRY_DELAY_MS = 300;
    private static final Pattern RANGE_REQ_PATTERN = Pattern.compile("bytes=(\\d*)-(\\d*)");
    private static final Pattern CONTENT_RANGE_PATTERN = Pattern.compile("bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)");

    public static class ByteRange {
        public final long start;
        public final long end;

        public ByteRange(long start, long end) {
            this.start = start;
            this.end = end;
        }

        public long length() {
            return end - start + 1;
        }
    }

    /**
     * Parses HTTP Range header against totalLength. Returns null if invalid/unsatisfiable.
     */
    public static ByteRange parseRangeHeader(String rangeHeader, long totalLength) {
        if (totalLength <= 0) return null;
        if (rangeHeader == null || rangeHeader.trim().isEmpty()) {
            return new ByteRange(0, totalLength - 1);
        }
        Matcher m = RANGE_REQ_PATTERN.matcher(rangeHeader.trim());
        if (!m.find()) {
            return new ByteRange(0, totalLength - 1);
        }
        String startStr = m.group(1);
        String endStr = m.group(2);
        try {
            long start;
            long end;
            if (startStr.isEmpty() && !endStr.isEmpty()) {
                long suffix = Long.parseLong(endStr);
                if (suffix <= 0) return null;
                start = Math.max(0, totalLength - suffix);
                end = totalLength - 1;
            } else {
                start = startStr.isEmpty() ? 0 : Long.parseLong(startStr);
                end = endStr.isEmpty() ? totalLength - 1 : Long.parseLong(endStr);
            }
            if (start < 0 || start >= totalLength) return null;
            if (end >= totalLength) end = totalLength - 1;
            if (end < start) return null;
            return new ByteRange(start, end);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Plans fixed-size chunk ranges covering [start, end] inclusive.
     */
    public static List<ByteRange> planChunks(long start, long end, int chunkSize) {
        List<ByteRange> chunks = new ArrayList<>();
        if (chunkSize <= 0 || start < 0 || end < start) {
            return chunks;
        }
        long pos = start;
        while (pos <= end) {
            long chunkEnd = Math.min(end, pos + chunkSize - 1L);
            chunks.add(new ByteRange(pos, chunkEnd));
            pos = chunkEnd + 1L;
        }
        return chunks;
    }

    public static long parseTotalLengthFromContentRange(String contentRange) {
        if (contentRange == null) return -1;
        Matcher m = CONTENT_RANGE_PATTERN.matcher(contentRange.trim());
        if (m.find() && !"*".equals(m.group(3))) {
            try {
                return Long.parseLong(m.group(3));
            } catch (NumberFormatException ignored) {
            }
        }
        return -1;
    }

    private final String sid;
    private final String url;
    private final Map<String, String> headers;
    private final int threads;
    private final SlabPool slabPool;
    private final OkHttpClient client;
    private final OkHttpClient requestClient;
    private final ExecutorService executor;
    private final Object chunkLock = new Object();
    private final Map<Long, CachedChunk> chunkCache = new LinkedHashMap<>(8, 0.75f, true);
    private final Map<Long, Future<CachedChunk>> inFlight = new HashMap<>();
    private final Set<ConcurrentRangeInputStream> activeStreams =
            Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<ConcurrentRangeInputStream, Boolean>());
    private final Set<Call> activeCalls = Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<Call, Boolean>());
    private volatile boolean probed = false;
    private volatile boolean rangeSupported = false;
    private volatile long totalLength = -1;
    private volatile String contentType = "video/mp4";
    private volatile boolean closed = false;
    private final AtomicLong chunkWaits = new AtomicLong(0);
    private final AtomicLong totalWaitMs = new AtomicLong(0);
    private final AtomicLong maxWaitMs = new AtomicLong(0);
    private final AtomicLong passthroughCount = new AtomicLong(0);
    private final AtomicLong cacheHits = new AtomicLong(0);
    private final AtomicLong idleRetries = new AtomicLong(0);
    private final AtomicLong slabFallbacks = new AtomicLong(0);
    private final AtomicLong foregroundEvictions = new AtomicLong(0);

    public RangeStreamer(String sid, String url, Map<String, String> headers, int threads, SlabPool slabPool) {
        this(sid, url, headers, threads, slabPool, null);
    }

    RangeStreamer(String sid, String url, Map<String, String> headers, int threads, SlabPool slabPool,
                  OkHttpClient client) {
        this.sid = sid;
        this.url = url;
        this.headers = headers != null ? headers : Collections.emptyMap();
        this.threads = Math.min(8, Math.max(1, threads));
        this.slabPool = slabPool;
        this.client = client;
        OkHttpClient base = client != null ? client : OkGoHelper.getDefaultClient();
        this.requestClient = client == null && base != null
                ? base.newBuilder().readTimeout(CHUNK_IDLE_TIMEOUT_SECONDS, TimeUnit.SECONDS).build()
                : null;
        this.executor = Executors.newFixedThreadPool(this.threads, task -> {
            Thread thread = new Thread(task, "range-streamer-" + sid);
            thread.setDaemon(true);
            return thread;
        });
    }

    private OkHttpClient client() {
        OkHttpClient configured = client;
        if (configured != null) return configured;
        OkHttpClient base = OkGoHelper.getDefaultClient();
        return base != null ? base : new OkHttpClient();
    }

    private OkHttpClient chunkClient() {
        if (client != null) return client;
        return requestClient != null ? requestClient : client();
    }

    public NanoHTTPD.Response serve(NanoHTTPD.IHTTPSession session) {
        return serve(session.getHeaders().get("range"));
    }

    NanoHTTPD.Response serve(String rangeHeader) {
        if (closed) {
            return NanoHTTPD.newFixedLengthResponse(
                    NanoHTTPD.Response.Status.INTERNAL_ERROR, NanoHTTPD.MIME_PLAINTEXT, "Session closed");
        }
        probeIfNeeded();
        if (!rangeSupported || totalLength <= 0) {
            passthroughCount.incrementAndGet();
            return passthrough(rangeHeader);
        }

        ByteRange reqRange = parseRangeHeader(rangeHeader, totalLength);
        if (reqRange == null) {
            NanoHTTPD.Response resp = NanoHTTPD.newFixedLengthResponse(
                    NanoHTTPD.Response.Status.RANGE_NOT_SATISFIABLE, NanoHTTPD.MIME_PLAINTEXT, "Range Not Satisfiable");
            resp.addHeader("Content-Range", "bytes */" + totalLength);
            return resp;
        }

        if (!hasForegroundCapacity()) {
            slabFallbacks.incrementAndGet();
            passthroughCount.incrementAndGet();
            return passthrough(rangeHeader);
        }

        boolean isPartial = rangeHeader != null && !rangeHeader.trim().isEmpty();
        InputStream stream = new ConcurrentRangeInputStream(reqRange.start, reqRange.end);
        NanoHTTPD.Response.Status status = isPartial
                ? NanoHTTPD.Response.Status.PARTIAL_CONTENT
                : NanoHTTPD.Response.Status.OK;
        NanoHTTPD.Response resp = NanoHTTPD.newFixedLengthResponse(status, contentType, stream, reqRange.length());
        resp.addHeader("Accept-Ranges", "bytes");
        if (isPartial) {
            resp.addHeader("Content-Range", "bytes " + reqRange.start + "-" + reqRange.end + "/" + totalLength);
        }
        // NanoHTTPD 2.3.1 keeps a keep-alive connection open when the body stream throws, so the player would
        // wait for the missing bytes until its own timeout; closing after the body ends surfaces the error at once.
        resp.closeConnection(true);
        return resp;
    }

    private boolean hasForegroundCapacity() {
        long size = chunkSize();
        long slabsPerChunk = (size + slabPool.getSlabSize() - 1L) / slabPool.getSlabSize();
        long needed = slabsPerChunk * threads;
        return slabPool.getForegroundAvailableCount() >= needed;
    }

    private long chunkSize() {
        return Math.max(1L, Math.min((long) CHUNK_SIZE, totalLength > 0 ? totalLength : CHUNK_SIZE));
    }

    private void probeIfNeeded() {
        if (probed || closed) return;
        synchronized (this) {
            if (probed || closed) return;
            probed = true;
            for (int attempt = 0; attempt < 2; attempt++) {
                Response resp = null;
                try {
                    Request.Builder rb = buildBaseRequest(url).header("Range", "bytes=0-0");
                    resp = client().newCall(rb.build()).execute();
                    String ct = resp.header("Content-Type");
                    if (ct != null && !ct.isEmpty()) {
                        contentType = ct;
                    }
                    if (resp.code() == 206) {
                        long total = parseTotalLengthFromContentRange(resp.header("Content-Range"));
                        if (total > 0) {
                            rangeSupported = true;
                            totalLength = total;
                        }
                    }
                    return;
                } catch (Throwable t) {
                    LOG.e("BufferProxy[" + sid + "] range probe failed url=" + url + " err=" + t.getMessage());
                    if (attempt == 0 && !closed) sleepBeforeRetry(PASSTHROUGH_RETRY_DELAY_MS);
                } finally {
                    if (resp != null) resp.close();
                }
            }
        }
    }

    private NanoHTTPD.Response passthrough(String rangeHeader) {
        for (int attempt = 0; ; attempt++) {
            try {
                Request.Builder rb = buildBaseRequest(url);
                if (rangeHeader != null && !rangeHeader.isEmpty()) {
                    rb.header("Range", rangeHeader);
                }
                Response resp = client().newCall(rb.build()).execute();
                if (!resp.isSuccessful() || resp.body() == null) {
                    int code = resp.code();
                    resp.close();
                    if (attempt < PASSTHROUGH_RETRIES && isRetryableStatus(code)
                            && sleepBeforeRetry(PASSTHROUGH_RETRY_DELAY_MS)) continue;
                    return NanoHTTPD.newFixedLengthResponse(
                            NanoHTTPD.Response.Status.SERVICE_UNAVAILABLE, NanoHTTPD.MIME_PLAINTEXT, "Upstream HTTP " + code);
                }
                String ct = resp.header("Content-Type");
                if (ct == null || ct.isEmpty()) ct = contentType;
                long len = resp.body().contentLength();
                NanoHTTPD.Response.Status st = resp.code() == 206
                        ? NanoHTTPD.Response.Status.PARTIAL_CONTENT
                        : NanoHTTPD.Response.Status.OK;
                NanoHTTPD.Response out = len > 0
                        ? NanoHTTPD.newFixedLengthResponse(st, ct, resp.body().byteStream(), len)
                        : NanoHTTPD.newChunkedResponse(st, ct, resp.body().byteStream());
                String cr = resp.header("Content-Range");
                if (cr != null) out.addHeader("Content-Range", cr);
                String ar = resp.header("Accept-Ranges");
                if (ar != null) out.addHeader("Accept-Ranges", ar);
                // Same as the concurrent path: close so an upstream read failure reaches the player as EOF.
                out.closeConnection(true);
                return out;
            } catch (IOException e) {
                if (attempt < PASSTHROUGH_RETRIES && isRetryableFailure(e)
                        && sleepBeforeRetry(PASSTHROUGH_RETRY_DELAY_MS)) continue;
                LOG.e("BufferProxy[" + sid + "] passthrough failed url=" + url + " err=" + e.getMessage());
                return NanoHTTPD.newFixedLengthResponse(
                        NanoHTTPD.Response.Status.SERVICE_UNAVAILABLE, NanoHTTPD.MIME_PLAINTEXT, "Bad Gateway");
            }
        }
    }

    private boolean sleepBeforeRetry(long delayMs) {
        if (closed) return false;
        try {
            Thread.sleep(delayMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        return !closed;
    }

    private static boolean isRetryableStatus(int code) {
        return code == 408 || code == 429 || code >= 500;
    }

    private static boolean isRetryableFailure(Throwable error) {
        return true;
    }

    private Request.Builder buildBaseRequest(String targetUrl) {
        Request.Builder rb = new Request.Builder().url(targetUrl);
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                String k = entry.getKey();
                if (!"Range".equalsIgnoreCase(k) && !"Host".equalsIgnoreCase(k)) {
                    rb.header(k, entry.getValue());
                }
            }
        }
        return rb;
    }

    private void recordWait(long elapsedMs) {
        long safe = Math.max(0L, elapsedMs);
        chunkWaits.incrementAndGet();
        totalWaitMs.addAndGet(safe);
        long prev;
        while (safe > (prev = maxWaitMs.get())) {
            if (maxWaitMs.compareAndSet(prev, safe)) break;
        }
    }

    public void close() {
        if (closed) return;
        closed = true;
        for (ConcurrentRangeInputStream stream : new ArrayList<>(activeStreams)) {
            stream.close();
        }
        activeStreams.clear();
        synchronized (chunkLock) {
            for (CachedChunk chunk : chunkCache.values()) chunk.data.release();
            chunkCache.clear();
            inFlight.clear();
        }
        for (Call call : new ArrayList<>(activeCalls)) call.cancel();
        executor.shutdownNow();
        if (PlaybackLog.isEnabled()) {
            PlaybackLog.info("tMs=" + System.nanoTime() + " event=range_close sid=" + sid
                    + " path=" + (rangeSupported ? "RANGE_CONCURRENT" : "PASSTHROUGH")
                    + " threads=" + threads + " waits=" + chunkWaits.get() + " waitMaxMs=" + maxWaitMs.get()
                    + " passthrough=" + passthroughCount.get() + " cacheHits=" + cacheHits.get()
                    + " idleRetries=" + idleRetries.get() + " slabFallbacks=" + slabFallbacks.get()
                    + " foregroundEvictions=" + foregroundEvictions.get());
        }
        if (BuildConfig.DEBUG) {
            try {
                String path = rangeSupported ? "RANGE_CONCURRENT" : "PASSTHROUGH";
                LOG.i("BufferProxy[" + sid + "] path=" + path
                        + " threads=" + threads
                        + " waits=" + chunkWaits.get()
                        + " waitTotalMs=" + totalWaitMs.get()
                        + " waitMaxMs=" + maxWaitMs.get()
                        + " passthrough=" + passthroughCount.get());
            } catch (Throwable ignored) {
            }
        }
    }

    private static final class CachedChunk {
        final SlabPool.SlabBuffer data;

        CachedChunk(SlabPool.SlabBuffer data) {
            this.data = data;
        }
    }

    private void requestChunk(long index) {
        if (closed) return;
        long start = index * chunkSize();
        long end = Math.min(totalLength - 1, start + chunkSize() - 1);
        synchronized (chunkLock) {
            if (closed || chunkCache.containsKey(index) || inFlight.containsKey(index)) return;
            try {
                Future<CachedChunk> future = executor.submit(new Callable<CachedChunk>() {
                    @Override public CachedChunk call() throws Exception {
                        return loadChunk(index, start, end);
                    }
                });
                inFlight.put(index, future);
            } catch (RuntimeException ignored) {
                // Session is closing; the caller sees the closed flag.
            }
        }
    }

    private CachedChunk loadChunk(long index, long start, long end) throws IOException {
        try {
            SlabPool.SlabBuffer buf = downloadChunk(start, end);
            if (buf == null) return null;
            CachedChunk chunk = new CachedChunk(buf);
            synchronized (chunkLock) {
                if (closed) {
                    buf.release();
                    return null;
                }
                CachedChunk existing = chunkCache.get(index);
                if (existing != null) {
                    buf.release();
                    return existing;
                }
                chunkCache.put(index, chunk);
                trimChunkCacheLocked();
            }
            return chunk;
        } finally {
            synchronized (chunkLock) {
                inFlight.remove(index);
            }
        }
    }

    private void trimChunkCacheLocked() {
        while (chunkCache.size() > MAX_CACHED_CHUNKS) {
            Iterator<Map.Entry<Long, CachedChunk>> iterator = chunkCache.entrySet().iterator();
            if (!iterator.hasNext()) return;
            Map.Entry<Long, CachedChunk> eldest = iterator.next();
            iterator.remove();
            eldest.getValue().data.release();
        }
    }

    private boolean evictOldestChunk() {
        synchronized (chunkLock) {
            Iterator<Map.Entry<Long, CachedChunk>> iterator = chunkCache.entrySet().iterator();
            if (!iterator.hasNext()) return false;
            Map.Entry<Long, CachedChunk> eldest = iterator.next();
            iterator.remove();
            eldest.getValue().data.release();
            return true;
        }
    }

    private SlabPool.SlabBuffer downloadChunk(long start, long end) throws IOException {
        final long expectedLength = end - start + 1L;
        long startedAt = System.nanoTime();
        long deadline = startedAt + TimeUnit.MILLISECONDS.toNanos(CHUNK_BUDGET_MS);
        IOException lastFailure = null;
        int idleRetryCount = 0;
        for (int attempt = 0; attempt < MAX_CHUNK_ATTEMPTS; attempt++) {
            if (closed) return null;
            if (attempt > 0) {
                long delayMs = CHUNK_RETRY_DELAYS_MS[Math.min(attempt - 1, CHUNK_RETRY_DELAYS_MS.length - 1)];
                if (deadline - System.nanoTime() <= TimeUnit.MILLISECONDS.toNanos(delayMs)) break;
                if (!sleepBeforeRetry(delayMs)) return null;
            }
            List<byte[]> slabs = new ArrayList<>();
            Response resp = null;
            Call call = null;
            boolean retryable = true;
            try {
                Request req = buildBaseRequest(url)
                        .header("Range", "bytes=" + start + "-" + end)
                        .build();
                call = chunkClient().newCall(req);
                activeCalls.add(call);
                if (closed) return null;
                resp = call.execute();
                if (resp.code() != 206 || resp.body() == null) {
                    // A 200 means the upstream ignored Range and would stream the whole file into the pool.
                    lastFailure = new IOException("Unexpected HTTP " + resp.code());
                    retryable = isRetryableStatus(resp.code());
                } else {
                    InputStream is = resp.body().byteStream();
                    byte[] ioBuf = new byte[IO_BUF_SIZE];
                    long total = 0;
                    byte[] curSlab = null;
                    int curOffset = 0;
                    int read;
                    while ((read = is.read(ioBuf)) != -1) {
                        if (closed) return null;
                        total += read;
                        if (total > expectedLength) {
                            throw new IOException("Upstream returned more than requested");
                        }
                        int srcPos = 0;
                        while (srcPos < read) {
                            if (curSlab == null || curOffset >= curSlab.length) {
                                curSlab = acquireSlab();
                                if (curSlab == null) {
                                    throw new IOException("SlabPool exhausted");
                                }
                                slabs.add(curSlab);
                                curOffset = 0;
                            }
                            int copy = Math.min(read - srcPos, curSlab.length - curOffset);
                            System.arraycopy(ioBuf, srcPos, curSlab, curOffset, copy);
                            curOffset += copy;
                            srcPos += copy;
                        }
                    }
                    // The response advertises a fixed length, so a short chunk would corrupt everything after it.
                    if (total != expectedLength) {
                        throw new IOException("Short chunk " + total + "/" + expectedLength);
                    }
                    SlabPool.SlabBuffer buffer = new SlabPool.SlabBuffer(slabPool, slabs, (int) total);
                    slabs = null;
                    return buffer;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                if (closed) return null;
                lastFailure = new IOException("Chunk " + start + "-" + end + " interrupted", e);
                retryable = false;
            } catch (Throwable t) {
                if (closed) return null;
                lastFailure = new IOException("Chunk " + start + "-" + end + " failed: " + t.getMessage(), t);
                retryable = isRetryableFailure(t);
                if (t instanceof SocketTimeoutException) {
                    if (idleRetryCount >= 1) {
                        retryable = false;
                    } else {
                        idleRetryCount++;
                        idleRetries.incrementAndGet();
                        if (PlaybackLog.isEnabled()) {
                            PlaybackLog.info("tMs=" + System.nanoTime() + " event=range_chunk_idle_retry chunk="
                                    + start + "-" + end);
                        }
                    }
                }
            } finally {
                if (slabs != null) slabPool.releaseAll(slabs);
                if (call != null) activeCalls.remove(call);
                if (resp != null) resp.close();
            }
            if (!retryable) break;
        }
        if (PlaybackLog.isEnabled()) {
            PlaybackLog.info("tMs=" + System.nanoTime() + " event=range_chunk_failed chunk=" + start + "-" + end
                    + " elapsedMs=" + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt));
        }
        // Never report a failed chunk as end-of-stream; the player must see an error and retry.
        throw lastFailure != null ? lastFailure : new IOException("Chunk " + start + "-" + end + " failed");
    }

    private byte[] acquireSlab() throws InterruptedException {
        byte[] slab = slabPool.tryAcquire(true);
        if (slab != null) return slab;
        while (!closed && evictOldestChunk()) {
            foregroundEvictions.incrementAndGet();
            slab = slabPool.tryAcquire(true);
            if (slab != null) return slab;
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(SLAB_WAIT_MS);
        while (!closed) {
            long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            if (remainingMs <= 0) return null;
            slab = slabPool.acquire(Math.min(200, remainingMs), true);
            if (slab != null) return slab;
        }
        return null;
    }

    private static void skipFully(InputStream in, long bytes) throws IOException {
        while (bytes > 0) {
            long skipped = in.skip(bytes);
            if (skipped > 0) {
                bytes -= skipped;
                continue;
            }
            if (in.read() == -1) throw new IOException("Unexpected end of cached chunk");
            bytes--;
        }
    }

    private static final class BoundedInputStream extends InputStream {
        private final InputStream in;
        private long remaining;

        BoundedInputStream(InputStream in, long length) {
            this.in = in;
            this.remaining = length;
        }

        @Override public int read() throws IOException {
            if (remaining <= 0) return -1;
            int value = in.read();
            if (value >= 0) remaining--;
            return value;
        }

        @Override public int read(byte[] bytes, int offset, int length) throws IOException {
            if (length == 0) return 0;
            if (remaining <= 0) return -1;
            int read = in.read(bytes, offset, (int) Math.min(length, remaining));
            if (read > 0) remaining -= read;
            return read;
        }

        @Override public void close() throws IOException {
            in.close();
        }
    }

    /**
     * Sliding-window concurrent Range InputStream over session-shared chunks and the shared executor.
     */
    private class ConcurrentRangeInputStream extends InputStream {
        private final long rangeStart;
        private final long rangeEnd;
        private final long chunkSize;
        private final long firstChunk;
        private final long lastChunk;
        private long nextPrefetchIndex;
        private long currentChunkIndex;
        private int windowSize = 1;
        private InputStream currentStream = null;
        private volatile boolean streamClosed = false;

        ConcurrentRangeInputStream(long start, long end) {
            this.rangeStart = start;
            this.rangeEnd = end;
            this.chunkSize = chunkSize();
            this.firstChunk = start / chunkSize;
            this.lastChunk = end / chunkSize;
            this.currentChunkIndex = firstChunk - 1;
            this.nextPrefetchIndex = firstChunk;
            activeStreams.add(this);
            fillWindow();
        }

        private void fillWindow() {
            if (streamClosed || closed) return;
            long end = Math.min(lastChunk, currentChunkIndex + windowSize);
            while (nextPrefetchIndex <= end) {
                requestChunk(nextPrefetchIndex);
                nextPrefetchIndex++;
            }
        }

        private CachedChunk awaitChunk(long index) throws IOException {
            for (;;) {
                if (streamClosed || closed) return null;
                Future<CachedChunk> future;
                synchronized (chunkLock) {
                    CachedChunk cached = chunkCache.get(index);
                    if (cached != null) {
                        cacheHits.incrementAndGet();
                        return cached;
                    }
                    future = inFlight.get(index);
                    if (future == null) {
                        requestChunk(index);
                        future = inFlight.get(index);
                    }
                }
                if (future == null) continue;
                try {
                    future.get();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("Chunk wait interrupted");
                } catch (ExecutionException e) {
                    throw new IOException("Failed reading concurrent chunk", e.getCause());
                }
            }
        }

        private boolean advanceChunk() throws IOException {
            releaseCurrent();
            if (streamClosed || closed) return false;
            fillWindow();
            long index = currentChunkIndex + 1;
            if (index > lastChunk) return false;
            CachedChunk chunk;
            InputStream raw;
            for (;;) {
                chunk = awaitChunk(index);
                if (chunk == null) return false;
                raw = chunk.data.tryOpenStream();
                if (raw != null) break;
                synchronized (chunkLock) {
                    if (chunkCache.get(index) == chunk) chunkCache.remove(index);
                }
                if (streamClosed || closed) return false;
            }
            long chunkStart = index * chunkSize;
            long sliceStart = Math.max(rangeStart, chunkStart);
            long sliceEnd = Math.min(rangeEnd, chunkStart + chunkSize - 1);
            try {
                skipFully(raw, sliceStart - chunkStart);
            } catch (IOException e) {
                try {
                    raw.close();
                } catch (IOException ignored) {
                }
                throw e;
            }
            currentStream = new BoundedInputStream(raw, sliceEnd - sliceStart + 1);
            currentChunkIndex = index;
            if (windowSize < threads) windowSize = threads;
            fillWindow();
            return true;
        }

        private void releaseCurrent() {
            if (currentStream != null) {
                try {
                    currentStream.close();
                } catch (IOException ignored) {
                }
                currentStream = null;
            }
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n == -1 ? -1 : (one[0] & 0xFF);
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) return 0;
            while (!streamClosed && !closed) {
                try {
                    if (currentStream == null && !advanceChunk()) {
                        return -1;
                    }
                    int n = currentStream.read(b, off, len);
                    if (n != -1) {
                        return n;
                    }
                    if (!advanceChunk()) {
                        return -1;
                    }
                } catch (IOException e) {
                    // NanoHTTPD skips closing the body stream when sending fails, so release resources here.
                    close();
                    throw e;
                }
            }
            return -1;
        }

        @Override
        public void close() {
            if (streamClosed) return;
            streamClosed = true;
            releaseCurrent();
            activeStreams.remove(this);
        }
    }
}
