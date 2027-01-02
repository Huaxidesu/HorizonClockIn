package dev.dsmnh.horizon.clockin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public class StatsSnapshotTest {
    @Test
    public void snapshotAndDailyCountsAreDefensivelyImmutable() {
        Map<String, Integer> counts = new LinkedHashMap<String, Integer>();
        counts.put("gtnh1", 2);
        StatsSnapshot.DailyCounts day = new StatsSnapshot.DailyCounts("2027-01-02", counts, 2);
        counts.put("gtnh2", 99);
        assertEquals(1, day.byServer.size());
        try {
            day.byServer.put("x", 1);
            fail("daily map must be unmodifiable");
        } catch (UnsupportedOperationException expected) {
        }
        assertEquals(2, day.total);
        List<String> servers = new ArrayList<String>(Arrays.asList("gtnh1", "gtnh2"));
        List<StatsSnapshot.DailyCounts> history = new ArrayList<StatsSnapshot.DailyCounts>();
        history.add(day);
        List<StatsSnapshot.RankEntry> top = new ArrayList<StatsSnapshot.RankEntry>();
        top.add(new StatsSnapshot.RankEntry("u1", "A", 2, 1, "2027-01-02"));
        StatsSnapshot.Self self = new StatsSnapshot.Self("u1", "A", 2, 1, "2027-01-02", 1, 1, true);
        StatsSnapshot snapshot = new StatsSnapshot(true, "2027-01-02", 7, 123L, servers, self, history, top, Collections.<StatsSnapshot.RankEntry>emptyList());
        servers.add("injected");
        history.clear();
        top.clear();
        assertEquals(Arrays.asList("gtnh1", "gtnh2"), snapshot.servers);
        assertEquals(1, snapshot.historyNewestFirst.size());
        assertEquals(1, snapshot.totalTop.size());
        try {
            snapshot.servers.add("x");
            fail("servers must be unmodifiable");
        } catch (UnsupportedOperationException expected) {
        }
        try {
            snapshot.historyNewestFirst.clear();
            fail("history must be unmodifiable");
        } catch (UnsupportedOperationException expected) {
        }
    }

    @Test
    public void singleVsGroupOnlineCountsNeverInventAnotherServer() {
        OnlineCountSnapshot single = OnlineCountRules.single(3);
        assertTrue(single.isAvailable());
        assertEquals(3L, single.getCount());
        assertEquals("3", single.getDisplayText());

        OnlineCountSnapshot zero = OnlineCountRules.single(0);
        assertTrue(zero.isAvailable());
        assertEquals("0", zero.getDisplayText());

        OnlineCountSnapshot group = OnlineCountRules.group(11, 12);
        assertEquals(23L, group.getCount());
        assertEquals("23", group.getDisplayText());

        OnlineCountSnapshot many = OnlineCountRules.fromLeaseCounts(1, new long[]{2, 0, 4});
        assertEquals(7L, many.getCount());

        OnlineCountSnapshot degraded = OnlineCountSnapshot.unavailable();
        assertFalse(degraded.isAvailable());
        assertTrue(degraded.getDisplayText() == null ? false : degraded.getDisplayText().contains("—"));
        assertEquals("—", degraded.getDisplayText());
    }

    @Test
    public void onlineRulesRejectNegativeAndOverflowWithoutWrapping() {
        for (long bad : new long[]{-1L, Long.MIN_VALUE}) {
            try {
                OnlineCountRules.single(bad);
                fail("negative local count must fail");
            } catch (IllegalArgumentException expected) {
            }
            try {
                OnlineCountRules.group(1, bad);
                fail("negative remote sum must fail");
            } catch (IllegalArgumentException expected) {
            }
        }
        OnlineCountSnapshot overflow = OnlineCountRules.group(Long.MAX_VALUE, 1);
        assertFalse("overflow must not wrap to negative", overflow.isAvailable());
        OnlineCountSnapshot overflowMany = OnlineCountRules.fromLeaseCounts(Long.MAX_VALUE - 1, new long[]{1, 1});
        assertFalse(overflowMany.isAvailable());
    }
}
