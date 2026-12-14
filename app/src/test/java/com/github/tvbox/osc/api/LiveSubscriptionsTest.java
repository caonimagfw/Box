package com.github.tvbox.osc.api;

import com.google.gson.JsonParser;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import okio.ByteString;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class LiveSubscriptionsTest {
    private static final String BASE = "https://example.org/config/main.json";

    private LiveSubscriptions parse(String json) {
        return new LiveSubscriptions(BASE, JsonParser.parseString(json).getAsJsonObject());
    }

    @Test
    public void skipsInvalidEntriesAndKeepsFirstOccurrenceInConfigOrder() {
        LiveSubscriptions result = parse("{\"lives\":[null,{}, {\"url\":\"invalid\"},"
                + "{\"type\":3,\"api\":\"https://example.org/script.js\"},"
                + "{\"url\":\"./a.txt\",\"epg\":\"https://example.org/guide\"},"
                + "{\"type\":\"0\",\"api\":\"../b.m3u\"},"
                + "{\"type\":0,\"url\":\"https://example.org/config/a.txt\"}],"
                + "\"video\":{\"lives\":[\"https://example.org/c.txt\"]}}");
        assertEquals(Arrays.asList("https://example.org/config/a.txt", "https://example.org/b.m3u",
                "https://example.org/c.txt"), new ArrayList<>(result.sources.keySet()));
        assertEquals("https://example.org/guide", result.sources.get("https://example.org/config/a.txt")
                .get("epg").getAsString());
    }

    @Test
    public void decodesLegacyProxyWithoutImportingIndividualChannels() {
        String url = "https://example.org/live.txt?x=1&y=2";
        String encoded = ByteString.encodeUtf8(url).base64Url();
        LiveSubscriptions result = parse("{\"lives\":[{\"group\":\"TV\",\"channels\":["
                + "{\"name\":\"A\",\"urls\":[\"proxy://do=live&type=txt&ext=" + encoded + "\","
                + "\"https://example.org/stream.m3u8$HD\"]},"
                + "{\"urls\":[\"proxy://do=live&ext=%%%\","
                + "\"proxy://do=live&ext=https%3A%2F%2Fexample.org%2Fsecond.m3u\"]}],"
                + "\"epg\":\"https://example.org/epg\"}]}");
        assertEquals(Arrays.asList(url, "https://example.org/second.m3u"), new ArrayList<>(result.sources.keySet()));
        assertEquals(1, result.groups.size());
        assertEquals("[{\"name\":\"A\",\"urls\":[\"https://example.org/stream.m3u8$HD\"]}]",
                result.groups.get(0).getAsJsonObject().get("channels").toString());
    }

    @Test
    public void missingOrEmptyLivesDoNotCreateEmptySubscriptions() {
        for (String json : Arrays.asList("{}", "{\"lives\":null}", "{\"lives\":[]}")) {
            LiveSubscriptions result = parse(json);
            assertTrue(result.sources.isEmpty());
            assertEquals(0, result.groups.size());
        }
    }

    @Test
    public void historyPreservesCurrentSelectionAndIsStableOnReload() {
        List<String> sources = new ArrayList<>();
        for (int i = 0; i < 25; i++) sources.add("https://example.org/" + i + ".txt");
        String current = "https://example.org/manual.m3u";
        List<String> history = LiveSubscriptions.mergeHistory(Collections.singletonList(current), sources, current);
        assertEquals(20, history.size());
        assertEquals(current, history.get(0));
        assertEquals(sources.subList(0, 19), history.subList(1, 20));
        assertEquals(history, LiveSubscriptions.mergeHistory(history, sources, current));
    }
}
