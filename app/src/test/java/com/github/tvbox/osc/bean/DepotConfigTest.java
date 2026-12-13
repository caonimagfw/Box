package com.github.tvbox.osc.bean;

import com.github.tvbox.osc.api.JsonCommentStripper;
import com.github.tvbox.osc.server.ConfigTransfer;
import com.github.tvbox.osc.util.ConfigStore;
import com.github.tvbox.osc.util.HawkConfig;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class DepotConfigTest {

    private static JsonObject json(String raw) {
        return JsonParser.parseString(raw).getAsJsonObject();
    }

    @Test
    public void urlsThreeFormsAndDefaultName() {
        List<Depot> depots = Depot.from(json("{"
                + "\"urls\":["
                + "{\"url\":\"https://a.example/1.json\",\"name\":\"甲\"},"
                + "{\"api\":\"https://b.example/2.json\"},"
                + "\"https://c.example/3.json\""
                + "]}"), "https://root.example/box.json");
        assertEquals(3, depots.size());
        assertEquals("甲", depots.get(0).name);
        assertEquals("https://a.example/1.json", depots.get(0).url);
        assertEquals("仓库 2", depots.get(1).name);
        assertEquals("https://b.example/2.json", depots.get(1).url);
        assertEquals("仓库 3", depots.get(2).name);
        assertEquals("https://c.example/3.json", depots.get(2).url);
    }

    @Test
    public void storeHouseAndPreferenceWhenBothPresent() {
        List<Depot> only = Depot.from(json("{"
                + "\"storeHouse\":[{\"sourceUrl\":\"https://s.example/a.json\",\"sourceName\":\"仓甲\"}]"
                + "}"), "https://root.example/box.json");
        assertEquals("仓甲", only.get(0).name);
        assertEquals("https://s.example/a.json", only.get(0).url);

        List<Depot> both = Depot.from(json("{"
                + "\"urls\":[{\"url\":\"https://u.example/u.json\",\"name\":\"线路\"}],"
                + "\"storeHouse\":[{\"sourceUrl\":\"https://s.example/a.json\",\"sourceName\":\"仓甲\"}]"
                + "}"), "https://root.example/box.json");
        assertEquals(1, both.size());
        assertEquals("https://s.example/a.json", both.get(0).url);
    }

    @Test
    public void sitesWinOverUrlsAndNestedLivesAreNotADepot() {
        assertTrue(Depot.from(json("{"
                + "\"sites\":[{\"key\":\"a\",\"name\":\"A\"}],"
                + "\"urls\":[{\"url\":\"https://a.example/1.json\",\"name\":\"甲\"}]"
                + "}"), "https://root.example/box.json").isEmpty());
        assertTrue(Depot.from(json("{"
                + "\"video\":{\"sites\":[{\"key\":\"a\"}]},"
                + "\"storeHouse\":[{\"sourceUrl\":\"https://s.example/a.json\",\"sourceName\":\"仓甲\"}]"
                + "}"), "https://root.example/box.json").isEmpty());
        assertTrue(Depot.from(json("{"
                + "\"lives\":[{\"urls\":[\"https://live.example/1\"]}]"
                + "}"), "https://root.example/box.json").isEmpty());
    }

    @Test
    public void dropsEmptyUrlAndResolvesRelative() {
        List<Depot> depots = Depot.from(json("{"
                + "\"urls\":["
                + "{\"url\":\"\",\"name\":\"空\"},"
                + "{\"url\":\"child.json\",\"name\":\"子\"},"
                + "{\"url\":\"clan://localhost/local.json\",\"name\":\"本地\"}"
                + "]}"), "https://root.example/box/index.json");
        assertEquals(2, depots.size());
        assertEquals("https://root.example/box/child.json", depots.get(0).url);
        assertEquals("clan://localhost/local.json", depots.get(1).url);
    }

    @Test
    public void secondLayerContinuesThirdLayerAndCycleFail() {
        List<Depot> depots = Arrays.asList(new Depot("甲", "https://a.example/1.json"), new Depot("乙", "https://b.example/2.json"));
        assertEquals("https://b.example/2.json", Depot.childToFetch(0, depots, "https://b.example/2.json"));
        assertEquals("https://a.example/1.json", Depot.childToFetch(1, depots, "https://b.example/2.json"));
        assertEquals("", Depot.childToFetch(2, depots, "https://b.example/2.json"));
        assertNull(Depot.childToFetch(0, new ArrayList<Depot>(), ""));
        HashSet<String> seen = new HashSet<>();
        seen.add("https://root.example/box.json");
        assertTrue(Depot.isCycle(seen, "https://root.example/box.json"));
    }

    @Test
    public void historyJsonAndPlainUrlRoundTrip() {
        ConfigStore.Entry named = ConfigStore.parse(ConfigStore.encode("香雅情", "https://xyq.example/a.json"));
        assertEquals("香雅情", named.name);
        assertEquals("https://xyq.example/a.json", named.url);
        assertEquals("香雅情", named.display());

        ConfigStore.Entry plain = ConfigStore.parse("https://old.example/a.json");
        assertEquals("", plain.name);
        assertEquals("https://old.example/a.json", plain.display());

        ArrayList<String> history = new ArrayList<>();
        history.add("https://old.example/a.json");
        history.add(ConfigStore.encode("旧名", "https://xyq.example/a.json"));
        ArrayList<String> next = ConfigStore.upsert(history, "新名", "https://xyq.example/a.json");
        assertEquals("新名", ConfigStore.parse(next.get(0)).name);
        assertEquals("https://xyq.example/a.json", ConfigStore.parse(next.get(0)).url);
        assertEquals("https://old.example/a.json", ConfigStore.parse(next.get(1)).url);
        assertEquals(2, next.size());
    }

    @Test
    public void commentStripKeepsUrlsInsideStrings() {
        String stripped = JsonCommentStripper.strip("{\n"
                + "  // line comment\n"
                + "  \"spider\": \"https://example.com/a.jar\", /* block */\n"
                + "  \"sites\": []\n"
                + "}");
        JsonObject obj = json(stripped);
        assertEquals("https://example.com/a.jar", obj.get("spider").getAsString());
        assertTrue(obj.get("sites").isJsonArray());
    }

    @Test
    public void backupAcceptsDepotKeysAndJsonHistory() {
        String json = "{"
                + "\"app\":\"yingshicang2026\","
                + "\"version\":1,"
                + "\"sources\":{"
                + "  \"api_url\":\"https://root.example/box.json\","
                + "  \"api_history\":[\"{\\\"name\\\":\\\"甲\\\",\\\"url\\\":\\\"https://root.example/box.json\\\"}\"],"
                + "  \"api_active_url\":\"https://a.example/1.json\","
                + "  \"api_depot_source\":\"https://root.example/box.json\","
                + "  \"api_depot_lines\":[\"{\\\"name\\\":\\\"甲\\\",\\\"url\\\":\\\"https://a.example/1.json\\\"}\"],"
                + "  \"api_depot_picks\":[\"{\\\"name\\\":\\\"https://root.example/box.json\\\",\\\"url\\\":\\\"https://a.example/1.json\\\"}\"]"
                + "}"
                + "}";
        ConfigTransfer.ValidationResult res = ConfigTransfer.validateAndParse(json);
        assertTrue(res.errors.toString(), res.valid);
        assertEquals("https://a.example/1.json", res.valuesToWrite.get(HawkConfig.API_ACTIVE_URL));
        assertTrue(res.valuesToWrite.get(HawkConfig.API_DEPOT_LINES) instanceof List);
    }
}
