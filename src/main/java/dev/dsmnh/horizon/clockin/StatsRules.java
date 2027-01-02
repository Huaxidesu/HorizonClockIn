package dev.dsmnh.horizon.clockin;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import dev.dsmnh.horizon.clockin.StatsSnapshot.RankEntry;

/** 打卡统计口径的无状态纯规则，不读取系统时钟、不依赖 Bukkit。 */
public final class StatsRules {
    public static final int MAX_HISTORY_DAYS = 366;
    public static final int BOARD_LIMIT = 10;

    private StatsRules() {
    }

    /**
     * 当前有效连续：上次打卡为今天或昨天时取原 streak，其余（断签、无记录、损坏或未来日期）为 0。
     */
    public static int effectiveStreak(int rawStreak, String lastDay, String today) {
        if (rawStreak <= 0 || lastDay == null || today == null) {
            return 0;
        }
        try {
            LocalDate last = LocalDate.parse(lastDay);
            LocalDate current = LocalDate.parse(today);
            if (last.equals(current) || last.plusDays(1).equals(current)) {
                return rawStreak;
            }
        } catch (DateTimeParseException ex) {
            return 0;
        }
        return 0;
    }

    public static int clampHistoryDays(int configured) {
        return Math.max(1, Math.min(MAX_HISTORY_DAYS, configured));
    }

    /** 以 today 为最后一天的完整自然日序列，新到旧，共 clampHistoryDays 天。 */
    public static List<String> recentDates(String today, int configuredDays) {
        LocalDate current;
        try {
            current = LocalDate.parse(today);
        } catch (DateTimeParseException ex) {
            throw new IllegalArgumentException("统计日期格式无效: " + today, ex);
        }
        List<String> dates = new ArrayList<String>();
        int days = clampHistoryDays(configuredDays);
        for (int offset = 0; offset < days; offset++) {
            dates.add(current.minusDays(offset).toString());
        }
        return Collections.unmodifiableList(dates);
    }

    /** 当月第一天（自然月，不依赖系统时钟）。today 必须是 yyyy-MM-dd。 */
    public static String monthStart(String today) {
        return LocalDate.parse(today).withDayOfMonth(1).toString();
    }

    /**
     * 本月月活跃是否完整：清理保留 day >= today-historyDays，若该截止日不晚于本月 1 日，
     * 则本月至今所有打卡明细仍在库中。保留天数少于本月已过天数时为 false，界面只可标明范围。
     */
    public static boolean monthRetentionComplete(int configuredHistoryDays, String today) {
        LocalDate current = LocalDate.parse(today);
        LocalDate earliestRetained = current.minusDays(Math.max(1, configuredHistoryDays));
        return !earliestRetained.isAfter(current.withDayOfMonth(1));
    }

    /** 自然月天数（含闰年二月）。month 格式 yyyy-MM。 */
    public static int daysInMonth(String month) {
        return YearMonth.parse(month).lengthOfMonth();
    }

    public static String shiftMonth(String month, int deltaMonths) {
        return YearMonth.parse(month).plusMonths(deltaMonths).toString();
    }

    public static String firstDay(String month) {
        return YearMonth.parse(month).atDay(1).toString();
    }

    public static String lastDay(String month) {
        return YearMonth.parse(month).atEndOfMonth().toString();
    }

    /** 今天之后、同一自然月内尚未到来的天数；历史月份或参数不在本月时返回 0。 */
    public static int futureDaysInMonth(String today, String month) {
        YearMonth selected = YearMonth.parse(month);
        LocalDate current = LocalDate.parse(today);
        if (selected.isBefore(YearMonth.from(current))) {
            return 0;
        }
        if (selected.isAfter(YearMonth.from(current))) {
            return selected.lengthOfMonth();
        }
        return selected.lengthOfMonth() - current.getDayOfMonth();
    }

    /**
     * 月历允许浏览的最早月份：只开放打卡明细从本月1日起均仍在保留范围内的完整自然月。
     * 若保留窗口不足以覆盖当前月，仍返回当前月作为默认页，并在标题说明月初可能不完整。
     */
    public static String earliestCompleteMonth(String today, int configuredHistoryDays) {
        LocalDate current = LocalDate.parse(today);
        LocalDate cutoff = current.minusDays(Math.max(1, configuredHistoryDays));
        LocalDate earliestFull = cutoff.getDayOfMonth() == 1 ? cutoff : cutoff.withDayOfMonth(1).plusMonths(1);
        String earliestMonth = earliestFull.toString().substring(0, 7);
        String latestMonth = current.toString().substring(0, 7);
        return earliestMonth.compareTo(latestMonth) > 0 ? latestMonth : earliestMonth;
    }

    /** 限制在 [earliestMonth, latestMonth] 内；空值、非法格式回到最新月。 */
    public static String clampMonth(String requested, String earliestMonth, String latestMonth) {
        if (requested == null || requested.length() != 7) {
            return latestMonth;
        }
        try {
            YearMonth.parse(requested);
        } catch (DateTimeParseException invalid) {
            return latestMonth;
        }
        if (requested.compareTo(earliestMonth) < 0) {
            return earliestMonth;
        }
        if (requested.compareTo(latestMonth) > 0) {
            return latestMonth;
        }
        return requested;
    }

    /** 累计榜：total>0，按 total、有效连续、UUID 升序依次降序/升序，仅取前 limit。 */
    public static List<RankEntry> rankTotal(List<RankEntry> candidates, int limit) {
        List<RankEntry> sorted = new ArrayList<RankEntry>();
        if (candidates != null) {
            for (RankEntry entry : candidates) {
                if (entry != null && entry.total > 0) {
                    sorted.add(entry);
                }
            }
        }
        Collections.sort(sorted, new Comparator<RankEntry>() {
            @Override
            public int compare(RankEntry a, RankEntry b) {
                int byTotal = Integer.compare(b.total, a.total);
                if (byTotal != 0) {
                    return byTotal;
                }
                int byStreak = Integer.compare(b.effectiveStreak, a.effectiveStreak);
                return byStreak != 0 ? byStreak : a.uuid.compareTo(b.uuid);
            }
        });
        return truncate(sorted, limit);
    }

    /** 连续榜：仅当前有效连续>0，按有效连续、total、UUID 依次降序/升序，仅取前 limit。 */
    public static List<RankEntry> rankStreak(List<RankEntry> candidates, int limit) {
        List<RankEntry> sorted = new ArrayList<RankEntry>();
        if (candidates != null) {
            for (RankEntry entry : candidates) {
                if (entry != null && entry.effectiveStreak > 0) {
                    sorted.add(entry);
                }
            }
        }
        Collections.sort(sorted, new Comparator<RankEntry>() {
            @Override
            public int compare(RankEntry a, RankEntry b) {
                int byStreak = Integer.compare(b.effectiveStreak, a.effectiveStreak);
                if (byStreak != 0) {
                    return byStreak;
                }
                int byTotal = Integer.compare(b.total, a.total);
                return byTotal != 0 ? byTotal : a.uuid.compareTo(b.uuid);
            }
        });
        return truncate(sorted, limit);
    }

    private static List<RankEntry> truncate(List<RankEntry> sorted, int limit) {
        if (limit <= 0) {
            return Collections.emptyList();
        }
        int size = Math.min(limit, sorted.size());
        return Collections.unmodifiableList(new ArrayList<RankEntry>(sorted.subList(0, size)));
    }
}
