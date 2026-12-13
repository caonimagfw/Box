package com.github.tvbox.osc.bean;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * One warehouse inside a single subscription address.
 * Field names follow FongMi urls and 影视仓 storeHouse.
 */
public final class Depot {
    public final String name;
    public final String url;

    public Depot(String name, String url) {
        this.name = name == null ? "" : name;
        this.url = url == null ? "" : url;
    }

    public static boolean isEmpty(String text) {
        return text == null || text.length() == 0;
    }

    /**
     * @return warehouses, or an empty list when this object is a normal sites config
     */
    public static List<Depot> from(JsonObject root, String baseUrl) {
        if (root == null || hasSites(root)) return Collections.emptyList();
        JsonArray storeHouse = array(root, "storeHouse");
        if (storeHouse != null && storeHouse.size() > 0) {
            List<Depot> parsed = parse(storeHouse, true, baseUrl);
            if (!parsed.isEmpty()) return parsed;
        }
        JsonArray urls = array(root, "urls");
        if (urls != null && urls.size() > 0) return parse(urls, false, baseUrl);
        return Collections.emptyList();
    }

    private static boolean hasSites(JsonObject root) {
        if (root.has("sites") && root.get("sites").isJsonArray()) return true;
        if (root.has("video") && root.get("video").isJsonObject()) {
            JsonObject video = root.getAsJsonObject("video");
            return video.has("sites") && video.get("sites").isJsonArray();
        }
        return false;
    }

    private static JsonArray array(JsonObject root, String key) {
        if (!root.has(key) || !root.get(key).isJsonArray()) return null;
        return root.getAsJsonArray(key);
    }

    static List<Depot> parse(JsonArray items, boolean storeHouse, String baseUrl) {
        List<Depot> out = new ArrayList<>();
        try {
            for (JsonElement element : items) {
                String url = "";
                String name = "";
                if (element != null && element.isJsonObject()) {
                    JsonObject item = element.getAsJsonObject();
                    if (storeHouse) {
                        url = string(item, "sourceUrl");
                        if (isEmpty(url)) url = string(item, "url");
                        name = string(item, "sourceName");
                        if (isEmpty(name)) name = string(item, "name");
                    } else {
                        url = string(item, "url");
                        if (isEmpty(url)) url = string(item, "api");
                        name = string(item, "name");
                    }
                } else if (element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
                    url = element.getAsString();
                }
                url = resolve(baseUrl, url);
                if (isEmpty(url)) continue;
                if (isEmpty(name)) name = "仓库 " + (out.size() + 1);
                out.add(new Depot(name.trim(), url));
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    public static String string(JsonObject object, String key) {
        if (object == null || !object.has(key)) return "";
        JsonElement element = object.get(key);
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) return "";
        String value = element.getAsString();
        return value == null ? "" : value.trim();
    }

    /**
     * @return child url to load, or empty when a depot at this depth must fail.
     *         Null when {@code depots} is empty (a normal config).
     *         Depth 0 keeps a remembered child; deeper depots take the first child.
     *         Depth 2 or more is the third warehouse layer and is rejected.
     */
    public static String childToFetch(int depth, List<Depot> depots, String remembered) {
        if (depots == null || depots.isEmpty()) return null;
        if (depth >= 2) return "";
        if (depth == 0 && remembered != null && remembered.length() > 0) {
            for (Depot depot : depots) {
                if (remembered.equals(depot.url)) return depot.url;
            }
        }
        return depots.get(0).url;
    }

    public static boolean isCycle(Set<String> seen, String url) {
        return url != null && seen != null && seen.contains(url);
    }

    public static String resolve(String baseUrl, String child) {
        if (isEmpty(child)) return "";
        String value = child.trim();
        if (value.startsWith("http://") || value.startsWith("https://")
                || value.startsWith("clan://") || value.startsWith("file://")) {
            return value;
        }
        if (isEmpty(baseUrl)) return value;
        try {
            return URI.create(baseUrl).resolve(value).toString();
        } catch (Throwable ignored) {
            return value;
        }
    }
}
