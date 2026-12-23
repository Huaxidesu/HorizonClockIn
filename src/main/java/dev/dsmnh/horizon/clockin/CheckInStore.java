package dev.dsmnh.horizon.clockin;

import java.util.UUID;

/**
 * 打卡存储接口：单服本地 YAML 与群组 MySQL 两种实现。
 */
public interface CheckInStore {
    /**
     * 为玩家执行或读取当天打卡，返回当天名次、今日人数、连续与累计天数。
     */
    CheckInResult checkIn(UUID uuid, String playerName, String day) throws Exception;

    /**
     * 查询某天已打卡人数。
     */
    int todayCount(String day) throws Exception;

    void close();
}
