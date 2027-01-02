package dev.dsmnh.horizon.clockin;

/** 单张打卡卡片的在线人数快照；不可用时不伪装成 0 或仅本服人数。 */
public final class OnlineCountSnapshot {
    private final boolean available;
    private final long count;

    private OnlineCountSnapshot(boolean available, long count) {
        this.available = available;
        this.count = count;
    }

    public static OnlineCountSnapshot available(long count) {
        if (count < 0) {
            throw new IllegalArgumentException("在线人数不能为负");
        }
        return new OnlineCountSnapshot(true, count);
    }

    public static OnlineCountSnapshot unavailable() {
        return new OnlineCountSnapshot(false, 0L);
    }

    public boolean isAvailable() {
        return available;
    }

    public long getCount() {
        return count;
    }

    /** 模板只替换普通文本：可用时为十进制整数，汇总失败时为全角破折号。 */
    public String getDisplayText() {
        return available ? Long.toString(count) : "—";
    }
}
