package com.github.tvbox.osc.util;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class ReleaseVersion {
    private static final Pattern VERSION_CODE = Pattern.compile(
            "(?m)^[ \\t]*(?:-[ \\t]+)?(?:\\*\\*Version Code\\*\\*|Version Code):[ \\t]*"
                    + "(`?)([0-9]+)\\1(?=[ \\t(]|$)");

    private ReleaseVersion() {}

    static long newerCode(String body, long minimumCode) {
        Matcher matcher = VERSION_CODE.matcher(body);
        if (!matcher.find()) return -1;
        try {
            int code = Integer.parseInt(matcher.group(2));
            return code > minimumCode ? code : -1;
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }
}
