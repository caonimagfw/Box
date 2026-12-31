package com.github.tvbox.osc.server;

import org.junit.Test;

import java.io.DataInputStream;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicIntegerArray;

import fi.iki.elonen.NanoHTTPD;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

public class SegmentPrefetcherTest {
    @Test public void servesExactBytesAcrossRepeatsSeeksAndNewSessions() throws Exception {
        SlabPool pool = new SlabPool(4096, 128);
        List<String> urls = Arrays.asList("https://vod.example.com/a.ts", "https://vod.example.com/b.ts",
                "https://vod.example.com/c.ts");
        for (int version = 0; version < 2; version++) {
            byte[][] bodies = PlaybackHttpProxyTest.markedSegments(version);
            AtomicIntegerArray requests = new AtomicIntegerArray(urls.size());
            OkHttpClient upstream = new OkHttpClient.Builder().addInterceptor(chain -> {
                int index = urls.indexOf(chain.request().url().toString());
                requests.incrementAndGet(index);
                return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                        .code(200).message("OK").body(ResponseBody.create(null, bodies[index])).build();
            }).build();
            SegmentPrefetcher prefetcher = new SegmentPrefetcher("session" + version, 2, pool, null, urls, upstream);
            try {
                // Prime in reverse so foreground reads never cancel an in-flight prefetch.
                for (int index : new int[]{2, 1, 0, 1, 1, 2, 0, 2, 1}) {
                    try (NanoHTTPD.Response response = prefetcher.serveSegment(index)) {
                        assertEquals(200, response.getStatus().getRequestStatus());
                        DataInputStream input = new DataInputStream(response.getData());
                        byte[] actual = new byte[bodies[index].length];
                        input.readFully(actual);
                        assertEquals(-1, input.read());
                        assertArrayEquals(bodies[index], actual);
                    }
                    if (index == 1) assertEquals(1, requests.get(1));
                }
            } finally {
                prefetcher.close();
            }
            assertEquals(0, pool.getInUseCount());
        }
    }
}
