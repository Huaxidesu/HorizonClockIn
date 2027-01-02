package dev.dsmnh.horizon.clockin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.ChatColor;
import org.junit.Test;

/** 每日活跃与每月活跃的口径、不可变快照及 GUI 文案。 */
public class ActivityStatsTest {
    private static StatsSnapshot snapshot(StatsSnapshot.Activity activity) {
        StatsSnapshot.Self self = new StatsSnapshot.Self("u", "A", 0, 0, null, 0, 0, false);
        return new StatsSnapshot(true, "2027-01-15", 60, 1L, Arrays.asList("gtnh1", "gtnh2"), self,
                Collections.<StatsSnapshot.DailyCounts>emptyList(),
                Collections.<StatsSnapshot.RankEntry>emptyList(),
                Collections.<StatsSnapshot.RankEntry>emptyList(), activity);
    }

    @Test
    public void calendarMonthAndRetentionCompletenessUseRealCalendar() {
        assertEquals("2027-01-01", StatsRules.monthStart("2027-01-15"));
        assertEquals("2026-12-01", StatsRules.monthStart("2026-12-31"));
        assertTrue("保留到上月已足够覆盖本月至今", StatsRules.monthRetentionComplete(60, "2027-01-31"));
        assertTrue("1 天保留在月初也完整", StatsRules.monthRetentionComplete(1, "2027-01-01"));
        assertTrue("恰好保留到本月1日仍完整", StatsRules.monthRetentionComplete(30, "2027-01-31"));
        assertFalse("只保留最近5天时，1月15日看不到完整月初", StatsRules.monthRetentionComplete(5, "2027-01-15"));
        assertFalse("31天月份只保留29天时缺少月初", StatsRules.monthRetentionComplete(29, "2027-03-31"));
    }

    @Test
    public void activityMapsAreDefensiveImmutableAndClampNegativeValues() {
        Map<String,Integer> daily = new LinkedHashMap<String,Integer>();
        daily.put("gtnh1", 3);
        daily.put("gtnh2", -2);
        Map<String,Integer> monthly = new LinkedHashMap<String,Integer>();
        monthly.put("gtnh1", 4);
        StatsSnapshot.Activity a = new StatsSnapshot.Activity("2027-01-15", daily, 3, monthly, 4, true);
        daily.put("injected", 99);
        monthly.clear();
        assertEquals("2027-01", a.month);
        assertEquals(Integer.valueOf(3), a.dailyByServer.get("gtnh1"));
        assertEquals(Integer.valueOf(0), a.dailyByServer.get("gtnh2"));
        assertEquals("负数归零但保留该后端条目", 2, a.dailyByServer.size());
        assertEquals(Integer.valueOf(4), a.monthlyByServer.get("gtnh1"));
        assertEquals(1, a.monthlyByServer.size());
        assertEquals(3, a.dailyTotal);
        assertEquals(4, a.monthlyTotal);
        assertTrue(a.monthlyComplete);
        try {
            a.dailyByServer.put("x", 1);
            fail("activity map must be unmodifiable");
        } catch (UnsupportedOperationException expected) {
        }
        StatsSnapshot.Activity negative = new StatsSnapshot.Activity("2027-01-15", null, -1, null, -5, false);
        assertEquals(0, negative.dailyTotal);
        assertEquals(0, negative.monthlyTotal);
        assertTrue(negative.dailyByServer.isEmpty());
        assertTrue(negative.monthlyByServer.isEmpty());
        assertFalse(negative.monthlyComplete);
    }

    @Test
    public void oldSnapshotConstructorStillWorksWithEmptyActivity() {
        StatsSnapshot.Self self = new StatsSnapshot.Self("u", "A", 0, 0, null, 0, 0, false);
        StatsSnapshot old = new StatsSnapshot(false, "2027-01-15", 7, 1L, Collections.singletonList("本服"), self,
                Collections.<StatsSnapshot.DailyCounts>emptyList(), Collections.<StatsSnapshot.RankEntry>emptyList(),
                Collections.<StatsSnapshot.RankEntry>emptyList());
        assertEquals(0, old.activity.dailyTotal);
        assertEquals(0, old.activity.monthlyTotal);
        assertEquals("2027-01", old.activity.month);
    }

    @Test
    public void buttonAndActivityPageRenderTotalsAndPerServerBreakdown() {
        Map<String,Integer> daily = new LinkedHashMap<String,Integer>();
        daily.put("gtnh1", 2);
        daily.put("gtnh2", 1);
        Map<String,Integer> monthly = new LinkedHashMap<String,Integer>();
        monthly.put("gtnh1", 3);
        monthly.put("gtnh2", 2);
        StatsSnapshot.Activity a = new StatsSnapshot.Activity("2027-01-15", daily, 3, monthly, 4, true);
        StatsSnapshot s = snapshot(a);
        ClockSettings settings = settings();

        assertEquals("活跃统计", ChatColor.stripColor(StatsText.activityButtonName()));
        List<String> buttonLore = StatsText.activityButtonLore(s);
        assertEquals(Arrays.asList("每日活跃: 3 人", "每月活跃: 4 人", "点击查看每日与每月活跃人数"), strip(buttonLore));
        assertEquals(Arrays.asList("gtnh1: 2 人", "gtnh2: 1 人", "合计: 3 人", "今日至少成功打卡一次的玩家数"), strip(StatsText.activityDailyLore(s, settings)));
        assertEquals(Arrays.asList("gtnh1: 3 人", "gtnh2: 2 人", "合计: 4 人", "本月1日至今至少成功打卡一次的独立玩家数", "各服人数按该服打卡记录统计；合计按玩家跨服去重"), strip(StatsText.activityMonthlyLore(s, settings)));
        String dailyName = StatsText.activityDailyName(s);
        String monthlyName = StatsText.activityMonthlyName(s);
        assertEquals("每日活跃 · 2027-01-15", ChatColor.stripColor(dailyName));
        assertEquals("每月活跃 · 2027-01", ChatColor.stripColor(monthlyName));
        assertTrue(dailyName.contains(ChatColor.GREEN.toString()));
        assertTrue(monthlyName.contains(ChatColor.AQUA.toString()));
        assertEquals("活跃统计说明", ChatColor.stripColor(StatsText.activityNotesTitle(s)));
        assertTrue(StatsText.activityNotesLore(s).size() >= 3);
    }

    @Test
    public void incompleteMonthlyHistoryIsMarkedAndLabelsAreNotExecutedAsCodes() {
        Map<String,Integer> monthly = new LinkedHashMap<String,Integer>();
        monthly.put("gtnh1", 1);
        StatsSnapshot.Activity a = new StatsSnapshot.Activity("2027-01-15", monthly, 1, monthly, 1, false);
        StatsSnapshot s = snapshot(a);
        ClockSettings cfg = settings();
        assertTrue(reasonsContain(StatsText.activityButtonLore(s), "保留"));
        assertTrue(reasonsContain(StatsText.activityMonthlyLore(s, cfg), "保留不足整月"));
        assertTrue(reasonsContain(StatsText.activityNotesLore(s), "保留不足整月"));
        StatsSnapshot.Activity complete = new StatsSnapshot.Activity("2027-01-15", monthly, 1, monthly, 1, true);
        assertFalse(reasonsContain(StatsText.activityMonthlyLore(snapshot(complete), cfg), "保留不足整月"));
        Map<String,Integer> bad = new LinkedHashMap<String,Integer>();
        bad.put("§cEvil", 2);
        StatsSnapshot.Activity untrusted = new StatsSnapshot.Activity("2027-01-15", bad, 2, bad, 2, true);
        StatsSnapshot evil = new StatsSnapshot(true, "2027-01-15", 60, 1L, Arrays.asList("\u00a7cEvil"), s.self,
                Collections.<StatsSnapshot.DailyCounts>emptyList(), Collections.<StatsSnapshot.RankEntry>emptyList(),
                Collections.<StatsSnapshot.RankEntry>emptyList(), untrusted);
        List<String> lines = StatsText.activityDailyLore(evil, cfg);
        assertTrue("server ids must not execute color codes", lines.get(0).startsWith(ChatColor.WHITE + "?cEvil"));
        assertFalse(lines.get(0).contains(ChatColor.RED.toString()));
    }

    private static boolean reasonsContain(List<String> lines, String needle) {
        for (String line : lines) {
            if (ChatColor.stripColor(line).contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private static List<String> strip(List<String> lines) {
        List<String> out = new ArrayList<String>();
        for (String line : lines) {
            out.add(ChatColor.stripColor(line));
        }
        return out;
    }

    private static ClockSettings settings() {
        org.bukkit.configuration.file.YamlConfiguration yaml = new org.bukkit.configuration.file.YamlConfiguration();
        return ClockSettings.from(yaml, null);
    }
}
