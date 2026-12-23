package dev.dsmnh.horizon.clockin;

import static org.junit.Assert.assertEquals;
import org.junit.Test;

public class CheckInRulesTest {
    @Test
    public void firstCheckInStartsAtOne() {
        assertEquals(1, CheckInRules.nextStreak(null, 0, "2026-12-23"));
        assertEquals(1, CheckInRules.nextStreak("", 0, "2026-12-23"));
    }

    @Test
    public void consecutiveDayIncrementsStreak() {
        assertEquals(2, CheckInRules.nextStreak("2026-12-22", 1, "2026-12-23"));
        assertEquals(12, CheckInRules.nextStreak("2026-12-22", 11, "2026-12-23"));
    }

    @Test
    public void sameDayKeepsStreak() {
        assertEquals(5, CheckInRules.nextStreak("2026-12-23", 5, "2026-12-23"));
    }

    @Test
    public void gapResetsStreakToOne() {
        assertEquals(1, CheckInRules.nextStreak("2026-12-21", 5, "2026-12-23"));
        assertEquals(1, CheckInRules.nextStreak("2026-12-23", 5, "2026-12-22"));
    }

    @Test
    public void monthAndYearBoundariesCountAsConsecutive() {
        assertEquals(4, CheckInRules.nextStreak("2026-12-31", 3, "2027-01-01"));
        assertEquals(2, CheckInRules.nextStreak("2028-02-28", 1, "2028-02-29"));
        assertEquals(2, CheckInRules.nextStreak("2027-02-28", 1, "2027-03-01"));
    }

    @Test
    public void corruptLastDayResetsStreak() {
        assertEquals(1, CheckInRules.nextStreak("not-a-date", 9, "2026-12-23"));
    }
}
