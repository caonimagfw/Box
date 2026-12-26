package com.github.tvbox.osc.util;

import android.util.Log;

import com.orhanobut.hawk.Hawk;

public final class PlaybackLog {
    private static volatile Boolean enabled;

    private PlaybackLog() {}

    public static boolean isEnabled() {
        Boolean current = enabled;
        if (current == null) {
            current = loadEnabled();
            enabled = current;
        }
        return current;
    }

    // Hawk is not initialized in JVM unit tests, so the flag falls back to off instead of failing.
    private static boolean loadEnabled() {
        try {
            return Hawk.get(HawkConfig.PLAYBACK_DIAGNOSTICS, false);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void setEnabled(boolean value) {
        if (Hawk.put(HawkConfig.PLAYBACK_DIAGNOSTICS, value)) enabled = value;
    }

    public static void info(String message) {
        if (isEnabled()) Log.i("TVBoxPlayback", message);
    }
}
