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
    /** 本次事务是否首次在持久化存储中建立该玩家记录。仅用于新玩家欢迎，不等同于“今天第一次”。 */
    public final boolean firstEver;
    public final String day;

    public CheckInResult(int ordinal, int todayCount, int streak, int total, boolean firstToday, boolean firstEver, String day) {
        this.ordinal = ordinal;
        this.todayCount = todayCount;
        this.streak = streak;
        this.total = total;
        this.firstToday = firstToday;
        this.firstEver = firstEver;
        this.day = day;
    }
}
