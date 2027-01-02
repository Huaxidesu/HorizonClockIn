package dev.dsmnh.horizon.clockin;

import java.util.Collections;

/** 测试快照共用的空活跃数据。 */
final class ActivityStatsTestFixtures {
    private ActivityStatsTestFixtures() {
    }

    static StatsSnapshot.Activity activity() {
        return new StatsSnapshot.Activity("2027-01-15", Collections.<String,Integer>emptyMap(), 0,
                Collections.<String,Integer>emptyMap(), 0, true);
    }
}
