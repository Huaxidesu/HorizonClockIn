package dev.dsmnh.horizon.clockin;

import static org.junit.Assert.assertEquals;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

public class StatsRulesTest {
    private static final String TODAY = "2027-01-02";

    /** 入榜模型保存的是已经按 today 计算的有效连续，原始 streak 只在 StatsRules 输入端出现。 */
    private static StatsSnapshot.RankEntry entry(String id, String name, int total, int rawStreak, String lastDay) {
        return new StatsSnapshot.RankEntry(id, name, total, StatsRules.effectiveStreak(rawStreak, lastDay, TODAY), lastDay);
    }

    private static List<String> ids(List<StatsSnapshot.RankEntry> list) {
        List<String> result = new ArrayList<String>();
        for (StatsSnapshot.RankEntry entry : list) {
            result.add(entry.uuid);
        }
        return result;
    }

    @Test
    public void effectiveStreakSurvivesTodayAndYesterdayOnly() {
        assertEquals(7, StatsRules.effectiveStreak(7, "2027-01-02", "2027-01-02"));
        assertEquals(7, StatsRules.effectiveStreak(7, "2027-01-01", "2027-01-02"));
        assertEquals("断两天历史 streak 不算当前连续", 0, StatsRules.effectiveStreak(7, "2026-12-31", "2027-01-02"));
        assertEquals(0, StatsRules.effectiveStreak(7, null, "2027-01-02"));
        assertEquals(0, StatsRules.effectiveStreak(-4, "2027-01-02", "2027-01-02"));
        assertEquals(0, StatsRules.effectiveStreak(7, "not-a-date", "2027-01-02"));
        assertEquals(0, StatsRules.effectiveStreak(7, "2027-01-03", "2027-01-02"));
    }

    @Test
    public void calendarArithmeticHandlesMonthYearAndLeapYears() {
        assertEquals(3, StatsRules.effectiveStreak(3, "2026-12-31", "2027-01-01"));
        assertEquals(3, StatsRules.effectiveStreak(3, "2027-02-28", "2027-03-01"));
        assertEquals(0, StatsRules.effectiveStreak(3, "2027-02-28", "2027-03-02"));
        assertEquals(4, StatsRules.effectiveStreak(4, "2028-02-29", "2028-03-01"));
        assertEquals(0, StatsRules.effectiveStreak(4, "2027-02-29", "2027-03-01"));
    }

    @Test
    public void totalBoardOrdersByTotalThenEffectiveStreakThenUuidAndKeepsTen() {
        List<StatsSnapshot.RankEntry> input = new ArrayList<StatsSnapshot.RankEntry>();
        input.add(entry("00000000-0000-0000-0000-000000000004", "D", 10, StatsRules.effectiveStreak(2, "2026-12-01", "2027-01-02"), "2026-12-01"));
        input.add(entry("00000000-0000-0000-0000-000000000003", "C", 10, 5, "2027-01-01"));
        input.add(entry("00000000-0000-0000-0000-000000000002", "B", 10, 5, "2027-01-02"));
        input.add(entry("00000000-0000-0000-0000-000000000001", "A", 3, 99, "2026-12-01"));
        input.add(entry("00000000-0000-0000-0000-000000000000", "Zero", 0, 4, "2027-01-02"));
        for (int i = 10; i < 20; i++) {
            input.add(entry(String.format("00000000-0000-0000-0000-%012d", 100 + i), "P" + i, 1, 1, "2027-01-02"));
        }
        List<StatsSnapshot.RankEntry> ranked = StatsRules.rankTotal(input, 10);
        assertEquals(10, ranked.size());
        assertEquals("00000000-0000-0000-0000-000000000002", ranked.get(0).uuid);
        assertEquals("00000000-0000-0000-0000-000000000003", ranked.get(1).uuid);
        assertEquals("00000000-0000-0000-0000-000000000004", ranked.get(2).uuid);
        assertEquals("00000000-0000-0000-0000-000000000001", ranked.get(3).uuid);
        assertEquals("同值按 UUID 升序，取前 10 截断其余 9 人", "00000000-0000-0000-0000-000000000115", ranked.get(9).uuid);
        assertEquals(1, ranked.get(9).total);
        for (StatsSnapshot.RankEntry entry : ranked) {
            assertEquals("累计榜使用当前有效连续", entry.effectiveStreak, StatsRules.effectiveStreak(entry.effectiveStreak, entry.lastDay, "2027-01-02"));
        }
    }

    @Test
    public void streakBoardKeepsOnlyActiveStreaksAndTieBreaksByTotalThenUuid() {
        List<StatsSnapshot.RankEntry> input = Arrays.asList(
                entry("00000000-0000-0000-0000-000000000001", "Expired", 100, 99, "2026-12-20"),
                entry("00000000-0000-0000-0000-000000000002", "B", 10, 6, "2027-01-01"),
                entry("00000000-0000-0000-0000-000000000003", "A", 12, 6, "2027-01-02"),
                entry("00000000-0000-0000-0000-000000000004", "A", 12, 6, "2027-01-02"),
                entry("00000000-0000-0000-0000-000000000005", "Top", 1, 8, "2027-01-02"),
                entry("00000000-0000-0000-0000-000000000006", "Zero", 5, 0, null));
        List<StatsSnapshot.RankEntry> ranked = StatsRules.rankStreak(input, 10);
        assertEquals(Arrays.asList(
                "00000000-0000-0000-0000-000000000005",
                "00000000-0000-0000-0000-000000000003",
                "00000000-0000-0000-0000-000000000004",
                "00000000-0000-0000-0000-000000000002"), ids(ranked));
        assertEquals("过期的历史连续不入当前连续榜", 4, ranked.size());
        assertEquals("输入列表不被重排", "Expired", input.get(0).name);
    }

    @Test
    public void historyWindowIncludesTodayNewestFirstAndClampsBounds() {
        List<String> d3 = StatsRules.recentDates("2027-01-02", 3);
        assertEquals(Arrays.asList("2027-01-02", "2027-01-01", "2026-12-31"), d3);
        assertEquals(Arrays.asList("2027-01-02"), StatsRules.recentDates("2027-01-02", 0));
        assertEquals(366, StatsRules.recentDates("2027-01-02", 10000).size());
        assertEquals("2027-01-02", StatsRules.recentDates("2027-01-02", 10000).get(0));
        assertEquals("2026-01-02", StatsRules.recentDates("2027-01-02", 10000).get(365));
    }

    @Test
    public void historyDatesHandleLeapDay() {
        List<String> dates = StatsRules.recentDates("2028-03-01", 3);
        assertEquals(Arrays.asList("2028-03-01", "2028-02-29", "2028-02-28"), dates);
    }
}
