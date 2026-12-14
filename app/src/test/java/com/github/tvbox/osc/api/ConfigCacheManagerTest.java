package com.github.tvbox.osc.api;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ConfigCacheManagerTest {
    private static final String ROOT_URL = "https://example.com/root.json";
    private static final String CHILD_A = "https://example.com/child_a.json";
    private static final String CHILD_B = "https://example.com/child_b.json";

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private static String siteJson(String key) {
        return "{\"sites\":[{\"key\":\"" + key + "\",\"name\":\"Site " + key
                + "\",\"type\":3,\"api\":\"csp_" + key + "\"}]}";
    }

    private static String depotJson(String urlA, String urlB) {
        return "{\"urls\":["
                + "{\"name\":\"A\",\"url\":\"" + urlA + "\"},"
                + "{\"name\":\"B\",\"url\":\"" + urlB + "\"}"
                + "]}";
    }

    private static final class FakeClock implements ConfigCacheManager.Clock {
        final AtomicLong now;

        FakeClock(long initialMs) {
            this.now = new AtomicLong(initialMs);
        }

        @Override
        public long nowMs() {
            return now.get();
        }
    }

    private static final class CountingFetcher implements ConfigCacheManager.Fetcher {
        final Map<String, String> responses = new HashMap<>();
        final Map<String, Exception> failures = new HashMap<>();
        final Map<String, AtomicInteger> counts = new HashMap<>();

        void put(String url, String body) {
            failures.remove(url);
            responses.put(url, body);
        }

        void fail(String url, Exception ex) {
            failures.put(url, ex);
        }

        int count(String url) {
            AtomicInteger c = counts.get(url);
            return c == null ? 0 : c.get();
        }

        @Override
        public String fetch(String url) throws Exception {
            AtomicInteger c = counts.get(url);
            if (c == null) {
                c = new AtomicInteger(0);
                counts.put(url, c);
            }
            c.incrementAndGet();
            if (failures.containsKey(url)) {
                throw failures.get(url);
            }
            if (!responses.containsKey(url)) {
                throw new IOException("404 " + url);
            }
            return responses.get(url);
        }
    }

    private static final class MapPickProvider implements ConfigCacheManager.PickProvider {
        final Map<String, String> picks = new HashMap<>();

        @Override
        public String findPick(String rootUrl) {
            String p = picks.get(rootUrl);
            return p == null ? "" : p;
        }
    }

    @Test
    public void singleSourceTtlBoundaryBeforeAndAt720Hours() throws Exception {
        long t0 = 1_700_000_000_000L;
        FakeClock clock = new FakeClock(t0);
        CountingFetcher fetcher = new CountingFetcher();
        fetcher.put(ROOT_URL, siteJson("s1"));
        ConfigCacheManager mgr = new ConfigCacheManager(tempFolder.newFolder("base"), clock, null);

        // First load -> 1 network request
        long g1 = mgr.nextGeneration();
        ConfigCacheManager.ResolutionResult r1 = mgr.resolve(ROOT_URL, ConfigCacheManager.LoadMode.NORMAL, g1, fetcher, null);
        assertEquals(ConfigCacheManager.Status.SUCCESS, r1.status);
        assertTrue(r1.refreshedFromNetwork);
        assertEquals(1, fetcher.count(ROOT_URL));

        // 1 ms before 30 days -> 0 network requests
        clock.now.set(t0 + ConfigCacheManager.TTL_MS - 1L);
        long g2 = mgr.nextGeneration();
        ConfigCacheManager.ResolutionResult r2 = mgr.resolve(ROOT_URL, ConfigCacheManager.LoadMode.NORMAL, g2, fetcher, null);
        assertEquals(ConfigCacheManager.Status.SUCCESS, r2.status);
        assertFalse(r2.refreshedFromNetwork);
        assertEquals(1, fetcher.count(ROOT_URL));

        // Exactly 30 days (720h) -> refreshes once
        clock.now.set(t0 + ConfigCacheManager.TTL_MS);
        fetcher.put(ROOT_URL, siteJson("s2"));
        long g3 = mgr.nextGeneration();
        ConfigCacheManager.ResolutionResult r3 = mgr.resolve(ROOT_URL, ConfigCacheManager.LoadMode.NORMAL, g3, fetcher, null);
        assertEquals(ConfigCacheManager.Status.SUCCESS, r3.status);
        assertTrue(r3.refreshedFromNetwork);
        assertTrue(r3.finalStrippedJson.contains("s2"));
        assertEquals(2, fetcher.count(ROOT_URL));
    }

    @Test
    public void rootFreshChildExpiredRefreshesOnlyChild() throws Exception {
        long t0 = 1_700_000_000_000L;
        FakeClock clock = new FakeClock(t0);
        CountingFetcher fetcher = new CountingFetcher();
        fetcher.put(ROOT_URL, depotJson(CHILD_A, CHILD_B));
        fetcher.put(CHILD_A, siteJson("a1"));
        fetcher.put(CHILD_B, siteJson("b1"));

        MapPickProvider picks = new MapPickProvider();
        picks.picks.put(ROOT_URL, CHILD_A);

        File baseDir = tempFolder.newFolder("depot");
        ConfigCacheManager mgr = new ConfigCacheManager(baseDir, clock, null);

        // Initial load fetches root + child A
        assertEquals(ConfigCacheManager.Status.SUCCESS,
                mgr.resolve(ROOT_URL, ConfigCacheManager.LoadMode.NORMAL, mgr.nextGeneration(), fetcher, picks).status);
        assertEquals(1, fetcher.count(ROOT_URL));
        assertEquals(1, fetcher.count(CHILD_A));
        assertEquals(0, fetcher.count(CHILD_B));

        // Advance 10 days and switch to child B -> root hits cache, child B fetched at t0 + 10d
        long tenDays = 10L * 24L * 60L * 60L * 1000L;
        clock.now.set(t0 + tenDays);
        picks.picks.put(ROOT_URL, CHILD_B);
        assertEquals(ConfigCacheManager.Status.SUCCESS,
                mgr.resolve(ROOT_URL, ConfigCacheManager.LoadMode.NORMAL, mgr.nextGeneration(), fetcher, picks).status);
        assertEquals(1, fetcher.count(ROOT_URL));
        assertEquals(1, fetcher.count(CHILD_B));

        // Force-refresh root + child B at t0 + 25d, then switch back to child A at t0 + 30d:
        // root is fresh (5d old), child A is expired (30d old) -> only child A fetched!
        clock.now.set(t0 + 25L * 24L * 60L * 60L * 1000L);
        assertEquals(ConfigCacheManager.Status.SUCCESS,
                mgr.resolve(ROOT_URL, ConfigCacheManager.LoadMode.FORCE_REFRESH, mgr.nextGeneration(), fetcher, picks).status);
        assertEquals(2, fetcher.count(ROOT_URL));
        assertEquals(2, fetcher.count(CHILD_B));
        assertEquals(1, fetcher.count(CHILD_A)); // unselected child untouched

        clock.now.set(t0 + ConfigCacheManager.TTL_MS);
        picks.picks.put(ROOT_URL, CHILD_A);
        fetcher.put(CHILD_A, siteJson("a2"));
        ConfigCacheManager.ResolutionResult res =
                mgr.resolve(ROOT_URL, ConfigCacheManager.LoadMode.NORMAL, mgr.nextGeneration(), fetcher, picks);
        assertEquals(ConfigCacheManager.Status.SUCCESS, res.status);
        assertEquals(2, fetcher.count(ROOT_URL)); // root still fresh!
        assertEquals(2, fetcher.count(CHILD_A)); // only expired child refreshed!
        assertTrue(res.finalStrippedJson.contains("a2"));
    }

    @Test
    public void forceRefreshFailsRollsBackWithoutRenewingTimestamp() throws Exception {
        long t0 = 1_700_000_000_000L;
        FakeClock clock = new FakeClock(t0);
        CountingFetcher fetcher = new CountingFetcher();
        fetcher.put(ROOT_URL, depotJson(CHILD_A, CHILD_B));
        fetcher.put(CHILD_A, siteJson("goodA"));
        MapPickProvider picks = new MapPickProvider();
        picks.picks.put(ROOT_URL, CHILD_A);

        File baseDir = tempFolder.newFolder("rollback");
        ConfigCacheManager mgr = new ConfigCacheManager(baseDir, clock, null);
        assertEquals(ConfigCacheManager.Status.SUCCESS,
                mgr.resolve(ROOT_URL, ConfigCacheManager.LoadMode.NORMAL, mgr.nextGeneration(), fetcher, picks).status);

        // 1. Timeout on child during force refresh -> fallback to goodA, timestamps unchanged
        clock.now.set(t0 + 5_000L);
        fetcher.fail(CHILD_A, new IOException("timeout"));
        ConfigCacheManager.ResolutionResult rTimeout =
                mgr.resolve(ROOT_URL, ConfigCacheManager.LoadMode.FORCE_REFRESH, mgr.nextGeneration(), fetcher, picks);
        assertEquals(ConfigCacheManager.Status.FALLBACK_USED, rTimeout.status);
        assertTrue(rTimeout.finalStrippedJson.contains("goodA"));
        assertEquals(t0, mgr.readSnapshot(ROOT_URL).nodes.get(CHILD_A).savedAtMs);

        // 2. HTTP 200 but invalid site config (missing required api field) -> fallback, timestamps unchanged
        fetcher.put(CHILD_A, "{\"sites\":[{\"key\":\"bad\",\"type\":3}]}");
        ConfigCacheManager.ResolutionResult rInvalid =
                mgr.resolve(ROOT_URL, ConfigCacheManager.LoadMode.FORCE_REFRESH, mgr.nextGeneration(), fetcher, picks);
        assertEquals(ConfigCacheManager.Status.FALLBACK_USED, rInvalid.status);
        assertTrue(rInvalid.finalStrippedJson.contains("goodA"));
        assertEquals(t0, mgr.readSnapshot(ROOT_URL).nodes.get(CHILD_A).savedAtMs);

        // 3. Cycle in child -> fallback
        fetcher.put(CHILD_A, depotJson(ROOT_URL, CHILD_B));
        ConfigCacheManager.ResolutionResult rCycle =
                mgr.resolve(ROOT_URL, ConfigCacheManager.LoadMode.FORCE_REFRESH, mgr.nextGeneration(), fetcher, picks);
        assertEquals(ConfigCacheManager.Status.FALLBACK_USED, rCycle.status);
        assertTrue(rCycle.finalStrippedJson.contains("goodA"));

        // 4. Restart simulation (new manager) still reads intact chain from disk
        ConfigCacheManager restarted = new ConfigCacheManager(baseDir, clock, null);
        ConfigCacheManager.ResolutionResult rRestart =
                restarted.resolve(ROOT_URL, ConfigCacheManager.LoadMode.NORMAL, restarted.nextGeneration(), fetcher, picks);
        assertEquals(ConfigCacheManager.Status.SUCCESS, rRestart.status);
        assertFalse(rRestart.refreshedFromNetwork);
        assertTrue(rRestart.finalStrippedJson.contains("goodA"));
    }

    @Test
    public void writeFailureKeepsPreviousSnapshotIntact() throws Exception {
        long t0 = 1_700_000_000_000L;
        FakeClock clock = new FakeClock(t0);
        CountingFetcher fetcher = new CountingFetcher();
        fetcher.put(ROOT_URL, siteJson("v1"));

        File baseDir = tempFolder.newFolder("writefail");
        ConfigCacheManager mgrOk = new ConfigCacheManager(baseDir, clock, null);
        assertEquals(ConfigCacheManager.Status.SUCCESS,
                mgrOk.resolve(ROOT_URL, ConfigCacheManager.LoadMode.NORMAL, mgrOk.nextGeneration(), fetcher, null).status);

        // Inject write interruption on refresh
        ConfigCacheManager mgrFailWrite = new ConfigCacheManager(baseDir, clock, new ConfigCacheManager.SnapshotWriter() {
            @Override
            public void writeAtomically(File target, byte[] data) throws IOException {
                throw new IOException("disk full");
            }
        });
        clock.now.set(t0 + ConfigCacheManager.TTL_MS);
        fetcher.put(ROOT_URL, siteJson("v2"));
        ConfigCacheManager.ResolutionResult res =
                mgrFailWrite.resolve(ROOT_URL, ConfigCacheManager.LoadMode.NORMAL, mgrFailWrite.nextGeneration(), fetcher, null);
        assertEquals(ConfigCacheManager.Status.FALLBACK_USED, res.status);
        assertTrue(res.finalStrippedJson.contains("v1"));
        assertEquals(t0, mgrFailWrite.readSnapshot(ROOT_URL).nodes.get(ROOT_URL).savedAtMs);
    }

    @Test
    public void legacyMd5CacheHonorsOriginalLastModified() throws Exception {
        long t0 = 1_700_000_000_000L;
        File baseDir = tempFolder.newFolder("legacy");
        File legacyFile = new File(baseDir, ConfigCacheManager.md5Hex(ROOT_URL));
        FileOutputStream fos = new FileOutputStream(legacyFile);
        try {
            fos.write(siteJson("legacySite").getBytes(StandardCharsets.UTF_8));
        } finally {
            fos.close();
        }
        assertTrue(legacyFile.setLastModified(t0));

        CountingFetcher fetcher = new CountingFetcher();
        fetcher.put(ROOT_URL, siteJson("newSite"));
        FakeClock clock = new FakeClock(t0 + ConfigCacheManager.TTL_MS - 1_000L);
        ConfigCacheManager mgr = new ConfigCacheManager(baseDir, clock, null);

        // Within 30 days of legacy lastModified -> 0 network requests
        ConfigCacheManager.ResolutionResult r1 =
                mgr.resolve(ROOT_URL, ConfigCacheManager.LoadMode.NORMAL, mgr.nextGeneration(), fetcher, null);
        assertEquals(ConfigCacheManager.Status.SUCCESS, r1.status);
        assertFalse(r1.refreshedFromNetwork);
        assertTrue(r1.finalStrippedJson.contains("legacySite"));
        assertEquals(0, fetcher.count(ROOT_URL));

        // After 30 days from legacy lastModified -> refreshes from network
        clock.now.set(t0 + ConfigCacheManager.TTL_MS + 1_000L);
        ConfigCacheManager.ResolutionResult r2 =
                mgr.resolve(ROOT_URL, ConfigCacheManager.LoadMode.NORMAL, mgr.nextGeneration(), fetcher, null);
        assertEquals(ConfigCacheManager.Status.SUCCESS, r2.status);
        assertTrue(r2.refreshedFromNetwork);
        assertTrue(r2.finalStrippedJson.contains("newSite"));
        assertEquals(1, fetcher.count(ROOT_URL));
    }

    @Test
    public void localConfigAlwaysReloadsWhileRemoteChildUsesTtl() throws Exception {
        String localRoot = "clan://localhost/tvbox/root.json";
        long t0 = 1_700_000_000_000L;
        FakeClock clock = new FakeClock(t0);
        CountingFetcher fetcher = new CountingFetcher();
        fetcher.put(localRoot, depotJson(CHILD_A, CHILD_B));
        fetcher.put(CHILD_A, siteJson("remoteChild"));

        ConfigCacheManager mgr = new ConfigCacheManager(tempFolder.newFolder("local"), clock, null);
        assertEquals(ConfigCacheManager.Status.SUCCESS,
                mgr.resolve(localRoot, ConfigCacheManager.LoadMode.NORMAL, mgr.nextGeneration(), fetcher, null).status);
        assertEquals(1, fetcher.count(localRoot));
        assertEquals(1, fetcher.count(CHILD_A));

        // Immediate reload: local root re-read (count=2), remote child hits cache (count=1)
        clock.now.set(t0 + 1_000L);
        assertEquals(ConfigCacheManager.Status.SUCCESS,
                mgr.resolve(localRoot, ConfigCacheManager.LoadMode.NORMAL, mgr.nextGeneration(), fetcher, null).status);
        assertEquals(2, fetcher.count(localRoot));
        assertEquals(1, fetcher.count(CHILD_A));
    }

    @Test
    public void staleGenerationDoesNotCommitOrOverwrite() throws Exception {
        long t0 = 1_700_000_000_000L;
        FakeClock clock = new FakeClock(t0);
        CountingFetcher fetcher = new CountingFetcher();
        fetcher.put(ROOT_URL, siteJson("late"));

        ConfigCacheManager mgr = new ConfigCacheManager(tempFolder.newFolder("stale"), clock, null);
        long oldGen = mgr.nextGeneration();
        long newerGen = mgr.nextGeneration();
        assertTrue(newerGen > oldGen);

        ConfigCacheManager.ResolutionResult res =
                mgr.resolve(ROOT_URL, ConfigCacheManager.LoadMode.NORMAL, oldGen, fetcher, null);
        assertEquals(ConfigCacheManager.Status.STALE, res.status);
        assertFalse(mgr.snapshotFileFor(ROOT_URL).exists());
    }
}
