package dev.dsmnh.horizon.clockin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Collections;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.AfterClass;
import org.junit.Assume;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.FixMethodOrder;
import org.junit.Test;
import org.junit.runners.MethodSorters;

/**
 * 真实 MySQL 的群组统计与在线租约测试。未设置 HCI_TEST_MYSQL=1 时整体跳过，不访问数据库。
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
public class OnlinePresenceIntegrationTest {
    private static final String TEST_DB = "horizon_clockin_stats_it";
    private static final String PREFIX = "hci_si_";
    private static String host;
    private static int port;
    private static String user;
    private static String password;
    private static GroupService serverA;
    private static GroupService serverB;
    private static GroupService otherGroup;
    private static GroupService otherPrefix;

    @BeforeClass
    public static void connectAll() throws Exception {
        Assume.assumeTrue("未设置 HCI_TEST_MYSQL=1，跳过 MySQL 集成测试", "1".equals(System.getenv("HCI_TEST_MYSQL")));
        host = env("HCI_TEST_MYSQL_HOST", "127.0.0.1");
        port = Integer.parseInt(env("HCI_TEST_MYSQL_PORT", "3306"));
        user = env("HCI_TEST_MYSQL_USER", "root");
        password = env("HCI_TEST_MYSQL_PASSWORD", "");
        Class.forName("com.mysql.cj.jdbc.Driver");
        try (Connection c = DriverManager.getConnection(baseUrl(), user, password); Statement st = c.createStatement()) {
            st.executeUpdate("DROP DATABASE IF EXISTS " + TEST_DB);
        }
        serverA = open(newService("gtnh1", "stats-it", PREFIX));
        serverB = open(newService("gtnh2", "stats-it", PREFIX));
        otherGroup = open(newService("gtnh3", "different-group", PREFIX));
        otherPrefix = open(newService("gtnh1", "stats-it", "hci_other_"));
        assertEquals(1, serverA.getSchemaVersion());
        assertEquals("原四张业务表结构版本不变", 1, GroupDatabase.SCHEMA_VERSION);
    }

    private static GroupService newService(String serverId, String groupId, String prefix) {
        return newService(serverId, groupId, prefix, user, password);
    }

    private static GroupService newService(String serverId, String groupId, String prefix, String loginUser, String loginPassword) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("group.enabled", true);
        yaml.set("group.group-id", groupId);
        yaml.set("group.server-id", serverId);
        yaml.set("group.mysql.host", host);
        yaml.set("group.mysql.port", port);
        yaml.set("group.mysql.database", TEST_DB);
        yaml.set("group.mysql.username", loginUser);
        yaml.set("group.mysql.password", loginPassword);
        yaml.set("group.mysql.table-prefix", prefix);
        yaml.set("group.mysql.pool-size", 4);
        yaml.set("history-days", 7);
        // 标签顺序 gtnh2 在前；gtnh1 由本服补入，验证配置顺序保持。
        yaml.set("stats.server-labels.gtnh2", "&b二服");
        yaml.set("stats.server-labels.gtnh1", "&6一服");
        return new GroupService(ClockSettings.from(yaml, null), Logger.getLogger("OnlinePresenceIntegrationTest-" + serverId));
    }

    private static GroupService open(GroupService s) throws Exception {
        s.connect();
        assertTrue("MySQL 连接失败", s.isConnected());
        return s;
    }

    @AfterClass
    public static void cleanup() throws Exception {
        for (GroupService s : new GroupService[]{serverA, serverB, otherGroup, otherPrefix}) {
            if (s != null) {
                s.close();
            }
        }
        if (host != null) {
            try (Connection c = DriverManager.getConnection(baseUrl(), user, password); Statement st = c.createStatement()) {
                st.executeUpdate("DROP DATABASE IF EXISTS " + TEST_DB);
            } catch (Exception ignored) {
            }
            try (Connection c = DriverManager.getConnection(baseUrl(), user, password); Statement st = c.createStatement()) {
                st.executeUpdate("DROP USER IF EXISTS 'hci_limited'@'%'");
            } catch (Exception ignored) {
            }
        }
    }

    @Before
    public void clearRows() throws Exception {
        try (Connection c = DriverManager.getConnection(dbUrl(), user, password); Statement st = c.createStatement()) {
            st.executeUpdate("DELETE FROM " + PREFIX + "checkins");
            st.executeUpdate("DELETE FROM " + PREFIX + "daily");
            st.executeUpdate("DELETE FROM " + PREFIX + "players");
            try {
                st.executeUpdate("DELETE FROM " + PREFIX + "presence");
                st.executeUpdate("DELETE FROM " + PREFIX + "presence_members");
            } catch (SQLException missingAfterFailureCase) {
                // 故障注入用例会暂时删表，后续用例自行重建。
            }
            try {
                st.executeUpdate("DELETE FROM hci_other_presence_members");
            } catch (SQLException missingOtherMemberTable) {
            }
            try {
                st.executeUpdate("DELETE FROM hci_other_presence");
            } catch (SQLException missingOtherPrefix) {
            }
        }
    }

    private static String env(String key, String fallback) {
        String value = System.getenv(key);
        return value == null || value.isEmpty() ? fallback : value;
    }

    private static String baseUrl() {
        return "jdbc:mysql://" + host + ":" + port + "/?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&connectTimeout=5000";
    }

    private static String dbUrl() {
        return "jdbc:mysql://" + host + ":" + port + "/" + TEST_DB + "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&connectTimeout=5000";
    }

    private static UUID uuid(int n) {
        return UUID.fromString(String.format("00000000-0000-0000-0000-%012d", n));
    }

    @Test
    public void aGroupSnapshotReadsBothServersHistoryAndRanksWithoutMutation() throws Exception {
        UUID alice = uuid(1);
        UUID carol = uuid(2);
        UUID bob = uuid(3);
        UUID dave = uuid(4);
        String d1 = "2027-01-01";
        String d2 = "2027-01-02";
        String today = "2027-01-03";

        serverA.checkIn(alice, "Alice", d1);
        CheckInResult movedSameDay = serverB.checkIn(alice, "Alice", d1);
        assertFalse("同日已打卡后再到另一后端不增人数", movedSameDay.firstToday);
        serverB.checkIn(bob, "Bob", d1);
        serverA.checkIn(dave, "Dave", d1);

        serverB.checkIn(alice, "Alice", d2);
        serverA.checkIn(carol, "Carol", d2);
        serverB.checkIn(bob, "Bob", d2);

        CheckInResult aliceToday = serverA.checkIn(alice, "Alice", today);
        assertTrue(aliceToday.firstToday);
        CheckInResult carolToday = serverB.checkIn(carol, "Carol", today);
        assertEquals(2, carolToday.ordinal);
        assertEquals("今天只有 Alice 与 Carol 完成打卡，Bob 虽昨天连续但今天未打", 2, carolToday.todayCount);

        try (Connection c = DriverManager.getConnection(dbUrl(), user, password); Statement st = c.createStatement()) {
            ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + PREFIX + "checkins");
            assertTrue(rs.next());
            assertEquals("7 次成功首打，各保留首次后端", 8, rs.getInt(1));
        }

        StatsSnapshot view = serverA.snapshot(carol, "fallback", today);
        assertTrue(view.groupMode);
        assertEquals(today, view.today);
        assertEquals(7, view.historyWindowDays);
        assertEquals(java.util.Arrays.asList("gtnh2", "gtnh1"), view.servers);
        assertEquals("Carol", view.self.name);
        assertEquals(2, view.self.total);
        assertEquals(2, view.self.rawStreak);
        assertEquals(2, view.self.effectiveStreak);
        assertEquals(2, view.self.lastOrdinal);
        assertTrue(view.self.checkedToday);

        StatsSnapshot bobView = serverB.snapshot(bob, "Bob", today);
        assertEquals("昨天仍连续、今天未打卡", 2, bobView.self.effectiveStreak);
        assertFalse(bobView.self.checkedToday);
        StatsSnapshot daveView = serverA.snapshot(dave, "Dave", today);
        assertEquals(1, daveView.self.rawStreak);
        assertEquals("前天打过，当前有效连续归零", 0, daveView.self.effectiveStreak);
        StatsSnapshot ghostView = serverA.snapshot(uuid(999), "Ghost", today);
        assertEquals("Ghost", ghostView.self.name);
        assertEquals(0, ghostView.self.total);
        assertFalse(ghostView.self.checkedToday);

        assertEquals("累计榜含离线且断签的历史玩家", 4, view.totalTop.size());
        assertEquals("Alice", view.totalTop.get(0).name);
        assertEquals(3, view.totalTop.get(0).total);
        assertEquals("Carol", view.totalTop.get(1).name);
        assertEquals("Bob", view.totalTop.get(2).name);
        assertEquals("Dave", view.totalTop.get(3).name);
        assertEquals(3, view.streakTop.size());
        assertEquals("Alice", view.streakTop.get(0).name);
        assertEquals(3, view.streakTop.get(0).effectiveStreak);
        assertEquals("Carol", view.streakTop.get(1).name);
        assertEquals("Bob", view.streakTop.get(2).name);
        assertEquals("2天连续但今日未打仍在，断签者不入", 2, view.streakTop.get(2).effectiveStreak);

        assertEquals(7, view.historyNewestFirst.size());
        StatsSnapshot.DailyCounts h0 = view.historyNewestFirst.get(0);
        StatsSnapshot.DailyCounts h1 = view.historyNewestFirst.get(1);
        StatsSnapshot.DailyCounts h2 = view.historyNewestFirst.get(2);
        assertEquals(today, h0.date);
        assertEquals(Integer.valueOf(1), h0.byServer.get("gtnh1"));
        assertEquals(Integer.valueOf(1), h0.byServer.get("gtnh2"));
        assertEquals(2, h0.total);
        assertEquals("换服重进只记首次后端，今日总数是成功打卡人数", 3, h1.total);
        assertEquals(Integer.valueOf(1), h1.byServer.get("gtnh1"));
        assertEquals(Integer.valueOf(2), h1.byServer.get("gtnh2"));
        assertEquals("前一天在A打、后一天在B打各归首次所在服", 3, h2.total);
        assertEquals(Integer.valueOf(2), h2.byServer.get("gtnh1"));
        assertEquals(Integer.valueOf(1), h2.byServer.get("gtnh2"));
        StatsSnapshot.DailyCounts missing = view.historyNewestFirst.get(3);
        assertEquals("2026-12-31", missing.date);
        assertEquals(0, missing.total);
        assertEquals(Integer.valueOf(0), missing.byServer.get("gtnh1"));
        assertEquals(Integer.valueOf(0), missing.byServer.get("gtnh2"));

        // 查询是只读的：行数、名次、累计、连续、每日人数和租约表均不被 snapshot 修改。
        try (Connection c = DriverManager.getConnection(dbUrl(), user, password); Statement st = c.createStatement()) {
            ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + PREFIX + "checkins");
            assertTrue(rs.next());
            assertEquals(8, rs.getInt(1));
            rs = st.executeQuery("SELECT COUNT(*) FROM " + PREFIX + "presence");
            assertTrue(rs.next());
            assertEquals(0, rs.getInt(1));
            rs = st.executeQuery("SELECT total, streak, last_ordinal FROM " + PREFIX + "players WHERE group_id='stats-it' AND player_uuid='" + alice + "'");
            assertTrue(rs.next());
            assertEquals(3, rs.getInt(1));
            assertEquals(3, rs.getInt(2));
            assertEquals(1, rs.getInt(3));
        }
        assertEquals(2, serverA.todayCount(today));

        // 每日活跃与每月活跃：按成功打卡的 UUID 去重，按月排除上月；两服月活跃有重叠但合计只计一次。
        StatsSnapshot.Activity active = view.activity;
        assertEquals(today, active.today);
        assertEquals("2027-01", active.month);
        assertEquals(2, active.dailyTotal);
        assertEquals(Integer.valueOf(1), active.dailyByServer.get("gtnh1"));
        assertEquals(Integer.valueOf(1), active.dailyByServer.get("gtnh2"));
        assertEquals("Alice、Bob、Carol、Dave 四人本月均有打卡记录", 4, active.monthlyTotal);
        assertEquals("gtnh1: Alice、Dave、Carol", Integer.valueOf(3), active.monthlyByServer.get("gtnh1"));
        assertEquals("gtnh2: Bob、Alice、Carol", Integer.valueOf(3), active.monthlyByServer.get("gtnh2"));
        assertTrue("7 天保留覆盖本月已过日期，月活跃完整", active.monthlyComplete);
        StatsSnapshot.CheckInCalendar calendar = view.checkInCalendar;
        assertEquals("个人月历只含 Carol 在全组任意后端的打卡日，不混入 Alice/Bob",
                java.util.Arrays.asList("2027-01-02", "2027-01-03"), calendar.checkedDates);
        assertTrue(calendar.isChecked("2027-01-02"));
        assertTrue("跨后端的当日记录也属于本人", calendar.isChecked("2027-01-03"));
        assertFalse(calendar.isChecked("2027-01-01"));
        assertEquals("保留7天时12月不完整，最早只展示完整的本月", "2027-01", calendar.earliestMonth);
        assertEquals("2027-01", calendar.latestMonth);
        assertEquals("其他玩家各自看到自己的月历", java.util.Arrays.asList("2027-01-01", "2027-01-02"), bobView.checkInCalendar.checkedDates);
        assertTrue("无打卡的 Ghost 得到空日历", ghostView.checkInCalendar.checkedDates.isEmpty());
        assertEquals("查询后业务行仍不变", 8, countRows("checkins"));
        assertEquals("查询后心跳表仍不被写入", 0, countRows("presence"));
    }

    private static int countRows(String table) throws Exception {
        try (Connection c = DriverManager.getConnection(dbUrl(), user, password); Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + PREFIX + table)) {
            assertTrue(rs.next());
            return rs.getInt(1);
        }
    }


    @Test
    public void bPresenceLeasesSumOnlyHealthySameGroupAndPrefix() throws Exception {
        assertTrue(serverA.isPresenceReady());
        serverA.heartbeatPresence(11);
        serverB.heartbeatPresence(12);
        otherGroup.heartbeatPresence(100);
        otherPrefix.heartbeatPresence(1000);

        assertEquals("只统计同组同表前缀的其他后端", 12L, serverA.remoteOnlineCount(OnlinePresenceService.LEASE_TTL_MS));
        assertEquals(11L, serverB.remoteOnlineCount(OnlinePresenceService.LEASE_TTL_MS));
        long totalA = OnlineCountRules.group(11, serverA.remoteOnlineCount(OnlinePresenceService.LEASE_TTL_MS)).getCount();
        long totalB = OnlineCountRules.group(12, serverB.remoteOnlineCount(OnlinePresenceService.LEASE_TTL_MS)).getCount();
        assertEquals("各端使用本服准确在线值加对方上报值，结果一致", 23L, totalA);
        assertEquals(23L, totalB);

        serverA.heartbeatPresence(5);
        try (Connection c = DriverManager.getConnection(dbUrl(), user, password); Statement st = c.createStatement()) {
            ResultSet rs = st.executeQuery("SELECT COUNT(*), MAX(online_count) FROM " + PREFIX + "presence WHERE group_id='stats-it' AND server_id='gtnh1'");
            assertTrue(rs.next());
            assertEquals("重复心跳仅更新单行", 1, rs.getInt(1));
            assertEquals(5, rs.getInt(2));
        }
        assertEquals(17L, OnlineCountRules.group(12, serverB.remoteOnlineCount(OnlinePresenceService.LEASE_TTL_MS)).getCount());
        assertEquals(17L, OnlineCountRules.group(5, serverA.remoteOnlineCount(OnlinePresenceService.LEASE_TTL_MS)).getCount());
        assertEquals("B 读取到的远端是 A 最新的 5", 5L, serverB.remoteOnlineCount(OnlinePresenceService.LEASE_TTL_MS));
        assertEquals("A 读取到的远端是 B 的 12", 12L, serverA.remoteOnlineCount(OnlinePresenceService.LEASE_TTL_MS));

        serverB.heartbeatPresence(0);
        assertEquals("零人后端仍上报 0，不影响其他服", 0L, serverA.remoteOnlineCount(OnlinePresenceService.LEASE_TTL_MS));

        try (Connection c = DriverManager.getConnection(dbUrl(), user, password); Statement st = c.createStatement()) {
            st.executeUpdate("UPDATE " + PREFIX + "presence SET updated_at = TIMESTAMPADD(MICROSECOND, -11000000, CURRENT_TIMESTAMP(3)) WHERE group_id='stats-it' AND server_id='gtnh2'");
        }
        assertEquals("超过租约有效期的旧上报不计入", 0L, serverA.remoteOnlineCount(OnlinePresenceService.LEASE_TTL_MS));
        assertEquals("远端过期不影响自己的行被另一端读取（gtnh1仍新鲜）", 5L, serverB.remoteOnlineCount(OnlinePresenceService.LEASE_TTL_MS));

        serverB.heartbeatPresence(12);
        assertEquals(12L, serverA.remoteOnlineCount(OnlinePresenceService.LEASE_TTL_MS));
        serverA.clearPresence();
        serverB.clearPresence();
        assertEquals(0L, serverA.remoteOnlineCount(OnlinePresenceService.LEASE_TTL_MS));
        assertEquals(0L, serverB.remoteOnlineCount(OnlinePresenceService.LEASE_TTL_MS));
        try (Connection c = DriverManager.getConnection(dbUrl(), user, password); Statement st = c.createStatement()) {
            ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + PREFIX + "presence");
            assertTrue(rs.next());
            assertEquals("同表其他群组不受清理影响", 1, rs.getInt(1));
            rs = st.executeQuery("SELECT COUNT(*) FROM hci_other_presence WHERE online_count=1000");
            assertTrue(rs.next());
            assertEquals("其他表前缀不受清理影响", 1, rs.getInt(1));
        }
    }

    private static void awaitOnlineCount(String serverId, int expected, long timeoutMillis) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        int last = Integer.MIN_VALUE;
        while (System.currentTimeMillis() < deadline) {
            try (Connection c = DriverManager.getConnection(dbUrl(), user, password);
                 java.sql.PreparedStatement ps = c.prepareStatement("SELECT online_count FROM " + PREFIX + "presence WHERE group_id='stats-it' AND server_id=?")) {
                ps.setString(1, serverId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        last = rs.getInt(1);
                        if (last == expected) {
                            return;
                        }
                    }
                }
            }
            Thread.sleep(40L);
        }
        fail("等待 " + serverId + " 心跳变为 " + expected + " 超时，最后为 " + last);
    }

    @Test
    public void bzPresenceServicePublishesOnStartAndChangesThenDeletesOwnLease() throws Exception {
        OnlinePresenceService a = new OnlinePresenceService(serverA, Logger.getLogger("PresenceService-A"));
        OnlinePresenceService b = new OnlinePresenceService(serverB, Logger.getLogger("PresenceService-B"));
        try {
            a.start(java.util.Arrays.asList(uuid(301), uuid(302)));
            b.start(java.util.Arrays.asList(uuid(311), uuid(312), uuid(313)));
            awaitOnlineCount("gtnh1", 2, 5000L);
            awaitOnlineCount("gtnh2", 3, 5000L);
            assertEquals("独立心跳发布后可互读远端", 3L, serverA.remoteOnlineCount(OnlinePresenceService.LEASE_TTL_MS));
            assertEquals(2L, serverB.remoteOnlineCount(OnlinePresenceService.LEASE_TTL_MS));
            a.updateLocalRoster(java.util.Arrays.asList(uuid(301), uuid(302), uuid(303), uuid(304)));
            awaitOnlineCount("gtnh1", 4, 2500L);
            assertEquals("上线变化后远端下一次查询读到新值", 4L, serverB.remoteOnlineCount(OnlinePresenceService.LEASE_TTL_MS));
            b.updateLocalRoster(Collections.<UUID>emptyList());
            awaitOnlineCount("gtnh2", 0, 2500L);
            assertEquals("某端无人时汇总包含其 0 而不影响本服", 0L, serverA.remoteOnlineCount(OnlinePresenceService.LEASE_TTL_MS));
            b.shutdown();
            b.shutdown();
            assertEquals("停用端删除自己的租约，留下仍在线端", 4L, serverB.remoteOnlineCount(OnlinePresenceService.LEASE_TTL_MS));
            assertEquals("远端 B 已清理，A 仅统计所有有效远端", 0L, serverA.remoteOnlineCount(OnlinePresenceService.LEASE_TTL_MS));
        } finally {
            a.shutdown();
            b.shutdown();
        }
        try (Connection c = DriverManager.getConnection(dbUrl(), user, password); Statement st = c.createStatement()) {
            ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + PREFIX + "presence WHERE group_id='stats-it'");
            assertTrue(rs.next());
            assertEquals("两端正常停用后无残留租约行", 0, rs.getInt(1));
        }
    }

    @Test
    public void bbPresenceMembersDeduplicateHandoffAndHonorLeaseScopeAndExpiry() throws Exception {
        UUID alice = uuid(201);
        UUID carol = uuid(202);
        UUID bob = uuid(203);
        long ttl = OnlinePresenceService.LEASE_TTL_MS;
        serverA.heartbeatPresence(2, java.util.Arrays.asList(alice, carol));
        serverB.heartbeatPresence(1, java.util.Arrays.asList(bob));
        otherGroup.heartbeatPresence(1, java.util.Arrays.asList(uuid(204)));
        otherPrefix.heartbeatPresence(1, java.util.Arrays.asList(uuid(205)));

        assertEquals("A 只看远端 B 的 Bob，不计同表其他群组或其他前缀",
                1L, serverA.remoteUniquePlayerCount(ttl, java.util.Arrays.asList(alice, carol)));
        assertEquals("B 看到 A 的 Alice 与 Carol", 2L, serverB.remoteUniquePlayerCount(ttl, java.util.Arrays.asList(bob)));
        assertEquals(3L, OnlineCountRules.group(2, serverA.remoteUniquePlayerCount(ttl, java.util.Arrays.asList(alice, carol))).getCount());
        assertEquals(3L, OnlineCountRules.group(1, serverB.remoteUniquePlayerCount(ttl, java.util.Arrays.asList(bob))).getCount());

        // 模拟玩家 Alice 通过代理从 A 切到 B；A 的旧心跳仍含 Alice，B 的新名单已含 Alice。
        serverB.heartbeatPresence(2, java.util.Arrays.asList(bob, alice));
        assertEquals("B 本地已有 Alice，远端 A 的 Alice 旧租约必须剔除，只余 Carol",
                1L, serverB.remoteUniquePlayerCount(ttl, java.util.Arrays.asList(bob, alice)));
        assertEquals("B 卡片：本地 Bob+Alice 加远端 Carol = 3，不是 4", 3L,
                OnlineCountRules.group(2, serverB.remoteUniquePlayerCount(ttl, java.util.Arrays.asList(bob, alice))).getCount());
        assertEquals("A 实际只剩 Carol，远端 B 的 Bob、Alice 均计一次",
                2L, serverA.remoteUniquePlayerCount(ttl, java.util.Arrays.asList(carol)));
        assertEquals(3L, OnlineCountRules.group(1, serverA.remoteUniquePlayerCount(ttl, java.util.Arrays.asList(carol))).getCount());

        serverA.heartbeatPresence(1, java.util.Arrays.asList(carol));
        assertEquals("切换稳定后仍然总和 3", 3L,
                OnlineCountRules.group(2, serverB.remoteUniquePlayerCount(ttl, java.util.Arrays.asList(bob, alice))).getCount());
        try (Connection c = DriverManager.getConnection(dbUrl(), user, password); Statement st = c.createStatement()) {
            ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + PREFIX + "presence_members WHERE group_id='stats-it' AND server_id='gtnh2'");
            assertTrue(rs.next());
            assertEquals("每次心跳替换自己的成员快照，无残留重复行", 2, rs.getInt(1));
        }

        try (Connection c = DriverManager.getConnection(dbUrl(), user, password); Statement st = c.createStatement()) {
            st.executeUpdate("UPDATE " + PREFIX + "presence_members SET updated_at = TIMESTAMPADD(MICROSECOND, -11000000, CURRENT_TIMESTAMP(3)) WHERE group_id='stats-it' AND server_id='gtnh1'");
        }
        assertEquals("成员租约超过 TTL 后不再把旧后端的人算入", 0L,
                serverB.remoteUniquePlayerCount(ttl, java.util.Arrays.asList(bob, alice)));
        serverA.heartbeatPresence(1, java.util.Arrays.asList(carol));
        assertEquals("恢复心跳后可重新计入", 1L,
                serverB.remoteUniquePlayerCount(ttl, java.util.Arrays.asList(bob, alice)));

        serverB.heartbeatPresence(0, Collections.<UUID>emptyList());
        assertEquals("后端清空所有成员后，远端不再计任何幽灵人数", 0L,
                serverA.remoteUniquePlayerCount(ttl, java.util.Arrays.asList(carol)));
        try (Connection c = DriverManager.getConnection(dbUrl(), user, password); Statement st = c.createStatement()) {
            ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + PREFIX + "presence_members");
            assertTrue(rs.next());
            assertEquals("仅同表同群组 A 的 Carol 与远端隔离用例的成员保留，B 清空为 0；A 1 + otherGroup 1 = 2", 2, rs.getInt(1));
        }
        serverA.clearPresence();
        otherGroup.clearPresence();
        otherPrefix.clearPresence();
        assertEquals(0L, serverB.remoteUniquePlayerCount(ttl, java.util.Arrays.asList(bob, alice)));
        try (Connection c = DriverManager.getConnection(dbUrl(), user, password); Statement st = c.createStatement()) {
            ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + PREFIX + "presence_members");
            assertTrue(rs.next());
            assertEquals("清理自己的成员行不触碰其他群组或前缀", 0, rs.getInt(1));
        }
    }

    @Test
    public void cMissingPresenceTableDoesNotPreventCheckInAndCanRecover() throws Exception {
        UUID alice = uuid(501);
        try (Connection c = DriverManager.getConnection(dbUrl(), user, password); Statement st = c.createStatement()) {
            st.executeUpdate("DROP TABLE " + PREFIX + "presence");
        }
        try {
            serverA.heartbeatPresence(7);
            fail("表缺失时心跳应失败供上层降级");
        } catch (SQLException expected) {
        }
        try {
            serverA.remoteOnlineCount(OnlinePresenceService.LEASE_TTL_MS);
            fail("表缺失时汇总应失败，不能返回 0 冒充完整");
        } catch (SQLException expected) {
        }
        CheckInResult result = serverA.checkIn(alice, "Alice", "2027-01-04");
        assertTrue("在线租约表故障不影响打卡", result.firstToday);
        assertEquals(1, serverA.todayCount("2027-01-04"));
    }

    @Test
    public void zPresenceSchemaCanBeRecreatedWithoutChangingBusinessTables() throws Exception {
        // 上一测试故意删了辅助表；重连应只重建它，不要求改动业务表或数据。
        serverA.checkIn(uuid(501), "Alice", "2027-01-04");
        serverA.close();
        serverA = open(newService("gtnh1", "stats-it", PREFIX));
        assertTrue(serverA.isPresenceReady());
        serverA.heartbeatPresence(3);
        assertEquals(3L, serverB.remoteOnlineCount(OnlinePresenceService.LEASE_TTL_MS));
        try (Connection c = DriverManager.getConnection(dbUrl(), user, password); Statement st = c.createStatement()) {
            ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + PREFIX + "players WHERE player_uuid='" + uuid(501) + "'");
            assertTrue(rs.next());
            assertEquals("重建辅助表后既有打卡记录仍在", 1, rs.getInt(1));
            rs = st.executeQuery("SELECT MAX(version) FROM " + PREFIX + "schema");
            assertTrue(rs.next());
            assertEquals(1, rs.getInt(1));
        }
    }
    @Test
    public void zzDmlOnlyAccountCanStillCheckInAndDegradesPresence() throws Exception {
        final String testPassword = "HciTest-DmlOnly-7x";
        try (Connection c = DriverManager.getConnection(baseUrl(), user, password); Statement st = c.createStatement()) {
            st.executeUpdate("DROP USER IF EXISTS 'hci_limited'@'%'");
            st.executeUpdate("CREATE USER 'hci_limited'@'%' IDENTIFIED BY '" + testPassword + "'");
            st.executeUpdate("GRANT SELECT, INSERT, UPDATE, DELETE ON " + TEST_DB + ".* TO 'hci_limited'@'%'");
            st.executeUpdate("DROP TABLE " + TEST_DB + "." + PREFIX + "presence");
        }
        GroupService limited = newService("gtnh1", "stats-it", PREFIX, "hci_limited", testPassword);
        try {
            limited.connect();
            assertTrue("仅 DML 权限的既有业务表账号应能连接", limited.isConnected());
            assertFalse("无 CREATE 权限时辅助表未创建，在线汇总标记不可用", limited.isPresenceReady());
            CheckInResult checked = limited.checkIn(uuid(801), "Limited", "2027-01-05");
            assertTrue("缺少建表权限不影响正常打卡", checked.firstToday);
            assertEquals(1, limited.todayCount("2027-01-05"));
            try {
                limited.heartbeatPresence(1);
                fail("辅助表不存在时心跳应抛异常供降级");
            } catch (SQLException expected) {
            }
            try {
                limited.remoteOnlineCount(OnlinePresenceService.LEASE_TTL_MS);
                fail("辅助表不存在时汇总必须失败而不是返回不完整合计");
            } catch (SQLException expected) {
            }
            StatsSnapshot view = limited.snapshot(uuid(801), "Limited", "2027-01-05");
            assertTrue("只读统计使用业务表 SELECT 仍可用", view.groupMode);
            assertEquals(1, view.self.total);
        } finally {
            limited.close();
        }
    }

}
