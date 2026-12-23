package dev.dsmnh.horizon.clockin;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.ChatColor;

/**
 * 卡片文案渲染：先翻译 & 颜色代码，再替换占位符，避免玩家名被当作颜色代码解析。
 */
public final class Text {
    private Text() {
    }

    public static String colorize(String raw) {
        return ChatColor.translateAlternateColorCodes('&', raw == null ? "" : raw);
    }

    public static List<String> renderCard(List<String> template, String playerName, CheckInResult result,
                                          String time, String date) {
        List<String> lines = new ArrayList<String>();
        for (String line : template) {
            String rendered = colorize(line)
                    .replace("{PLAYER}", playerName == null ? "" : playerName)
                    .replace("{ORDINAL}", String.valueOf(result.ordinal))
                    .replace("{TODAY_COUNT}", String.valueOf(result.todayCount))
                    .replace("{STREAK}", String.valueOf(result.streak))
                    .replace("{TOTAL}", String.valueOf(result.total))
                    .replace("{TIME}", time == null ? "" : time)
                    .replace("{DATE}", date == null ? "" : date);
            lines.add(rendered);
        }
        return lines;
    }
}
