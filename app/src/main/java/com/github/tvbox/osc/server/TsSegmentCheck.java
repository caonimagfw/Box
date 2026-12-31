package com.github.tvbox.osc.server;

import java.util.Arrays;

/** Checks plain 188-byte TS packets without rewriting or retaining media payloads. */
final class TsSegmentCheck {
    private static final int PACKET_SIZE = 188;
    private static final int NULL_PID = 0x1fff;
    private final byte[] counters = new byte[8192];
    private final byte[] header = new byte[6];
    private int position;

    TsSegmentCheck() {
        Arrays.fill(counters, (byte) -1);
    }

    boolean accept(byte[] bytes, int offset, int length) {
        while (length > 0) {
            int step = Math.min(length, PACKET_SIZE - position);
            if (position < header.length) {
                int copy = Math.min(step, header.length - position);
                System.arraycopy(bytes, offset, header, position, copy);
                if (position + copy == header.length && !validHeader()) return false;
            }
            position += step;
            if (position == PACKET_SIZE) position = 0;
            offset += step;
            length -= step;
        }
        return true;
    }

    boolean endsOnPacketBoundary() {
        return position == 0;
    }

    private boolean validHeader() {
        if (header[0] != 0x47 || (header[1] & 0x80) != 0) return false;
        int pid = ((header[1] & 0x1f) << 8) | (header[2] & 0xff);
        if (pid == NULL_PID) return true;
        int control = (header[3] >> 4) & 3;
        if (control == 0) return false;
        if ((control & 2) != 0) {
            int length = header[4] & 0xff;
            if (length > 183 || (control == 3 && length == 183)) return false;
            if (length > 0 && (header[5] & 0x80) != 0) counters[pid] = -1;
        }
        // Adaptation-only packets do not increment the counter; duplicates may repeat it.
        if ((control & 1) == 0) return true;
        int previous = counters[pid];
        int current = header[3] & 15;
        counters[pid] = (byte) current;
        return previous < 0 || current == previous || current == ((previous + 1) & 15);
    }
}
