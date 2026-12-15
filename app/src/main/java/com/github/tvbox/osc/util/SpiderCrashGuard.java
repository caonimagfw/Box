package com.github.tvbox.osc.util;

import android.os.Looper;
import android.util.Log;

/**
 * Limit recovery to unresolved native calls made directly by background spiders.
 */
public final class SpiderCrashGuard implements Thread.UncaughtExceptionHandler {
    private static final String TAG = "SpiderCrashGuard";
    private static final String SPIDER_PACKAGE = "com.github.catvod.spider.";

    private final Thread.UncaughtExceptionHandler fallback;

    private SpiderCrashGuard(Thread.UncaughtExceptionHandler fallback) {
        this.fallback = fallback;
    }

    public static synchronized void install() {
        Thread.UncaughtExceptionHandler current = Thread.getDefaultUncaughtExceptionHandler();
        if (current instanceof SpiderCrashGuard) {
            return;
        }
        Thread.setDefaultUncaughtExceptionHandler(new SpiderCrashGuard(current));
    }

    @Override
    public void uncaughtException(Thread thread, Throwable throwable) {
        boolean isMainThread = thread == Looper.getMainLooper().getThread();
        if (shouldHandle(isMainThread, throwable)) {
            Log.e(TAG, "Spider native call failed on " + thread.getName(), throwable);
            return;
        }
        if (fallback != null) {
            fallback.uncaughtException(thread, throwable);
        }
    }

    static boolean shouldHandle(boolean mainThread, Throwable failure) {
        if (mainThread || !(failure instanceof UnsatisfiedLinkError)) return false;
        StackTraceElement[] frames = failure.getStackTrace();
        return frames.length > 0 && frames[0].isNativeMethod()
                && frames[0].getClassName().startsWith(SPIDER_PACKAGE);
    }
}
