package dev.dsmnh.horizon.clockin;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.ChatColor;

/**
 * 卡片文案渲染：先翻译 & 颜色代码，再替换占位符，避免玩家名被当作颜色代码解析。
 */
public final class Text {
    /** 欢迎公告最多显示的行数。 */
    public static final int MAX_WELCOME_LINES = 8;
    /** 欢迎公告每行可见字符上限，颜色码不计数。 */
    public static final int MAX_WELCOME_VISIBLE_CHARS = 256;
    private static final String COLOR_CODES = "0123456789abcdefklmnorABCDEFKLMNOR";

    private Text() {
    }

    public static String colorize(String raw) {
        return ChatColor.translateAlternateColorCodes('&', raw == null ? "" : raw);
    }

    public static List<String> renderCard(List<String> template, String playerName, CheckInResult result,
                                          String time, String date) {
        return renderCard(template, playerName, result, time, date, "—");
    }

    /**
     * 渲染打卡卡片。onlineText 是已经由在线规则生成的普通文本（十进制人数或全角破折号），
     * 先翻译模板颜色再替换占位符，避免把玩家名或在线文本当成格式代码。
     */
    public static List<String> renderCard(List<String> template, String playerName, CheckInResult result,
                                          String time, String date, String onlineText) {
        String online = onlineText == null || onlineText.isEmpty() ? "—" : onlineText;
        List<String> lines = new ArrayList<String>();
        for (String line : template) {
            String rendered = colorize(line)
                    .replace("{PLAYER}", playerName == null ? "" : playerName)
                    .replace("{ORDINAL}", String.valueOf(result.ordinal))
                    .replace("{TODAY_COUNT}", String.valueOf(result.todayCount))
                    .replace("{STREAK}", String.valueOf(result.streak))
                    .replace("{TOTAL}", String.valueOf(result.total))
                    .replace("{ONLINE}", online)
                    .replace("{TIME}", time == null ? "" : time)
                    .replace("{DATE}", date == null ? "" : date);
            lines.add(rendered);
        }
        return lines;
    }

    /**
     * 渲染欢迎公告的一行：先翻译模板中的 & 颜色码，再替换占位符，避免玩家名被着色。
     * 控制字符会被移除或替换为空格，最多保留 256 个可见字符（颜色码不计数）。
     */
    public static String renderWelcome(String template, String playerName, String time, String date) {
        if (template == null) {
            return "";
        }
        String rendered = colorize(template)
                .replace("{PLAYER}", playerName == null ? "" : playerName)
                .replace("{TIME}", time == null ? "" : time)
                .replace("{DATE}", date == null ? "" : date);
        return truncateVisible(cleanControls(rendered), MAX_WELCOME_VISIBLE_CHARS);
    }

    /**
     * 渲染整份欢迎公告：每行共用 256 可见字符上限，总行数最多 8 行。
     */
    public static List<String> renderWelcomeLines(List<String> templates, String playerName, String time, String date) {
        List<String> lines = new ArrayList<String>();
        if (templates == null) {
            return lines;
        }
        int limit = Math.min(templates.size(), MAX_WELCOME_LINES);
        for (int i = 0; i < limit; i++) {
            lines.add(renderWelcome(templates.get(i), playerName, time, date));
        }
        return lines;
    }

    /** 按可见字符计长度：跳过 \u00a7 与其后的格式码。 */
    public static int visibleLength(String text) {
        if (text == null) {
            return 0;
        }
        int count = 0;
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (isFormatCodeAt(text, i)) {
                i += 2;
            } else {
                count++;
                i++;
            }
        }
        return count;
    }

    private static String cleanControls(String raw) {
        StringBuilder out = new StringBuilder(raw.length());
        boolean pendingSpace = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\r' || c == '\n' || c == '\t') {
                pendingSpace = out.length() > 0;
                continue;
            }
            if (c < 0x20 || c == 0x7F) {
                continue;
            }
            if (pendingSpace) {
                out.append(' ');
                pendingSpace = false;
            }
            out.append(c);
        }
        if (pendingSpace) {
            out.append(' ');
        }
        return out.toString();
    }

    private static String truncateVisible(String raw, int maxVisible) {
        StringBuilder out = new StringBuilder(raw.length());
        int visible = 0;
        int i = 0;
        while (i < raw.length()) {
            if (visible >= maxVisible) {
                break;
            }
            if (isFormatCodeAt(raw, i)) {
                out.append(raw.charAt(i)).append(raw.charAt(i + 1));
                i += 2;
            } else {
                out.append(raw.charAt(i));
                visible++;
                i++;
            }
        }
        return out.toString();
    }

    private static boolean isFormatCodeAt(String text, int index) {
        return index + 1 < text.length() && text.charAt(index) == '\u00a7'
                && COLOR_CODES.indexOf(text.charAt(index + 1)) >= 0;
    }
}
