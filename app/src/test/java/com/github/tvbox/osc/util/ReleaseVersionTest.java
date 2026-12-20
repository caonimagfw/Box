package com.github.tvbox.osc.util;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class ReleaseVersionTest {
    @Test public void onlyHigherNumericCodeWinsRegardlessOfCommit() {
        String ref = "- **Ref**: `main` (`ecd1d5d`)\r\n";
        assertEquals(100, ReleaseVersion.newerCode(ref + "- **Version Code**: `100`", 99));
        assertEquals(-1, ReleaseVersion.newerCode("- **Version Code**: `100` (`abcdef0`)", 100));
        assertEquals(-1, ReleaseVersion.newerCode("- **Version Code**: `99` (`9999999`)", 100));
    }

    @Test public void ignoresTrailingHashAndAcceptsPlainVersionCode() {
        assertEquals(102, ReleaseVersion.newerCode("- **Version Code**: `102` (`ecd1d5d`)", 101));
        assertEquals(102, ReleaseVersion.newerCode("Version Code: 102 (ecd1d5d)", 101));
    }

    @Test public void neverUsesRefOrMalformedNumberAsVersion() {
        for (String body : new String[]{"- **Ref**: `main` (`9999999`)", "Version Code:\n1234567",
                "Version Code: 123abcd", "Version Code: 123.4", "Version Code: 999999999999999999999"}) {
            assertEquals(body, -1, ReleaseVersion.newerCode(body, 1));
        }
    }
}
