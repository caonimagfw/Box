package com.github.tvbox.osc.api;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ApiConfigJarCachePolicyTest {

    @Test
    public void missingCacheNeverUsesCache() {
        assertFalse(ApiConfig.shouldUseCachedJar(true, false, true, false, false, "abc", "abc"));
        assertFalse(ApiConfig.shouldUseCachedJar(false, true, true, false, false, "", ""));
    }

    @Test
    public void forceRefreshSkipsSevenDayCacheWhenNoMd5() {
        // Normal load within 7 days uses disk cache
        assertTrue(ApiConfig.shouldUseCachedJar(false, false, true, true, false, "", ""));
        // Force refresh without MD5 must bypass disk cache and re-download
        assertFalse(ApiConfig.shouldUseCachedJar(false, true, true, true, false, "", ""));
        assertFalse(ApiConfig.shouldUseCachedJar(true, true, true, true, false, "", ""));
    }

    @Test
    public void forceRefreshWithMd5ReusesOnlyWhenMd5Matches() {
        assertTrue(ApiConfig.shouldUseCachedJar(false, true, true, true, true, "ABCDEF", "abcdef"));
        assertFalse(ApiConfig.shouldUseCachedJar(false, true, true, true, false, "newmd5", "oldmd5"));
        // Even if useCache=true, forceRefresh must still verify MD5
        assertFalse(ApiConfig.shouldUseCachedJar(true, true, true, true, false, "newmd5", "oldmd5"));
    }

    @Test
    public void normalLoadRespectsSevenDayExpiryAndJarCacheFlag() {
        assertFalse(ApiConfig.shouldUseCachedJar(false, false, true, true, true, "", ""));
        assertFalse(ApiConfig.shouldUseCachedJar(false, false, false, true, false, "", ""));
        assertTrue(ApiConfig.shouldUseCachedJar(true, false, false, true, true, "", ""));
    }
}
