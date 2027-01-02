package dev.dsmnh.horizon.clockin;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 统计菜单使用的不可变视图模型。构造时复制全部集合，GUI 不接触缓存 Map 或可变玩家状态。
 */
public final class StatsSnapshot {
    public final boolean groupMode;
    public final String today;
    public final int historyWindowDays;
    public final long generatedAtMillis;
    public final List<String> servers;
    public final Self self;
    /** 最近 windowDays 个自然日，今天在最前；窗口内每天恰好一条。 */
    public final List<DailyCounts> historyNewestFirst;
    public final List<RankEntry> totalTop;
    public final List<RankEntry> streakTop;
    /** 每日活跃（今天）与每月活跃（本自然月至今）的只读人数视图。 */
    public final Activity activity;
    /** 当前查看者自己的已打卡日期与可浏览月份，用于个人月历。 */
    public final CheckInCalendar checkInCalendar;

    public StatsSnapshot(boolean groupMode, String today, int historyWindowDays, long generatedAtMillis,
                         List<String> servers, Self self, List<DailyCounts> historyNewestFirst,
                         List<RankEntry> totalTop, List<RankEntry> streakTop) {
        this(groupMode, today, historyWindowDays, generatedAtMillis, servers, self, historyNewestFirst, totalTop, streakTop, null, null);
    }

    public StatsSnapshot(boolean groupMode, String today, int historyWindowDays, long generatedAtMillis,
                         List<String> servers, Self self, List<DailyCounts> historyNewestFirst,
                         List<RankEntry> totalTop, List<RankEntry> streakTop, Activity activity) {
        this(groupMode, today, historyWindowDays, generatedAtMillis, servers, self, historyNewestFirst, totalTop, streakTop, activity, null);
    }

    public StatsSnapshot(boolean groupMode, String today, int historyWindowDays, long generatedAtMillis,
                         List<String> servers, Self self, List<DailyCounts> historyNewestFirst,
                         List<RankEntry> totalTop, List<RankEntry> streakTop, Activity activity, CheckInCalendar checkInCalendar) {
        this.groupMode = groupMode;
        this.today = today;
        this.historyWindowDays = historyWindowDays;
        this.generatedAtMillis = generatedAtMillis;
        this.servers = immutableCopy(servers);
        this.self = self;
        this.historyNewestFirst = immutableCopy(historyNewestFirst);
        this.totalTop = immutableCopy(totalTop);
        this.streakTop = immutableCopy(streakTop);
        this.activity = activity == null ? Activity.empty(today) : activity;
        this.checkInCalendar = checkInCalendar == null ? CheckInCalendar.empty(today) : checkInCalendar;
    }

    private static <T> List<T> immutableCopy(List<T> source) {
        if (source == null || source.isEmpty()) {
            return Collections.emptyList();
        }
        return Collections.unmodifiableList(new ArrayList<T>(source));
    }

    /** 本人的打卡概况。name 为当前展示名；无记录时统计值为零。 */
    public static final class Self {
        public final String uuid;
        public final String name;
        public final int total;
        public final int rawStreak;
        public final String lastDay;
        public final int lastOrdinal;
        public final int effectiveStreak;
        public final boolean checkedToday;

        public Self(String uuid, String name, int total, int rawStreak, String lastDay, int lastOrdinal,
                    int effectiveStreak, boolean checkedToday) {
            this.uuid = uuid;
            this.name = name;
            this.total = total;
            this.rawStreak = rawStreak;
            this.lastDay = lastDay;
            this.lastOrdinal = lastOrdinal;
            this.effectiveStreak = effectiveStreak;
            this.checkedToday = checkedToday;
        }
    }

    /** 已按口径计算有效连续并排序的榜单项；uuid 仅作稳定排序与识别，不在界面直接展示。 */
    public static final class RankEntry {
        public final String uuid;
        public final String name;
        public final int total;
        public final int effectiveStreak;
        public final String lastDay;

        public RankEntry(String uuid, String name, int total, int effectiveStreak, String lastDay) {
            this.uuid = uuid;
            this.name = name == null ? "" : name;
            this.total = total;
            this.effectiveStreak = effectiveStreak;
            this.lastDay = lastDay;
        }
    }

    /** 某自然日各首次打卡后端的人数与合计；byServer 按服务器稳定顺序保存且不可修改。 */
    public static final class DailyCounts {
        public final String date;
        public final Map<String, Integer> byServer;
        public final int total;

        public DailyCounts(String date, Map<String, Integer> byServer, int total) {
            this.date = date;
            Map<String, Integer> copy = new LinkedHashMap<String, Integer>();
            if (byServer != null) {
                copy.putAll(byServer);
            }
            this.byServer = Collections.unmodifiableMap(copy);
            this.total = total;
        }
    }

    /**
     * 个人月历的不可变数据：checkedDates 为查看者本人成功打卡的去重日期（升序、yyyy-MM-dd）；
     * earliestMonth/latestMonth 为可浏览的闭区间 yyyy-MM。只含当前保留期内且不晚于 today 的记录。
     */
    public static final class CheckInCalendar {
        public final List<String> checkedDates;
        public final String earliestMonth;
        public final String latestMonth;
        private final Set<String> checkedLookup;

        public CheckInCalendar(String today, Collection<String> checkedDates, String earliestMonth) {
            String normalizedToday = validDate(today) ? today : "";
            TreeSet<String> sorted = new TreeSet<String>();
            if (checkedDates != null) {
                for (String date : checkedDates) {
                    if (validDate(date) && (normalizedToday.isEmpty() || date.compareTo(normalizedToday) <= 0)) {
                        sorted.add(date);
                    }
                }
            }
            this.checkedDates = Collections.unmodifiableList(new ArrayList<String>(sorted));
            this.checkedLookup = Collections.unmodifiableSet(new LinkedHashSet<String>(sorted));
            this.latestMonth = normalizedToday.length() >= 7 ? normalizedToday.substring(0, 7) : "";
            String earliest = validMonth(earliestMonth) ? earliestMonth : latestMonth;
            if (!latestMonth.isEmpty()) {
                if (earliest.isEmpty() || earliest.compareTo(latestMonth) > 0) {
                    earliest = latestMonth;
                }
                if (!sorted.isEmpty()) {
                    String oldestCheckedMonth = sorted.first().substring(0, 7);
                    if (earliest.compareTo(oldestCheckedMonth) > 0) {
                        earliest = oldestCheckedMonth;
                    }
                }
            }
            this.earliestMonth = earliest == null ? "" : earliest;
        }

        static CheckInCalendar empty(String today) {
            String normalized = validDate(today) ? today : "";
            String month = normalized.length() >= 7 ? normalized.substring(0, 7) : "";
            return new CheckInCalendar(today, null, month);
        }

        public boolean isChecked(String date) {
            return date != null && checkedLookup.contains(date);
        }

        private static boolean validDate(String value) {
            if (value == null || value.length() != 10) {
                return false;
            }
            try {
                LocalDate.parse(value);
                return true;
            } catch (RuntimeException invalid) {
                return false;
            }
        }

        private static boolean validMonth(String value) {
            if (value == null || value.length() != 7) {
                return false;
            }
            try {
                YearMonth.parse(value);
                return true;
            } catch (RuntimeException invalid) {
                return false;
            }
        }
    }

    /**
     * 活跃人数快照：daily 为今天至少成功打卡一次的玩家数，monthly 为本自然月 1 日至今天的独立玩家数。
     * 群组中各服月度人数可重叠，monthlyTotal 是跨服按 UUID 去重后的并集，不能由各服直接相加。
     */
    public static final class Activity {
        public final String today;
        public final String month;
        public final Map<String, Integer> dailyByServer;
        public final int dailyTotal;
        public final Map<String, Integer> monthlyByServer;
        public final int monthlyTotal;
        /** 历史保留窗口是否覆盖本月 1 日至今；false 时月活跃只代表保留范围内，不冒充完整值。 */
        public final boolean monthlyComplete;

        public Activity(String today, Map<String, Integer> dailyByServer, int dailyTotal,
                        Map<String, Integer> monthlyByServer, int monthlyTotal, boolean monthlyComplete) {
            this.today = today == null ? "" : today;
            this.month = this.today.length() >= 7 ? this.today.substring(0, 7) : "";
            this.dailyByServer = immutableCounts(dailyByServer);
            this.dailyTotal = Math.max(0, dailyTotal);
            this.monthlyByServer = immutableCounts(monthlyByServer);
            this.monthlyTotal = Math.max(0, monthlyTotal);
            this.monthlyComplete = monthlyComplete;
        }

        static Activity empty(String today) {
            return new Activity(today, null, 0, null, 0, true);
        }

        private static Map<String, Integer> immutableCounts(Map<String, Integer> source) {
            Map<String, Integer> copy = new LinkedHashMap<String, Integer>();
            if (source != null) {
                for (Map.Entry<String, Integer> entry : source.entrySet()) {
                    if (entry.getKey() != null) {
                        int value = entry.getValue() == null ? 0 : entry.getValue().intValue();
                        copy.put(entry.getKey(), Integer.valueOf(Math.max(0, value)));
                    }
                }
            }
            return Collections.unmodifiableMap(copy);
        }
    }
}
