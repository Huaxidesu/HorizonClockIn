package dev.dsmnh.horizon.clockin;

import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 群组模式在线租约：独立单线程向共享库发布本后端人数与成员 UUID，不参与打卡事务，不占用主线程等待网络。
 * 本服准确名单由主线程事件提供；远端按有效成员租约去重并排除本服在线者，避免跨服切换时重复计数。
 */
public final class OnlinePresenceService {
    public static final long HEARTBEAT_INTERVAL_MS = 2000L;
    /** 连续约 5 次漏报才判失效，正常短暂抖动不抹掉后端人数。 */
    public static final long LEASE_TTL_MS = 10000L;
    public static final long WARNING_INTERVAL_MS = 30000L;

    private static final class Roster {
        final int count;
        final Set<UUID> ids;

        Roster(Collection<UUID> players) {
            Set<UUID> copy = new HashSet<UUID>();
            if (players != null) {
                for (UUID id : players) {
                    if (id != null) {
                        copy.add(id);
                    }
                }
            }
            this.ids = Collections.unmodifiableSet(copy);
            this.count = copy.size();
        }
    }

    private final GroupService group;
    private final Logger logger;
    private final ScheduledExecutorService scheduler;
    private final AtomicReference<Roster> desired = new AtomicReference<Roster>(new Roster(null));
    private final AtomicBoolean wakeQueued = new AtomicBoolean(false);
    private volatile boolean accepting;
    private volatile long lastWarningMillis;

    public OnlinePresenceService(GroupService group, Logger logger) {
        this.group = group;
        this.logger = logger;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
            @Override
            public Thread newThread(Runnable runnable) {
                Thread thread = new Thread(runnable, "HorizonClockIn-Presence");
                thread.setDaemon(true);
                return thread;
            }
        });
    }

    /** 必须由主线程以当前完整在线名单调用；数据库尚未连上时跳过，下个心跳周期自动重试。 */
    public void start(Collection<UUID> initialPlayers) {
        if (accepting) {
            return;
        }
        desired.set(new Roster(initialPlayers));
        accepting = true;
        try {
            scheduler.scheduleWithFixedDelay(new Runnable() {
                @Override
                public void run() {
                    publishBestEffort(desired.get());
                }
            }, 0L, HEARTBEAT_INTERVAL_MS, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException alreadyStopped) {
            accepting = false;
        }
    }

    /** 上线/退出或下一 tick 的名单变化；只保留最新完整名单并合并连续变化。 */
    public void updateLocalRoster(Collection<UUID> players) {
        desired.set(new Roster(players));
        if (!accepting) {
            return;
        }
        if (wakeQueued.compareAndSet(false, true)) {
            try {
                scheduler.execute(new Runnable() {
                    @Override
                    public void run() {
                        wakeQueued.set(false);
                        publishBestEffort(desired.get());
                    }
                });
            } catch (RejectedExecutionException ignored) {
                wakeQueued.set(false);
            }
        }
    }

    private void publishBestEffort(Roster roster) {
        if (!accepting || !group.isConnected() || !group.isPresenceReady()) {
            return;
        }
        try {
            group.heartbeatPresence(roster.count, roster.ids);
        } catch (Exception ex) {
            long now = System.currentTimeMillis();
            if (lastWarningMillis == 0L || now - lastWarningMillis >= WARNING_INTERVAL_MS) {
                lastWarningMillis = now;
                logger.warning("群组在线人数心跳失败，将自动重试；恢复前其他后端的合计可能不完整: " + ex.getMessage());
            }
        }
    }

    /**
     * 停用：不再接受新心跳，有限等待当前发布结束，再尽力删除自己的租约行。
     * 即使清理失败也不会遗留永久幽灵人数，最多保留一个 TTL。
     */
    public void shutdown() {
        if (!accepting) {
            return;
        }
        accepting = false;
        scheduler.shutdownNow();
        try {
            scheduler.awaitTermination(2L, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        try {
            group.clearPresence();
        } catch (Exception ex) {
            logger.warning("停用时清理在线人数租约失败，将在有效期过后自动失效: " + ex.getMessage());
        }
    }
}
