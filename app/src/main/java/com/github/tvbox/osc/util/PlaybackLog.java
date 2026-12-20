package com.github.tvbox.osc.util;

import android.util.Log;

import com.orhanobut.hawk.Hawk;

public final class PlaybackLog {
    private static volatile boolean enabled = Hawk.get(HawkConfig.PLAYBACK_DIAGNOSTICS, false);

    private PlaybackLog() {}

    public static boolean isEnabled() {
        return enabled;
    }

    public static void setEnabled(boolean value) {
        if (Hawk.put(HawkConfig.PLAYBACK_DIAGNOSTICS, value)) enabled = value;
    }

    public static void info(String message) {
        if (enabled) Log.i("TVBoxPlayback", message);
    }
}
