package com.github.tvbox.osc.server;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class TsSegmentCheckTest {
    private static byte[] packet(int pid, int counter) {
        byte[] packet = new byte[188];
        packet[0] = 0x47;
        packet[1] = (byte) (pid >> 8);
        packet[2] = (byte) pid;
        packet[3] = (byte) (0x10 | counter);
        return packet;
    }

    @Test public void handlesSplitHeadersWrapAndInterleavedStreams() {
        TsSegmentCheck check = new TsSegmentCheck();
        byte[] data = new byte[188 * 5 + 3];
        int offset = 3;
        for (byte[] packet : new byte[][]{packet(256, 15), packet(257, 7), packet(256, 0),
                packet(256, 0), packet(257, 8)}) {
            System.arraycopy(packet, 0, data, offset, 188);
            offset += 188;
        }
        for (int i = 3; i < data.length; i++) assertTrue(check.accept(data, i, 1));
        assertTrue(check.endsOnPacketBoundary());
        assertFalse(check.accept(packet(256, 2), 0, 188));
    }

    @Test public void respectsAdaptationOnlyAndSignaledResets() {
        TsSegmentCheck check = new TsSegmentCheck();
        assertTrue(check.accept(packet(256, 2), 0, 188));
        byte[] padding = packet(256, 2);
        padding[3] = 0x22;
        padding[4] = (byte) 183;
        assertTrue(check.accept(padding, 0, 188));
        assertTrue(check.accept(packet(256, 3), 0, 188));
        byte[] reset = packet(256, 9);
        reset[3] = 0x39;
        reset[4] = 1;
        reset[5] = (byte) 0x80;
        assertTrue(check.accept(reset, 0, 188));
        assertTrue(check.accept(packet(256, 10), 0, 188));
    }

    @Test public void rejectsTransportErrorsAndRecognizesIncompleteTails() {
        TsSegmentCheck check = new TsSegmentCheck();
        assertTrue(check.accept(packet(256, 3), 0, 187));
        assertFalse(check.endsOnPacketBoundary());
        byte[] error = packet(256, 4);
        error[1] |= 0x80;
        assertFalse(new TsSegmentCheck().accept(error, 0, 188));
    }
}
