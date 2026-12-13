package com.github.tvbox.osc.util;

import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AdBlockerHostTest {

    @Before
    public void reset() {
        AdBlocker.replaceHosts(Arrays.asList("ads.tracker.example", "cnzz.com", "ae01.alicdn.com"));
    }

    @Test
    public void hostBoundaryMatch() {
        assertTrue(AdBlocker.isAd("https://ads.tracker.example/pixel.gif"));
        assertTrue(AdBlocker.isAd("https://sub.cnzz.com/stat.js"));
        assertFalse(AdBlocker.isAd("https://notcnzz.com/stat.js"));
        assertFalse(AdBlocker.isAd("https://cdn.example.com/v.m3u8?ad=ads.tracker.example"));
    }

    @Test
    public void mediaAndPublicCdnPass() {
        assertFalse(AdBlocker.isAd("https://ads.tracker.example/play.m3u8"));
        assertFalse(AdBlocker.isAd("https://ae01.alicdn.com/img.png"));
        assertFalse(AdBlocker.isAd("https://cdn.bootcss.com/jquery.js"));
    }

    @Test
    public void replaceHostsDropsPreviousSource() {
        int rev = AdBlocker.getRevision();
        AdBlocker.replaceHosts(Collections.singletonList("other.ads.test"));
        assertTrue(AdBlocker.getRevision() > rev);
        assertFalse(AdBlocker.isAd("https://ads.tracker.example/pixel.gif"));
        assertTrue(AdBlocker.isAd("https://other.ads.test/a.js"));
        AdBlocker.replaceHosts(Collections.<String>emptyList());
        assertFalse(AdBlocker.isAd("https://other.ads.test/a.js"));
    }

    @Test
    public void parseHostIgnoresUserinfoAndPort() {
        assertEquals("ads.tracker.example", AdBlocker.parseHost("https://u:p@ads.tracker.example:443/x"));
    }
}
