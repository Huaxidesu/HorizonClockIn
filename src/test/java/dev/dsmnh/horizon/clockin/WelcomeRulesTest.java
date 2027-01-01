package dev.dsmnh.horizon.clockin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.bukkit.ChatColor;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.Test;

/**
 * 新玩家欢迎规则：默认定稿文案、配置回退、占位符、逐字炫彩与文本上限。
 */
public class WelcomeRulesTest {
    private YamlConfiguration bundledYaml() {
        return YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml"));
    }

    private ClockSettings defaults() {
        return ClockSettings.from(bundledYaml(), null);
    }

    @Test
    public void defaultCopyIsTwoColoredLinesWithoutPluginName() {
        ClockSettings s = defaults();
        assertTrue("升级后默认开启欢迎", s.welcomeEnabled);
        assertEquals("默认欢迎必须恰好两行", 2, s.welcomeLines.size());
        assertEquals("&8[&6&l深空矩阵·新视野&8] &6&l入职通知", s.welcomeLines.get(0));
        assertEquals("&e欢迎 &b&l{PLAYER} &e入职&6&l深空矩阵&e，&f你准备好寻找&6戴&c墨&9镜&5的&e大&a头&f隐藏的&b真&c相&f了吗？", s.welcomeLines.get(1));
        String all = s.welcomeLines.get(0) + "\n" + s.welcomeLines.get(1);
        assertTrue("第一行含金色加粗入职通知", s.welcomeLines.get(0).contains("&6&l入职通知"));
        assertTrue("第二行含青色加粗玩家名", s.welcomeLines.get(1).contains("&b&l{PLAYER}"));
        assertTrue("第二行含金色加粗深空矩阵", s.welcomeLines.get(1).contains("&6&l深空矩阵"));
        assertTrue("六个字各自带色码", s.welcomeLines.get(1).contains("&6戴&c墨&9镜&5的&e大&a头"));
        assertTrue("真相沿用青红", s.welcomeLines.get(1).contains("&b真&c相"));
        assertFalse("不含插件名", all.toLowerCase().contains("horizonclockin"));
        for (String line : s.welcomeLines) {
            assertTrue("默认两行均有颜色码", line.contains("&"));
        }
        // 颜色码翻译后应逐字保留六种颜色，不能被整体同色替代。
        String colored = ChatColor.translateAlternateColorCodes('&', s.welcomeLines.get(1));
        assertTrue(colored.contains("§6戴§c墨§9镜§5的§e大§a头"));
        assertTrue(colored.contains("§b真§c相"));
        assertEquals("欢迎 {PLAYER} 入职深空矩阵，你准备好寻找戴墨镜的大头隐藏的真相了吗？", ChatColor.stripColor(colored));
    }

    @Test
    public void welcomeLineReplacesPlaceholdersAndKeepsColors() {
        ClockSettings s = defaults();
        String rendered = Text.renderWelcome(s.welcomeLines.get(1), "Huaxidesu", "14:32", "2027-01-02");
        assertEquals("§e欢迎 §b§lHuaxidesu §e入职§6§l深空矩阵§e，§f你准备好寻找§6戴§c墨§9镜§5的§e大§a头§f隐藏的§b真§c相§f了吗？", rendered);
        assertEquals("欢迎 Huaxidesu 入职深空矩阵，你准备好寻找戴墨镜的大头隐藏的真相了吗？", ChatColor.stripColor(rendered));
        String first = Text.renderWelcome(s.welcomeLines.get(0), "Huaxidesu", "14:32", "2027-01-02");
        assertEquals("§8[§6§l深空矩阵·新视野§8] §6§l入职通知", first);
        assertEquals("深空矩阵 14:32 2027-01-02/王小明", ChatColor.stripColor(Text.renderWelcome("&6深空矩阵 &e{TIME} &f{DATE}/&b{PLAYER}", "王小明", "14:32", "2027-01-02")));
        assertEquals("", Text.renderWelcome(null, "A", "00:00", "2027-01-02"));
    }

    @Test
    public void playerNameColorCodesAreNotInterpreted() {
        String rendered = Text.renderWelcome("&e欢迎 &b&l{PLAYER} &f!&c红", "A&cB", "00:00", "2027-01-02");
        assertEquals("§e欢迎 §b§lA&cB §f!§c红", rendered);
        // 玩家名里的 & 不能被二次翻译成 §。
        assertFalse(rendered.contains("§b§lA§cB"));
    }

    @Test
    public void controlCharsRemovedAndLineCappedAt256VisibleChars() {
        String rendered = Text.renderWelcome("&a第一行\n第二行\t尾\r\n", "A", "00:00", "2027-01-02");
        assertEquals("§a第一行 第二行 尾 ", rendered);
        assertFalse(rendered.contains("\n"));
        assertFalse(rendered.contains("\t"));
        assertFalse(rendered.contains("\r"));
        StringBuilder raw = new StringBuilder("&a");
        for (int i = 0; i < 300; i++) {
            if (i == 50 || i == 100) {
                raw.append("&b");
            }
            raw.append((char) ('a' + (i % 26)));
        }
        String truncated = Text.renderWelcome(raw.toString(), "A", "00:00", "2027-01-02");
        assertEquals("可见字符（不算颜色码）最多 256", 256, ChatColor.stripColor(truncated).length());
        assertTrue("保留中途的颜色码", truncated.contains("§b"));
        assertFalse(ChatColor.stripColor(truncated).contains("&"));
        assertEquals("颜色码不计入可见长度", 256, Text.visibleLength("§a§l" + repeat('x', 246) + "§b" + repeat('y', 10)));
    }

    private static String repeat(char c, int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) {
            b.append(c);
        }
        return b.toString();
    }

    @Test
    public void welcomeLinesCapAtEightAndHandleNull() {
        List<String> many = new ArrayList<String>();
        for (int i = 0; i < 10; i++) {
            many.add("&e第" + i + "行");
        }
        List<String> rendered = Text.renderWelcomeLines(many, "Steve", "12:00", "2027-01-02");
        assertEquals(8, rendered.size());
        assertEquals("第0行", ChatColor.stripColor(rendered.get(0)));
        assertEquals("第7行", ChatColor.stripColor(rendered.get(7)));
        assertTrue(Text.renderWelcomeLines(null, "Steve", "12:00", "2027-01-02").isEmpty());
        assertTrue(Text.renderWelcomeLines(Collections.<String>emptyList(), "Steve", "12:00", "2027-01-02").isEmpty());
        assertEquals(1, Text.renderWelcomeLines(Arrays.asList((String) null), "Steve", "12:00", "2027-01-02").size());
    }

    @Test
    public void shouldAnnounceTruthTable() {
        YamlConfiguration bundled = bundledYaml();
        ClockSettings on = ClockSettings.from(bundled, null);
        YamlConfiguration offYaml = new YamlConfiguration();
        offYaml.set("welcome.enabled", false);
        ClockSettings off = ClockSettings.from(offYaml, bundled);
        CheckInResult newPlayer = new CheckInResult(1, 1, 1, 1, true, true, "2027-01-02");
        CheckInResult existingToday = new CheckInResult(1, 1, 1, 1, false, false, "2027-01-02");
        CheckInResult existingNextDay = new CheckInResult(1, 1, 2, 2, true, false, "2027-01-03");
        assertTrue("仅三项同时满足才公告", WelcomeAnnouncer.shouldAnnounce(on, newPlayer, false));
        assertFalse("总开关关闭不公告", WelcomeAnnouncer.shouldAnnounce(off, newPlayer, false));
        assertFalse("不是首次建库：同日重复", WelcomeAnnouncer.shouldAnnounce(on, existingToday, false));
        assertFalse("不是首次建库：已有玩家跨日", WelcomeAnnouncer.shouldAnnounce(on, existingNextDay, false));
        assertFalse("老玩家守卫：此前已在本后端游玩", WelcomeAnnouncer.shouldAnnounce(on, newPlayer, true));
        assertFalse("空参数安全", WelcomeAnnouncer.shouldAnnounce(null, newPlayer, false));
        assertFalse("空参数安全", WelcomeAnnouncer.shouldAnnounce(on, null, false));
        writerTestForRelayOrigin();
    }

    private void writerTestForRelayOrigin() {
        assertEquals("gtnh1", WelcomeRelay.safeOrigin("gtnh1"));
        assertEquals("unknown", WelcomeRelay.safeOrigin(null));
        assertEquals("unknown", WelcomeRelay.safeOrigin("  \n\t "));
        assertEquals("main backend", WelcomeRelay.safeOrigin("main\nbackend"));
    }

    @Test
    public void welcomeDefaultsAndOverrides() {
        YamlConfiguration bundled = bundledYaml();
        ClockSettings fallback = ClockSettings.from(new YamlConfiguration(), bundled);
        assertTrue("空配置回退到 jar 默认开启", fallback.welcomeEnabled);
        assertEquals(2, fallback.welcomeLines.size());
        assertEquals("&8[&6&l深空矩阵·新视野&8] &6&l入职通知", fallback.welcomeLines.get(0));

        YamlConfiguration disabled = new YamlConfiguration();
        disabled.set("welcome.enabled", false);
        ClockSettings off = ClockSettings.from(disabled, bundled);
        assertFalse(off.welcomeEnabled);
        assertEquals("未覆盖的文案仍回退默认", 2, off.welcomeLines.size());

        YamlConfiguration custom = new YamlConfiguration();
        custom.set("welcome.announce-lines", Arrays.asList("&a欢迎 &b{PLAYER}", "&e{TIME}"));
        ClockSettings overridden = ClockSettings.from(custom, bundled);
        assertTrue(overridden.welcomeEnabled);
        assertEquals(Arrays.asList("&a欢迎 &b{PLAYER}", "&e{TIME}"), overridden.welcomeLines);
        assertEquals("欢迎 小明", ChatColor.stripColor(Text.renderWelcome(overridden.welcomeLines.get(0), "小明", "08:00", "2027-01-02")));
        assertEquals("08:00", ChatColor.stripColor(Text.renderWelcome(overridden.welcomeLines.get(1), "小明", "08:00", "2027-01-02")));
        // 外面没有默认配置时，缺失字段使用内置回退。
        ClockSettings bare = ClockSettings.from(new YamlConfiguration(), null);
        assertTrue("旧调用方式无 defaults 仍默认开启", bare.welcomeEnabled);
        assertEquals("无 defaults 时以代码默认文案兜底", 2, bare.welcomeLines.size());
    }
}
