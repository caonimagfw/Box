package com.github.tvbox.osc.server;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLException;

import okhttp3.Call;
import okhttp3.Headers;
import okhttp3.HttpUrl;
import okhttp3.Response;
import okhttp3.ResponseBody;

import com.github.tvbox.osc.util.PlaybackLog;

final class PlaybackSegmentPrefetcher {
    private static final int MAX_PREFETCH_THREADS = 8;
    private static final int MAX_SEGMENT_BYTES = 24 * 1024 * 1024;
    private static final long WAIT_NANOS = TimeUnit.SECONDS.toNanos(120);
    private static final int TARGET_BUFFER_SECONDS = 24;
    private static final long[] RETRY_DELAYS_NANOS = {
            TimeUnit.MILLISECONDS.toNanos(200),
            TimeUnit.MILLISECONDS.toNanos(600),
            TimeUnit.MILLISECONDS.toNanos(1500)
    };

    interface CallFactory {
        Call create(HttpUrl url, boolean foreground);
    }

    static final class Result {
        final int code;
        final String message;
        final Headers headers;
        final long length;
        final InputStream stream;
        final HttpUrl effectiveUrl;

        Result(int code, String message, Headers headers, long length, InputStream stream, HttpUrl effectiveUrl) {
            this.code = code;
            this.message = message;
            this.headers = headers;
            this.length = length;
            this.stream = stream;
            this.effectiveUrl = effectiveUrl;
        }
    }

    private final class Job implements Runnable {
        final PrefetchPlaylist.Segment segment;
        boolean background;
        long deadline;
        boolean terminalFailure;
        boolean running;
        boolean cancelled;
        Call call;

        Job(PrefetchPlaylist.Segment segment, boolean background, long deadline) {
            this.segment = segment;
            this.background = background;
            this.deadline = deadline;
            this.running = !background;
        }

        @Override public void run() {
            synchronized (PlaybackSegmentPrefetcher.this) {
                if (cancelled) return;
                running = true;
            }
            prefetch(this);
        }
    }

    private static final int TS_PACKET_BYTES = 188;
    private static final class TransportStreamCheck {
        private int inspected;

        boolean accept(byte[] bytes, int offset, int count) {
            for (int i = 0; i < count && inspected <= TS_PACKET_BYTES; i++, inspected++) {
                if ((inspected == 0 || inspected == TS_PACKET_BYTES) && bytes[offset + i] != 0x47) return false;
            }
            return true;
        }

        boolean confirmed() {
            return inspected > TS_PACKET_BYTES;
        }
    }

    private static final class Cached {
        final String message;
        final Headers headers;
        final SlabPool.SlabBuffer data;

        Cached(String message, Headers headers, SlabPool.SlabBuffer data) {
            this.message = message;
            this.headers = headers;
            this.data = data;
        }
    }

    private final SlabPool pool;
    private final CallFactory calls;
    private final ThreadPoolExecutor executor;
    private final int threads;
    private boolean validateSegments;
    private final Map<PrefetchPlaylist.Segment, Job> jobs = new HashMap<>();
    private final Map<PrefetchPlaylist.Segment, Cached> cache = new HashMap<>();
    private boolean closed;
    private long recoveryDeadline;
    private PrefetchPlaylist activePlaylist;
    private int currentIndex = -1;
    private long lastConsumption;
    private double averageConsumption;
    private double averageBytesPerSecond;
    private double averageSegmentBytes;
    private long foregroundPreemptions;
    private long idleRetryCount;
    private long busyResponses;

    PlaybackSegmentPrefetcher(SlabPool pool, CallFactory calls, int threads, long recoveryRemainingMillis) {
        this.pool = pool;
        this.calls = calls;
        this.threads = Math.min(MAX_PREFETCH_THREADS, threads);
        this.executor = new ThreadPoolExecutor(this.threads, this.threads, 15, TimeUnit.SECONDS,
                new LinkedBlockingQueue<Runnable>(), task -> {
                    Thread thread = new Thread(task, "playback-hls-prefetch");
                    thread.setDaemon(true);
                    return thread;
                });
        executor.allowCoreThreadTimeOut(true);
        if (recoveryRemainingMillis >= 0) {
            recoveryDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(
                    Math.min(recoveryRemainingMillis, Integer.MAX_VALUE));
        }
    }

    synchronized void enableSegmentValidation() {
        validateSegments = true;
    }

    synchronized void clearRecoveryDeadline() {
        recoveryDeadline = 0;
    }

    Result serve(PrefetchPlaylist.Segment segment) throws IOException {
        long start = System.nanoTime();
        long deadline = requestDeadline(start);
        Job owner;
        synchronized (this) {
            if (closed || deadline - start <= 0) throw new IOException("Playback segment deadline expired");
            if (!segment.playlist.retired) select(segment, start);
            Job joined = null;
            while (true) {
                if (closed) throw new IOException("Playback segment cancelled");
                if (segment.playlist.retired && !jobs.containsKey(segment)) return null;
                Cached hit = cache.get(segment);
                if (hit != null) {
                    InputStream stream = hit.data.tryOpenStream();
                    if (stream != null) {
                        schedule(segment);
                        return new Result(200, hit.message, hit.headers, hit.data.size(), stream, null);
                    }
                }
                Job existing = jobs.get(segment);
                if (existing != null && existing.background && !existing.running) {
                    existing.cancelled = true;
                    executor.remove(existing);
                    jobs.remove(segment);
                    foregroundPreemptions++;
                    if (PlaybackLog.isEnabled()) {
                        PlaybackLog.info("tMs=" + System.nanoTime() + " event=hls_segment_promote_queued index="
                                + segment.index);
                    }
                    existing = null;
                }
                if (existing == null) {
                    if (joined != null && joined.terminalFailure) throw new IOException("Unrecoverable playback segment failure");
                    if (deadline - System.nanoTime() <= 0) throw new IOException("Playback segment deadline expired");
                    owner = new Job(segment, false, deadline);
                    jobs.put(segment, owner);
                    break;
                }
                if (existing.background) {
                    promote(existing, deadline);
                    cancelCompetingBackground(segment);
                    foregroundPreemptions++;
                }
                joined = existing;
                long now = System.nanoTime();
                long wait = existing.deadline - now;
                if (wait <= 0) {
                    busyResponses++;
                    if (PlaybackLog.isEnabled()) {
                        PlaybackLog.info("tMs=" + now + " event=hls_segment_busy index=" + segment.index
                                + " background=" + existing.background);
                    }
                    return busy();
                }
                try {
                    TimeUnit.NANOSECONDS.timedWait(this, wait);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("Playback segment interrupted");
                }
            }
        }
        return openForeground(owner);
    }

    private void promote(Job job, long deadline) {
        job.background = false;
        if (deadline > job.deadline) job.deadline = deadline;
        if (PlaybackLog.isEnabled()) {
            PlaybackLog.info("tMs=" + System.nanoTime() + " event=hls_segment_promote index=" + job.segment.index
                    + " running=" + job.running);
        }
    }

    private void cancelCompetingBackground(PrefetchPlaylist.Segment requested) {
        for (Job job : new ArrayList<>(jobs.values())) {
            if (job.background && job.segment.playlist == requested.playlist
                    && job.segment.index > requested.index) {
                cancel(job);
            }
        }
    }

    private static Result busy() {
        return new Result(503, "Segment busy", new Headers.Builder().build(), 0, null, null);
    }

    private synchronized long requestDeadline(long start) {
        if (recoveryDeadline == 0) return start + WAIT_NANOS;
        return start + Math.min(WAIT_NANOS, recoveryDeadline - start);
    }

    private Result openForeground(Job job) throws IOException {
        boolean transferred = false;
        try {
            Response response = execute(job, !job.background);
            ResponseBody body = response.body();
            if (body == null || response.code() == 204 || response.code() == 304) {
                if (body != null) response.close();
                return new Result(response.code(), response.message(), response.headers(), 0, null, null);
            }
            InputStream stream = new SegmentStream(job, response, newWriter(job, response));
            transferred = true;
            return new Result(response.code(), response.message(), response.headers(), body.contentLength(), stream, response.request().url());
        } finally {
            if (!transferred) finish(job, null, 0);
        }
    }

    private Response execute(Job job, boolean retry) throws IOException {
        int retries = 0;
        int idleRetries = 0;
        for (;;) {
            Call call;
            synchronized (this) {
                long remaining = job.deadline - System.nanoTime();
                if (closed || job.cancelled || remaining <= 0) throw new IOException("Playback segment cancelled or expired");
                call = calls.create(job.segment.url, !job.background);
                // Don't cap the whole call: OkHttp's call timeout also covers body streaming and would abort
                // slow-but-steady segments; the client's idle read timeout fails stalled connections instead.
                job.call = call;
            }
            try {
                Response response = call.execute();
                int code = response.code();
                if (!retry || retries >= RETRY_DELAYS_NANOS.length || (code != 502 && code != 503 && code != 504)
                        || call.isCanceled() || job.deadline - System.nanoTime() <= 0) return response;
                if (response.body() != null) response.close();
            } catch (IOException e) {
                if (PlaybackLog.isEnabled() && e instanceof SocketTimeoutException) {
                    PlaybackLog.info("tMs=" + System.nanoTime() + " event=hls_segment_idle_timeout index="
                            + job.segment.index + " error=" + e);
                }
                if (e instanceof SocketTimeoutException) {
                    if (!retry || idleRetries >= 1 || call.isCanceled() || job.deadline - System.nanoTime() <= 0) {
                        throw e;
                    }
                    idleRetries++;
                    synchronized (this) {
                        idleRetryCount++;
                    }
                    if (PlaybackLog.isEnabled()) {
                        PlaybackLog.info("tMs=" + System.nanoTime() + " event=hls_segment_idle_retry index="
                                + job.segment.index);
                    }
                    waitBeforeRetry(job, TimeUnit.MILLISECONDS.toNanos(100));
                    continue;
                }
                if (!retry || retries >= RETRY_DELAYS_NANOS.length || call.isCanceled() || !isTransient(e)) throw e;
            }
            waitBeforeRetry(job, RETRY_DELAYS_NANOS[retries]);
            retries++;
        }
    }

    private synchronized void waitBeforeRetry(Job job, long delayNanos) throws IOException {
        long wakeAt = System.nanoTime() + delayNanos;
        while (true) {
            if (closed || job.cancelled) throw new IOException("Playback segment cancelled");
            long remaining = job.deadline - System.nanoTime();
            if (remaining <= 0) throw new IOException("Playback segment deadline expired");
            long wait = Math.min(remaining, wakeAt - System.nanoTime());
            if (wait <= 0) return;
            try {
                TimeUnit.NANOSECONDS.timedWait(this, wait);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("Playback segment interrupted");
            }
        }
    }

    private static boolean isTransient(IOException error) {
        if (error instanceof SSLException || error instanceof SocketTimeoutException) return false;
        return error instanceof SocketException || error instanceof EOFException
                || error.getCause() instanceof EOFException;
    }

    private void prefetch(Job job) {
        Cached cached = null;
        long start = System.nanoTime();
        try (Response response = execute(job, false);
             SlabPool.BufferWriter writer = newWriter(job, response)) {
            if (writer == null) return;
            ResponseBody body = response.body();
            InputStream in = body.byteStream();
            byte[] bytes = new byte[32 * 1024];
            long size = 0;
            TransportStreamCheck format = new TransportStreamCheck();
            TsSegmentCheck check = validateSegments ? new TsSegmentCheck() : null;
            for (int read; (read = in.read(bytes)) != -1; ) {
                if (!format.accept(bytes, 0, read)) {
                    job.segment.skipPrefetch = true;
                    return;
                }
                if (check != null && !check.accept(bytes, 0, read)) {
                    bypassCache(job.segment);
                    return;
                }
                if (!writer.append(bytes, 0, read)) return;
                size += read;
            }
            if (check != null && !check.endsOnPacketBoundary()) {
                bypassCache(job.segment);
                return;
            }
            if (format.confirmed() && (body.contentLength() < 0 || body.contentLength() == size)) {
                cached = new Cached(response.message(), response.headers(), writer.finish());
            }
        } catch (IOException error) {
            job.terminalFailure = error instanceof SSLException;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            finish(job, cached, System.nanoTime() - start);
        }
    }

    private static void bypassCache(PrefetchPlaylist.Segment segment) {
        segment.skipPrefetch = true;
        if (PlaybackLog.isEnabled()) {
            PlaybackLog.info("event=system_ts_cache_bypass index=" + segment.index);
        }
    }

    private SlabPool.BufferWriter newWriter(Job job, Response response) {
        ResponseBody body = response.body();
        if (response.code() != 200 || body == null || job.segment.skipPrefetch) return null;
        okhttp3.CacheControl policy = response.cacheControl();
        if (body.contentLength() == 0 || body.contentLength() > MAX_SEGMENT_BYTES
                || response.header("Content-Range") != null || response.header("Content-Encoding") != null
                || response.header("Vary") != null || policy.noStore() || policy.noCache() || policy.maxAgeSeconds() == 0
                || !hasTransportStreamType(response)) {
            job.segment.skipPrefetch = true;
            return null;
        }
        return new SlabPool.BufferWriter(pool, MAX_SEGMENT_BYTES,
                job.background ? () -> pool.tryAcquire(false) : () -> acquireForCurrent(job.segment));
    }

    private synchronized byte[] acquireForCurrent(PrefetchPlaylist.Segment segment) {
        byte[] slab = pool.tryAcquire(true);
        if (slab != null || closed || segment.playlist != activePlaylist || segment.index != currentIndex) return slab;
        PrefetchPlaylist.Segment farthest = null;
        for (PrefetchPlaylist.Segment candidate : cache.keySet()) {
            if (candidate.index > currentIndex && (farthest == null || candidate.index > farthest.index)) farthest = candidate;
        }
        if (farthest != null) {
            cache.remove(farthest).data.release();
            return pool.tryAcquire(true);
        }
        return null;
    }

    private static boolean hasTransportStreamType(Response response) {
        String type = response.header("Content-Type", "").toLowerCase(Locale.ROOT).split(";", 2)[0].trim();
        return type.isEmpty() || type.equals("video/mp2t") || type.equals("application/octet-stream");
    }

    private final class SegmentStream extends InputStream {
        private final Job job;
        private final Response response;
        private final InputStream upstream;
        private final long expected;
        private final long start = System.nanoTime();
        private final TransportStreamCheck format = new TransportStreamCheck();
        private SlabPool.BufferWriter writer;
        private final TsSegmentCheck check;
        private boolean streamConfirmed;
        private boolean compatible;
        private long count;
        private boolean done;

        SegmentStream(Job job, Response response, SlabPool.BufferWriter writer) {
            this.job = job;
            this.response = response;
            this.writer = writer;
            this.check = validateSegments && writer != null ? new TsSegmentCheck() : null;
            this.expected = response.body().contentLength();
            this.upstream = response.body().byteStream();
            this.compatible = response.code() == 200 && hasTransportStreamType(response);
        }

        @Override public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) == -1 ? -1 : one[0] & 0xff;
        }

        @Override public synchronized int read(byte[] bytes, int offset, int length) throws IOException {
            if (length == 0) return 0;
            if (done) return -1;
            try {
                int read = upstream.read(bytes, offset, length);
                if (read < 0 && expected >= 0 && count != expected) throw new EOFException("Incomplete playback segment");
                if (read > 0) {
                    count += read;
                    if (compatible && !streamConfirmed) {
                        compatible = format.accept(bytes, offset, read);
                        if (!compatible) {
                            job.segment.skipPrefetch = true;
                            discardWriter();
                        }
                        streamConfirmed = compatible && format.confirmed();
                        if (streamConfirmed) schedule(job.segment);
                    }
                    // Once bytes have reached the player, only abandon the cache copy, never splice a retry.
                    if (writer != null && check != null && !check.accept(bytes, offset, read)) {
                        bypassCache(job.segment);
                        discardWriter();
                    }
                    if (writer != null && !writer.append(bytes, offset, read)) discardWriter();
                }
                if (read < 0 || count == expected) complete(true);
                return read;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                complete(false);
                throw new InterruptedIOException("Playback segment interrupted");
            } catch (IOException e) {
                complete(false);
                throw e;
            }
        }

        private void discardWriter() {
            if (writer == null) return;
            writer.close();
            writer = null;
        }

        private void complete(boolean consumed) {
            if (done) return;
            done = true;
            if (consumed && writer != null && check != null && !check.endsOnPacketBoundary()) {
                bypassCache(job.segment);
                discardWriter();
            }
            Cached cached = consumed && streamConfirmed && writer != null
                    ? new Cached(response.message(), response.headers(), writer.finish()) : null;
            try {
                discardWriter();
                if (!consumed) job.call.cancel();
                response.close();
            } finally {
                finish(job, cached, System.nanoTime() - start);
            }
        }

        @Override public synchronized void close() {
            complete(false);
        }
    }

    private void select(PrefetchPlaylist.Segment segment, long now) {
        if (segment.playlist != activePlaylist || segment.index != currentIndex) {
            if (segment.playlist == activePlaylist && segment.index == currentIndex + 1 && lastConsumption != 0) {
                double elapsed = (now - lastConsumption) / 1e9;
                if (elapsed > 0.05) averageConsumption = smooth(averageConsumption, elapsed);
            } else {
                averageConsumption = 0;
            }
            activePlaylist = segment.playlist;
            currentIndex = segment.index;
            lastConsumption = now;
            trimWindow();
        }
    }

    private int retentionDepth() {
        PrefetchPlaylist.Segment current = activePlaylist.segments.get(currentIndex);
        double consumption = averageConsumption > 0 ? Math.min(current.seconds, averageConsumption) : current.seconds;
        double estimatedDownload = averageBytesPerSecond > 0 ? averageSegmentBytes / averageBytesPerSecond : 0;
        int target = (int) Math.ceil(TARGET_BUFFER_SECONDS / Math.max(1, current.seconds));
        int needed = estimatedDownload > 0 ? (int) Math.ceil(1 + estimatedDownload / Math.max(0.25, consumption)) : 0;
        int desired = Math.max(2, Math.max(target, needed));
        int spare = pool.getForegroundAvailableCount();
        int expectedSlabs = averageSegmentBytes > 0 ? (int) Math.ceil(averageSegmentBytes / pool.getSlabSize()) : 4;
        return Math.min(threads, Math.min(desired, Math.max(0, spare / Math.max(1, expectedSlabs))));
    }

    private int backgroundLimit() {
        if (threads <= 1 || activePlaylist == null || currentIndex < 0
                || currentIndex >= activePlaylist.segments.size()) return 1;
        if (averageSegmentBytes <= 0 || averageBytesPerSecond <= 0) return 1;
        PrefetchPlaylist.Segment current = activePlaylist.segments.get(currentIndex);
        double bitrate = averageSegmentBytes / Math.max(0.25, current.seconds);
        if (bitrate <= 0) return 1;
        double headroom = averageBytesPerSecond / bitrate;
        if (headroom < 1.25) return 1;
        int limit = 1 + (int) Math.floor((headroom - 1.0) * 2.0);
        return Math.max(1, Math.min(threads, limit));
    }

    private int backgroundDepth() {
        return Math.min(backgroundLimit(), retentionDepth());
    }

    private synchronized void schedule(PrefetchPlaylist.Segment segment) {
        if (closed || segment.playlist.retired || segment.playlist != activePlaylist || segment.index != currentIndex) return;
        int limit = backgroundLimit();
        int end = Math.min(activePlaylist.segments.size() - 1, currentIndex + retentionDepth());
        int activeBackground = 0;
        for (Job job : jobs.values()) {
            if (job.background && job.segment.playlist == activePlaylist) activeBackground++;
        }
        for (int index = currentIndex + 1; index <= end && activeBackground < limit; index++) {
            PrefetchPlaylist.Segment next = activePlaylist.segments.get(index);
            if (next.skipPrefetch || jobs.containsKey(next) || cache.containsKey(next)) continue;
            long now = System.nanoTime();
            long deadline = requestDeadline(now);
            if (deadline - now <= 0) break;
            Job job = new Job(next, true, deadline);
            jobs.put(next, job);
            executor.execute(job);
            activeBackground++;
        }
    }

    private void trimWindow() {
        int retentionEnd = currentIndex + retentionDepth();
        int backgroundEnd = currentIndex + backgroundDepth();
        for (Job job : new ArrayList<>(jobs.values())) {
            if (job.background && (job.segment.playlist != activePlaylist
                    || job.segment.index < currentIndex || job.segment.index > backgroundEnd)) cancel(job);
        }
        Iterator<Map.Entry<PrefetchPlaylist.Segment, Cached>> entries = cache.entrySet().iterator();
        while (entries.hasNext()) {
            Map.Entry<PrefetchPlaylist.Segment, Cached> entry = entries.next();
            PrefetchPlaylist.Segment segment = entry.getKey();
            if (segment.playlist != activePlaylist || segment.index < currentIndex - 1 || segment.index > retentionEnd) {
                entry.getValue().data.release();
                entries.remove();
            }
        }
    }

    private synchronized void cancel(Job job) {
        job.cancelled = true;
        if (job.call != null) job.call.cancel();
        if (!job.running) {
            executor.remove(job);
            jobs.remove(job.segment);
        }
        if (PlaybackLog.isEnabled()) {
            PlaybackLog.info("tMs=" + System.nanoTime() + " event=hls_segment_cancel index=" + job.segment.index
                    + " running=" + job.running);
        }
        notifyAll();
    }

    private synchronized void finish(Job job, Cached result, long elapsed) {
        jobs.remove(job.segment);
        PrefetchPlaylist.Segment segment = job.segment;
        if (result != null) {
            if (!closed && !segment.playlist.retired && !job.cancelled && segment.playlist == activePlaylist
                    && segment.index >= currentIndex - 1 && segment.index <= currentIndex + retentionDepth()) {
                Cached replaced = cache.put(segment, result);
                if (replaced != null) replaced.data.release();
                averageBytesPerSecond = smooth(averageBytesPerSecond, result.data.size() / Math.max(0.001, elapsed / 1e9));
                averageSegmentBytes = smooth(averageSegmentBytes, result.data.size());
            } else {
                result.data.release();
            }
        }
        notifyAll();
    }

    private static double smooth(double previous, double sample) {
        return previous == 0 ? sample : previous * 0.75 + sample * 0.25;
    }

    synchronized void retire(PrefetchPlaylist playlist) {
        playlist.retired = true;
        if (activePlaylist == playlist) {
            activePlaylist = null;
            currentIndex = -1;
        }
        for (Job job : new ArrayList<>(jobs.values())) {
            if (job.background && job.segment.playlist == playlist) cancel(job);
        }
        Iterator<Map.Entry<PrefetchPlaylist.Segment, Cached>> entries = cache.entrySet().iterator();
        while (entries.hasNext()) {
            Map.Entry<PrefetchPlaylist.Segment, Cached> entry = entries.next();
            if (entry.getKey().playlist == playlist) {
                entry.getValue().data.release();
                entries.remove();
            }
        }
        notifyAll();
    }

    synchronized void close() {
        closed = true;
        for (Job job : new ArrayList<>(jobs.values())) cancel(job);
        executor.shutdownNow();
        clearCache();
        if (PlaybackLog.isEnabled()) {
            PlaybackLog.info("tMs=" + System.nanoTime() + " event=hls_prefetch_close threads=" + threads
                    + " preemptions=" + foregroundPreemptions + " idleRetries=" + idleRetryCount
                    + " busy=" + busyResponses);
        }
    }

    private void clearCache() {
        for (Cached item : cache.values()) item.data.release();
        cache.clear();
        notifyAll();
    }
}
