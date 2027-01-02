package dev.dsmnh.horizon.clockin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;

public class StatsQueryServiceTest {
    private static final UUID ALICE = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private final BlockingQueue<Throwable> failures = new LinkedBlockingQueue<Throwable>();

    private static StatsSnapshot emptySnapshot(String today) {
        StatsSnapshot.Self self = new StatsSnapshot.Self(ALICE.toString(), "Alice", 0, 0, null, 0, 0, false);
        return new StatsSnapshot(false, today, 7, 1L, java.util.Collections.singletonList("本服"), self,
                java.util.Collections.<StatsSnapshot.DailyCounts>emptyList(), java.util.Collections.<StatsSnapshot.RankEntry>emptyList(), java.util.Collections.<StatsSnapshot.RankEntry>emptyList());
    }

    private static StatsQueryService.Callback record(final BlockingQueue<StatsSnapshot> successes, final BlockingQueue<Throwable> failures) {
        return new StatsQueryService.Callback() {
            @Override
            public void onResult(StatsSnapshot snapshot) {
                successes.add(snapshot);
            }

            @Override
            public void onFailure(Throwable error) {
                failures.add(error);
            }
        };
    }

    @Test
    public void queryReturnsOnDispatcherNotWorkerAndReadsOnlyAfterGate() throws Exception {
        final CountDownLatch called = new CountDownLatch(1);
        final AtomicInteger reads = new AtomicInteger();
        final StatsSnapshot expected = emptySnapshot("2027-01-03");
        StatsStore store = new StatsStore() {
            @Override
            public StatsSnapshot snapshot(UUID uuid, String fallbackName, String today) {
                reads.incrementAndGet();
                return expected;
            }
        };
        final BlockingQueue<Runnable> mainQueue = new LinkedBlockingQueue<Runnable>();
        StatsQueryService service = new StatsQueryService(store, mainQueue::add);
        try {
            CompletableFuture<Void> gate = service.beginCheckIn(ALICE);
            final BlockingQueue<StatsSnapshot> successes = new LinkedBlockingQueue<StatsSnapshot>();
            service.request(ALICE, "Alice", "2027-01-03", record(successes, failures));
            assertFalse("进服打卡未完成时不应读取统计", called.await(150, TimeUnit.MILLISECONDS));
            assertEquals("尚未读取", 0, reads.get());
            assertEquals("尚不能有回调", 0, successes.size());
            service.finishCheckIn(ALICE, gate);
            Runnable delivered = mainQueue.poll(2, TimeUnit.SECONDS);
            assertNotNull("结果应提交给主线程调度器", delivered);
            assertEquals("调度器尚未运行前不能回调", 0, successes.size());
            delivered.run();
            assertEquals(1, successes.size());
            assertEquals(expected, successes.poll());
            assertEquals("只在打卡完成后读一次", 1, reads.get());
            assertTrue("主线程调度器没有在统计线程里被绕过", mainQueue.isEmpty());
        } finally {
            service.close();
        }
    }

    @Test
    public void waitForGateTimesOutAsFailureAndWorkerStaysUsable() throws Exception {
        final BlockingQueue<StatsSnapshot> successes = new LinkedBlockingQueue<StatsSnapshot>();
        final AtomicInteger reads = new AtomicInteger();
        StatsStore store = new StatsStore() {
            @Override
            public StatsSnapshot snapshot(UUID uuid, String fallbackName, String today) {
                reads.incrementAndGet();
                return emptySnapshot(today);
            }
        };
        ExecutorService worker = Executors.newSingleThreadExecutor();
        StatsQueryService service = new StatsQueryService(store, Runnable::run, worker, 80L);
        try {
            CompletableFuture<Void> gate = service.beginCheckIn(ALICE);
            service.request(ALICE, "Alice", "2027-01-03", record(successes, failures));
            Throwable error = failures.poll(2, TimeUnit.SECONDS);
            assertNotNull(error);
            assertTrue("等待超时应返回失败而不是旧快照", error instanceof TimeoutException);
            assertEquals(0, successes.size());
            assertEquals("超时不应绕过等待读取", 0, reads.get());
            service.finishCheckIn(ALICE, gate);
            CompletableFuture<Void> secondGate = service.beginCheckIn(ALICE);
            service.finishCheckIn(ALICE, secondGate);
            service.request(ALICE, "Alice", "2027-01-03", record(successes, failures));
            assertNotNull("超时之后服务线程仍可处理下一次请求", successes.poll(2, TimeUnit.SECONDS));
            assertEquals(1, reads.get());
        } finally {
            service.close();
        }
    }

    @Test
    public void storeFailureBecomesGenericFailureAndNextQuerySucceeds() throws Exception {
        final BlockingQueue<StatsSnapshot> successes = new LinkedBlockingQueue<StatsSnapshot>();
        final AtomicInteger calls = new AtomicInteger();
        StatsStore store = new StatsStore() {
            @Override
            public StatsSnapshot snapshot(UUID uuid, String fallbackName, String today) {
                if (calls.getAndIncrement() == 0) {
                    throw new IllegalStateException("database password-bearing internal detail");
                }
                return emptySnapshot(today);
            }
        };
        StatsQueryService service = new StatsQueryService(store, Runnable::run);
        try {
            service.request(ALICE, "Alice", "2027-01-03", record(successes, failures));
            Throwable error = failures.poll(2, TimeUnit.SECONDS);
            assertNotNull(error);
            assertTrue(error instanceof IllegalStateException);
            assertEquals(0, successes.size());
            service.request(ALICE, "Alice", "2027-01-03", record(successes, failures));
            assertNotNull("失败不杀死统计执行器", successes.poll(2, TimeUnit.SECONDS));
        } finally {
            service.close();
        }
    }

    @Test
    public void closeSuppressesCallbacksAndCancelsPendingWorkers() throws Exception {
        final CountDownLatch readStarted = new CountDownLatch(1);
        final CountDownLatch releaseRead = new CountDownLatch(1);
        StatsStore store = new StatsStore() {
            @Override
            public StatsSnapshot snapshot(UUID uuid, String fallbackName, String today) {
                readStarted.countDown();
                try {
                    releaseRead.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException expectedWorkerCancel) {
                    Thread.currentThread().interrupt();
                }
                return emptySnapshot(today);
            }
        };
        final BlockingQueue<StatsSnapshot> successes = new LinkedBlockingQueue<StatsSnapshot>();
        final BlockingQueue<Runnable> mainQueue = new LinkedBlockingQueue<Runnable>();
        StatsQueryService service = new StatsQueryService(store, mainQueue::add);
        service.request(ALICE, "Alice", "2027-01-03", record(successes, failures));
        assertTrue(readStarted.await(2, TimeUnit.SECONDS));
        service.close();
        releaseRead.countDown();
        service.request(ALICE, "Alice", "2027-01-03", record(successes, failures));
        for (Runnable r : mainQueue) {
            r.run();
        }
        assertTrue(mainQueue.isEmpty());
        assertTrue(failures.isEmpty());
        assertTrue(successes.isEmpty());
        assertEquals("关闭后新请求不提交", true, mainQueue.isEmpty());
    }

    @Test
    public void gateCompletionIsIdempotentAndCloseReleasesGate() throws Exception {
        StatsStore store = new StatsStore() {
            @Override
            public StatsSnapshot snapshot(UUID uuid, String fallbackName, String today) {
                return emptySnapshot(today);
            }
        };
        ExecutorService worker = Executors.newSingleThreadExecutor();
        StatsQueryService service = new StatsQueryService(store, Runnable::run, worker, 10000L);
        CompletableFuture<Void> gate = service.beginCheckIn(ALICE);
        service.finishCheckIn(ALICE, gate);
        service.finishCheckIn(ALICE, gate);
        assertTrue(gate.isDone());
        assertFalse(gate.isCompletedExceptionally());
        CompletableFuture<Void> second = service.beginCheckIn(ALICE);
        service.close();
        assertTrue("关闭释放等待中的进服打卡门闩", second.isCancelled());
        assertTrue(worker.isShutdown());
        try {
            second.get(1, TimeUnit.SECONDS);
        } catch (CancellationException expected) {
        }
    }
}
