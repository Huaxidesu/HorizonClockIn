package dev.dsmnh.horizon.clockin;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;

/**
 * 与存储无关的打卡规则。日期均为 ISO 格式（yyyy-MM-dd）。
 */
public final class CheckInRules {
    private CheckInRules() {
    }

    /**
     * 计算下一次打卡后的连续天数：
     * 首次或断签为 1，昨天打过则加 1，同一天保持不变。
     */
    public static int nextStreak(String lastDay, int currentStreak, String today) {
        if (lastDay == null || lastDay.isEmpty()) {
            return 1;
        }
        if (lastDay.equals(today)) {
            return Math.max(1, currentStreak);
        }
        try {
            LocalDate previous = LocalDate.parse(lastDay);
            LocalDate current = LocalDate.parse(today);
            if (previous.plusDays(1).equals(current)) {
                return currentStreak + 1;
            }
        } catch (DateTimeParseException ignored) {
            // 历史日期损坏时按断签处理，至少保证当天连续一天。
        }
        return 1;
    }
}
