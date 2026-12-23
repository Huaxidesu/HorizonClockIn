package dev.dsmnh.horizon.clockin;

import java.sql.Connection;

/**
 * 在数据库连接上执行的读写操作。
 */
public interface SqlFunction<T> {
    T apply(Connection connection) throws Exception;
}
