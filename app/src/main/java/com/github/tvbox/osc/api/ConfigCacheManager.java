package com.github.tvbox.osc.api;

import com.github.tvbox.osc.bean.Depot;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Per-root remote config snapshot cache with 30-day TTL, whole-chain validation,
 * atomic persistence, legacy cache fallback, and read-only failure rollback.
 */
public class ConfigCacheManager {
    public static final long TTL_MS = 30L * 24L * 60L * 60L * 1000L; // 720 hours
    private static final int SNAPSHOT_VERSION = 1;
    private static final String SNAPSHOT_DIR = "config_snapshots";
    private static final char[] HEX_DIGITS = {
            '0', '1', '2', '3', '4', '5', '6', '7',
            '8', '9', 'a', 'b', 'c', 'd', 'e', 'f'
    };

    public enum LoadMode {
        NORMAL,
        FORCE_REFRESH
    }

    public enum Status {
        SUCCESS,
        FALLBACK_USED,
        STALE,
        ERROR
    }

    public interface Clock {
        long nowMs();
    }

    public interface Fetcher {
        String fetch(String url) throws Exception;
    }

    public interface PickProvider {
        String findPick(String rootUrl);
    }

    public interface SnapshotWriter {
        void writeAtomically(File target, byte[] data) throws IOException;
    }

    public static final class CachedNode {
        public final long savedAtMs;
        public final String content;

        public CachedNode(long savedAtMs, String content) {
            this.savedAtMs = savedAtMs;
            this.content = content;
        }
    }

    public static final class Snapshot {
        public final String rootUrl;
        public final Map<String, CachedNode> nodes;

        public Snapshot(String rootUrl, Map<String, CachedNode> nodes) {
            this.rootUrl = rootUrl;
            this.nodes = nodes;
        }
    }

    public static final class ResolutionResult {
        public final Status status;
        public final String rootUrl;
        public final String activeUrl;
        public final String finalStrippedJson;
        public final List<Depot> rootDepots;
        public final boolean refreshedFromNetwork;
        public final String errorMessage;

        private ResolutionResult(Status status, String rootUrl, String activeUrl,
                                 String finalStrippedJson, List<Depot> rootDepots,
                                 boolean refreshedFromNetwork, String errorMessage) {
            this.status = status;
            this.rootUrl = rootUrl;
            this.activeUrl = activeUrl;
            this.finalStrippedJson = finalStrippedJson;
            this.rootDepots = rootDepots != null ? rootDepots : Collections.<Depot>emptyList();
            this.refreshedFromNetwork = refreshedFromNetwork;
            this.errorMessage = errorMessage == null ? "" : errorMessage;
        }

        public static ResolutionResult success(String rootUrl, String activeUrl, String strippedJson,
                                               List<Depot> rootDepots, boolean refreshedFromNetwork) {
            return new ResolutionResult(Status.SUCCESS, rootUrl, activeUrl, strippedJson,
                    rootDepots, refreshedFromNetwork, "");
        }

        public static ResolutionResult fallback(String rootUrl, String activeUrl, String strippedJson,
                                                List<Depot> rootDepots, String errorMessage) {
            return new ResolutionResult(Status.FALLBACK_USED, rootUrl, activeUrl, strippedJson,
                    rootDepots, false, errorMessage);
        }

        public static ResolutionResult stale(String rootUrl) {
            return new ResolutionResult(Status.STALE, rootUrl, "", "", Collections.<Depot>emptyList(), false, "");
        }

        public static ResolutionResult error(String rootUrl, String errorMessage) {
            return new ResolutionResult(Status.ERROR, rootUrl, "", "", Collections.<Depot>emptyList(), false, errorMessage);
        }
    }

    private static final class ChainDraft {
        String activeUrl = "";
        String finalStrippedJson = "";
        List<Depot> rootDepots = Collections.emptyList();
        final Map<String, String> updatedRemoteNodes = new LinkedHashMap<>();
    }

    private final File baseDir;
    private final File snapshotDir;
    private final Clock clock;
    private final SnapshotWriter writer;
    private final Object commitLock = new Object();
    private final AtomicLong generation = new AtomicLong(0);
    private final Gson gson = new Gson();

    public ConfigCacheManager(File baseDir) {
        this(baseDir, new Clock() {
            @Override
            public long nowMs() {
                return System.currentTimeMillis();
            }
        }, new DefaultSnapshotWriter());
    }

    public ConfigCacheManager(File baseDir, Clock clock, SnapshotWriter writer) {
        this.baseDir = baseDir;
        this.snapshotDir = new File(baseDir, SNAPSHOT_DIR);
        this.clock = clock;
        this.writer = writer != null ? writer : new DefaultSnapshotWriter();
    }

    public long nextGeneration() {
        return generation.incrementAndGet();
    }

    public long currentGeneration() {
        return generation.get();
    }

    public static boolean isFresh(long savedAtMs, long nowMs) {
        return savedAtMs > 0L && nowMs >= savedAtMs && (nowMs - savedAtMs) < TTL_MS;
    }

    public static boolean isLocalUrl(String url) {
        if (url == null) return false;
        String trimmed = url.trim();
        return trimmed.startsWith("file://")
                || trimmed.startsWith("clan://localhost/")
                || trimmed.equals("clan://localhost");
    }

    public static String md5Hex(String text) {
        if (text == null) return "";
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(text.getBytes(StandardCharsets.UTF_8));
            char[] out = new char[digest.length * 2];
            int k = 0;
            for (byte b : digest) {
                out[k++] = HEX_DIGITS[(b >>> 4) & 0x0f];
                out[k++] = HEX_DIGITS[b & 0x0f];
            }
            return new String(out);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("MD5 algorithm unavailable", e);
        }
    }

    public File snapshotFileFor(String rootUrl) {
        return new File(snapshotDir, md5Hex(rootUrl) + ".json");
    }

    public File legacyFileFor(String url) {
        return new File(baseDir, md5Hex(url));
    }

    /**
     * Validates a stripped site config JSON against required fields consumed by ApiConfig.parseJson.
     */
    public static boolean isValidSiteConfig(JsonObject infoJson) {
        if (infoJson == null) return false;
        JsonArray sites;
        if (infoJson.has("video")) {
            if (!infoJson.get("video").isJsonObject()) return false;
            JsonObject video = infoJson.getAsJsonObject("video");
            if (!video.has("sites") || !video.get("sites").isJsonArray()) return false;
            sites = video.getAsJsonArray("sites");
        } else if (infoJson.has("sites") && infoJson.get("sites").isJsonArray()) {
            sites = infoJson.getAsJsonArray("sites");
        } else {
            return false;
        }

        for (JsonElement elem : sites) {
            if (elem == null || !elem.isJsonObject()) return false;
            JsonObject obj = elem.getAsJsonObject();
            if (!hasNonEmptyString(obj, "key")) return false;
            if (!hasInt(obj, "type")) return false;
            if (!hasNonEmptyString(obj, "api")) return false;
        }

        if (infoJson.has("parses")) {
            if (!infoJson.get("parses").isJsonArray()) return false;
            for (JsonElement elem : infoJson.getAsJsonArray("parses")) {
                if (elem == null || !elem.isJsonObject()) return false;
                JsonObject obj = elem.getAsJsonObject();
                if (!hasString(obj, "name") || !hasString(obj, "url")) return false;
                if (obj.has("ext") && !obj.get("ext").isJsonObject()) return false;
            }
        }
        return true;
    }

    private static boolean hasNonEmptyString(JsonObject obj, String key) {
        if (!hasString(obj, key)) return false;
        return !obj.get(key).getAsString().trim().isEmpty();
    }

    private static boolean hasString(JsonObject obj, String key) {
        return obj.has(key)
                && obj.get(key) != null
                && obj.get(key).isJsonPrimitive()
                && obj.get(key).getAsJsonPrimitive().isString();
    }

    private static boolean hasInt(JsonObject obj, String key) {
        if (!obj.has(key) || obj.get(key) == null || !obj.get(key).isJsonPrimitive()) {
            return false;
        }
        try {
            obj.get(key).getAsInt();
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public ResolutionResult resolve(String rootUrl, LoadMode mode, long requestGen,
                                    Fetcher fetcher, PickProvider pickProvider) {
        if (rootUrl == null || rootUrl.trim().isEmpty()) {
            return ResolutionResult.error("", "源地址为空");
        }
        if (requestGen != generation.get()) {
            return ResolutionResult.stale(rootUrl);
        }

        Snapshot existingSnapshot = readSnapshot(rootUrl);
        long startNowMs = clock.nowMs();
        ChainDraft draft = new ChainDraft();

        try {
            resolveNode(rootUrl, rootUrl, 0, new HashSet<String>(), mode, startNowMs,
                    existingSnapshot, fetcher, pickProvider, draft, false);
        } catch (Throwable primaryFailure) {
            if (requestGen != generation.get()) {
                return ResolutionResult.stale(rootUrl);
            }
            String errMsg = primaryFailure.getMessage() != null && !primaryFailure.getMessage().isEmpty()
                    ? primaryFailure.getMessage()
                    : "解析配置失败";
            return tryReadOnlyFallback(rootUrl, requestGen, existingSnapshot, fetcher, pickProvider, errMsg);
        }

        synchronized (commitLock) {
            if (requestGen != generation.get()) {
                return ResolutionResult.stale(rootUrl);
            }
            if (!draft.updatedRemoteNodes.isEmpty()) {
                try {
                    commitSnapshot(rootUrl, existingSnapshot, draft.updatedRemoteNodes, clock.nowMs());
                } catch (Throwable writeFailure) {
                    String errMsg = writeFailure.getMessage() != null && !writeFailure.getMessage().isEmpty()
                            ? writeFailure.getMessage()
                            : "写入配置缓存失败";
                    return tryReadOnlyFallback(rootUrl, requestGen, existingSnapshot, fetcher, pickProvider, errMsg);
                }
            }
            return ResolutionResult.success(
                    rootUrl,
                    draft.activeUrl,
                    draft.finalStrippedJson,
                    draft.rootDepots,
                    !draft.updatedRemoteNodes.isEmpty()
            );
        }
    }

    private ResolutionResult tryReadOnlyFallback(String rootUrl, long requestGen,
                                                 Snapshot existingSnapshot,
                                                 Fetcher fetcher, PickProvider pickProvider,
                                                 String errMsg) {
        if (requestGen != generation.get()) {
            return ResolutionResult.stale(rootUrl);
        }
        ChainDraft fallbackDraft = new ChainDraft();
        try {
            // Fresh cycle-detection set; read-only from existing cache (no remote network calls, no TTL renewal).
            resolveNode(rootUrl, rootUrl, 0, new HashSet<String>(), LoadMode.NORMAL, clock.nowMs(),
                    existingSnapshot, fetcher, pickProvider, fallbackDraft, true);
            if (requestGen != generation.get()) {
                return ResolutionResult.stale(rootUrl);
            }
            return ResolutionResult.fallback(
                    rootUrl,
                    fallbackDraft.activeUrl,
                    fallbackDraft.finalStrippedJson,
                    fallbackDraft.rootDepots,
                    errMsg
            );
        } catch (Throwable ignored) {
            return ResolutionResult.error(rootUrl, errMsg);
        }
    }

    private void resolveNode(String rootUrl, String fetchUrl, int depth, Set<String> seen,
                             LoadMode mode, long nowMs, Snapshot snapshot,
                             Fetcher fetcher, PickProvider pickProvider,
                             ChainDraft draft, boolean readOnlyFallback) throws Exception {
        if (fetchUrl == null || fetchUrl.trim().isEmpty()) {
            throw new IllegalArgumentException("源地址为空");
        }
        if (Depot.isCycle(seen, fetchUrl)) {
            throw new IllegalStateException("解析配置失败");
        }
        seen.add(fetchUrl);

        boolean local = isLocalUrl(fetchUrl);
        String rawContent = null;
        boolean fetchedRemotely = false;

        if (local) {
            rawContent = fetcher.fetch(fetchUrl);
            if (rawContent == null || rawContent.trim().isEmpty()) {
                throw new IOException("本地配置为空");
            }
        } else {
            CachedNode cached = findCachedNode(snapshot, fetchUrl);
            if (readOnlyFallback) {
                if (cached == null || cached.content == null || cached.content.trim().isEmpty()) {
                    throw new IOException("无可用缓存");
                }
                rawContent = cached.content;
            } else {
                boolean canUseCache = mode == LoadMode.NORMAL
                        && cached != null
                        && isFresh(cached.savedAtMs, nowMs)
                        && isStructurallyUsable(cached.content, fetchUrl);
                if (canUseCache) {
                    rawContent = cached.content;
                } else {
                    rawContent = fetcher.fetch(fetchUrl);
                    if (rawContent == null || rawContent.trim().isEmpty()) {
                        throw new IOException("拉取配置为空");
                    }
                    fetchedRemotely = true;
                }
            }
        }

        String stripped = JsonCommentStripper.strip(rawContent);
        JsonObject info = parseObject(stripped);
        if (info == null) {
            throw new IllegalArgumentException("解析配置失败");
        }

        List<Depot> depots = Depot.from(info, fetchUrl);
        if (!depots.isEmpty()) {
            String remembered = (depth == 0 && pickProvider != null) ? pickProvider.findPick(rootUrl) : "";
            String child = Depot.childToFetch(depth, depots, remembered);
            if (child == null || child.isEmpty()) {
                throw new IllegalArgumentException("解析配置失败");
            }
            if (depth == 0) {
                draft.rootDepots = depots;
            }
            if (fetchedRemotely) {
                draft.updatedRemoteNodes.put(fetchUrl, rawContent);
            }
            resolveNode(rootUrl, child, depth + 1, seen, mode, nowMs,
                    snapshot, fetcher, pickProvider, draft, readOnlyFallback);
            return;
        }

        if (!isValidSiteConfig(info)) {
            throw new IllegalArgumentException("解析配置失败");
        }

        if (fetchedRemotely) {
            draft.updatedRemoteNodes.put(fetchUrl, rawContent);
        }
        draft.activeUrl = fetchUrl;
        draft.finalStrippedJson = stripped;
    }

    private boolean isStructurallyUsable(String rawContent, String fetchUrl) {
        try {
            String stripped = JsonCommentStripper.strip(rawContent);
            JsonObject info = parseObject(stripped);
            if (info == null) return false;
            List<Depot> depots = Depot.from(info, fetchUrl);
            if (!depots.isEmpty()) return true;
            return isValidSiteConfig(info);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private JsonObject parseObject(String strippedJson) {
        try {
            JsonElement elem = JsonParser.parseString(strippedJson);
            return (elem != null && elem.isJsonObject()) ? elem.getAsJsonObject() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private CachedNode findCachedNode(Snapshot snapshot, String url) {
        if (snapshot != null && snapshot.nodes.containsKey(url)) {
            return snapshot.nodes.get(url);
        }
        // Backward compatibility: read legacy MD5 file only when absent from new snapshot, keeping lastModified.
        File legacy = legacyFileFor(url);
        if (legacy.exists() && legacy.isFile()) {
            try {
                String content = readFileUtf8(legacy);
                long lastMod = legacy.lastModified();
                if (content != null && !content.trim().isEmpty() && lastMod > 0L) {
                    return new CachedNode(lastMod, content);
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    public Snapshot readSnapshot(String rootUrl) {
        File file = snapshotFileFor(rootUrl);
        Snapshot primary = parseSnapshotFile(rootUrl, file);
        if (primary != null) {
            return primary;
        }
        File bak = new File(file.getAbsolutePath() + ".bak");
        Snapshot backup = parseSnapshotFile(rootUrl, bak);
        if (backup != null) {
            return backup;
        }
        return new Snapshot(rootUrl, new HashMap<String, CachedNode>());
    }

    private Snapshot parseSnapshotFile(String rootUrl, File target) {
        if (target == null || !target.exists() || !target.isFile()) {
            return null;
        }
        try {
            String raw = readFileUtf8(target);
            JsonElement elem = JsonParser.parseString(raw);
            if (elem == null || !elem.isJsonObject()) {
                return null;
            }
            JsonObject obj = elem.getAsJsonObject();
            Map<String, CachedNode> nodes = new HashMap<>();
            if (obj.has("nodes") && obj.get("nodes").isJsonObject()) {
                JsonObject nodesObj = obj.getAsJsonObject("nodes");
                for (Map.Entry<String, JsonElement> entry : nodesObj.entrySet()) {
                    if (entry.getValue() == null || !entry.getValue().isJsonObject()) continue;
                    JsonObject nodeObj = entry.getValue().getAsJsonObject();
                    long savedAtMs = nodeObj.has("savedAtMs") ? nodeObj.get("savedAtMs").getAsLong() : 0L;
                    String content = nodeObj.has("content") ? nodeObj.get("content").getAsString() : "";
                    if (savedAtMs > 0L && content != null && !content.isEmpty()) {
                        nodes.put(entry.getKey(), new CachedNode(savedAtMs, content));
                    }
                }
            }
            return new Snapshot(rootUrl, nodes);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void commitSnapshot(String rootUrl, Snapshot previous,
                                Map<String, String> updatedNodes, long commitNowMs) throws IOException {
        Map<String, CachedNode> merged = new LinkedHashMap<>();
        if (previous != null && previous.nodes != null) {
            merged.putAll(previous.nodes);
        }
        for (Map.Entry<String, String> entry : updatedNodes.entrySet()) {
            merged.put(entry.getKey(), new CachedNode(commitNowMs, entry.getValue()));
        }

        JsonObject root = new JsonObject();
        root.addProperty("version", SNAPSHOT_VERSION);
        root.addProperty("rootUrl", rootUrl);
        JsonObject nodesObj = new JsonObject();
        for (Map.Entry<String, CachedNode> entry : merged.entrySet()) {
            JsonObject nodeObj = new JsonObject();
            nodeObj.addProperty("savedAtMs", entry.getValue().savedAtMs);
            nodeObj.addProperty("content", entry.getValue().content);
            nodesObj.add(entry.getKey(), nodeObj);
        }
        root.add("nodes", nodesObj);

        byte[] payload = gson.toJson(root).getBytes(StandardCharsets.UTF_8);
        writer.writeAtomically(snapshotFileFor(rootUrl), payload);
    }

    private static String readFileUtf8(File file) throws IOException {
        FileInputStream fis = new FileInputStream(file);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) != -1) {
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            fis.close();
        }
    }

    public static final class DefaultSnapshotWriter implements SnapshotWriter {
        @Override
        public void writeAtomically(File target, byte[] data) throws IOException {
            File parent = target.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                throw new IOException("Unable to create snapshot dir: " + parent.getAbsolutePath());
            }
            File tmp = new File(target.getAbsolutePath() + ".tmp");
            File bak = new File(target.getAbsolutePath() + ".bak");

            FileOutputStream fos = new FileOutputStream(tmp);
            try {
                fos.write(data);
                fos.flush();
                fos.getFD().sync();
            } finally {
                fos.close();
            }

            if (target.exists()) {
                if (bak.exists() && !bak.delete()) {
                    throw new IOException("Unable to delete old backup: " + bak.getAbsolutePath());
                }
                if (!target.renameTo(bak)) {
                    tmp.delete();
                    throw new IOException("Unable to backup snapshot: " + target.getAbsolutePath());
                }
            }

            if (!tmp.renameTo(target)) {
                if (bak.exists()) {
                    bak.renameTo(target);
                }
                tmp.delete();
                throw new IOException("Unable to replace snapshot: " + target.getAbsolutePath());
            }

            if (bak.exists()) {
                bak.delete();
            }
        }
    }
}
