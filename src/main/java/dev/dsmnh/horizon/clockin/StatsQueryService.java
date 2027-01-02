package dev.dsmnh.horizon.clockin;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 统计快照的异步查询服务：单线程读取 store，回调交回主线程调度器。
 * 菜单序号与持有者校验由菜单完成；关闭后不再投递成功或失败回调。
 */
public final class StatsQueryService {
    public static final long DEFAULT_GATE_TIMEOUT_MS = 20000L;
    public static final long CLOSE_WAIT_MS = 2000L;

    public interface Dispatcher {
        void dispatch(Runnable task);
    }

    public interface Callback {
        void onResult(StatsSnapshot snapshot);
        void onFailure(Throwable error);
    }

    private final StatsStore statsStore;
    private final ExecutorService statsExecutor;
    private final Dispatcher mainDispatcher;
    private final long gateTimeoutMillis;
    private final AtomicBoolean accepting = new AtomicBoolean(true);
    private final Map<UUID, CopyOnWriteArrayList<CompletableFuture<Void>>> pending = new ConcurrentHashMap<UUID, CopyOnWriteArrayList<CompletableFuture<Void>>>();

    public StatsQueryService(StatsStore statsStore, Dispatcher mainDispatcher) {
        this(statsStore, mainDispatcher, newExecutor(), DEFAULT_GATE_TIMEOUT_MS);
    }

    StatsQueryService(StatsStore statsStore, Dispatcher mainDispatcher, ExecutorService statsExecutor, long gateTimeoutMillis) {
        this.statsStore = statsStore;
        this.mainDispatcher = mainDispatcher;
        this.statsExecutor = statsExecutor;
        this.gateTimeoutMillis = Math.max(1L, gateTimeoutMillis);
    }

    private static ExecutorService newExecutor() {
        return Executors.newSingleThreadExecutor(new ThreadFactory() {
            @Override
            public Thread newThread(Runnable runnable) {
                Thread thread = new Thread(runnable, "HorizonClockIn-Stats");
                thread.setDaemon(true);
                return thread;
            }
        });
    }

    /** 群组打卡提交到执行器前登记；查询会等待该玩家所有尚未结束的进服打卡写入结果。 */
    public CompletableFuture<Void> beginCheckIn(UUID uuid) {
        if (uuid == null) {
            throw new IllegalArgumentException("uuid 不能为空");
        }
        if (!accepting.get()) {
            return CompletableFuture.completedFuture(null);
        }
        CompletableFuture<Void> gate = new CompletableFuture<Void>();
        CopyOnWriteArrayList<CompletableFuture<Void>> list = pending.get(uuid);
        if (list == null) {
            CopyOnWriteArrayList<CompletableFuture<Void>> created = new CopyOnWriteArrayList<CompletableFuture<Void>>();
            CopyOnWriteArrayList<CompletableFuture<Void>> previous = pending.putIfAbsent(uuid, created);
            list = previous == null ? created : previous;
        }
        list.add(gate);
        if (!accepting.get()) {
            // close 与登记并发时允许等待方尽快退出。
            gate.completeExceptionally(new CancellationException("统计查询服务正在关闭"));
            finishCheckIn(uuid, gate);
        }
        return gate;
    }

    /** 成功、失败、异常、取消的所有进服打卡出口都调用；重复调用无副作用。 */
    public void finishCheckIn(UUID uuid, CompletableFuture<Void> gate) {
        if (uuid == null || gate == null) {
            return;
        }
        gate.complete(null);
        CopyOnWriteArrayList<CompletableFuture<Void>> list = pending.get(uuid);
        if (list != null) {
            list.remove(gate);
            if (list.isEmpty()) {
                pending.remove(uuid, list);
            }
        }
    }

    private void awaitPending(UUID uuid) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(gateTimeoutMillis);
        // 可能有另一个打卡在同玩家的等待期间登记，循环直到当前没有待完成项。
        for (;;) {
            CopyOnWriteArrayList<CompletableFuture<Void>> list = pending.get(uuid);
            if (list == null || list.isEmpty()) {
                return;
            }
            for (CompletableFuture<Void> gate : new ArrayList<CompletableFuture<Void>>(list)) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0L) {
                    throw new TimeoutException("等待进服打卡完成超时");
                }
                try {
                    gate.get(remaining, TimeUnit.NANOSECONDS);
                } catch (ExecutionException cancelled) {
                    if (!accepting.get()) {
                        return;
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw interrupted;
                }
            }
        }
    }

    /**
     * 请求异步快照。等待进服打卡完成、查询与回调均在服务边界内完成；不返回 Future 给菜单轮询。
     */
    public void request(final UUID uuid, final String fallbackName, final String today, final Callback callback) {
        if (callback == null) {
            return;
        }
        if (!accepting.get()) {
            return;
        }
        try {
            statsExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        awaitPending(uuid);
                        if (!accepting.get()) {
                            return;
                        }
                        StatsSnapshot snapshot = statsStore.snapshot(uuid, fallbackName, today);
                        if (snapshot == null) {
                            throw new IllegalStateException("统计存储返回空快照");
                        }
                        if (!accepting.get()) {
                            return;
                        }
                        dispatch(new Runnable() {
                            @Override
                            public void run() {
                                if (accepting.get()) {
                                    callback.onResult(snapshot);
                                }
                            }
                        });
                    } catch (Throwable failure) {
                        if (!accepting.get()) {
                            return;
                        }
                        dispatchFailure(callback, failure);
                    }
                }
            });
        } catch (RejectedExecutionException closing) {
            // 关闭过程中忽略，不向已失效的菜单投递。
        }
    }

    private void dispatchFailure(final Callback callback, final Throwable failure) {
        if (!accepting.get()) {
            return;
        }
        dispatch(new Runnable() {
            @Override
            public void run() {
                if (accepting.get()) {
                    callback.onFailure(failure);
                }
            }
        });
    }

    private void dispatch(Runnable task) {
        try {
            mainDispatcher.dispatch(task);
        } catch (Throwable ignored) {
            // 主线程调度器已关闭（停服），丢弃回调。
        }
    }

    /** 停用顺序中先关闭查询：取消等待、阻止新请求、释放线程，不发布打卡数据。 */
    public void close() {
        if (!accepting.compareAndSet(true, false)) {
            return;
        }
        for (CopyOnWriteArrayList<CompletableFuture<Void>> list : pending.values()) {
            for (CompletableFuture<Void> gate : list) {
                gate.completeExceptionally(new CancellationException("统计查询服务正在关闭"));
            }
        }
        pending.clear();
        statsExecutor.shutdownNow();
        try {
            if (!statsExecutor.awaitTermination(CLOSE_WAIT_MS, TimeUnit.MILLISECONDS)) {
                // 套接字超时最终会退出；回调已由 accepting=false 阻止。
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
