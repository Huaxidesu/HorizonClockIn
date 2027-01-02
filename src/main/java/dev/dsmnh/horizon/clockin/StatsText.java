package dev.dsmnh.horizon.clockin;

import java.util.ArrayList;
import java.util.List;

/** 统计界面全部文案与显示转义。模板先着色，再插入清洗过的玩家名、标签与数字。 */
public final class StatsText {
    public static final String MENU_TITLE = "&8[&6深空矩阵&8] &6打卡统计";
    public static final String LOADING_NAME = "&e正在读取打卡统计…";
    public static final String FAILED_NAME = "&c暂时无法读取打卡统计";
    public static final String DISABLED_NAME = "&c打卡统计功能已关闭";
    public static final String EMPTY_BOARD_NAME = "&7暂无上榜记录";

    private StatsText() {
    }

    public static String color(String template) {
        return Text.colorize(template);
    }

    /** 数据库/配置中的原始标识与名字只作普通文本：不执行 § 色码、去掉控制字符并限长。 */
    public static String sanitizeData(String raw, int maxChars) {
        if (raw == null) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < raw.length() && out.length() < maxChars; i++) {
            char c = raw.charAt(i);
            if (c == '\u00a7') {
                out.append('?');
            } else if (c == '\r' || c == '\n' || c == '\t') {
                out.append(' ');
            } else if (c >= 0x20 && c != 0x7F) {
                out.append(c);
            }
        }
        return out.toString().trim();
    }

    public static String displayName(String databaseName, String fallbackName) {
        String safe = sanitizeData(databaseName, 32);
        if (safe.isEmpty()) {
            safe = sanitizeData(fallbackName, 32);
        }
        return safe.isEmpty() ? "未知员工" : safe;
    }

    /** 管理员标签允许 & 色码；未配置时原始 server-id 仅作为普通文本展示。 */
    public static String serverLabel(String serverId, ClockSettings settings) {
        String configured = settings == null ? null : settings.serverLabels.get(serverId);
        if (configured != null) {
            return color(configured);
        }
        String plain = sanitizeData(serverId, 32);
        return plain.isEmpty() ? "未知服务器" : plain;
    }

    public static String selfTitle() {
        return color("&6&l我的打卡");
    }

    public static String selfSubtitle() {
        return color("&8个人累计与当前状态");
    }

    public static List<String> selfLore(StatsSnapshot.Self self) {
        List<String> lore = new ArrayList<String>();
        lore.add(color("&7累计打卡: &e") + Math.max(0, self.total) + color(" &7天"));
        lore.add(color("&7当前连续: &e") + Math.max(0, self.effectiveStreak) + color(" &7天"));
        if (self.checkedToday) {
            lore.add(color("&a今日已打卡 &7· 第 &e") + Math.max(0, self.lastOrdinal) + color(" &a位"));
        } else {
            lore.add(color("&c今日尚未打卡"));
        }
        lore.add(color("&8昨天打过且未断签时，今天尚未打卡仍保留连续"));
        return lore;
    }

    public static String todayName(String date) {
        return color("&6&l今日概况 &7· &f") + sanitizeData(date, 10);
    }

    /** 主面板仅展示今日；单服只列本服人数，不重复列合计。 */
    public static List<String> todayLore(StatsSnapshot snapshot, ClockSettings settings) {
        List<String> lore = new ArrayList<String>();
        if (snapshot.historyNewestFirst.isEmpty()) {
            lore.add(color("&7暂无今日统计"));
            return lore;
        }
        StatsSnapshot.DailyCounts today = snapshot.historyNewestFirst.get(0);
        for (String server : snapshot.servers) {
            Integer n = today.byServer.get(server);
            lore.add(serverLabel(server, settings) + color("&7: &f") + (n == null ? 0 : n.intValue()) + color("&7 人"));
        }
        if (snapshot.groupMode && snapshot.servers.size() > 1) {
            lore.add(color("&7合计: &e") + today.total + color("&7 人"));
        }
        lore.add(color("&8今日首次成功打卡人数，不是当前在线人数"));
        return lore;
    }

    public static String historyButtonName() {
        return color("&6&l历史打卡人数");
    }

    public static List<String> historyButtonLore(StatsSnapshot snapshot) {
        List<String> lore = new ArrayList<String>();
        lore.add(color("&7查看最近 &e") + snapshot.historyWindowDays + color(" &7天"));
        lore.add(color("&7各服务器每日首次打卡人数与合计"));
        lore.add(color("&e点击打开 &8· &7每页 28 天"));
        return lore;
    }

    public static String totalBoardButtonName() {
        return color("&6&l累计打卡榜");
    }

    public static List<String> totalBoardButtonLore() {
        List<String> lore = new ArrayList<String>();
        lore.add(color("&7累计打卡天数前 &e10 &7名"));
        lore.add(color("&8包含已离线或已断签的老玩家"));
        lore.add(color("&e点击查看"));
        return lore;
    }

    public static String streakBoardButtonName() {
        return color("&b&l连续打卡榜");
    }

    public static List<String> streakBoardButtonLore() {
        List<String> lore = new ArrayList<String>();
        lore.add(color("&7当前有效连续天数前 &e10 &7名"));
        lore.add(color("&8仅包含今天或昨天仍连续者"));
        lore.add(color("&e点击查看"));
        return lore;
    }

    public static String activityButtonName() {
        return color("&a&l活跃统计");
    }

    /** 主面板按钮直接显示两项人数；月度保留窗口不足整月时明确标记，避免误导。 */
    public static List<String> activityButtonLore(StatsSnapshot snapshot) {
        List<String> lore = new ArrayList<String>();
        StatsSnapshot.Activity activity = snapshot.activity;
        lore.add(color("&7每日活跃: &e") + activity.dailyTotal + color(" &7人"));
        lore.add(color("&7每月活跃: &e") + activity.monthlyTotal + color(" &7人"));
        if (!activity.monthlyComplete) {
            lore.add(color("&e历史明细保留不足整月，月初可能未计入"));
        }
        lore.add(color("&e点击查看每日与每月活跃人数"));
        return lore;
    }

    public static String activityDailyName(StatsSnapshot snapshot) {
        return color("&a&l每日活跃 &7· &f") + sanitizeData(snapshot.activity.today, 10);
    }

    public static String activityMonthlyName(StatsSnapshot snapshot) {
        return color("&b&l每月活跃 &7· &f") + sanitizeData(snapshot.activity.month, 7);
    }

    public static List<String> activityDailyLore(StatsSnapshot snapshot, ClockSettings settings) {
        StatsSnapshot.Activity activity = snapshot.activity;
        List<String> lore = new ArrayList<String>();
        for (String server : snapshot.servers) {
            Integer n = activity.dailyByServer.get(server);
            lore.add(color("&f") + serverLabel(server, settings) + color("&7: &f") + (n == null ? 0 : n.intValue()) + color("&7 人"));
        }
        if (snapshot.groupMode && snapshot.servers.size() > 1) {
            lore.add(color("&7合计: &e") + activity.dailyTotal + color("&7 人"));
        }
        lore.add(color("&8今日至少成功打卡一次的玩家数"));
        return lore;
    }

    public static List<String> activityMonthlyLore(StatsSnapshot snapshot, ClockSettings settings) {
        StatsSnapshot.Activity activity = snapshot.activity;
        List<String> lore = new ArrayList<String>();
        for (String server : snapshot.servers) {
            Integer n = activity.monthlyByServer.get(server);
            lore.add(color("&f") + serverLabel(server, settings) + color("&7: &f") + (n == null ? 0 : n.intValue()) + color("&7 人"));
        }
        if (snapshot.groupMode && snapshot.servers.size() > 1) {
            lore.add(color("&7合计: &e") + activity.monthlyTotal + color("&7 人"));
        }
        lore.add(color("&8本月1日至今至少成功打卡一次的独立玩家数"));
        if (snapshot.groupMode) {
            lore.add(color("&8各服人数按该服打卡记录统计；合计按玩家跨服去重"));
        }
        if (!activity.monthlyComplete) {
            lore.add(color("&e历史明细保留不足整月，月初数据可能未计入"));
        }
        return lore;
    }

    public static String activityNotesTitle(StatsSnapshot snapshot) {
        return color("&e&l活跃统计说明");
    }

    public static List<String> activityNotesLore(StatsSnapshot snapshot) {
        List<String> lore = new ArrayList<String>();
        lore.add(color("&7每日活跃: 今天至少成功打卡一次的玩家数"));
        lore.add(color("&7每月活跃: 本月1日至今至少成功打卡一次的独立玩家数"));
        lore.add(color("&7各服按该服打卡记录统计；月度合计按玩家跨服去重"));
        lore.add(color("&7活跃人数按打卡明细只读汇总，不会写回或改动名次"));
        if (!snapshot.activity.monthlyComplete) {
            lore.add(color("&e历史明细保留不足整月，月初数据可能未计入"));
        }
        lore.add(snapshot.groupMode ? color("&7群组模式：只读同组现有打卡数据") : color("&7单服模式仅统计本服"));
        return lore;
    }

    public static String notesTitle() {
        return color("&e&l统计说明");
    }

    public static List<String> notesLore(StatsSnapshot snapshot) {
        List<String> lore = new ArrayList<String>();
        lore.add(color("&7历史人数按每天首次成功打卡所在服务器归属"));
        lore.add(color("&7同一天换服重进不会给另一服重复计数"));
        lore.add(color("&7缺失日期显示 0，最多保留最近 &e") + StatsRules.MAX_HISTORY_DAYS + color(" &7天"));
        lore.add(color("&7累计只增不减；当前连续须今天或昨天仍连续"));
        lore.add(snapshot.groupMode ? color("&7群组模式：只读同组现有打卡数据") : color("&7单服模式仅统计本服"));
        return lore;
    }

    public static String closeName() {
        return color("&c关闭");
    }

    public static List<String> closeLore() {
        List<String> lore = new ArrayList<String>();
        lore.add(color("&7关闭打卡统计菜单"));
        return lore;
    }

    public static String refreshName() {
        return color("&e刷新");
    }

    public static List<String> refreshLore() {
        List<String> lore = new ArrayList<String>();
        lore.add(color("&7重新读取最新打卡统计"));
        return lore;
    }

    public static String backName() {
        return color("&6返回主面板");
    }

    public static List<String> backLore() {
        List<String> lore = new ArrayList<String>();
        lore.add(color("&7回到我的打卡与今日概况"));
        return lore;
    }

    public static String historyPageTitle(StatsSnapshot snapshot) {
        return color("&6&l历史打卡人数 &7· &f最近 ") + snapshot.historyWindowDays + color(" &f天");
    }

    public static String historyDateName(String date, boolean isToday) {
        return color("&6") + sanitizeData(date, 10) + (isToday ? color(" &a· 今天") : "");
    }

    public static List<String> historyDayLore(StatsSnapshot.DailyCounts day, StatsSnapshot snapshot, ClockSettings settings) {
        List<String> lore = new ArrayList<String>();
        for (String server : snapshot.servers) {
            Integer n = day.byServer.get(server);
            lore.add(serverLabel(server, settings) + color("&7: &f") + (n == null ? 0 : n.intValue()) + color("&7 人"));
        }
        if (snapshot.groupMode) {
            lore.add(color("&7合计: &e") + day.total + color("&7 人"));
        }
        lore.add(color("&8按每日首次打卡所在服务器统计"));
        return lore;
    }

    public static String prevName() {
        return color("&e上一页");
    }

    public static String nextName() {
        return color("&e下一页");
    }

    public static String disabledPagerName() {
        return color("&8无更多页面");
    }

    public static List<String> pagerLore(String direction) {
        List<String> lore = new ArrayList<String>();
        lore.add(color("&7查看更") + color(direction) + color("的日期"));
        return lore;
    }

    public static List<String> disabledPagerLore() {
        List<String> lore = new ArrayList<String>();
        lore.add(color("&8已经是边界，无法继续翻页"));
        return lore;
    }

    public static String pageInfoName(int page, int pageCount, StatsSnapshot snapshot) {
        return color("&6第 &e") + page + color(" &6/ &e") + pageCount + color(" &6页 &7· &f近 ") + snapshot.historyWindowDays + color(" &f天");
    }

    public static List<String> pageInfoLore(StatsSnapshot snapshot) {
        List<String> lore = new ArrayList<String>();
        lore.add(color("&7日期由新到旧，每页 28 天"));
        lore.add(color("&8读取时刻: &7") + sanitizeData(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(java.time.ZoneId.systemDefault()).format(java.time.Instant.ofEpochMilli(snapshot.generatedAtMillis)), 19));
        lore.add(snapshot.groupMode ? color("&7群组模式可查看多服对比") : color("&7单服模式仅统计本服；群组模式可查看多服对比"));
        return lore;
    }

    public static String totalBoardTitle() {
        return color("&6&l累计打卡榜 &7· &f前 10 名");
    }

    public static String streakBoardTitle() {
        return color("&b&l连续打卡榜 &7· &f前 10 名");
    }

    public static String boardEntryName(int rank, StatsSnapshot.RankEntry entry, String selfUuid) {
        StringBuilder out = new StringBuilder();
        out.append(color("&6#")).append(rank).append(' ');
        if (rank == 1) {
            out.append(color("&6"));
        } else if (rank == 2) {
            out.append(color("&7"));
        } else if (rank == 3) {
            out.append(color("&c"));
        } else {
            out.append(color("&f"));
        }
        out.append(displayName(entry.name, "")).append(rank <= 3 ? color("&r") : "");
        if (selfUuid != null && selfUuid.equals(entry.uuid)) {
            out.append(color(" &e（你）"));
        }
        return out.toString();
    }

    public static List<String> boardEntryLore(StatsSnapshot.RankEntry entry, boolean cumulativeBoard) {
        List<String> lore = new ArrayList<String>();
        if (cumulativeBoard) {
            lore.add(color("&7累计打卡: &e") + Math.max(0, entry.total) + color(" &7天"));
            lore.add(color("&7当前连续: &e") + Math.max(0, entry.effectiveStreak) + color(" &7天"));
        } else {
            lore.add(color("&7当前连续: &e") + Math.max(0, entry.effectiveStreak) + color(" &7天"));
            lore.add(color("&7累计打卡: &e") + Math.max(0, entry.total) + color(" &7天"));
        }
        String last = sanitizeData(entry.lastDay, 10);
        lore.add(color("&7上次打卡: &f") + (last.isEmpty() ? "—" : last));
        return lore;
    }

    public static List<String> totalBoardRulesLore() {
        List<String> lore = new ArrayList<String>();
        lore.add(color("&7入榜条件: 累计打卡天数大于 0"));
        lore.add(color("&7排序: 累计降序 → 当前连续降序 → UUID 升序"));
        lore.add(color("&8离线或已断签的老玩家凭历史累计仍可入榜"));
        return lore;
    }

    public static List<String> streakBoardRulesLore() {
        List<String> lore = new ArrayList<String>();
        lore.add(color("&7入榜条件: 当前有效连续大于 0"));
        lore.add(color("&7排序: 当前连续降序 → 累计降序 → UUID 升序"));
        lore.add(color("&8仅含今天或昨天仍连续者；断签者的历史 streak 不算当前"));
        return lore;
    }

    public static List<String> loadingLore() {
        List<String> lore = new ArrayList<String>();
        lore.add(color("&7读取完成前请稍候，只能关闭菜单"));
        return lore;
    }

    public static List<String> failedLore() {
        List<String> lore = new ArrayList<String>();
        lore.add(color("&7统计读取失败，请稍后点击底部刷新重试"));
        lore.add(color("&8具体原因仅记录在服务端日志，不在界面展示"));
        return lore;
    }

    public static List<String> disabledLore() {
        List<String> lore = new ArrayList<String>();
        lore.add(color("&7管理员已关闭 stats.enabled"));
        lore.add(color("&7重新启用后可点击底部刷新重试"));
        return lore;
    }

    public static List<String> emptyBoardLore(boolean cumulativeBoard) {
        List<String> lore = new ArrayList<String>();
        lore.add(color("&7还没有人上榜，快去打卡吧"));
        lore.add(color(cumulativeBoard ? "&8累计打卡天数大于 0 才会入榜" : "&8今天或昨天仍连续且连续天数大于 0 才会入榜"));
        return lore;
    }

    public static String calendarButtonName() {
        return color("&b&l我的月度打卡");
    }

    private static String calendarMonthLabel(String month) {
        if (month == null || month.length() != 7) {
            return sanitizeData(month, 7);
        }
        return month.substring(0, 4) + "年" + month.substring(5, 7) + "月";
    }

    private static int checkedInMonth(StatsSnapshot.CheckInCalendar calendar, String month) {
        String prefix = month + "-";
        int count = 0;
        for (String date : calendar.checkedDates) {
            if (date.startsWith(prefix)) {
                count++;
            }
        }
        return count;
    }

    /** 主面板入口：默认本月天数与本人已/未打卡天数，未到来日期也算未打卡占位。 */
    public static List<String> calendarButtonLore(StatsSnapshot snapshot) {
        StatsSnapshot.CheckInCalendar calendar = snapshot.checkInCalendar;
        String month = calendar.latestMonth;
        int days = StatsRules.daysInMonth(month);
        int checked = checkedInMonth(calendar, month);
        int future = StatsRules.futureDaysInMonth(snapshot.today, month);
        List<String> lore = new ArrayList<String>();
        lore.add(color("&7默认显示本月: &f") + calendarMonthLabel(month) + color(" &7· &f") + days + color(" &7天"));
        lore.add(color("&7本月已打卡: &a") + checked + color(" &7天"));
        lore.add(color("&7本月未打卡: &e") + (days - checked) + color(" &7天") + (future > 0 ? color("&8（含尚未到来的日期）") : ""));
        lore.add(color("&e点击按月查找每日打卡记录"));
        return lore;
    }

    public static String calendarTitle(StatsSnapshot snapshot, String selectedMonth) {
        boolean current = selectedMonth.equals(snapshot.checkInCalendar.latestMonth);
        return color(current ? "&6&l本月打卡日历 &7· &f" : "&6&l月度打卡日历 &7· &f") + calendarMonthLabel(selectedMonth) + color(" &7· &f共") + StatsRules.daysInMonth(selectedMonth) + color("&7天");
    }

    public static List<String> calendarTitleLore(StatsSnapshot snapshot, String selectedMonth) {
        StatsSnapshot.CheckInCalendar calendar = snapshot.checkInCalendar;
        int days = StatsRules.daysInMonth(selectedMonth);
        int checked = checkedInMonth(calendar, selectedMonth);
        int future = StatsRules.futureDaysInMonth(snapshot.today, selectedMonth);
        List<String> lore = new ArrayList<String>();
        lore.add(color("&7月份: &f") + calendarMonthLabel(selectedMonth));
        lore.add(color("&7已打卡: &a") + checked + color(" &7天"));
        lore.add(color("&7未打卡: &e") + (days - checked) + color(" &7天"));
        if (selectedMonth.equals(calendar.latestMonth) && !StatsRules.monthRetentionComplete(snapshot.historyWindowDays, snapshot.today)) {
            lore.add(color("&c历史明细保留不足整月，月初未打卡项可能只是明细未保留"));
        }
        if (future > 0) {
            lore.add(color("&8未打卡包含今后尚未到来的 ") + future + color(" 天"));
        }
        lore.add(color("&7可查看月份: &f") + calendarMonthLabel(calendar.earliestMonth) + color(" &7至 &f") + calendarMonthLabel(calendar.latestMonth));
        lore.add(color("&8只读日历；未打卡不补签，不影响累计与连续"));
        return lore;
    }

    public static String calendarDayName(int dayOfMonth, boolean checked) {
        return checked ? color("&a&l已打卡 &f") + dayOfMonth + color("&7 日") : color("&7&l未打卡 &f") + dayOfMonth + color("&7 日");
    }

    public static List<String> calendarDayLore(String date, StatsSnapshot snapshot, boolean checked) {
        List<String> lore = new ArrayList<String>();
        if (checked) {
            lore.add(color("&a") + sanitizeData(date, 10) + color(" 已打卡"));
            lore.add(color("&7当天成功打卡，已计入累计与连续"));
        } else {
            lore.add(color("&7") + sanitizeData(date, 10) + color(" 未打卡"));
            if (date.compareTo(snapshot.today) > 0) {
                lore.add(color("&7尚未到来，暂未打卡"));
            } else if (date.equals(snapshot.today)) {
                lore.add(color("&e今天尚未打卡"));
            } else {
                lore.add(color("&7当天没有打卡记录"));
            }
        }
        lore.add(color("&8只读日历，点击日期不会补打卡"));
        return lore;
    }

    public static String calendarPrevName(boolean enabled) {
        return enabled ? color("&e上一月") : color("&8已到最早保留月份");
    }

    public static String calendarNextName(boolean enabled) {
        return enabled ? color("&e下一月") : color("&8已是本月，不能查看未来");
    }

    public static String calendarCurrentName(boolean alreadyCurrent) {
        return alreadyCurrent ? color("&8当前已是本月") : color("&a回到本月");
    }

    public static List<String> calendarPrevLore(boolean enabled) {
        List<String> lore = new ArrayList<String>();
        lore.add(enabled ? color("&7查看更早的月份 &8（仅完整保留的月份）") : color("&8已到最早可完整查看的月份"));
        return lore;
    }

    public static List<String> calendarNextLore(boolean enabled) {
        List<String> lore = new ArrayList<String>();
        lore.add(enabled ? color("&7查看较新的月份") : color("&8已是本月，不能查看未来月份"));
        return lore;
    }

    public static List<String> calendarCurrentLore(boolean alreadyCurrent) {
        List<String> lore = new ArrayList<String>();
        lore.add(alreadyCurrent ? color("&8当前已经是本月日历") : color("&7回到本月日历"));
        lore.add(color("&8切换月份不会修改任何打卡记录"));
        return lore;
    }

}
