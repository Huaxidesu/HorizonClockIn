package dev.dsmnh.horizon.clockin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.ChatColor;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.Test;

public class StatsTextTest {
    @Test
    public void rawDatabaseStringsAreDisplayEscapedAndNeverExecuteColorCodes() {
        assertEquals("?cEvil&r", StatsText.sanitizeData("\u00a7cEvil&r", 32));
        assertEquals("a  b", StatsText.sanitizeData("a\r\nb", 32));
        assertEquals("", StatsText.sanitizeData(" \n\t ", 32));
        assertEquals("?cBad", StatsText.displayName("\u00a7cBad", "Fallback"));
        assertEquals("Fallback", StatsText.displayName("", "Fallback"));
        assertEquals("未知员工", StatsText.displayName(null, null));
        assertEquals("12345", StatsText.sanitizeData("123456789", 5));
        assertEquals("literal&c is not translated", "literal&c", StatsText.sanitizeData("literal&c", 32));

        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("stats.server-labels.gtnh1", "&6一服");
        ClockSettings settings = ClockSettings.from(yaml, null);
        assertEquals("§6一服", StatsText.serverLabel("gtnh1", settings));
        assertEquals("未配置的原始 ID 不执行 & 或 § 色码", "&cRaw?b", StatsText.serverLabel("&cRaw§b", settings));
        String name = StatsText.boardEntryName(4, new StatsSnapshot.RankEntry("u", "§cMallory", 9, 2, "2027-01-02"), "u");
        assertTrue(name.contains("?cMallory"));
        assertTrue(name.contains("（你）"));
        assertFalse(name.contains("§cMallory"));
        assertEquals("A&cB", StatsText.sanitizeData("A&cB", 32));
    }

    @Test
    public void selfLoreShowsEffectiveStreakNotStaleRawAndCheckedState() {
        StatsSnapshot.Self checked = new StatsSnapshot.Self("u", "A", 12, 9, "2027-01-02", 3, 5, true);
        List<String> lore = StatsText.selfLore(checked);
        String joined = lore.toString();
        assertTrue(joined.contains("当前连续: " + ChatColor.YELLOW + "5"));
        assertTrue(joined.contains("累计打卡: " + ChatColor.YELLOW + "12"));
        assertTrue(joined.contains("今日已打卡") && joined.contains("第 " + ChatColor.YELLOW + "3"));
        StatsSnapshot.Self notYet = new StatsSnapshot.Self("u", "A", 12, 9, "2027-01-01", 3, 6, false);
        String second = StatsText.selfLore(notYet).toString();
        assertTrue(second.contains("当前连续: " + ChatColor.YELLOW + "6"));
        assertTrue(second.contains("今日尚未打卡"));
    }

    @Test
    public void historyLoreListsZeroesAndTotalOnlyForGroup() {
        Map<String, Integer> counts = new LinkedHashMap<String, Integer>();
        counts.put("gtnh1", 0);
        counts.put("gtnh2", 0);
        StatsSnapshot.DailyCounts quiet = new StatsSnapshot.DailyCounts("2027-01-01", counts, 0);
        StatsSnapshot group = new StatsSnapshot(true, "2027-01-02", 7, 1L, Arrays.asList("gtnh1", "gtnh2"), null,
                Collections.<StatsSnapshot.DailyCounts>emptyList(), Collections.<StatsSnapshot.RankEntry>emptyList(), Collections.<StatsSnapshot.RankEntry>emptyList());
        List<String> groupLore = StatsText.historyDayLore(quiet, group, null);
        assertEquals(4, groupLore.size());
        assertTrue(groupLore.get(0).contains("gtnh1"));
        assertTrue(groupLore.get(0).contains("0"));
        assertTrue(groupLore.get(2).contains("合计"));
        assertTrue(groupLore.get(2).contains("0"));
        StatsSnapshot single = new StatsSnapshot(false, "2027-01-02", 7, 1L, Collections.singletonList("本服"), null,
                Collections.<StatsSnapshot.DailyCounts>emptyList(), Collections.<StatsSnapshot.RankEntry>emptyList(), Collections.<StatsSnapshot.RankEntry>emptyList());
        Map<String, Integer> one = new LinkedHashMap<String, Integer>();
        one.put("本服", 4);
        List<String> singleLore = StatsText.historyDayLore(new StatsSnapshot.DailyCounts("2027-01-02", one, 4), single, null);
        assertEquals(2, singleLore.size());
        assertTrue(singleLore.get(0).contains("本服") && singleLore.get(0).contains("4"));
        assertFalse("单服不重复列合计", singleLore.get(1).contains("合计"));
    }

    @Test
    public void boardLoreShowsRequestedOrderAndUnknownLastDayFallback() {
        StatsSnapshot.RankEntry entry = new StatsSnapshot.RankEntry("u", "A", 9, 2, null);
        List<String> total = StatsText.boardEntryLore(entry, true);
        assertTrue(total.get(0).contains("累计打卡"));
        assertTrue(total.get(1).contains("当前连续"));
        assertTrue(total.get(2).contains("—"));
        List<String> streak = StatsText.boardEntryLore(entry, false);
        assertTrue(streak.get(0).contains("当前连续"));
        assertTrue(streak.get(1).contains("累计打卡"));
        assertFalse(StatsText.EMPTY_BOARD_NAME.isEmpty());
    }
}
