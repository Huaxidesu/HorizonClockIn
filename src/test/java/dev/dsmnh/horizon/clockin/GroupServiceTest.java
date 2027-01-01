package dev.dsmnh.horizon.clockin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.AfterClass;
import org.junit.Assume;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * 群组模式集成测试：需要可用的 MySQL 与建库权限。
 * 未设置环境变量 HCI_TEST_MYSQL=1 时自动跳过，不会访问数据库。
 * 连接参数通过环境变量 HCI_TEST_MYSQL_HOST/PORT/USER/PASSWORD 提供，不写入仓库。
 */
public class GroupServiceTest {
    private static final String TEST_DB = "horizon_clockin_it";
    private static final String PREFIX = "hci_it_";
    private static String host;
    private static int port;
    private static String user;
    private static String password;
    private static GroupService serverA;
    private static GroupService serverB;

    @BeforeClass
    public static void connect() throws Exception {
        Assume.assumeTrue("未设置 HCI_TEST_MYSQL=1，跳过 MySQL 集成测试", "1".equals(System.getenv("HCI_TEST_MYSQL")));
        host = env("HCI_TEST_MYSQL_HOST", "127.0.0.1");
        port = Integer.parseInt(env("HCI_TEST_MYSQL_PORT", "3306"));
        user = env("HCI_TEST_MYSQL_USER", "root");
        password = env("HCI_TEST_MYSQL_PASSWORD", "");
        Class.forName("com.mysql.cj.jdbc.Driver");
        String base = "jdbc:mysql://" + host + ":" + port + "/?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&connectTimeout=5000";
        try (Connection c = DriverManager.getConnection(base, user, password); Statement st = c.createStatement()) {
            st.executeUpdate("DROP DATABASE IF EXISTS " + TEST_DB);
        }
        serverA = new GroupService(settings("backend-a"), Logger.getLogger("hci-test-a"));
        serverA.connect();
        assertTrue("MySQL 连接失败，无法执行群组集成测试", serverA.isConnected());
        serverB = new GroupService(settings("backend-b"), Logger.getLogger("hci-test-b"));
        serverB.connect();
        assertTrue("第二个后端连接失败", serverB.isConnected());
    }

    @AfterClass
    public static void cleanup() throws Exception {
        if (serverA != null) {
            serverA.close();
        }
        if (serverB != null) {
            serverB.close();
        }
        if (host != null) {
            String base = "jdbc:mysql://" + host + ":" + port + "/?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&connectTimeout=5000";
            try (Connection c = DriverManager.getConnection(base, user, password); Statement st = c.createStatement()) {
                st.executeUpdate("DROP DATABASE IF EXISTS " + TEST_DB);
            } catch (Exception ignored) {
            }
        }
    }

    @Before
    public void clearData() throws Exception {
        try (Connection c = DriverManager.getConnection(dbUrl(), user, password); Statement st = c.createStatement()) {
            st.executeUpdate("DELETE FROM " + PREFIX + "checkins");
            st.executeUpdate("DELETE FROM " + PREFIX + "daily");
            st.executeUpdate("DELETE FROM " + PREFIX + "players");
        }
    }

    private static String env(String key, String fallback) {
        String value = System.getenv(key);
        return value == null || value.isEmpty() ? fallback : value;
    }

    private static String dbUrl() {
        return "jdbc:mysql://" + host + ":" + port + "/" + TEST_DB + "?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&connectTimeout=5000";
    }

    private static ClockSettings settings(String serverId) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("group.enabled", true);
        yaml.set("group.group-id", "it-group");
        yaml.set("group.server-id", serverId);
        yaml.set("group.mysql.host", host);
        yaml.set("group.mysql.port", port);
        yaml.set("group.mysql.database", TEST_DB);
        yaml.set("group.mysql.username", user);
        yaml.set("group.mysql.password", password);
        yaml.set("group.mysql.table-prefix", PREFIX);
        yaml.set("group.mysql.pool-size", 8);
        return ClockSettings.from(yaml, null);
    }

    private static UUID uuid(int n) {
        return UUID.fromString(String.format("00000000-0000-0000-0000-%012d", n));
    }

    @Test
    public void crossServerSharedStatistics() throws Exception {
        UUID alice = uuid(1);
        UUID bob = uuid(2);
        UUID carol = uuid(3);

        CheckInResult a1 = serverA.checkIn(alice, "Alice", "2026-12-23");
        assertTrue(a1.firstToday);
        assertTrue("首次建行应为 firstEver", a1.firstEver);
        assertEquals(1, a1.ordinal);
        assertEquals(1, a1.todayCount);
        assertEquals(1, a1.streak);
        assertEquals(1, a1.total);

        CheckInResult b1 = serverB.checkIn(bob, "Bob", "2026-12-23");
        assertTrue(b1.firstToday);
        assertTrue(b1.firstEver);
        assertEquals(2, b1.ordinal);
        assertEquals(2, b1.todayCount);
        assertEquals(1, b1.streak);
        assertEquals(1, b1.total);

        // Alice 当天换到 B 服：名次、连续、累计不变，只看到更新的今日人数。
        CheckInResult repeat = serverB.checkIn(alice, "Alice", "2026-12-23");
        assertFalse(repeat.firstToday);
        assertFalse("换到另一个后端不应再是 firstEver", repeat.firstEver);
        assertEquals(1, repeat.ordinal);
        assertEquals(2, repeat.todayCount);
        assertEquals(1, repeat.streak);
        assertEquals(1, repeat.total);
        assertEquals(2, serverA.todayCount("2026-12-23"));

        // 次日：Bob 在 A 服打卡，Alice 在 B 服打卡，连续与累计各自 +1。
        CheckInResult bobNext = serverA.checkIn(bob, "Bob", "2026-12-24");
        assertTrue(bobNext.firstToday);
        assertFalse("次日打卡仍是已有玩家", bobNext.firstEver);
        assertEquals(1, bobNext.ordinal);
        assertEquals(2, bobNext.streak);
        assertEquals(2, bobNext.total);
        CheckInResult aliceNext = serverB.checkIn(alice, "Alice", "2026-12-24");
        assertTrue(aliceNext.firstToday);
        assertFalse(aliceNext.firstEver);
        assertEquals(2, aliceNext.ordinal);
        assertEquals(2, aliceNext.todayCount);
        assertEquals(2, aliceNext.streak);
        assertEquals(2, aliceNext.total);

        // 断签一天：连续重置为 1，累计继续增加。
        CheckInResult carolFirst = serverB.checkIn(carol, "Carol", "2026-12-26");
        assertTrue(carolFirst.firstEver);
        assertEquals(1, carolFirst.ordinal);
        assertEquals(1, carolFirst.streak);
        assertEquals(1, carolFirst.total);
        CheckInResult bobAfterGap = serverB.checkIn(bob, "Bob", "2026-12-26");
        assertTrue(bobAfterGap.firstToday);
        assertFalse(bobAfterGap.firstEver);
        assertEquals(2, bobAfterGap.ordinal);
        assertEquals(1, bobAfterGap.streak);
        assertEquals(3, bobAfterGap.total);
        assertEquals(2, serverA.todayCount("2026-12-26"));
        assertEquals(2, serverA.todayCount("2026-12-23"));

        // 明细表记录来源服务器，名次与当日人数一致。
        try (Connection c = DriverManager.getConnection(dbUrl(), user, password)) {
            assertEquals("backend-a", checkinServer(c, alice, "2026-12-23"));
            assertEquals("backend-b", checkinServer(c, alice, "2026-12-24"));
            assertEquals("backend-a", checkinServer(c, bob, "2026-12-24"));
            assertEquals(2, checkinOrdinal(c, bob, "2026-12-23"));
            assertEquals(1, checkinOrdinal(c, alice, "2026-12-23"));
        }
    }

    private static String checkinServer(Connection c, UUID uuid, String day) throws Exception {
        try (PreparedStatement ps = c.prepareStatement("SELECT server_id FROM " + PREFIX + "checkins WHERE group_id = ? AND day = ? AND player_uuid = ?")) {
            ps.setString(1, "it-group");
            ps.setString(2, day);
            ps.setString(3, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getString(1);
            }
        }
    }

    private static int checkinOrdinal(Connection c, UUID uuid, String day) throws Exception {
        try (PreparedStatement ps = c.prepareStatement("SELECT ordinal FROM " + PREFIX + "checkins WHERE group_id = ? AND day = ? AND player_uuid = ?")) {
            ps.setString(1, "it-group");
            ps.setString(2, day);
            ps.setString(3, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getInt(1);
            }
        }
    }

    @Test
    public void concurrentPlayersGetUniqueOrdinalsAcrossServers() throws Exception {
        final int players = 24;
        final String day = "2026-12-25";
        final CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<CheckInResult>> futures = new ArrayList<Future<CheckInResult>>();
            for (int i = 0; i < players; i++) {
                final int index = i;
                futures.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    GroupService target = index % 2 == 0 ? serverA : serverB;
                    return target.checkIn(uuid(100 + index), "Player" + index, day);
                }));
            }
            start.countDown();
            Set<Integer> ordinals = new HashSet<Integer>();
            for (Future<CheckInResult> future : futures) {
                CheckInResult result = future.get(20, TimeUnit.SECONDS);
                assertTrue("每个玩家当天首次打卡应为 firstToday", result.firstToday);
                assertTrue("每个新玩家首次建库应为 firstEver", result.firstEver);
                ordinals.add(result.ordinal);
                assertEquals(1, result.streak);
                assertEquals(1, result.total);
            }
            assertEquals(players, ordinals.size());
            for (int i = 1; i <= players; i++) {
                assertTrue("缺少名次 " + i, ordinals.contains(i));
            }
            assertEquals(players, serverA.todayCount(day));
            assertEquals(players, serverB.todayCount(day));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void concurrentRepeatJoinsForSamePlayerCountOnce() throws Exception {
        final UUID player = uuid(999);
        final String day = "2026-12-27";
        final int attempts = 10;
        final CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(attempts);
        try {
            List<Future<CheckInResult>> futures = new ArrayList<Future<CheckInResult>>();
            for (int i = 0; i < attempts; i++) {
                final int index = i;
                futures.add(pool.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    GroupService target = index % 2 == 0 ? serverA : serverB;
                    return target.checkIn(player, "SamePlayer", day);
                }));
            }
            start.countDown();
            int firstCount = 0;
            int firstEverCount = 0;
            for (Future<CheckInResult> future : futures) {
                CheckInResult result = future.get(20, TimeUnit.SECONDS);
                if (result.firstToday) {
                    firstCount++;
                }
                if (result.firstEver) {
                    firstEverCount++;
                }
                assertEquals(1, result.ordinal);
                assertEquals(1, result.todayCount);
                assertEquals(1, result.streak);
                assertEquals(1, result.total);
            }
            assertEquals("同一玩家并发打卡只应有一次首次计入", 1, firstCount);
            assertEquals("同一玩家并发打卡只应有一次首次建库", 1, firstEverCount);
            assertEquals(1, serverA.todayCount(day));
            try (Connection c = DriverManager.getConnection(dbUrl(), user, password); Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + PREFIX + "checkins WHERE group_id = 'it-group' AND day = '" + day + "'")) {
                assertTrue(rs.next());
                assertEquals(1, rs.getInt(1));
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void groupsAreIsolatedInSameDatabase() throws Exception {
        YamlConfiguration other = new YamlConfiguration();
        other.set("group.enabled", true);
        other.set("group.group-id", "other-group");
        other.set("group.server-id", "backend-c");
        other.set("group.mysql.host", host);
        other.set("group.mysql.port", port);
        other.set("group.mysql.database", TEST_DB);
        other.set("group.mysql.username", user);
        other.set("group.mysql.password", password);
        other.set("group.mysql.table-prefix", PREFIX);
        other.set("group.mysql.pool-size", 2);
        GroupService serverC = new GroupService(ClockSettings.from(other, null), Logger.getLogger("hci-test-c"));
        serverC.connect();
        try {
            assertTrue(serverC.isConnected());
            CheckInResult inA = serverA.checkIn(uuid(501), "GroupA", "2026-12-28");
            CheckInResult inC = serverC.checkIn(uuid(502), "GroupC", "2026-12-28");
            assertEquals(1, inA.ordinal);
            assertEquals(1, inC.ordinal);
            assertEquals(1, serverA.todayCount("2026-12-28"));
            assertEquals(1, serverC.todayCount("2026-12-28"));
        } finally {
            serverC.close();
        }
    }
}
