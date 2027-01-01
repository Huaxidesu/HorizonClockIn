package dev.dsmnh.horizon.clockin;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.bukkit.configuration.file.FileConfiguration;

/**
 * 配置快照。只读，重载时整体替换，不在运行中修改。
 */
public final class ClockSettings {
    /** 无 jar 默认配置可用时的代码内回退文案，与 config.yml 保持一致。 */
    private static final String[] BUILT_IN_WELCOME = {
        "&8[&6&l深空矩阵·新视野&8] &6&l入职通知",
        "&e欢迎 &b&l{PLAYER} &e入职&6&l深空矩阵&e，&f你准备好寻找&6戴&c墨&9镜&5的&e大&a头&f隐藏的&b真&c相&f了吗？"
    };

    public final String timezone;
    public final ZoneId zone;
    public final DateTimeFormatter timeFormatter;
    public final DateTimeFormatter dateFormatter;
    public final int historyDays;
    public final List<String> firstJoinCard;
    public final List<String> alreadyCheckedCard;
    public final String unavailableMessage;
    public final boolean welcomeEnabled;
    public final List<String> welcomeLines;

    public final boolean groupEnabled;
    public final String groupId;
    public final String serverId;
    public final String host;
    public final int port;
    public final String database;
    public final String username;
    public final String password;
    public final String tablePrefix;
    public final int poolSize;

    private ClockSettings(FileConfiguration file, FileConfiguration defaults) {
        String rawZone = text(file, defaults, "time-zone", "Asia/Shanghai");
        ZoneId parsedZone;
        try {
            parsedZone = ZoneId.of(rawZone);
        } catch (Exception ex) {
            parsedZone = ZoneId.of("Asia/Shanghai");
        }
        this.zone = parsedZone;
        this.timezone = parsedZone.getId();
        this.timeFormatter = formatter(text(file, defaults, "time-format", "HH:mm"), "HH:mm");
        this.dateFormatter = formatter(text(file, defaults, "date-format", "yyyy-MM-dd"), "yyyy-MM-dd");
        this.historyDays = Math.max(1, integer(file, defaults, "history-days", 60));

        this.firstJoinCard = lines(file, defaults, "card.first-join");
        this.alreadyCheckedCard = lines(file, defaults, "card.already-checked");
        this.unavailableMessage = text(file, defaults, "messages.unavailable", "&c打卡服务暂不可用，本次未计入，请稍后重新进服。");
        this.welcomeEnabled = bool(file, defaults, "welcome.enabled", true);
        String welcomePath = "welcome.announce-lines";
        if ((file != null && file.contains(welcomePath)) || (defaults != null && defaults.contains(welcomePath))) {
            this.welcomeLines = lines(file, defaults, welcomePath);
        } else {
            this.welcomeLines = Collections.unmodifiableList(new ArrayList<String>(java.util.Arrays.asList(BUILT_IN_WELCOME)));
        }

        this.groupEnabled = bool(file, defaults, "group.enabled", false);
        this.groupId = text(file, defaults, "group.group-id", "main").trim();
        this.serverId = text(file, defaults, "group.server-id", "backend-1").trim();
        this.host = text(file, defaults, "group.mysql.host", "localhost").trim();
        this.port = integer(file, defaults, "group.mysql.port", 3306);
        this.database = sanitizeIdentifier(text(file, defaults, "group.mysql.database", "horizon_clockin"));
        this.username = text(file, defaults, "group.mysql.username", "");
        this.password = text(file, defaults, "group.mysql.password", "");
        String rawPrefix = sanitizeIdentifier(text(file, defaults, "group.mysql.table-prefix", "hci_"));
        this.tablePrefix = rawPrefix.isEmpty() ? "hci_" : rawPrefix;
        this.poolSize = Math.max(1, Math.min(16, integer(file, defaults, "group.mysql.pool-size", 4)));
    }

    public static ClockSettings from(FileConfiguration file, FileConfiguration defaults) {
        return new ClockSettings(file, defaults);
    }

    public String today() {
        return java.time.LocalDate.now(zone).toString();
    }

    /**
     * 群组开关或数据库连接参数是否变化。变化后需要重启服务器才能生效。
     */
    public boolean sameGroupConfig(ClockSettings other) {
        if (other == null) {
            return false;
        }
        return groupEnabled == other.groupEnabled
                && groupId.equals(other.groupId)
                && serverId.equals(other.serverId)
                && host.equals(other.host)
                && port == other.port
                && database.equals(other.database)
                && username.equals(other.username)
                && password.equals(other.password)
                && tablePrefix.equals(other.tablePrefix)
                && poolSize == other.poolSize;
    }

    private static String sanitizeIdentifier(String raw) {
        return raw == null ? "" : raw.replaceAll("[^A-Za-z0-9_]", "");
    }

    private static DateTimeFormatter formatter(String pattern, String fallback) {
        try {
            return DateTimeFormatter.ofPattern(pattern);
        } catch (Exception ex) {
            return DateTimeFormatter.ofPattern(fallback);
        }
    }

    private static String text(FileConfiguration file, FileConfiguration defaults, String path, String fallback) {
        if (file != null && file.contains(path)) {
            String value = file.getString(path);
            return value == null ? fallback : value;
        }
        if (defaults != null && defaults.contains(path)) {
            String value = defaults.getString(path);
            return value == null ? fallback : value;
        }
        return fallback;
    }

    private static int integer(FileConfiguration file, FileConfiguration defaults, String path, int fallback) {
        if (file != null && file.contains(path)) {
            return file.getInt(path, fallback);
        }
        if (defaults != null && defaults.contains(path)) {
            return defaults.getInt(path, fallback);
        }
        return fallback;
    }

    private static boolean bool(FileConfiguration file, FileConfiguration defaults, String path, boolean fallback) {
        if (file != null && file.contains(path)) {
            return file.getBoolean(path, fallback);
        }
        if (defaults != null && defaults.contains(path)) {
            return defaults.getBoolean(path, fallback);
        }
        return fallback;
    }

    private static List<String> lines(FileConfiguration file, FileConfiguration defaults, String path) {
        List<String> source = null;
        if (file != null && file.contains(path)) {
            source = file.getStringList(path);
        } else if (defaults != null && defaults.contains(path)) {
            source = defaults.getStringList(path);
        }
        if (source == null) {
            return Collections.emptyList();
        }
        return Collections.unmodifiableList(new ArrayList<String>(source));
    }
}
