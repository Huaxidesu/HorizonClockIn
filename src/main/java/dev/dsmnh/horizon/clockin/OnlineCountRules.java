package dev.dsmnh.horizon.clockin;

/** 在线人数纯规则：单服只取本服；群组取本服准确值加远端有效租约之和。 */
public final class OnlineCountRules {
    private OnlineCountRules() {
    }

    public static OnlineCountSnapshot single(long localCount) {
        return OnlineCountSnapshot.available(localCount);
    }

    public static OnlineCountSnapshot group(long localCount, long remoteSum) {
        return sum(localCount, new long[]{remoteSum});
    }

    public static OnlineCountSnapshot fromLeaseCounts(long localCount, long... remoteCounts) {
        return sum(localCount, remoteCounts);
    }

    private static OnlineCountSnapshot sum(long localCount, long[] remoteCounts) {
        if (localCount < 0) {
            throw new IllegalArgumentException("本服在线人数不能为负");
        }
        long sum = localCount;
        if (remoteCounts != null) {
            for (long remote : remoteCounts) {
                if (remote < 0) {
                    throw new IllegalArgumentException("远端在线人数不能为负");
                }
                try {
                    sum = Math.addExact(sum, remote);
                } catch (ArithmeticException overflow) {
                    return OnlineCountSnapshot.unavailable();
                }
            }
        }
        return OnlineCountSnapshot.available(sum);
    }
}
