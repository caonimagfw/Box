package com.github.tvbox.osc.api;

/**
 * Removes // and block comments that sit outside JSON strings.
 * Slashes inside quoted values, including https://, are kept.
 */
public final class JsonCommentStripper {
    private JsonCommentStripper() {
    }

    public static String strip(String raw) {
        if (raw == null || raw.length() == 0) return "";
        StringBuilder out = new StringBuilder(raw.length());
        boolean inString = false;
        boolean escape = false;
        int i = 0;
        while (i < raw.length()) {
            char c = raw.charAt(i);
            if (inString) {
                out.append(c);
                if (escape) {
                    escape = false;
                } else if (c == '\\') {
                    escape = true;
                } else if (c == '"') {
                    inString = false;
                }
                i++;
                continue;
            }
            if (c == '"') {
                inString = true;
                out.append(c);
                i++;
                continue;
            }
            if (c == '/' && i + 1 < raw.length()) {
                char next = raw.charAt(i + 1);
                if (next == '/') {
                    i += 2;
                    while (i < raw.length() && raw.charAt(i) != '\n') i++;
                    continue;
                }
                if (next == '*') {
                    i += 2;
                    while (i + 1 < raw.length() && !(raw.charAt(i) == '*' && raw.charAt(i + 1) == '/')) i++;
                    if (i + 1 < raw.length()) i += 2;
                    else i = raw.length();
                    continue;
                }
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }
}
