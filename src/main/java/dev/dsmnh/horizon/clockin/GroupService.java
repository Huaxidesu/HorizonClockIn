package dev.dsmnh.horizon.clockin;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 群组模式的打卡服务：MySQL 是唯一数据源，断开时不退回本地计数。
 */
public final class GroupService implements CheckInStore {
    private static final int MAX_DEADLOCK_RETRIES = 3;

    private final ClockSettings settings;
    private final Logger logger;
    private final GroupDatabase db;
    private volatile boolean connecting;
    private volatile String lastCleanupDay;
    private volatile String lastConnectError;

    public GroupService(ClockSettings settings, Logger logger) {
        this.settings = settings;
        this.logger = logger;
        this.db = new GroupDatabase(settings, logger);
    }

    public ClockSettings getSettings() {
        return settings;
    }

    public boolean isConnected() {
        return db.isConnected();
    }

    public int getSchemaVersion() {
        return GroupDatabase.SCHEMA_VERSION;
    }

    /**
     * 建立连接并清理过期明细。由异步定时任务调用，不占用主线程。
     */
    public synchronized void connect() {
        if (connecting || db.isConnected()) {
            return;
        }
        connecting = true;
        try {
            db.connect();
            lastCleanupDay = null;
            lastConnectError = null;
            logger.info("群组数据库已连接：" + settings.host + ":" + settings.port + "/" + settings.database
                    + "（group-id=" + settings.groupId + "，server-id=" + settings.serverId + "）");
            runDailyCleanupIfNeeded();
        } catch (Throwable t) {
            String message = String.valueOf(t.getMessage());
            if (!message.equals(lastConnectError)) {
                // 同一原因持续失败时只完整记录一次，避免每次重连都刷屏。
                logger.log(Level.SEVERE, "群组数据库连接失败，打卡暂不可用（不会退回本地计数）: " + message, t);
                lastConnectError = message;
            }
            db.markDisconnected();
        } finally {
            connecting = false;
        }
    }

    /**
     * 周期任务：未连接时尝试重连；已连接时检查连通性并执行每日清理。
     */
    public void tick() {
        if (!db.isConnected()) {
            connect();
            return;
        }
        if (!db.ping()) {
            logger.warning("群组数据库连接检测失败，将尝试重新连接");
            db.markDisconnected();
            connect();
            return;
        }
        runDailyCleanupIfNeeded();
    }

    private void runDailyCleanupIfNeeded() {
        final String today = LocalDate.now(settings.zone).toString();
        if (today.equals(lastCleanupDay)) {
            return;
        }
        final String cutoff = LocalDate.now(settings.zone).minusDays(settings.historyDays).toString();
        try {
            db.transaction(new SqlFunction<Void>() {
                @Override
                public Void apply(Connection c) throws Exception {
                    try (PreparedStatement ps = c.prepareStatement("DELETE FROM " + db.table("checkins") + " WHERE group_id = ? AND day < ?")) {
                        ps.setString(1, settings.groupId);
                        ps.setString(2, cutoff);
                        ps.executeUpdate();
                    }
                    try (PreparedStatement ps = c.prepareStatement("DELETE FROM " + db.table("daily") + " WHERE group_id = ? AND day < ?")) {
                        ps.setString(1, settings.groupId);
                        ps.setString(2, cutoff);
                        ps.executeUpdate();
                    }
                    return null;
                }
            });
            lastCleanupDay = today;
        } catch (Exception ex) {
            logger.warning("清理过期打卡明细失败（下次重连或换日时重试）: " + ex.getMessage());
        }
    }

    @Override
    public CheckInResult checkIn(final UUID uuid, final String playerName, final String day) throws Exception {
        if (!db.isConnected()) {
            throw new SQLException("群组数据库未连接");
        }
        SQLException last = null;
        for (int attempt = 0; attempt < MAX_DEADLOCK_RETRIES; attempt++) {
            try {
                return db.transaction(new SqlFunction<CheckInResult>() {
                    @Override
                    public CheckInResult apply(Connection c) throws Exception {
                        return checkInTransaction(c, uuid, playerName, day);
                    }
                });
            } catch (SQLException ex) {
                last = ex;
                if (!isRetryable(ex) || attempt == MAX_DEADLOCK_RETRIES - 1) {
                    throw ex;
                }
                try {
                    Thread.sleep(20L * (attempt + 1));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw ex;
                }
            }
        }
        throw last == null ? new SQLException("打卡失败") : last;
    }

    private static boolean isRetryable(SQLException ex) {
        int code = ex.getErrorCode();
        String state = ex.getSQLState();
        return code == 1213 || code == 1205 || "40001".equals(state);
    }

    private CheckInResult checkInTransaction(Connection c, UUID uuid, String playerName, String day) throws SQLException {
        final String gid = settings.groupId;
        final String id = uuid.toString();
        final String safeName = playerName == null ? "" : playerName;
        final long now = System.currentTimeMillis();
        final String players = db.table("players");
        final String daily = db.table("daily");
        final String checkins = db.table("checkins");

        // 先锁定玩家行，再锁定每日计数行；所有事务保持相同顺序以避免死锁。
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO " + players
                + " (group_id, player_uuid, player_name, total, streak, last_day, last_ordinal, updated_at)"
                + " VALUES (?, ?, ?, 0, 0, NULL, 0, ?)"
                + " ON DUPLICATE KEY UPDATE player_uuid = VALUES(player_uuid)")) {
            ps.setString(1, gid);
            ps.setString(2, id);
            ps.setString(3, safeName);
            ps.setLong(4, now);
            ps.executeUpdate();
        }

        int total = 0;
        int streak = 0;
        int lastOrdinal = 0;
        String lastDay = null;
        try (PreparedStatement ps = c.prepareStatement("SELECT total, streak, last_day, last_ordinal FROM " + players
                + " WHERE group_id = ? AND player_uuid = ? FOR UPDATE")) {
            ps.setString(1, gid);
            ps.setString(2, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    total = rs.getInt("total");
                    streak = rs.getInt("streak");
                    lastDay = rs.getString("last_day");
                    lastOrdinal = rs.getInt("last_ordinal");
                } else {
                    throw new SQLException("无法锁定玩家打卡记录");
                }
            }
        }

        if (day.equals(lastDay)) {
            int count = lastOrdinal;
            try (PreparedStatement ps = c.prepareStatement("SELECT count FROM " + daily + " WHERE group_id = ? AND day = ?")) {
                ps.setString(1, gid);
                ps.setString(2, day);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        count = Math.max(count, rs.getInt("count"));
                    }
                }
            }
            return new CheckInResult(lastOrdinal, count, streak, total, false, false, day);
        }

        // 事务开头 upsert 后，首次建行且尚未打卡的玩家是 total=0、last_day=NULL；已有记录至少打过一次。
        final boolean firstEver = total == 0 && lastDay == null;

        try (PreparedStatement ps = c.prepareStatement("INSERT INTO " + daily
                + " (group_id, day, count) VALUES (?, ?, 0) ON DUPLICATE KEY UPDATE count = count")) {
            ps.setString(1, gid);
            ps.setString(2, day);
            ps.executeUpdate();
        }
        int currentCount;
        try (PreparedStatement ps = c.prepareStatement("SELECT count FROM " + daily
                + " WHERE group_id = ? AND day = ? FOR UPDATE")) {
            ps.setString(1, gid);
            ps.setString(2, day);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new SQLException("无法锁定每日打卡计数");
                }
                currentCount = rs.getInt("count");
            }
        }
        int newCount = currentCount + 1;
        try (PreparedStatement ps = c.prepareStatement("UPDATE " + daily + " SET count = ? WHERE group_id = ? AND day = ?")) {
            ps.setInt(1, newCount);
            ps.setString(2, gid);
            ps.setString(3, day);
            ps.executeUpdate();
        }

        int newStreak = CheckInRules.nextStreak(lastDay, streak, day);
        int newTotal = total + 1;
        try (PreparedStatement ps = c.prepareStatement("UPDATE " + players
                + " SET player_name = ?, total = ?, streak = ?, last_day = ?, last_ordinal = ?, updated_at = ?"
                + " WHERE group_id = ? AND player_uuid = ?")) {
            ps.setString(1, safeName);
            ps.setInt(2, newTotal);
            ps.setInt(3, newStreak);
            ps.setString(4, day);
            ps.setInt(5, newCount);
            ps.setLong(6, now);
            ps.setString(7, gid);
            ps.setString(8, id);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO " + checkins
                + " (group_id, day, player_uuid, ordinal, player_name, server_id, checked_at) VALUES (?, ?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, gid);
            ps.setString(2, day);
            ps.setString(3, id);
            ps.setInt(4, newCount);
            ps.setString(5, safeName);
            ps.setString(6, settings.serverId);
            ps.setLong(7, now);
            ps.executeUpdate();
        }
        return new CheckInResult(newCount, newCount, newStreak, newTotal, true, firstEver, day);
    }

    @Override
    public int todayCount(final String day) throws Exception {
        if (!db.isConnected()) {
            throw new SQLException("群组数据库未连接");
        }
        return db.query(new SqlFunction<Integer>() {
            @Override
            public Integer apply(Connection c) throws Exception {
                try (PreparedStatement ps = c.prepareStatement("SELECT count FROM " + db.table("daily") + " WHERE group_id = ? AND day = ?")) {
                    ps.setString(1, settings.groupId);
                    ps.setString(2, day);
                    try (ResultSet rs = ps.executeQuery()) {
                        return rs.next() ? rs.getInt("count") : 0;
                    }
                }
            }
        });
    }

    @Override
    public void close() {
        db.closeAll();
    }
}
