package dev.dsmnh.horizon.clockin;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 群组模式的打卡服务：MySQL 是唯一数据源，断开时不退回本地计数。
 */
public final class GroupService implements CheckInStore, StatsStore {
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

    /** 在线租约辅助表是否可用于群组心跳与汇总。 */
    public boolean isPresenceReady() {
        return db.isPresenceReady();
    }

    /** 兼容性入口：只发布聚合人数，不登记成员 UUID；实际插件心跳使用带在线名单的重载。 */
    public void heartbeatPresence(final int online) throws Exception {
        if (online < 0) {
            throw new IllegalArgumentException("在线人数不能为负");
        }
        requirePresenceReady();
        db.query(new SqlFunction<Void>() {
            @Override
            public Void apply(Connection c) throws Exception {
                writePresenceCount(c, online);
                return null;
            }
        });
    }

    /**
     * 发布本后端在线人数与完整在线 UUID 名单，两者在同一辅助事务内更新，时间戳取数据库时钟。
     * 成员行使跨服切换期间能排除已在本地在线者的旧租约，避免把同一玩家算两次。
     */
    public void heartbeatPresence(final int online, final Collection<UUID> playerIds) throws Exception {
        if (online < 0) {
            throw new IllegalArgumentException("在线人数不能为负");
        }
        if (playerIds == null) {
            throw new IllegalArgumentException("在线名单不能为空对象");
        }
        requirePresenceReady();
        final Set<UUID> unique = new HashSet<UUID>(playerIds);
        if (unique.contains(null)) {
            throw new IllegalArgumentException("在线名单包含空 UUID");
        }
        // 生产服务总是传入完整名单；允许调用方仅登记心跳而不提供名单的测试入口不代表实际采样路径。
        final List<UUID> ordered = new ArrayList<UUID>(unique);
        db.transaction(new SqlFunction<Void>() {
            @Override
            public Void apply(Connection c) throws Exception {
                writePresenceCount(c, online);
                // 仅清理自己的成员行，绝不触碰其他后端或其他群组的数据。
                try (PreparedStatement delete = c.prepareStatement("DELETE FROM " + db.table("presence_members") + " WHERE group_id = ? AND server_id = ?")) {
                    delete.setString(1, settings.groupId);
                    delete.setString(2, settings.serverId);
                    delete.executeUpdate();
                }
                if (!ordered.isEmpty()) {
                    String insert = "INSERT INTO " + db.table("presence_members")
                            + " (group_id, server_id, player_uuid, updated_at) VALUES (?, ?, ?, CURRENT_TIMESTAMP(3))";
                    try (PreparedStatement ps = c.prepareStatement(insert)) {
                        for (UUID id : ordered) {
                            ps.setString(1, settings.groupId);
                            ps.setString(2, settings.serverId);
                            ps.setString(3, id.toString());
                            ps.addBatch();
                        }
                        ps.executeBatch();
                    }
                }
                return null;
            }
        });
    }

    private void requirePresenceReady() throws SQLException {
        if (!db.isConnected() || !db.isPresenceReady()) {
            throw new SQLException("群组在线人数租约表不可用");
        }
    }

    private void writePresenceCount(Connection c, final int online) throws SQLException {
        String sql = "INSERT INTO " + db.table("presence")
                + " (group_id, server_id, online_count, updated_at) VALUES (?, ?, ?, CURRENT_TIMESTAMP(3))"
                + " ON DUPLICATE KEY UPDATE online_count = VALUES(online_count), updated_at = CURRENT_TIMESTAMP(3)";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, settings.groupId);
            ps.setString(2, settings.serverId);
            ps.setInt(3, online);
            ps.executeUpdate();
        }
    }

    /**
     * 同组其他后端仍在有效期内的在线人数之和。不包含本后端的租约行；
     * 没有远端行时为 0，表不可用或连接断开时抛异常，由调用方决定降级显示。
     */
    public long remoteOnlineCount(final long ttlMillis) throws Exception {
        if (ttlMillis <= 0L) {
            throw new IllegalArgumentException("租约有效期必须为正数");
        }
        final long lookbackMicros;
        try {
            lookbackMicros = Math.multiplyExact(ttlMillis, 1000L);
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("租约有效期过大", overflow);
        }
        if (!db.isConnected() || !db.isPresenceReady()) {
            throw new SQLException("群组在线人数租约表不可用");
        }
        return db.query(new SqlFunction<Long>() {
            @Override
            public Long apply(Connection c) throws Exception {
                String sql = "SELECT COALESCE(SUM(online_count), 0) FROM " + db.table("presence")
                        + " WHERE group_id = ? AND server_id <> ? AND online_count >= 0"
                        + " AND updated_at >= TIMESTAMPADD(MICROSECOND, ?, CURRENT_TIMESTAMP(3))";
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    ps.setString(1, settings.groupId);
                    ps.setString(2, settings.serverId);
                    ps.setLong(3, -lookbackMicros);
                    try (ResultSet rs = ps.executeQuery()) {
                        return rs.next() ? Long.valueOf(rs.getLong(1)) : Long.valueOf(0L);
                    }
                }
            }
        }).longValue();
    }

    /**
     * 汇总同组其他后端在线名单中的去重玩家数，并排除本后端当前在线的 UUID。
     * 仅统计租约未过期的成员；若玩家刚切换到本服而旧后端租约未清，不再重复计数。
     */
    public long remoteUniquePlayerCount(final long ttlMillis, final Collection<UUID> localPlayers) throws Exception {
        if (ttlMillis <= 0L) {
            throw new IllegalArgumentException("租约有效期必须为正数");
        }
        final long lookbackMicros;
        try {
            lookbackMicros = Math.multiplyExact(ttlMillis, 1000L);
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("租约有效期过大", overflow);
        }
        requirePresenceReady();
        final Set<UUID> local = new HashSet<UUID>();
        if (localPlayers != null) {
            local.addAll(localPlayers);
            local.remove(null);
        }
        return db.query(new SqlFunction<Long>() {
            @Override
            public Long apply(Connection c) throws Exception {
                String sql = "SELECT DISTINCT player_uuid FROM " + db.table("presence_members")
                        + " WHERE group_id = ? AND server_id <> ?"
                        + " AND updated_at >= TIMESTAMPADD(MICROSECOND, ?, CURRENT_TIMESTAMP(3))";
                Set<UUID> remote = new HashSet<UUID>();
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    ps.setString(1, settings.groupId);
                    ps.setString(2, settings.serverId);
                    ps.setLong(3, -lookbackMicros);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            try {
                                UUID id = UUID.fromString(rs.getString(1));
                                if (!local.contains(id)) {
                                    remote.add(id);
                                }
                            } catch (IllegalArgumentException malformed) {
                                // 损坏的 UUID 不能计作一名在线玩家；下轮心跳会覆盖正常数据。
                            }
                        }
                    }
                }
                return Long.valueOf(remote.size());
            }
        }).longValue();
    }

    /** 优雅停用时移除自己的心跳行；失败时由租约自然过期。 */
    public void clearPresence() throws Exception {
        if (!db.isConnected() || !db.isPresenceReady()) {
            return;
        }
        db.query(new SqlFunction<Void>() {
            @Override
            public Void apply(Connection c) throws Exception {
                try (PreparedStatement ps = c.prepareStatement("DELETE FROM " + db.table("presence") + " WHERE group_id = ? AND server_id = ?")) {
                    ps.setString(1, settings.groupId);
                    ps.setString(2, settings.serverId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = c.prepareStatement("DELETE FROM " + db.table("presence_members") + " WHERE group_id = ? AND server_id = ?")) {
                    ps.setString(1, settings.groupId);
                    ps.setString(2, settings.serverId);
                    ps.executeUpdate();
                }
                return null;
            }
        });
    }

    private List<StatsSnapshot.DailyCounts> readHistory(Connection c, List<String> dates, List<String> servers) throws SQLException {
        Map<String, Integer> totals = new LinkedHashMap<String, Integer>();
        try (PreparedStatement ps = c.prepareStatement("SELECT day, count FROM " + db.table("daily") + " WHERE group_id = ? AND day >= ? AND day <= ?")) {
            ps.setString(1, settings.groupId);
            ps.setString(2, dates.get(dates.size() - 1));
            ps.setString(3, dates.get(0));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    totals.put(rs.getString("day"), Integer.valueOf(rs.getInt("count")));
                }
            }
        }
        Map<String, Integer> perServer = new LinkedHashMap<String, Integer>();
        try (PreparedStatement ps = c.prepareStatement("SELECT day, server_id, COUNT(*) AS n FROM " + db.table("checkins") + " WHERE group_id = ? AND day >= ? AND day <= ? GROUP BY day, server_id")) {
            ps.setString(1, settings.groupId);
            ps.setString(2, dates.get(dates.size() - 1));
            ps.setString(3, dates.get(0));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    perServer.put(rs.getString("day") + "\u0000" + rs.getString("server_id"), Integer.valueOf(rs.getInt("n")));
                }
            }
        }
        List<StatsSnapshot.DailyCounts> history = new ArrayList<StatsSnapshot.DailyCounts>();
        for (String date : dates) {
            Map<String, Integer> byServer = new LinkedHashMap<String, Integer>();
            for (String server : servers) {
                Integer n = perServer.get(date + "\u0000" + server);
                byServer.put(server, n == null ? Integer.valueOf(0) : n);
            }
            Integer total = totals.get(date);
            history.add(new StatsSnapshot.DailyCounts(date, byServer, total == null ? 0 : total.intValue()));
        }
        return history;
    }

    private List<String> readServers(Connection c, List<String> dates, String monthStart) throws SQLException {
        String historyStart = dates.get(dates.size() - 1);
        String earliest = monthStart.compareTo(historyStart) < 0 ? monthStart : historyStart;
        Set<String> known = new LinkedHashSet<String>();
        // 配置中的名称即管理员预期的列，按书写顺序保留，即使当期为零也展示。
        known.addAll(settings.serverLabels.keySet());
        try (PreparedStatement ps = c.prepareStatement("SELECT DISTINCT server_id FROM " + db.table("checkins") + " WHERE group_id = ? AND day >= ? AND day <= ? ORDER BY server_id")) {
            ps.setString(1, settings.groupId);
            ps.setString(2, earliest);
            ps.setString(3, dates.get(0));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String id = rs.getString(1);
                    if (id != null && !id.isEmpty()) {
                        known.add(id);
                    }
                }
            }
        }
        known.add(settings.serverId);
        return new ArrayList<String>(known);
    }

    /**
     * 活跃人数只读查询：每日取今天、每月取本自然月 1 日至今天。
     * 每服按该服成功打卡的去重玩家数统计；月度合计另查全组 COUNT(DISTINCT)，避免跨服重复计人。
     */
    private StatsSnapshot.Activity readActivity(Connection c, String today, String monthStart, List<String> servers) throws SQLException {
        Map<String, Integer> daily = new LinkedHashMap<String, Integer>();
        Map<String, Integer> monthly = new LinkedHashMap<String, Integer>();
        for (String server : servers) {
            daily.put(server, Integer.valueOf(0));
            monthly.put(server, Integer.valueOf(0));
        }
        int dailyTotal = 0;
        try (PreparedStatement ps = c.prepareStatement("SELECT server_id, COUNT(DISTINCT player_uuid) AS n FROM " + db.table("checkins") + " WHERE group_id = ? AND day = ? GROUP BY server_id")) {
            ps.setString(1, settings.groupId);
            ps.setString(2, today);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String server = rs.getString("server_id");
                    int count = Math.max(0, rs.getInt("n"));
                    if (server != null) {
                        daily.put(server, Integer.valueOf(count));
                    }
                    dailyTotal += count;
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT server_id, COUNT(DISTINCT player_uuid) AS n FROM " + db.table("checkins") + " WHERE group_id = ? AND day >= ? AND day <= ? GROUP BY server_id")) {
            ps.setString(1, settings.groupId);
            ps.setString(2, monthStart);
            ps.setString(3, today);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String server = rs.getString("server_id");
                    if (server != null) {
                        monthly.put(server, Integer.valueOf(Math.max(0, rs.getInt("n"))));
                    }
                }
            }
        }
        int monthlyTotal = 0;
        try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(DISTINCT player_uuid) AS n FROM " + db.table("checkins") + " WHERE group_id = ? AND day >= ? AND day <= ?")) {
            ps.setString(1, settings.groupId);
            ps.setString(2, monthStart);
            ps.setString(3, today);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    monthlyTotal = Math.max(0, rs.getInt("n"));
                }
            }
        }
        return new StatsSnapshot.Activity(today, daily, dailyTotal, monthly, monthlyTotal,
                StatsRules.monthRetentionComplete(settings.historyDays, today));
    }

    /** 只读查看者本人在同组任意后端的成功打卡日期；截止日之外已被保留策略清理。 */
    private StatsSnapshot.CheckInCalendar readCalendar(Connection c, UUID viewer, String today) throws SQLException {
        String cutoff = LocalDate.parse(today).minusDays(Math.max(1, settings.historyDays)).toString();
        List<String> checkedDates = new ArrayList<String>();
        String sql = "SELECT day FROM " + db.table("checkins") + " WHERE group_id = ? AND player_uuid = ? AND day >= ? AND day <= ? ORDER BY day ASC";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, settings.groupId);
            ps.setString(2, viewer.toString());
            ps.setString(3, cutoff);
            ps.setString(4, today);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String day = rs.getString("day");
                    if (day != null) {
                        checkedDates.add(day);
                    }
                }
            }
        }
        return new StatsSnapshot.CheckInCalendar(today, checkedDates, StatsRules.earliestCompleteMonth(today, settings.historyDays));
    }

    private List<StatsSnapshot.RankEntry> readBoard(Connection c, String today, boolean byTotal) throws SQLException {
        String yesterday = LocalDate.parse(today).minusDays(1).toString();
        List<StatsSnapshot.RankEntry> board = new ArrayList<StatsSnapshot.RankEntry>();
        String sql = byTotal
                ? "SELECT player_uuid, player_name, total, last_day, (CASE WHEN (last_day = ? OR last_day = ?) AND streak > 0 THEN streak ELSE 0 END) AS effective_streak FROM " + db.table("players")
                        + " WHERE group_id = ? AND total > 0 ORDER BY total DESC, effective_streak DESC, player_uuid ASC LIMIT ?"
                : "SELECT player_uuid, player_name, total, last_day, streak AS effective_streak FROM " + db.table("players")
                        + " WHERE group_id = ? AND (last_day = ? OR last_day = ?) AND streak > 0"
                        + " ORDER BY effective_streak DESC, total DESC, player_uuid ASC LIMIT ?";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            if (byTotal) {
                ps.setString(1, today);
                ps.setString(2, yesterday);
                ps.setString(3, settings.groupId);
                ps.setInt(4, StatsRules.BOARD_LIMIT);
            } else {
                ps.setString(1, settings.groupId);
                ps.setString(2, today);
                ps.setString(3, yesterday);
                ps.setInt(4, StatsRules.BOARD_LIMIT);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String name = rs.getString("player_name");
                    board.add(new StatsSnapshot.RankEntry(rs.getString("player_uuid"), name == null ? "" : name,
                            Math.max(0, rs.getInt("total")), Math.max(0, rs.getInt("effective_streak")), rs.getString("last_day")));
                }
            }
        }
        return board;
    }

    /**
     * 只读汇总同一 group-id 的现有四张表。一次查询借用一条连接，不锁业务行、不写库。
     * 时间口径与历史清理一致，由调用方传入已按配置时区确定的 today。
     */
    @Override
    public StatsSnapshot snapshot(final UUID uuid, final String fallbackName, final String today) throws Exception {
        if (!db.isConnected()) {
            throw new SQLException("群组数据库未连接");
        }
        final int window = StatsRules.clampHistoryDays(settings.historyDays);
        final List<String> dates = StatsRules.recentDates(today, window);
        return db.query(new SqlFunction<StatsSnapshot>() {
            @Override
            public StatsSnapshot apply(Connection c) throws Exception {
                StatsSnapshot.Self self;
                String sqlSelf = "SELECT player_name, total, streak, last_day, last_ordinal FROM " + db.table("players") + " WHERE group_id = ? AND player_uuid = ?";
                try (PreparedStatement ps = c.prepareStatement(sqlSelf)) {
                    ps.setString(1, settings.groupId);
                    ps.setString(2, uuid.toString());
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            String name = rs.getString("player_name");
                            int total = Math.max(0, rs.getInt("total"));
                            int rawStreak = rs.getInt("streak");
                            String lastDay = rs.getString("last_day");
                            int ordinal = Math.max(0, rs.getInt("last_ordinal"));
                            self = new StatsSnapshot.Self(uuid.toString(), name == null || name.isEmpty() ? (fallbackName == null ? "" : fallbackName) : name,
                                    total, rawStreak, lastDay, ordinal, StatsRules.effectiveStreak(rawStreak, lastDay, today), today.equals(lastDay));
                        } else {
                            self = new StatsSnapshot.Self(uuid.toString(), fallbackName == null ? "" : fallbackName, 0, 0, null, 0, 0, false);
                        }
                    }
                }
                String monthStart = StatsRules.monthStart(today);
                // 服务器列同时参考历史窗口与本月活跃范围，避免短历史窗口漏掉本月曾活跃的其他后端。
                List<String> servers = readServers(c, dates, monthStart);
                List<StatsSnapshot.DailyCounts> history = readHistory(c, dates, servers);
                StatsSnapshot.Activity activity = readActivity(c, today, monthStart, servers);
                List<StatsSnapshot.RankEntry> totalTop = readBoard(c, today, true);
                List<StatsSnapshot.RankEntry> streakTop = readBoard(c, today, false);
                StatsSnapshot.CheckInCalendar calendar = readCalendar(c, uuid, today);
                return new StatsSnapshot(true, today, window, System.currentTimeMillis(), servers, self, history, totalTop, streakTop, activity, calendar);
            }
        });
    }

    @Override
    public void close() {
        db.closeAll();
    }
}
