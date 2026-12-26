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
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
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
    private static final long SLAB_WAIT_MS = 30_000;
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
    private volatile boolean probed = false;
    private volatile boolean rangeSupported = false;
    private volatile long totalLength = -1;
    private volatile String contentType = "video/mp4";
    private volatile boolean closed = false;
    private final AtomicLong chunkWaits = new AtomicLong(0);
    private final AtomicLong totalWaitMs = new AtomicLong(0);
    private final AtomicLong maxWaitMs = new AtomicLong(0);
    private final AtomicLong passthroughCount = new AtomicLong(0);

    public RangeStreamer(String sid, String url, Map<String, String> headers, int threads, SlabPool slabPool) {
        this(sid, url, headers, threads, slabPool, null);
    }

    RangeStreamer(String sid, String url, Map<String, String> headers, int threads, SlabPool slabPool,
                  OkHttpClient client) {
        this.sid = sid;
        this.url = url;
        this.headers = headers != null ? headers : Collections.emptyMap();
        this.threads = Math.max(1, threads);
        this.slabPool = slabPool;
        this.client = client;
    }

    private OkHttpClient client() {
        return client != null ? client : OkGoHelper.getDefaultClient();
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

    private synchronized void probeIfNeeded() {
        if (probed || closed) return;
        probed = true;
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
        } catch (Throwable t) {
            LOG.e("BufferProxy[" + sid + "] range probe failed url=" + url + " err=" + t.getMessage());
        } finally {
            if (resp != null) resp.close();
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

    // A socket timeout already spent the full idle read timeout, so retrying only delays recovery.
    private static boolean isRetryableFailure(Throwable error) {
        return !(error instanceof SocketTimeoutException);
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

    /**
     * Sliding-window concurrent Range InputStream: keeps at most N chunks in SlabPool and
     * releases each chunk immediately once consumed.
     */
    private class ConcurrentRangeInputStream extends InputStream {
        private final long rangeEnd;
        private final ExecutorService pool;
        private final LinkedBlockingQueue<Future<SlabPool.SlabBuffer>> queue;
        private long nextSubmitPos;
        private SlabPool.SlabBuffer currentBuf = null;
        private InputStream currentStream = null;
        private volatile boolean streamClosed = false;
        private final Set<Call> activeCalls = Collections.newSetFromMap(new ConcurrentHashMap<Call, Boolean>());

        ConcurrentRangeInputStream(long start, long end) {
            this.rangeEnd = end;
            this.nextSubmitPos = start;
            this.pool = Executors.newFixedThreadPool(threads);
            this.queue = new LinkedBlockingQueue<>();
            fillWindow();
        }

        private void fillWindow() {
            while (!streamClosed && !closed && nextSubmitPos <= rangeEnd && queue.size() < threads) {
                final long chunkStart = nextSubmitPos;
                final long chunkEnd = Math.min(rangeEnd, chunkStart + CHUNK_SIZE - 1L);
                nextSubmitPos = chunkEnd + 1L;
                Future<SlabPool.SlabBuffer> future = pool.submit(new Callable<SlabPool.SlabBuffer>() {
                    @Override
                    public SlabPool.SlabBuffer call() throws Exception {
                        return downloadChunk(chunkStart, chunkEnd);
                    }
                });
                queue.offer(future);
            }
        }

        private SlabPool.SlabBuffer downloadChunk(long start, long end) throws IOException {
            final long expectedLength = end - start + 1L;
            long startedAt = System.nanoTime();
            long deadline = startedAt + TimeUnit.MILLISECONDS.toNanos(CHUNK_BUDGET_MS);
            IOException lastFailure = null;
            for (int attempt = 0; attempt < MAX_CHUNK_ATTEMPTS; attempt++) {
                if (streamClosed || closed) return null;
                if (attempt > 0) {
                    long delayMs = CHUNK_RETRY_DELAYS_MS[attempt - 1];
                    if (deadline - System.nanoTime() <= TimeUnit.MILLISECONDS.toNanos(delayMs)) break;
                    if (!waitBeforeRetry(delayMs)) return null;
                }
                List<byte[]> slabs = new ArrayList<>();
                Response resp = null;
                Call call = null;
                boolean retryable = true;
                try {
                    Request req = buildBaseRequest(url)
                            .header("Range", "bytes=" + start + "-" + end)
                            .build();
                    call = client().newCall(req);
                    activeCalls.add(call);
                    if (streamClosed || closed) return null;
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
                            if (streamClosed || closed) {
                                return null;
                            }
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
                    if (streamClosed || closed) return null;
                    lastFailure = new IOException("Chunk " + start + "-" + end + " interrupted", e);
                    retryable = false;
                } catch (Throwable t) {
                    if (streamClosed || closed) return null;
                    lastFailure = new IOException("Chunk " + start + "-" + end + " failed: " + t.getMessage(), t);
                    retryable = isRetryableFailure(t);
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
            // Pool exhaustion is backpressure from concurrent prefetchers; wait for a release instead of failing the chunk.
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(SLAB_WAIT_MS);
            while (!streamClosed && !closed) {
                byte[] slab = slabPool.tryAcquire();
                if (slab != null) return slab;
                long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
                if (remainingMs <= 0) return null;
                slab = slabPool.acquire(Math.min(1000, remainingMs));
                if (slab != null) return slab;
            }
            return null;
        }

        private boolean waitBeforeRetry(long delayMs) {
            if (streamClosed || closed) return false;
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
            return !streamClosed && !closed;
        }

        private boolean advanceChunk() throws IOException {
            releaseCurrent();
            if (streamClosed || closed) return false;
            fillWindow();
            Future<SlabPool.SlabBuffer> next = queue.poll();
            if (next == null) return false;
            fillWindow();
            long waitStart = System.currentTimeMillis();
            try {
                SlabPool.SlabBuffer buf = next.get();
                recordWait(System.currentTimeMillis() - waitStart);
                if (buf == null || buf.size() <= 0) return false;
                currentBuf = buf;
                currentStream = buf.openStream();
                return true;
            } catch (Throwable t) {
                recordWait(System.currentTimeMillis() - waitStart);
                throw new IOException("Failed reading concurrent chunk", t);
            }
        }

        private void releaseCurrent() {
            if (currentStream != null) {
                try {
                    currentStream.close();
                } catch (IOException ignored) {
                }
                currentStream = null;
            }
            if (currentBuf != null) {
                currentBuf.release();
                currentBuf = null;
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
                    // NanoHTTPD skips closing the body stream when sending fails, so release the pool here.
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
            Future<SlabPool.SlabBuffer> f;
            while ((f = queue.poll()) != null) {
                if (f.isDone() && !f.isCancelled()) {
                    try {
                        SlabPool.SlabBuffer buf = f.get();
                        if (buf != null) buf.release();
                    } catch (Throwable ignored) {
                    }
                } else {
                    f.cancel(true);
                }
            }
            for (Call call : activeCalls) {
                call.cancel();
            }
            pool.shutdownNow();
        }
    }
}
