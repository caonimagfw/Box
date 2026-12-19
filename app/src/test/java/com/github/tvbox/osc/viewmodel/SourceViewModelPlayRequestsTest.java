package com.github.tvbox.osc.viewmodel;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class SourceViewModelPlayRequestsTest {
    private final BlockingQueue<Runnable> mainQueue = new LinkedBlockingQueue<>();
    private final SourceViewModel.PlayRequests<String> requests =
            new SourceViewModel.PlayRequests<>(mainQueue::add, 5, TimeUnit.SECONDS);

    @Test
    public void replacingRequestDropsAlreadyQueuedSuccess() throws Exception {
        List<String> delivered = new ArrayList<>();
        requests.start(() -> "old", (value, error) -> delivered.add(value));
        Runnable oldDelivery = takeDelivery();

        requests.start(() -> "current", (value, error) -> delivered.add(value));
        oldDelivery.run();
        takeDelivery().run();

        assertEquals(Collections.singletonList("current"), delivered);
    }

    @Test
    public void cancelDropsAlreadyQueuedFailure() throws Exception {
        List<Throwable> delivered = new ArrayList<>();
        requests.start(() -> { throw new IOException("failed"); }, (value, error) -> delivered.add(error));
        Runnable oldDelivery = takeDelivery();

        requests.cancel();
        oldDelivery.run();

        assertTrue(delivered.isEmpty());
    }

    @Test
    public void currentFailureDeliversOriginalCause() throws Exception {
        IOException cause = new IOException("failed");
        AtomicReference<Throwable> failure = new AtomicReference<>();
        requests.start(() -> { throw cause; }, (value, error) -> failure.set(error));

        takeDelivery().run();

        assertSame(cause, failure.get());
    }

    @Test
    public void timeoutPublishesFailureAndInterruptsWorker() throws Exception {
        SourceViewModel.PlayRequests<String> timedRequests =
                new SourceViewModel.PlayRequests<>(mainQueue::add, 1, TimeUnit.SECONDS);
        CountDownLatch interrupted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<Throwable> delivered = new ArrayList<>();
        timedRequests.start(() -> {
            try {
                release.await();
                return "unexpected";
            } catch (InterruptedException ignored) {
                interrupted.countDown();
                release.await();
                return "late";
            }
        }, (value, error) -> delivered.add(error));
        try {
            takeDelivery().run();

            assertTrue(interrupted.await(5, TimeUnit.SECONDS));
            assertEquals(1, delivered.size());
            assertTrue(delivered.get(0) instanceof TimeoutException);
            assertTrue(mainQueue.isEmpty());
        } finally {
            release.countDown();
            timedRequests.cancel();
        }
    }

    @Test
    public void activeCancellationInterruptsOnlyTheOldWorker() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<String> delivered = new ArrayList<>();
        requests.start(() -> {
            started.countDown();
            for (;;) {
                try {
                    release.await();
                    return "late";
                } catch (InterruptedException ignored) {
                    interrupted.countDown();
                }
            }
        }, (value, error) -> delivered.add(value));
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS));
            requests.cancel();
            assertTrue(interrupted.await(5, TimeUnit.SECONDS));

            requests.start(() -> "current", (value, error) -> delivered.add(value));
            takeDelivery().run();
            assertEquals(Collections.singletonList("current"), delivered);
        } finally {
            release.countDown();
            requests.cancel();
        }
    }

    private Runnable takeDelivery() throws InterruptedException {
        Runnable delivery = mainQueue.poll(5, TimeUnit.SECONDS);
        assertNotNull("Expected a main-thread delivery", delivery);
        return delivery;
    }
}
