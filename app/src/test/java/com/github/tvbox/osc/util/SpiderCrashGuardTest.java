package com.github.tvbox.osc.util;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SpiderCrashGuardTest {

    private static final StackTraceElement NATIVE_CALL =
            new StackTraceElement("com.github.catvod.spider.MyCrypto", "extDe", null, -2);

    private static UnsatisfiedLinkError missingNativeMethod() {
        UnsatisfiedLinkError t = new UnsatisfiedLinkError("No implementation found");
        t.setStackTrace(new StackTraceElement[]{
                NATIVE_CALL,
                new StackTraceElement("java.util.concurrent.ThreadPoolExecutor", "runWorker", "T.java", 2)
        });
        return t;
    }

    @Test
    public void onlyBackgroundNativeFailureIsHandled() {
        assertTrue(SpiderCrashGuard.shouldHandle(false, missingNativeMethod()));
        assertFalse(SpiderCrashGuard.shouldHandle(true, missingNativeMethod()));
    }

    @Test
    public void spiderInCauseOrLowerFrameDoesNotMaskHostFailure() {
        assertFalse(SpiderCrashGuard.shouldHandle(false, new RuntimeException(missingNativeMethod())));
        Throwable failure = missingNativeMethod();
        failure.setStackTrace(new StackTraceElement[]{
                new StackTraceElement("com.github.tvbox.osc.Player", "load", null, -2), NATIVE_CALL});
        assertFalse(SpiderCrashGuard.shouldHandle(false, failure));
    }

    @Test
    public void installIsIdempotentAndRewrapsReplacedHandler() {
        Thread.UncaughtExceptionHandler original = Thread.getDefaultUncaughtExceptionHandler();
        try {
            SpiderCrashGuard.install();
            Thread.UncaughtExceptionHandler first = Thread.getDefaultUncaughtExceptionHandler();
            assertTrue(first instanceof SpiderCrashGuard);
            SpiderCrashGuard.install();
            assertTrue(first == Thread.getDefaultUncaughtExceptionHandler());

            Thread.UncaughtExceptionHandler foreign = (thread, throwable) -> { };
            Thread.setDefaultUncaughtExceptionHandler(foreign);
            SpiderCrashGuard.install();
            Thread.UncaughtExceptionHandler rewrapped = Thread.getDefaultUncaughtExceptionHandler();
            assertTrue(rewrapped instanceof SpiderCrashGuard);
            assertFalse(rewrapped == first);
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(original);
        }
    }

    @Test
    public void unrelatedFailuresAreNotSuppressed() {
        Throwable oom = new OutOfMemoryError();
        oom.setStackTrace(new StackTraceElement[]{NATIVE_CALL});
        assertFalse(SpiderCrashGuard.shouldHandle(false, oom));
        Throwable failure = missingNativeMethod();
        failure.setStackTrace(new StackTraceElement[0]);
        assertFalse(SpiderCrashGuard.shouldHandle(false, failure));
        failure.setStackTrace(new StackTraceElement[]{
                new StackTraceElement("com.github.catvod.spider.Init", "init", "Init.java", 1)});
        assertFalse(SpiderCrashGuard.shouldHandle(false, failure));
    }
}
