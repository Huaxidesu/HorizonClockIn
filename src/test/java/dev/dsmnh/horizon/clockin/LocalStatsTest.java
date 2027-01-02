package dev.dsmnh.horizon.clockin;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class LocalStatsTest {
    private File dir;
    private File dataFile;
    private LocalStore store;
    private final UUID alice = UUID.fromString("00000000-0000-0000-0000-000000000011");
    private final UUID bob = UUID.fromString("00000000-0000-0000-0000-000000000022");
    private final String today = "2027-01-03";

    @Before
    public void setUp() throws Exception {
        dir = Files.createTempDirectory("horizon-clockin-stats-local").toFile();
        dataFile = new File(dir, "data.yml");
        store = new LocalStore(dataFile, 3, Logger.getLogger("LocalStatsTest"));
    }

    @After
    public void tearDown() {
        File[] files = dir == null ? null : dir.listFiles();
        if (files != null) {
            for (File f : files) {
                f.delete();
            }
        }
        if (dir != null) {
            dir.delete();
        }
    }

    @Test
    public void emptyStoreHasFriendlyZeroSnapshotAndLocalOnly() throws Exception {
        StatsSnapshot s = store.snapshot(alice, "Alice", today);
        assertFalse(s.groupMode);
        assertEquals(Collections.singletonList("本服"), s.servers);
        assertEquals(today, s.today);
        assertEquals(3, s.historyWindowDays);
        assertEquals(0, s.self.total);
        assertEquals(0, s.self.effectiveStreak);
        assertEquals("Alice", s.self.name);
        assertFalse(s.self.checkedToday);
        assertEquals(0, s.totalTop.size());
        assertEquals(0, s.streakTop.size());
        assertEquals(Arrays.asList("2027-01-03", "2027-01-02", "2027-01-01"), dates(s));
        for (StatsSnapshot.DailyCounts day : s.historyNewestFirst) {
            assertEquals(0, day.total);
            assertEquals(Integer.valueOf(0), day.byServer.get("本服"));
        }
        assertFalse("空库只读快照不应创建 data.yml", dataFile.exists());
        assertTrue(s.generatedAtMillis > 0);
    }

    @Test
    public void ownStatsHistoryAndBothBoardsUseEffectiveStreak() throws Exception {
        store.checkIn(alice, "Alice", "2027-01-01");
        store.checkIn(bob, "Bob", "2027-01-01");
        store.checkIn(bob, "Bob", "2027-01-02");
        store.checkIn(alice, "Alice", "2027-01-02");
        store.checkIn(alice, "Alice", "2027-01-03");
        byte[] before = Files.readAllBytes(dataFile.toPath());
        String[] filesBefore = dir.list();
        Arrays.sort(filesBefore);

        StatsSnapshot s = store.snapshot(alice, "ignored", today);
        Arrays.sort(Files.exists(dataFile.toPath()) ? dir.list() : new String[0]);
        assertArrayEquals("只读查询不能改写数据文件", before, Files.readAllBytes(dataFile.toPath()));
        assertArrayEquals("不能留下临时文件", filesBefore, dir.list());
        assertEquals(true, s.groupMode == false);
        assertEquals("自统计用库中展示名", "Alice", s.self.name);
        assertEquals(3, s.self.total);
        assertEquals(3, s.self.rawStreak);
        assertEquals(3, s.self.effectiveStreak);
        assertEquals("当天第一位打卡", 1, s.self.lastOrdinal);
        assertTrue(s.self.checkedToday);
        assertEquals("Alice", s.totalTop.get(0).name);
        assertEquals(3, s.totalTop.get(0).total);
        assertEquals("Bob", s.totalTop.get(1).name);
        assertEquals(2, s.streakTop.size());
        assertEquals("Alice", s.streakTop.get(0).name);
        assertEquals(3, s.streakTop.get(0).effectiveStreak);
        assertEquals("Bob 昨天连续 2 天，今天还未打卡但仍在有效榜内", 2, s.streakTop.get(1).effectiveStreak);
        assertEquals(Arrays.asList("2027-01-03", "2027-01-02", "2027-01-01"), dates(s));
        assertEquals(1, s.historyNewestFirst.get(0).total);
        assertEquals(2, s.historyNewestFirst.get(1).total);
        assertEquals(2, s.historyNewestFirst.get(2).total);
        assertEquals(Integer.valueOf(2), s.historyNewestFirst.get(2).byServer.get("本服"));
    }

    @Test
    public void stalePlayerIsTotalRankedButExcludedFromCurrentStreak() throws Exception {
        store.checkIn(bob, "Bob", "2027-01-01");
        StatsSnapshot bobView = store.snapshot(bob, "Bob", today);
        assertEquals("最后打卡是前天，当前有效连续必须为 0", 0, bobView.self.effectiveStreak);
        assertFalse(bobView.self.checkedToday);
        assertEquals(1, bobView.self.rawStreak);
        assertEquals(1, bobView.totalTop.size());
        assertEquals("老玩家仍可入累计榜", "Bob", bobView.totalTop.get(0).name);
        assertEquals(0, bobView.streakTop.size());
        assertEquals(0, stubbedEmptyCheckinCount());
    }

    @Test
    public void dailyAndMonthlyActiveCountDistinctPlayersAndIgnorePreviousMonth() throws Exception {
        UUID carol = UUID.fromString("00000000-0000-0000-0000-000000000033");
        LocalStore retained = new LocalStore(dataFile, 60, Logger.getLogger("LocalStatsTest"));
        retained.checkIn(carol, "Carol", "2026-12-31");
        retained.checkIn(alice, "Alice", "2026-12-31");
        retained.checkIn(alice, "Alice", "2027-01-01");
        retained.checkIn(bob, "Bob", "2027-01-01");
        retained.checkIn(bob, "Bob", "2027-01-02");
        retained.checkIn(alice, "Alice", "2027-01-02");
        retained.checkIn(bob, "Bob", today);
        byte[] before = Files.readAllBytes(dataFile.toPath());
        StatsSnapshot s = retained.snapshot(carol, "ignored", today);
        assertArrayEquals("活跃统计同为只读", before, Files.readAllBytes(dataFile.toPath()));
        StatsSnapshot.Activity a = s.activity;
        assertEquals(today, a.today);
        assertEquals("2027-01", a.month);
        assertEquals("今日只有 Bob 打卡，前一天 Alice 不计每日活跃", 1, a.dailyTotal);
        assertEquals(Integer.valueOf(1), a.dailyByServer.get("本服"));
        assertEquals("Alice 与 Bob 本月均打卡，Bob 两天只计一次，Carol 本月未打卡不计", 2, a.monthlyTotal);
        assertEquals(Integer.valueOf(2), a.monthlyByServer.get("本服"));
        assertTrue("本月 1 日至今明细均在保留范围内", a.monthlyComplete);
        assertEquals(1, a.dailyByServer.size());
        StatsSnapshot.CheckInCalendar cal = s.checkInCalendar;
        assertEquals("只列出当前查看者自己的打卡日，不混入其他玩家", Arrays.asList("2026-12-31"), cal.checkedDates);
        assertTrue(cal.isChecked("2026-12-31"));
        assertFalse("Carol 在1月没有打卡，不能借用 Alice/Bob 的记录", cal.isChecked("2027-01-03"));
        assertEquals("保留60天时可完整查看上月与本月", "2026-12", cal.earliestMonth);
        assertEquals(today.substring(0, 7), cal.latestMonth);
    }

    @Test
    public void shortRetentionMarksMonthAsPotentiallyIncomplete() throws Exception {
        LocalStore shortStore = new LocalStore(dataFile, 3, Logger.getLogger("LocalStatsTest"));
        StatsSnapshot later = shortStore.snapshot(alice, "Alice", "2027-01-15");
        assertEquals("2027-01", later.activity.month);
        assertFalse(later.activity.monthlyComplete);
        assertTrue(shortStore.snapshot(alice, "Alice", "2027-01-03").activity.monthlyComplete);
        LocalStore empty = new LocalStore(new File(dir, "empty.yml"), 60, Logger.getLogger("LocalStatsTest"));
        StatsSnapshot none = empty.snapshot(alice, "Alice", today);
        assertEquals(0, none.activity.dailyTotal);
        assertEquals(0, none.activity.monthlyTotal);
        assertEquals(Integer.valueOf(0), none.activity.dailyByServer.get("本服"));
        assertEquals(Integer.valueOf(0), none.activity.monthlyByServer.get("本服"));
        assertTrue(none.activity.monthlyComplete);
        assertEquals("保留不足整月仍默认本月，但最早可浏览月被夹到本月", "2027-01", later.checkInCalendar.earliestMonth);
        assertTrue("无打卡时日历为空", none.checkInCalendar.checkedDates.isEmpty());
    }

    @Test
    public void historyWindowClampsToConfiguredAndMissingDaysBecomeZero() throws Exception {
        LocalStore tiny = new LocalStore(dataFile, 10000, Logger.getLogger("LocalStatsTest"));
        StatsSnapshot large = tiny.snapshot(alice, "Alice", today);
        assertEquals(366, large.historyWindowDays);
        assertEquals(366, large.historyNewestFirst.size());
        LocalStore zero = new LocalStore(dataFile, 0, Logger.getLogger("LocalStatsTest"));
        assertEquals(1, zero.snapshot(alice, "Alice", today).historyNewestFirst.size());
    }

    private int stubbedEmptyCheckinCount() throws Exception {
        // 快照不触发写回：此时仍只有 Bob 的一条初始打卡日期，今日人数应为 0。
        return store.todayCount(today);
    }

    private static java.util.List<String> dates(StatsSnapshot s) {
        java.util.ArrayList<String> out = new java.util.ArrayList<String>();
        for (StatsSnapshot.DailyCounts d : s.historyNewestFirst) {
            out.add(d.date);
        }
        return out;
    }
}
