package com.github.tvbox.osc.api;

import com.github.tvbox.osc.bean.Depot;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import okhttp3.HttpUrl;
import okio.ByteString;

final class LiveSubscriptions {
    final Map<String, JsonObject> sources = new LinkedHashMap<>();
    final JsonArray groups = new JsonArray();
    private final String baseUrl;

    LiveSubscriptions(String baseUrl, JsonObject config) {
        this.baseUrl = baseUrl;
        read(config.get("lives"));
        JsonElement video = config.get("video");
        if (video != null && video.isJsonObject()) read(video.getAsJsonObject().get("lives"));
    }

    private void read(JsonElement lives) {
        if (lives == null || lives.isJsonNull()) return;
        if (lives.isJsonArray()) {
            for (JsonElement item : lives.getAsJsonArray()) readEntry(item);
        } else {
            readEntry(lives);
        }
    }

    private void readEntry(JsonElement item) {
        if (item.isJsonPrimitive() && item.getAsJsonPrimitive().isString()) {
            add(item.getAsString().trim(), new JsonObject());
            return;
        }
        if (!item.isJsonObject()) return;
        JsonObject entry = item.getAsJsonObject();
        JsonElement channels = entry.get("channels");
        if (channels != null && channels.isJsonArray()) {
            readGroup(entry, channels.getAsJsonArray());
            return;
        }
        JsonElement type = entry.get("type");
        if (type != null && !type.isJsonNull() && (!type.isJsonPrimitive() || !"0".equals(type.getAsString().trim()))) return;
        String url = Depot.string(entry, "url");
        add(url.isEmpty() ? Depot.string(entry, "api") : url, entry);
    }

    private void readGroup(JsonObject entry, JsonArray channels) {
        // Legacy configs wrap subscriptions in channels[].urls alongside real streams.
        JsonArray streams = new JsonArray();
        for (JsonElement channel : channels) {
            if (!channel.isJsonObject()) continue;
            JsonObject object = channel.getAsJsonObject();
            JsonElement urls = object.get("urls");
            if (urls == null || !urls.isJsonArray()) continue;
            JsonArray direct = new JsonArray();
            for (JsonElement value : urls.getAsJsonArray()) {
                if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) continue;
                String url = value.getAsString().trim();
                if (url.startsWith("proxy://")) add(url, entry);
                else if (!url.isEmpty()) direct.add(url);
            }
            if (direct.size() == 0 || Depot.string(object, "name").isEmpty()) continue;
            JsonObject stream = new JsonObject();
            stream.addProperty("name", Depot.string(object, "name"));
            stream.add("urls", direct);
            streams.add(stream);
        }
        String name = Depot.string(entry, "group");
        if (streams.size() == 0 || name.isEmpty()) return;
        JsonObject group = new JsonObject();
        group.addProperty("group", name);
        group.add("channels", streams);
        groups.add(group);
    }

    private static String proxyTarget(String value) {
        String query = value.substring("proxy://".length()).replace("+", "%2B");
        HttpUrl proxy = HttpUrl.parse("http://localhost/?" + query);
        if (proxy == null) return "";
        String action = proxy.queryParameter("do");
        if (action != null && !"live".equals(action)) return "";
        String ext = proxy.queryParameter("ext");
        if (ext == null || ext.isEmpty()) return "";
        if (ext.contains("://") || ext.startsWith("./") || ext.startsWith("../")) return ext;
        ByteString decoded = ByteString.decodeBase64(ext);
        return decoded == null ? "" : decoded.utf8().trim();
    }

    private void add(String value, JsonObject entry) {
        if (value.startsWith("proxy://")) value = proxyTarget(value);
        if (value.isEmpty() || value.startsWith("csp_") || value.startsWith("#")) return;
        if (!value.contains("://") && !value.startsWith("/") && !value.startsWith("./")
                && !value.startsWith("../") && !value.matches("(?i).+\\.(txt|m3u8?)([?#].*)?")) return;
        String url = Depot.resolve(baseUrl, value);
        if (url.startsWith("clan://") || url.startsWith("file://")) {
            if (url.endsWith("/")) return;
        } else {
            HttpUrl parsed = HttpUrl.parse(url);
            if (parsed == null || !parsed.username().isEmpty() || !parsed.password().isEmpty()) return;
        }
        if (!sources.containsKey(url)) sources.put(url, entry);
    }

    static ArrayList<String> mergeHistory(List<String> history, Iterable<String> urls, String current) {
        LinkedHashSet<String> merged = new LinkedHashSet<>();
        if (!current.isEmpty()) merged.add(current);
        for (String url : urls) merged.add(url);
        merged.addAll(history);
        ArrayList<String> result = new ArrayList<>(merged);
        return new ArrayList<>(result.subList(0, Math.min(20, result.size())));
    }
}
