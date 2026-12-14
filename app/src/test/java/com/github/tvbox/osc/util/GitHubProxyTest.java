package com.github.tvbox.osc.util;

import org.junit.Test;

import okhttp3.Request;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class GitHubProxyTest {
    private static final String RAW = "https://raw.githubusercontent.com/org/repo/main/a%20b.json?v=1&x=%2F";

    @Test
    public void forwardsOnceAndKeepsOriginalRequestAndRange() {
        Request original = new Request.Builder().url(RAW)
                .header("Host", "raw.githubusercontent.com").header("Range", "bytes=0-99").build();
        assertTrue(GitHubProxy.isPublicDownload(original));
        for (String address : GitHubProxy.ADDRESSES) {
            Request forwarded = GitHubProxy.forward(original, address);
            assertEquals(address + "/" + RAW, forwarded.url().toString());
            assertNull(forwarded.header("Host"));
            assertEquals("bytes=0-99", forwarded.header("Range"));
            assertFalse(GitHubProxy.isPublicDownload(forwarded));
        }
        assertEquals(RAW, original.url().toString());
    }

    @Test
    public void acceptsOnlyExactHttpsHostsAndDownloadMethods() {
        Request.Builder builder = new Request.Builder().url("https://github.com/org/repo/releases/download/v1/file");
        assertTrue(GitHubProxy.isPublicDownload(builder.head().build()));
        assertFalse(GitHubProxy.isPublicDownload(builder.delete().build()));
        assertFalse(GitHubProxy.isPublicDownload(builder.get().url("http://github.com/a").build()));
        assertFalse(GitHubProxy.isPublicDownload(builder.url("https://github.com.example.org/a").build()));
        assertFalse(GitHubProxy.isPublicDownload(builder.url("https://example.org/?url=" + RAW).build()));
        assertFalse(GitHubProxy.isPublicDownload(builder.url("https://api.github.com/repos").build()));
    }

    @Test
    public void skipsPrivateRequests() {
        Request request = new Request.Builder().url(RAW).build();
        assertFalse(GitHubProxy.isPublicDownload(request.newBuilder().header("Authorization", "test").build()));
        assertFalse(GitHubProxy.isPublicDownload(request.newBuilder().header("Cookie", "test").build()));
        assertFalse(GitHubProxy.isPublicDownload(request.newBuilder().url(RAW + "&access_token=test").build()));
        assertFalse(GitHubProxy.isPublicDownload(request.newBuilder().url("https://user@github.com/a").build()));
    }
}
