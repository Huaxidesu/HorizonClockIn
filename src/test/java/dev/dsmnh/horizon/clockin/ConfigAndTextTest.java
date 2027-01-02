package dev.dsmnh.horizon.clockin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.io.File;
import java.util.List;
import org.bukkit.ChatColor;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.Test;

public class ConfigAndTextTest {
    private YamlConfiguration bundledYaml() {
        return YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml"));
    }

    private ClockSettings defaults() {
        return ClockSettings.from(bundledYaml(), null);
    }

    @Test
    public void bundledConfigMatchesApprovedCard() {
        ClockSettings s = defaults();
        assertFalse(s.groupEnabled);
        assertEquals("Asia/Shanghai", s.timezone);
        assertEquals("14:32", s.timeFormatter.format(java.time.LocalTime.of(14, 32)));
        assertEquals("2026-12-23", s.dateFormatter.format(java.time.LocalDate.of(2026, 12, 23)));
        assertEquals(11, s.firstJoinCard.size());
        assertEquals(11, s.alreadyCheckedCard.size());
        assertEquals("&a当前在线员工: &e{ONLINE} &a人", s.firstJoinCard.get(6));
        assertEquals("&a当前在线员工: &e{ONLINE} &a人", s.alreadyCheckedCard.get(6));
        for (String line : s.firstJoinCard) {
            assertFalse("卡片不应出现插件名", line.toLowerCase().contains("horizonclockin"));
        }
        for (String line : s.alreadyCheckedCard) {
            assertFalse("卡片不应出现插件名", line.toLowerCase().contains("horizonclockin"));
        }
        assertEquals("&8[&6&l深空矩阵·新视野&8]", s.firstJoinCard.get(0));
        assertEquals("&f员工 &b{PLAYER} &f上班打卡成功!", s.firstJoinCard.get(3));
        assertEquals("&f员工 &b{PLAYER} &f今日已打卡!", s.alreadyCheckedCard.get(3));
        assertTrue(s.firstJoinCard.contains("&a你是今天第 &e{ORDINAL} &a位打卡的员工"));
        assertTrue(s.firstJoinCard.contains("&a今日打卡人数: &e{TODAY_COUNT} &a人"));
        assertTrue(s.firstJoinCard.contains("&a连续打卡: &e{STREAK} &a天 &7| &a累计打卡: &e{TOTAL} &a天"));
        assertTrue(s.firstJoinCard.contains("&6当前时间: &e{TIME} &7| &e{DATE}"));
        assertTrue(s.firstJoinCard.get(10).startsWith("&f准备好寻找&6戴&c墨&9镜"));
    }

    @Test
    public void firstCardRendersApprovedPreview() {
        ClockSettings s = defaults();
        CheckInResult result = new CheckInResult(12, 12, 5, 23, true, true, "2026-12-23");
        List<String> lines = Text.renderCard(s.firstJoinCard, "Huaxidesu", result, "14:32", "2026-12-23", "23");
        assertEquals(11, lines.size());
        assertEquals(ChatColor.translateAlternateColorCodes('&', "&8[&6&l深空矩阵·新视野&8]"), lines.get(0));
        assertEquals(ChatColor.translateAlternateColorCodes('&', "&f员工 &bHuaxidesu &f上班打卡成功!"), lines.get(3));
        assertEquals("你是今天第 12 位打卡的员工", ChatColor.stripColor(lines.get(4)));
        assertEquals("今日打卡人数: 12 人", ChatColor.stripColor(lines.get(5)));
        assertEquals("当前在线员工: 23 人", ChatColor.stripColor(lines.get(6)));
        assertEquals("亮绿标签、黄色数字、绿色人单位", ChatColor.GREEN + "当前在线员工: " + ChatColor.YELLOW + "23 " + ChatColor.GREEN + "人", lines.get(6));
        assertEquals("连续打卡: 5 天 | 累计打卡: 23 天", ChatColor.stripColor(lines.get(7)));
        assertEquals("当前时间: 14:32 | 2026-12-23", ChatColor.stripColor(lines.get(8)));
        assertTrue(lines.get(4).contains(ChatColor.YELLOW + "12"));
    }

    @Test
    public void repeatCardRendersSameOrdinalWithUpdatedCount() {
        ClockSettings s = defaults();
        CheckInResult result = new CheckInResult(12, 15, 5, 23, false, false, "2026-12-23");
        List<String> lines = Text.renderCard(s.alreadyCheckedCard, "Huaxidesu", result, "18:06", "2026-12-23", "150");
        assertEquals(11, lines.size());
        assertEquals("员工 Huaxidesu 今日已打卡!", ChatColor.stripColor(lines.get(3)));
        assertEquals("你是今天第 12 位打卡的员工", ChatColor.stripColor(lines.get(4)));
        assertEquals("今日打卡人数: 15 人", ChatColor.stripColor(lines.get(5)));
        assertEquals("当前在线员工: 150 人", ChatColor.stripColor(lines.get(6)));
        assertTrue(lines.get(6).contains(ChatColor.YELLOW + "150 " + ChatColor.GREEN + "人"));
        assertEquals("连续打卡: 5 天 | 累计打卡: 23 天", ChatColor.stripColor(lines.get(7)));
        assertEquals("当前时间: 18:06 | 2026-12-23", ChatColor.stripColor(lines.get(8)));
    }

    @Test
    public void userOverridesAndFallbackDefaults() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("time-zone", "UTC");
        yaml.set("history-days", 0);
        yaml.set("group.enabled", true);
        yaml.set("group.group-id", "main");
        yaml.set("group.server-id", "lobby-1");
        yaml.set("group.mysql.database", "clock-in;drop");
        yaml.set("group.mysql.table-prefix", "bad-prefix");
        yaml.set("group.mysql.pool-size", 99);
        yaml.set("card.first-join", java.util.Arrays.asList("&aHello {PLAYER}"));
        YamlConfiguration bundled = bundledYaml();
        ClockSettings fallback = ClockSettings.from(bundled, null);
        ClockSettings s = ClockSettings.from(yaml, bundled);
        assertEquals("UTC", s.timezone);
        assertEquals(1, s.historyDays);
        assertTrue(s.groupEnabled);
        assertEquals("clockindrop", s.database);
        assertEquals("badprefix", s.tablePrefix);
        assertEquals(16, s.poolSize);
        assertEquals(1, s.firstJoinCard.size());
        assertEquals("&aHello {PLAYER}", s.firstJoinCard.get(0));
        assertEquals(fallback.alreadyCheckedCard, s.alreadyCheckedCard);
        assertFalse(s.sameGroupConfig(fallback));
    }
    @Test
    public void onlinePlaceholderUsesUnavailableFallbackAndCannotBeInjectedByPlayerName() {
        CheckInResult result = new CheckInResult(1, 1, 1, 1, true, true, "2027-01-02");
        List<String> lines = Text.renderCard(java.util.Arrays.asList("&e{A} {ONLINE} {ONLINE}", "&a{PLAYER}"), "A&cB", result, "00:00", "2027-01-02", "23");
        assertEquals("§e{A} 23 23", lines.get(0));
        assertEquals("§aA&cB", lines.get(1));
        assertEquals("玩家名里的 &c 不应在第二遍翻译中着色", false, lines.get(1).contains("§cB"));
        assertEquals("§e— —", Text.renderCard(java.util.Arrays.asList("&e{ONLINE} {ONLINE}"), "A", result, "00:00", "2027-01-02", null).get(0));
        assertEquals("旧版欢迎不替换 ONLINE", "§b{ONLINE}", Text.renderWelcome("&b{ONLINE}", "A", "00:00", "2027-01-02"));
    }

    @Test
    public void legacyBundledCardsUpgradeInMemoryButCustomOnesStayUnchanged() {
        List<String> oldFirst = java.util.Arrays.asList(
            "&8[&6&l深空矩阵·新视野&8]", "&4G&cT&6N&eE&aW&2H&bO&3R&9I&dZ&5O&fN&4S &f29x",
            "&7----------------------------", "&f员工 &b{PLAYER} &f上班打卡成功!",
            "&a你是今天第 &e{ORDINAL} &a位打卡的员工", "&a今日打卡人数: &e{TODAY_COUNT} &a人",
            "&a连续打卡: &e{STREAK} &a天 &7| &a累计打卡: &e{TOTAL} &a天",
            "&6当前时间: &e{TIME} &7| &e{DATE}", "&7----------------------------",
            "&f准备好寻找&6戴&c墨&9镜&5的&e大&a头&f隐藏的&b真&c相&f了吗？");
        List<String> oldAlready = new java.util.ArrayList<String>(oldFirst);
        oldAlready.set(3, "&f员工 &b{PLAYER} &f今日已打卡!");
        YamlConfiguration legacy = new YamlConfiguration();
        legacy.set("card.first-join", oldFirst);
        legacy.set("card.already-checked", oldAlready);
        ClockSettings migrated = ClockSettings.from(legacy, bundledYaml());
        assertEquals(11, migrated.firstJoinCard.size());
        assertEquals(11, migrated.alreadyCheckedCard.size());
        assertEquals("&a当前在线员工: &e{ONLINE} &a人", migrated.firstJoinCard.get(6));
        assertEquals("&a当前在线员工: &e{ONLINE} &a人", migrated.alreadyCheckedCard.get(6));
        assertEquals("旧行顺序保持不变", "&a连续打卡: &e{STREAK} &a天 &7| &a累计打卡: &e{TOTAL} &a天", migrated.firstJoinCard.get(7));
        assertEquals("原来只有 10 行", 10, oldFirst.size());
        YamlConfiguration custom = new YamlConfiguration();
        java.util.List<String> changed = new java.util.ArrayList<String>(oldFirst);
        changed.set(3, "&f员工 &b{PLAYER} &f自定义打卡!");
        custom.set("card.first-join", changed);
        custom.set("card.already-checked", oldAlready);
        ClockSettings kept = ClockSettings.from(custom, bundledYaml());
        assertEquals("有自定义的模板不自动加行", 10, kept.firstJoinCard.size());
        assertEquals("&f员工 &b{PLAYER} &f自定义打卡!", kept.firstJoinCard.get(3));
        assertEquals("未自定义的另一套默认仍升级", 11, kept.alreadyCheckedCard.size());
    }

    @Test
    public void statsConfigDefaultsOrderedColoredLabelsAndSanitization() {
        ClockSettings def = defaults();
        assertTrue(def.statsEnabled);
        assertTrue(def.serverLabels.isEmpty());
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("stats.enabled", false);
        yaml.set("stats.server-labels.gtnh2", "&b二服\n主城");
        yaml.set("stats.server-labels.gtnh1", "&6一服");
        yaml.set("stats.server-labels.bad", "&a\t");
        ClockSettings s = ClockSettings.from(yaml, bundledYaml());
        assertFalse(s.statsEnabled);
        assertEquals(java.util.Arrays.asList("gtnh2", "gtnh1", "bad"), new java.util.ArrayList<String>(s.serverLabels.keySet()));
        assertEquals("&b二服 主城", s.serverLabels.get("gtnh2"));
        assertEquals("&6一服", s.serverLabels.get("gtnh1"));
        assertEquals("空白颜色码回退原 ID", "bad", s.serverLabels.get("bad"));
        try {
            s.serverLabels.put("x", "x");
            org.junit.Assert.fail("labels must be immutable");
        } catch (UnsupportedOperationException expected) {
        }
        YamlConfiguration missing = new YamlConfiguration();
        missing.set("stats.enabled", true);
        ClockSettings fallbackLabels = ClockSettings.from(missing, bundledYaml());
        assertTrue(fallbackLabels.statsEnabled);
        assertTrue(fallbackLabels.serverLabels.isEmpty());
    }

}
