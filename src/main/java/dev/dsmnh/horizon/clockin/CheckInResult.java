package dev.dsmnh.horizon.clockin;

/**
 * 一次进服打卡的结果。无论当天首次打卡还是重复进服，都返回同一份当天数据。
 */
public final class CheckInResult {
    public final int ordinal;
    public final int todayCount;
    public final int streak;
    public final int total;
    public final boolean firstToday;
    public final String day;

    public CheckInResult(int ordinal, int todayCount, int streak, int total, boolean firstToday, String day) {
        this.ordinal = ordinal;
        this.todayCount = todayCount;
        this.streak = streak;
        this.total = total;
        this.firstToday = firstToday;
        this.day = day;
    }
}
