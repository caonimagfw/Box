package com.github.tvbox.osc.util;

import com.github.tvbox.osc.bean.Depot;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.orhanobut.hawk.Hawk;

import java.util.ArrayList;
import java.util.List;

/**
 * Named config history and the warehouse picked inside one subscription address.
 * Stored values stay strings so existing backup validation still accepts them.
 */
public final class ConfigStore {
    public static final int LIMIT = 20;

    private ConfigStore() {
    }

    public static final class Entry {
        public final String name;
        public final String url;

        public Entry(String name, String url) {
            this.name = name == null ? "" : name;
            this.url = url == null ? "" : url;
        }

        public String display() {
            if (name.trim().length() > 0) return name.trim();
            return url;
        }
    }

    public static Entry parse(String raw) {
        if (raw != null && raw.startsWith("{")) {
            try {
                JsonObject obj = JsonParser.parseString(raw).getAsJsonObject();
                return new Entry(Depot.string(obj, "name"), Depot.string(obj, "url"));
            } catch (Throwable ignored) {
            }
        }
        return new Entry("", raw == null ? "" : raw);
    }

    public static String encode(String name, String url) {
        JsonObject obj = new JsonObject();
        obj.addProperty("name", name == null ? "" : name.trim());
        obj.addProperty("url", url == null ? "" : url.trim());
        return obj.toString();
    }

    public static ArrayList<String> upsert(List<String> history, String name, String url) {
        ArrayList<String> next = new ArrayList<>();
        if (url == null || url.trim().length() == 0) {
            if (history != null) next.addAll(history);
            return next;
        }
        String cleanUrl = url.trim();
        String cleanName = name == null ? "" : name.trim();
        next.add(encode(cleanName, cleanUrl));
        if (history != null) {
            for (String raw : history) {
                if (next.size() >= LIMIT) break;
                Entry entry = parse(raw);
                if (cleanUrl.equals(entry.url)) continue;
                next.add(raw);
            }
        }
        return next;
    }

    public static void save(String name, String url) {
        if (url == null || url.trim().length() == 0) return;
        String clean = url.trim();
        Hawk.put(HawkConfig.API_URL, clean);
        ArrayList<String> history = Hawk.get(HawkConfig.API_HISTORY, new ArrayList<String>());
        Hawk.put(HawkConfig.API_HISTORY, upsert(history, name, clean));
    }

    public static String displayOf(String url) {
        if (url == null) return "";
        ArrayList<String> history = Hawk.get(HawkConfig.API_HISTORY, new ArrayList<String>());
        for (String raw : history) {
            Entry entry = parse(raw);
            if (url.equals(entry.url) && entry.name.trim().length() > 0) return entry.name.trim();
        }
        return url;
    }

    public static void saveDepot(String parent, List<Depot> depots) {
        ArrayList<String> lines = new ArrayList<>();
        if (depots != null) {
            for (Depot depot : depots) lines.add(encode(depot.name, depot.url));
        }
        Hawk.put(HawkConfig.API_DEPOT_SOURCE, parent == null ? "" : parent);
        Hawk.put(HawkConfig.API_DEPOT_LINES, lines);
        if (depots != null && !depots.isEmpty()) remember(parent, choose(parent, depots));
    }

    public static void clearDepot() {
        Hawk.put(HawkConfig.API_DEPOT_SOURCE, "");
        Hawk.put(HawkConfig.API_DEPOT_LINES, new ArrayList<String>());
    }

    public static String choose(String parent, List<Depot> depots) {
        String remembered = findPick(parent);
        if (remembered.length() > 0 && depots != null) {
            for (Depot depot : depots) {
                if (remembered.equals(depot.url)) return depot.url;
            }
        }
        if (depots == null || depots.isEmpty()) return "";
        return depots.get(0).url;
    }

    public static void remember(String parent, String child) {
        if (Depot.isEmpty(parent) || Depot.isEmpty(child)) return;
        ArrayList<String> picks = Hawk.get(HawkConfig.API_DEPOT_PICKS, new ArrayList<String>());
        ArrayList<String> next = new ArrayList<>();
        next.add(encodePick(parent, child));
        for (String raw : picks) {
            if (next.size() >= LIMIT) break;
            Entry entry = parse(raw);
            if (parent.equals(entry.name)) continue;
            next.add(raw);
        }
        Hawk.put(HawkConfig.API_DEPOT_PICKS, next);
    }

    public static String findPick(String parent) {
        ArrayList<String> picks = Hawk.get(HawkConfig.API_DEPOT_PICKS, new ArrayList<String>());
        for (String raw : picks) {
            Entry entry = parse(raw);
            if (parent != null && parent.equals(entry.name)) return entry.url;
        }
        return "";
    }

    public static String nextLoadUrl() {
        String api = Hawk.get(HawkConfig.API_URL, "");
        String source = Hawk.get(HawkConfig.API_DEPOT_SOURCE, "");
        if (api != null && api.equals(source)) {
            String picked = findPick(api);
            if (picked.length() > 0) return picked;
            ArrayList<String> lines = Hawk.get(HawkConfig.API_DEPOT_LINES, new ArrayList<String>());
            if (!lines.isEmpty()) return parse(lines.get(0)).url;
        }
        return api == null ? "" : api;
    }

    public static ArrayList<Entry> currentDepots() {
        ArrayList<Entry> out = new ArrayList<>();
        String api = Hawk.get(HawkConfig.API_URL, "");
        String source = Hawk.get(HawkConfig.API_DEPOT_SOURCE, "");
        if (api == null || !api.equals(source)) return out;
        ArrayList<String> lines = Hawk.get(HawkConfig.API_DEPOT_LINES, new ArrayList<String>());
        for (String raw : lines) out.add(parse(raw));
        return out;
    }

    private static String encodePick(String parent, String child) {
        JsonObject obj = new JsonObject();
        obj.addProperty("name", parent);
        obj.addProperty("url", child);
        return obj.toString();
    }
}
