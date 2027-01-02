package dev.dsmnh.horizon.clockin;

import java.util.UUID;

/** 统计菜单的统一只读快照入口；实现不得为查询补写打卡数据。 */
public interface StatsStore {
    StatsSnapshot snapshot(UUID uuid, String fallbackName, String today) throws Exception;
}
