package dev.dsmnh.horizon.clockin;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * 群组模式的 MySQL 连接池与建表逻辑：
 * 首次连接自动建库建表，使用事务与行锁保证跨后端并发安全。
 */
public final class GroupDatabase {
    public static final int SCHEMA_VERSION = 1;

    private final Logger logger;
    private final String host;
    private final int port;
    private final String database;
    private final String username;
    private final String password;
    private final String prefix;
    private final int poolSize;
    private final BlockingQueue<Connection> idle = new LinkedBlockingQueue<Connection>();
    private final List<Connection> all = Collections.synchronizedList(new ArrayList<Connection>());
    private volatile boolean connected;
    /** 仅表示在线租约辅助表是否可用；创建失败不能中断原有打卡功能。 */
    private volatile boolean presenceReady;
    private String jdbcUrl;

    public GroupDatabase(ClockSettings settings, Logger logger) {
        this.logger = logger;
        this.host = settings.host;
        this.port = settings.port;
        this.database = settings.database;
        this.username = settings.username;
        this.password = settings.password;
        this.prefix = settings.tablePrefix;
        this.poolSize = settings.poolSize;
    }

    public String table(String name) {
        return prefix + name;
    }

    public boolean isConnected() {
        return connected;
    }

    public boolean isPresenceReady() {
        return connected && presenceReady;
    }

    public synchronized void connect() throws Exception {
        closeAll();
        if (database.isEmpty()) {
            throw new SQLException("群组数据库名称为空");
        }
        Class.forName("com.mysql.cj.jdbc.Driver");
        String params = "?useUnicode=true&characterEncoding=utf8&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&connectTimeout=5000&socketTimeout=15000";
        String base = "jdbc:mysql://" + host + ":" + port + "/" + params;
        try (Connection c = DriverManager.getConnection(base, username, password); Statement st = c.createStatement()) {
            st.executeUpdate("CREATE DATABASE IF NOT EXISTS " + database + " CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci");
        } catch (SQLException ex) {
            logger.warning("自动创建群组数据库失败（若数据库已由管理员预先创建可忽略）: " + ex.getMessage());
        }
        this.jdbcUrl = "jdbc:mysql://" + host + ":" + port + "/" + database + params;
        try {
            for (int i = 0; i < poolSize; i++) {
                Connection c = open();
                all.add(c);
                idle.add(c);
            }
            // createTables 需要从连接池借用连接，因此先标记已连接；失败时 closeAll 会复位。
            connected = true;
            createTables();
        } catch (Exception ex) {
            closeAll();
            throw ex;
        }
    }

    private Connection open() throws SQLException {
        Connection c = DriverManager.getConnection(jdbcUrl, username, password);
        try {
            c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
        } catch (SQLException ignored) {
        }
        c.setAutoCommit(true);
        return c;
    }

    private boolean usable(Connection c) {
        if (c == null) {
            return false;
        }
        try {
            return !c.isClosed() && c.isValid(2);
        } catch (SQLException ex) {
            return false;
        }
    }

    public Connection borrow() throws SQLException {
        if (!connected) {
            throw new SQLException("群组数据库未连接");
        }
        try {
            Connection c = idle.poll(3, TimeUnit.SECONDS);
            if (c == null) {
                throw new SQLException("群组数据库连接池繁忙");
            }
            if (!usable(c)) {
                closeQuietly(c);
                all.remove(c);
                c = open();
                all.add(c);
            }
            return c;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new SQLException("等待群组数据库连接被中断");
        }
    }

    public void release(Connection c) {
        if (c == null) {
            return;
        }
        try {
            if (!c.getAutoCommit()) {
                try {
                    c.rollback();
                } catch (SQLException ignored) {
                }
                c.setAutoCommit(true);
            }
        } catch (SQLException ignored) {
        }
        if (usable(c)) {
            if (!idle.offer(c)) {
                closeQuietly(c);
                all.remove(c);
            }
        } else {
            closeQuietly(c);
            all.remove(c);
            if (connected) {
                try {
                    Connection replacement = open();
                    all.add(replacement);
                    idle.offer(replacement);
                } catch (SQLException ex) {
                    logger.warning("重建群组数据库连接失败: " + ex.getMessage());
                }
            }
        }
    }

    public <T> T transaction(SqlFunction<T> work) throws Exception {
        Connection c = borrow();
        try {
            c.setAutoCommit(false);
            T result = work.apply(c);
            c.commit();
            return result;
        } catch (Exception ex) {
            try {
                c.rollback();
            } catch (SQLException ignored) {
            }
            throw ex;
        } finally {
            try {
                c.setAutoCommit(true);
            } catch (SQLException ignored) {
            }
            release(c);
        }
    }

    public <T> T query(SqlFunction<T> work) throws Exception {
        Connection c = borrow();
        try {
            return work.apply(c);
        } finally {
            release(c);
        }
    }

    /**
     * 连接是否仍然可用。失败时由调用方决定是否重建连接池。
     */
    public boolean ping() {
        if (!connected) {
            return false;
        }
        try {
            Connection c = borrow();
            try {
                return usable(c);
            } finally {
                release(c);
            }
        } catch (Exception ex) {
            return false;
        }
    }

    public synchronized void markDisconnected() {
        closeAll();
    }

    public synchronized void closeAll() {
        connected = false;
        presenceReady = false;
        for (Connection c : new ArrayList<Connection>(all)) {
            closeQuietly(c);
        }
        all.clear();
        idle.clear();
    }

    private static void closeQuietly(Connection c) {
        if (c != null) {
            try {
                c.close();
            } catch (SQLException ignored) {
            }
        }
    }

    private void createTables() throws SQLException {
        String schema = table("schema");
        String players = table("players");
        String daily = table("daily");
        String checkins = table("checkins");
        List<String> ddls = new ArrayList<String>();
        ddls.add("CREATE TABLE IF NOT EXISTS " + schema + " (version INT NOT NULL PRIMARY KEY) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
        ddls.add("CREATE TABLE IF NOT EXISTS " + players + " ("
                + "group_id VARCHAR(64) NOT NULL, "
                + "player_uuid CHAR(36) NOT NULL, "
                + "player_name VARCHAR(32) NOT NULL, "
                + "total INT NOT NULL DEFAULT 0, "
                + "streak INT NOT NULL DEFAULT 0, "
                + "last_day CHAR(10) NULL, "
                + "last_ordinal INT NOT NULL DEFAULT 0, "
                + "updated_at BIGINT NOT NULL, "
                + "PRIMARY KEY (group_id, player_uuid)"
                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci");
        ddls.add("CREATE TABLE IF NOT EXISTS " + daily + " ("
                + "group_id VARCHAR(64) NOT NULL, "
                + "day CHAR(10) NOT NULL, "
                + "count INT NOT NULL DEFAULT 0, "
                + "PRIMARY KEY (group_id, day)"
                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci");
        ddls.add("CREATE TABLE IF NOT EXISTS " + checkins + " ("
                + "group_id VARCHAR(64) NOT NULL, "
                + "day CHAR(10) NOT NULL, "
                + "player_uuid CHAR(36) NOT NULL, "
                + "ordinal INT NOT NULL, "
                + "player_name VARCHAR(32) NOT NULL, "
                + "server_id VARCHAR(64) NOT NULL, "
                + "checked_at BIGINT NOT NULL, "
                + "PRIMARY KEY (group_id, day, player_uuid), "
                + "UNIQUE KEY uk_ordinal (group_id, day, ordinal)"
                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci");

        Connection c = borrow();
        try {
            SQLException firstDdlFailure = null;
            try (Statement st = c.createStatement()) {
                for (String ddl : ddls) {
                    try {
                        st.executeUpdate(ddl);
                    } catch (SQLException ddlFailure) {
                        // 仅持有既有表 DML 权限的账号不能执行 CREATE TABLE IF NOT EXISTS；下面验证表确实可用后继续。
                        if (firstDdlFailure == null) {
                            firstDdlFailure = ddlFailure;
                        }
                    }
                }
            }
            // 四张原有业务表必须可访问；缺表、缺权限时仍按原行为拒绝启动群组打卡。
            try (Statement st = c.createStatement()) {
                for (String required : new String[]{schema, players, daily, checkins}) {
                    try (ResultSet ignored = st.executeQuery("SELECT 1 FROM " + required + " LIMIT 0")) {
                        // 仅验证可读，不读取业务行。
                    } catch (SQLException verifiedFailure) {
                        if (firstDdlFailure != null) {
                            verifiedFailure.addSuppressed(firstDdlFailure);
                        }
                        throw verifiedFailure;
                    }
                }
            }
            if (firstDdlFailure != null) {
                logger.info("群组打卡表已存在但数据库账号不能执行建表语句，使用既有四张业务表继续（在线人数辅助表若不可创建将降级）");
            }
            Integer schemaVersion = null;
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT MAX(version) FROM " + schema)) {
                if (rs.next()) {
                    int raw = rs.getInt(1);
                    if (!rs.wasNull()) {
                        schemaVersion = Integer.valueOf(raw);
                    }
                }
            }
            if (schemaVersion == null) {
                try (PreparedStatement ps = c.prepareStatement("INSERT IGNORE INTO " + schema + " (version) VALUES (?)")) {
                    ps.setInt(1, SCHEMA_VERSION);
                    ps.executeUpdate();
                }
                try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT MAX(version) FROM " + schema)) {
                    if (rs.next()) {
                        int raw = rs.getInt(1);
                        if (!rs.wasNull()) {
                            schemaVersion = Integer.valueOf(raw);
                        }
                    }
                }
                if (schemaVersion == null) {
                    throw new SQLException("群组数据结构版本记录无法初始化");
                }
            }
            if (schemaVersion.intValue() != SCHEMA_VERSION) {
                throw new SQLException("不支持的群组数据结构版本: " + schemaVersion + "（本插件支持 " + SCHEMA_VERSION + "）");
            }
            try (Statement st = c.createStatement()) {
                // 独立辅助表，不参与打卡事务，不改变 SCHEMA_VERSION。
                st.executeUpdate("CREATE TABLE IF NOT EXISTS " + table("presence") + " ("
                        + "group_id VARCHAR(64) NOT NULL, "
                        + "server_id VARCHAR(64) NOT NULL, "
                        + "online_count INT NOT NULL DEFAULT 0, "
                        + "updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), "
                        + "PRIMARY KEY (group_id, server_id)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci");
                // 在线成员租约用于跨服切换时按 UUID 去重，仍只属于在线辅助数据。
                st.executeUpdate("CREATE TABLE IF NOT EXISTS " + table("presence_members") + " ("
                        + "group_id VARCHAR(64) NOT NULL, "
                        + "server_id VARCHAR(64) NOT NULL, "
                        + "player_uuid CHAR(36) NOT NULL, "
                        + "updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), "
                        + "PRIMARY KEY (group_id, server_id, player_uuid), "
                        + "KEY idx_presence_members_fresh (group_id, updated_at)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci");
                presenceReady = true;
            } catch (SQLException ex) {
                presenceReady = false;
                // 权限不足或旧库只读时仍允许原有打卡继续工作，卡片在线合计降级。
                logger.warning("在线人数租约表不可用，打卡与欢迎不受影响，群组在线人数将显示不可用: " + ex.getMessage());
            }
        } finally {
            release(c);
        }
    }
}
