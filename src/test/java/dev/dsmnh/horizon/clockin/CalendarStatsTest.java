package dev.dsmnh.horizon.clockin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.junit.Test;

/** 玩家个人月度打卡日历：月份天数、跨月导航、已打卡/未打卡区分与只读说明。 */
public class CalendarStatsTest {
    private static StatsSnapshot snapshot(StatsSnapshot.CheckInCalendar calendar) {
        StatsSnapshot.Self self = new StatsSnapshot.Self("u", "A", 2, 1, "2027-01-03", 1, 1, false);
        return new StatsSnapshot(true, "2027-01-15", 60, 1L, Arrays.asList("gtnh1", "gtnh2"), self,
                Collections.<StatsSnapshot.DailyCounts>emptyList(), Collections.<StatsSnapshot.RankEntry>emptyList(),
                Collections.<StatsSnapshot.RankEntry>emptyList(), ActivityStatsTestFixtures.activity(), calendar);
    }

    @Test
    public void monthLengthsLeapYearsAndNavigationUseRealCalendar() {
        assertEquals(31, StatsRules.daysInMonth("2027-01"));
        assertEquals(28, StatsRules.daysInMonth("2027-02"));
        assertEquals(29, StatsRules.daysInMonth("2028-02"));
        assertEquals(30, StatsRules.daysInMonth("2026-04"));
        assertEquals("2026-12", StatsRules.shiftMonth("2027-01", -1));
        assertEquals("2028-02", StatsRules.shiftMonth("2027-01", 13));
        assertEquals("2027-01-01", StatsRules.firstDay("2027-01"));
        assertEquals("2027-01-31", StatsRules.lastDay("2027-01"));
        assertEquals("2027-02-28", StatsRules.lastDay("2027-02"));
    }

    @Test
    public void navigationOnlyCoversFullyRetainedMonthsAndNeverFutureMonths() {
        // 1月3日、保留60天：截止日前推到11月5日，11月不完整，只能回看完整的12月和本月。
        assertEquals("2026-12", StatsRules.earliestCompleteMonth("2027-01-03", 60));
        assertEquals("2026-12", StatsRules.earliestCompleteMonth("2027-01-15", 60));
        // 1月31日、保留60天：截止日12月2日，12月不完整，因此只展示本月。
        assertEquals("2027-01", StatsRules.earliestCompleteMonth("2027-01-31", 60));
        assertEquals("2027-01", StatsRules.earliestCompleteMonth("2027-01-15", 1));
        // 保留整年时，年初当月仍在保留窗口内，最早完整月为去年同月之后一个月。
        assertEquals("2026-02", StatsRules.earliestCompleteMonth("2027-01-31", 366));
        assertEquals("2027-01", StatsRules.clampMonth(null, "2026-12", "2027-01"));
        assertEquals("2026-12", StatsRules.clampMonth("2025-05", "2026-12", "2027-01"));
        assertEquals("2027-01", StatsRules.clampMonth("2028-03", "2026-12", "2027-01"));
        assertEquals("2026-12", StatsRules.clampMonth("2026-12", "2026-12", "2027-01"));
    }

    @Test
    public void checkedDatesAreSortedFilteredAndImmutable() {
        Set<String> dates = new LinkedHashSet<String>(Arrays.asList("2027-01-03", "bad", "2027-01-01", "2027-02-01", "2027-01-03"));
        StatsSnapshot.CheckInCalendar cal = new StatsSnapshot.CheckInCalendar("2027-01-15", dates, "2026-12");
        dates.add("2027-01-09");
        assertEquals(Arrays.asList("2027-01-01", "2027-01-03"), cal.checkedDates);
        assertTrue(cal.isChecked("2027-01-01"));
        assertFalse(cal.isChecked("2027-01-02"));
        assertFalse("future date cannot be marked as checked", cal.isChecked("2027-01-16"));
        assertEquals("2026-12", cal.earliestMonth);
        assertEquals("2027-01", cal.latestMonth);
        try {
            cal.checkedDates.add("2027-01-04");
            fail("checked dates must be unmodifiable");
        } catch (UnsupportedOperationException expected) {
        }
        StatsSnapshot.CheckInCalendar noOlder = new StatsSnapshot.CheckInCalendar("2027-01-15", Arrays.asList("2026-12-31", "2027-01-01"), "2027-01");
        assertEquals("checked dates older than nominal bound still become browsable", "2026-12", noOlder.earliestMonth);
        StatsSnapshot.CheckInCalendar empty = StatsSnapshot.CheckInCalendar.empty("2027-01-15");
        assertTrue(empty.checkedDates.isEmpty());
        assertEquals("2027-01", empty.earliestMonth);
        assertEquals("2027-01", empty.latestMonth);
    }

    @Test
    public void thirtyOneDaysHaveDistinctDaySlotsOutsideTopControls() {
        Set<Integer> used = new LinkedHashSet<Integer>();
        for (int i = 0; i < 31; i++) {
            int slot = StatsMenu.calendarDaySlot(i);
            assertTrue("slot in inventory", slot >= 0 && slot < 54);
            assertTrue("slot must not overlap top navigation row", slot >= 9);
            assertTrue("every day has its own button", used.add(slot));
        }
        assertEquals(31, used.size());
        assertEquals(Integer.valueOf(10), Integer.valueOf(StatsMenu.calendarDaySlot(0)));
        assertEquals(Integer.valueOf(48), Integer.valueOf(StatsMenu.calendarDaySlot(30)));
        assertEquals("已打卡用绿宝石", Material.EMERALD, StatsMenu.calendarDayIcon(true));
        assertEquals("未打卡用纸", Material.PAPER, StatsMenu.calendarDayIcon(false));
        assertTrue("两类物品必须不同", StatsMenu.calendarDayIcon(true) != StatsMenu.calendarDayIcon(false));
    }

    @Test
    public void defaultCurrentMonthSummaryAndDayItemsAreClear() {
        Set<String> dates = new LinkedHashSet<String>(Arrays.asList("2027-01-01", "2027-01-03", "2026-12-31"));
        StatsSnapshot.CheckInCalendar cal = new StatsSnapshot.CheckInCalendar("2027-01-15", dates, "2026-12");
        StatsSnapshot s = snapshot(cal);
        assertEquals("我的月度打卡", ChatColor.stripColor(StatsText.calendarButtonName()));
        List<String> button = strip(StatsText.calendarButtonLore(s));
        assertEquals(Arrays.asList("默认显示本月: 2027年01月 · 31 天", "本月已打卡: 2 天", "本月未打卡: 29 天（含尚未到来的日期）", "点击按月查找每日打卡记录"), button);
        assertEquals("本月打卡日历 · 2027年01月 · 共31天", ChatColor.stripColor(StatsText.calendarTitle(s, "2027-01")));
        assertEquals("月度打卡日历 · 2026年12月 · 共31天", ChatColor.stripColor(StatsText.calendarTitle(s, "2026-12")));
        assertEquals(Arrays.asList("月份: 2027年01月", "已打卡: 2 天", "未打卡: 29 天", "未打卡包含今后尚未到来的 16 天", "可查看月份: 2026年12月 至 2027年01月", "只读日历；未打卡不补签，不影响累计与连续"), strip(StatsText.calendarTitleLore(s, "2027-01")));
        assertEquals(Arrays.asList("月份: 2026年12月", "已打卡: 1 天", "未打卡: 30 天", "可查看月份: 2026年12月 至 2027年01月", "只读日历；未打卡不补签，不影响累计与连续"), strip(StatsText.calendarTitleLore(s, "2026-12")));
        assertEquals(Arrays.asList("已打卡 1 日", "2027-01-01 已打卡", "当天成功打卡，已计入累计与连续", "只读日历，点击日期不会补打卡"), calendarDay(cal, s, "2027-01-01"));
        assertEquals(Arrays.asList("未打卡 2 日", "2027-01-02 未打卡", "当天没有打卡记录", "只读日历，点击日期不会补打卡"), calendarDay(cal, s, "2027-01-02"));
        assertEquals(Arrays.asList("未打卡 15 日", "2027-01-15 未打卡", "今天尚未打卡", "只读日历，点击日期不会补打卡"), calendarDay(cal, s, "2027-01-15"));
        assertEquals(Arrays.asList("未打卡 16 日", "2027-01-16 未打卡", "尚未到来，暂未打卡", "只读日历，点击日期不会补打卡"), calendarDay(cal, s, "2027-01-16"));
        assertEquals("上一月", ChatColor.stripColor(StatsText.calendarPrevName(true)));
        assertEquals("已到最早保留月份", ChatColor.stripColor(StatsText.calendarPrevName(false)));
        assertEquals("下一月", ChatColor.stripColor(StatsText.calendarNextName(true)));
        assertEquals("已是本月，不能查看未来", ChatColor.stripColor(StatsText.calendarNextName(false)));
        assertEquals("回到本月", ChatColor.stripColor(StatsText.calendarCurrentName(false)));
        assertEquals("当前已是本月", ChatColor.stripColor(StatsText.calendarCurrentName(true)));
    }

    @Test
    public void shortRetentionWarnsThatEarlyCurrentMonthDaysMayJustBeUnavailable() {
        StatsSnapshot.CheckInCalendar cal = new StatsSnapshot.CheckInCalendar("2027-01-15", Collections.<String>emptySet(), "2027-01");
        StatsSnapshot.Self self = new StatsSnapshot.Self("u", "A", 0, 0, null, 0, 0, false);
        StatsSnapshot s = new StatsSnapshot(false, "2027-01-15", 3, 1L, Collections.singletonList("本服"), self,
                Collections.<StatsSnapshot.DailyCounts>emptyList(), Collections.<StatsSnapshot.RankEntry>emptyList(),
                Collections.<StatsSnapshot.RankEntry>emptyList(), ActivityStatsTestFixtures.activity(), cal);
        assertTrue(join(StatsText.calendarTitleLore(s, "2027-01")).contains("历史明细保留不足整月"));
        assertTrue(join(StatsText.calendarTitleLore(s, "2027-01")).contains("月初未打卡项可能只是明细未保留"));
        assertFalse(join(StatsText.calendarTitleLore(snapshot(new StatsSnapshot.CheckInCalendar("2027-01-15", Collections.<String>emptySet(), "2026-12")), "2027-01")).contains("保留不足整月"));
        assertEquals("未打卡用同一种物品，不伪造已打卡", Material.PAPER, StatsMenu.calendarDayIcon(cal.isChecked("2027-01-05")));
    }

    private static List<String> calendarDay(StatsSnapshot.CheckInCalendar cal, StatsSnapshot s, String date) {
        int day = Integer.parseInt(date.substring(8, 10));
        boolean checked = cal.isChecked(date);
        List<String> out = new ArrayList<String>();
        out.add(ChatColor.stripColor(StatsText.calendarDayName(day, checked)));
        for (String line : StatsText.calendarDayLore(date, s, checked)) {
            out.add(ChatColor.stripColor(line));
        }
        return out;
    }

    private static String join(List<String> lines) {
        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            sb.append(ChatColor.stripColor(line)).append('\n');
        }
        return sb.toString();
    }

    private static List<String> strip(List<String> lines) {
        List<String> out = new ArrayList<String>();
        for (String line : lines) {
            out.add(ChatColor.stripColor(line));
        }
        return out;
    }
}
