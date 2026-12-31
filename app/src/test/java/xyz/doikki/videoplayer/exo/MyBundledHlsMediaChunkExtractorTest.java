package xyz.doikki.videoplayer.exo;

import androidx.media3.common.ParserException;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorInput;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.PositionHolder;

import org.junit.Test;

import java.io.EOFException;
import java.io.IOException;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class MyBundledHlsMediaChunkExtractorTest {
    private static MyBundledHlsMediaChunkExtractor chunk(int successfulReads, IOException failure) {
        Extractor extractor = new Extractor() {
            private int reads;

            @Override public int read(ExtractorInput input, PositionHolder position) throws IOException {
                if (reads++ < successfulReads) return RESULT_CONTINUE;
                if (failure != null) throw failure;
                return RESULT_END_OF_INPUT;
            }

            @Override public boolean sniff(ExtractorInput input) { throw new AssertionError(); }
            @Override public void init(ExtractorOutput output) { throw new AssertionError(); }
            @Override public void seek(long position, long timeUs) { throw new AssertionError(); }
            @Override public void release() { throw new AssertionError(); }
        };
        return new MyBundledHlsMediaChunkExtractor(extractor, null, null);
    }

    @Test public void normalEndStopsExtraction() throws IOException {
        MyBundledHlsMediaChunkExtractor chunk = chunk(1, null);
        assertTrue(chunk.read(null));
        assertFalse(chunk.read(null));
    }

    @Test public void malformedContainerNeverLooksLikeNormalEnd() throws IOException {
        for (int progress = 0; progress <= 1; progress++) {
            ParserException failure = ParserException.createForMalformedContainer("bad segment", null);
            MyBundledHlsMediaChunkExtractor chunk = chunk(progress, failure);
            if (progress == 1) assertTrue(chunk.read(null));
            assertSame(failure, assertThrows(ParserException.class, () -> chunk.read(null)));
        }
    }

    @Test public void preservesUnexpectedEofAndOtherReadFailures() throws IOException {
        for (IOException failure : new IOException[]{new EOFException(), new IOException()}) {
            MyBundledHlsMediaChunkExtractor chunk = chunk(1, failure);
            assertTrue(chunk.read(null));
            assertSame(failure, assertThrows(IOException.class, () -> chunk.read(null)));
        }
    }
}
