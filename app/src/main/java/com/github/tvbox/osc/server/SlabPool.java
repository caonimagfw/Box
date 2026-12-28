package com.github.tvbox.osc.server;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Bounded fixed-size byte[] slab pool for zero-disk in-memory playback buffering.
 * Uses 256 KB slabs to prevent 32-bit heap fragmentation and GC pauses.
 */
public class SlabPool {
    public static final int SLAB_SIZE = 256 * 1024;
    public static final int DEFAULT_MAX_SLABS = 192; // 48 MB hard cap
    public static final int DEFAULT_FOREGROUND_RESERVE_SLABS = 48; // 12 MB kept for the player path

    private final int slabSize;
    private final int maxSlabs;
    private final int foregroundReserveSlabs;
    private final ArrayDeque<byte[]> freeSlabs = new ArrayDeque<>();
    private int allocatedCount = 0;

    public SlabPool() {
        this(SLAB_SIZE, DEFAULT_MAX_SLABS, DEFAULT_FOREGROUND_RESERVE_SLABS);
    }

    public SlabPool(int slabSize, int maxSlabs) {
        this(slabSize, maxSlabs, Math.max(1, maxSlabs / 4));
    }

    public SlabPool(int slabSize, int maxSlabs, int foregroundReserveSlabs) {
        if (slabSize <= 0 || maxSlabs <= 0) {
            throw new IllegalArgumentException("slabSize and maxSlabs must be positive");
        }
        this.slabSize = slabSize;
        this.maxSlabs = maxSlabs;
        this.foregroundReserveSlabs = Math.max(0, Math.min(foregroundReserveSlabs, maxSlabs));
    }

    public int getSlabSize() {
        return slabSize;
    }

    public int getMaxSlabs() {
        return maxSlabs;
    }

    public synchronized int getAllocatedCount() {
        return allocatedCount;
    }

    public synchronized int getFreeCount() {
        return freeSlabs.size();
    }

    public synchronized int getInUseCount() {
        return allocatedCount - freeSlabs.size();
    }

    public synchronized byte[] tryAcquire() {
        return tryAcquire(true);
    }

    public synchronized byte[] tryAcquire(boolean foreground) {
        if (!foreground && getAvailableSlabsLocked() <= foregroundReserveSlabs) {
            return null;
        }
        if (!freeSlabs.isEmpty()) {
            return freeSlabs.pollFirst();
        }
        if (allocatedCount < maxSlabs) {
            allocatedCount++;
            return new byte[slabSize];
        }
        return null;
    }

    public synchronized byte[] acquire(long timeoutMs) throws InterruptedException {
        return acquire(timeoutMs, true);
    }

    public synchronized byte[] acquire(long timeoutMs, boolean foreground) throws InterruptedException {
        long deadline = System.currentTimeMillis() + Math.max(0L, timeoutMs);
        while (true) {
            byte[] slab = tryAcquire(foreground);
            if (slab != null) {
                return slab;
            }
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 0) {
                return null;
            }
            wait(remaining);
        }
    }

    public synchronized int getForegroundAvailableCount() {
        return getAvailableSlabsLocked();
    }

    public synchronized int getForegroundReserveSlabs() {
        return foregroundReserveSlabs;
    }

    private int getAvailableSlabsLocked() {
        return maxSlabs - (allocatedCount - freeSlabs.size());
    }

    public synchronized void release(byte[] slab) {
        if (slab == null || slab.length != slabSize) {
            return;
        }
        if (addToFree(slab)) {
            notifyAll();
        }
    }

    // A slab queued twice would later be handed to two writers at once.
    private boolean addToFree(byte[] slab) {
        if (freeSlabs.size() >= allocatedCount || containsSlab(slab)) {
            return false;
        }
        freeSlabs.addFirst(slab);
        return true;
    }

    private boolean containsSlab(byte[] slab) {
        for (byte[] free : freeSlabs) {
            if (free == slab) return true;
        }
        return false;
    }

    public synchronized void releaseAll(List<byte[]> slabs) {
        if (slabs == null || slabs.isEmpty()) {
            return;
        }
        for (byte[] slab : slabs) {
            if (slab != null && slab.length == slabSize) {
                addToFree(slab);
            }
        }
        notifyAll();
    }

    /**
     * Drops idle slabs back to GC when the system reports memory pressure or playback stops.
     */
    public synchronized void trimFree() {
        int dropped = freeSlabs.size();
        freeSlabs.clear();
        allocatedCount = Math.max(0, allocatedCount - dropped);
    }

    /**
     * Chained slab buffer that exposes an InputStream without copying into a contiguous array.
     */
    public static class SlabBuffer {
        private final SlabPool pool;
        private final List<byte[]> slabs;
        private final int totalBytes;
        private volatile boolean released = false;
        private int readers;

        public SlabBuffer(SlabPool pool, List<byte[]> slabs, int totalBytes) {
            this.pool = pool;
            this.slabs = new ArrayList<>(slabs);
            this.totalBytes = totalBytes;
        }

        public int size() {
            return totalBytes;
        }

        public boolean isReleased() {
            return released;
        }

        public synchronized void release() {
            if (!released) {
                released = true;
                releaseIfUnused();
            }
        }

        private synchronized void readerClosed() {
            readers--;
            releaseIfUnused();
        }

        private void releaseIfUnused() {
            if (released && readers == 0) {
                pool.releaseAll(slabs);
                slabs.clear();
            }
        }

        public InputStream openStream() {
            InputStream stream = tryOpenStream();
            return stream != null ? stream : new ByteArrayInputStream(new byte[0]);
        }

        synchronized InputStream tryOpenStream() {
            if (released) return null;
            if (totalBytes <= 0) return new ByteArrayInputStream(new byte[0]);
            readers++;
            return new SlabInputStream(slabs, totalBytes, this::readerClosed);
        }
    }

    interface SlabAcquirer {
        byte[] acquire() throws InterruptedException;
    }

    static final class BufferWriter implements AutoCloseable {
        private final SlabPool pool;
        private final int limit;
        private final SlabAcquirer acquirer;
        private final List<byte[]> slabs = new ArrayList<>();
        private int size;

        BufferWriter(SlabPool pool, int limit, SlabAcquirer acquirer) {
            this.pool = pool;
            this.limit = limit;
            this.acquirer = acquirer;
        }

        boolean append(byte[] bytes, int offset, int count) throws InterruptedException {
            if (count > limit - size) return false;
            while (count > 0) {
                int slabOffset = size % pool.slabSize;
                if (slabOffset == 0) {
                    byte[] slab = acquirer.acquire();
                    if (slab == null) return false;
                    slabs.add(slab);
                }
                int copy = Math.min(count, pool.slabSize - slabOffset);
                System.arraycopy(bytes, offset, slabs.get(slabs.size() - 1), slabOffset, copy);
                size += copy;
                offset += copy;
                count -= copy;
            }
            return true;
        }

        SlabBuffer finish() {
            SlabBuffer buffer = new SlabBuffer(pool, slabs, size);
            slabs.clear();
            return buffer;
        }

        @Override public void close() {
            pool.releaseAll(slabs);
            slabs.clear();
        }
    }

    private static class SlabInputStream extends InputStream {
        private final List<byte[]> slabs;
        private final int totalBytes;
        private final Runnable onClose;
        private boolean closed;
        private int globalPos = 0;
        private int slabIdx = 0;
        private int slabOffset = 0;

        SlabInputStream(List<byte[]> slabs, int totalBytes, Runnable onClose) {
            this.slabs = slabs;
            this.totalBytes = totalBytes;
            this.onClose = onClose;
        }

        @Override public synchronized void close() {
            if (closed) return;
            closed = true;
            onClose.run();
        }

        @Override
        public synchronized int read() {
            if (closed || globalPos >= totalBytes || slabIdx >= slabs.size()) return -1;
            byte[] cur = slabs.get(slabIdx);
            int val = cur[slabOffset++] & 0xFF;
            globalPos++;
            if (slabOffset >= cur.length) {
                slabIdx++;
                slabOffset = 0;
            }
            if (globalPos == totalBytes) close();
            return val;
        }

        @Override
        public synchronized int read(byte[] b, int off, int len) {
            if (b == null) throw new NullPointerException();
            if (off < 0 || len < 0 || len > b.length - off) throw new IndexOutOfBoundsException();
            if (len == 0) return 0;
            if (closed || globalPos >= totalBytes || slabIdx >= slabs.size()) return -1;
            int remainingTotal = totalBytes - globalPos;
            int toCopy = Math.min(len, remainingTotal);
            int copied = 0;
            while (copied < toCopy && slabIdx < slabs.size()) {
                byte[] cur = slabs.get(slabIdx);
                int availInSlab = cur.length - slabOffset;
                int chunk = Math.min(toCopy - copied, availInSlab);
                System.arraycopy(cur, slabOffset, b, off + copied, chunk);
                copied += chunk;
                slabOffset += chunk;
                globalPos += chunk;
                if (slabOffset >= cur.length) {
                    slabIdx++;
                    slabOffset = 0;
                }
            }
            if (globalPos == totalBytes) close();
            return copied;
        }
    }
}
