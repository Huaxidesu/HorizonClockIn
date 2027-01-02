package dev.dsmnh.horizon.clockin;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * 单服模式的本地 data.yml 存储。所有读写都在本实例内同步完成。
 */
public final class LocalStore implements CheckInStore, StatsStore {
    private final File dataFile;
    private final int historyDays;
    private final Logger logger;
    private final Map<String, PlayerState> players = new LinkedHashMap<String, PlayerState>();
    private final Map<String, DayState> days = new LinkedHashMap<String, DayState>();

    public LocalStore(File dataFile, int historyDays, Logger logger) {
        this.dataFile = dataFile;
        this.historyDays = Math.max(1, historyDays);
        this.logger = logger;
        load();
    }

    @Override
    public synchronized CheckInResult checkIn(UUID uuid, String playerName, String day) throws Exception {
        String id = uuid.toString();
        PlayerState player = players.get(id);
        DayState dayState = days.get(day);

        // 同一天已有记录：名次、连续与累计保持不变，只刷新今日人数。
        if (player != null && day.equals(player.lastDay)) {
            int ordinal = player.lastOrdinal;
            if (ordinal <= 0 && dayState != null && dayState.order.containsKey(id)) {
                ordinal = dayState.order.get(id);
            }
            int count = dayState == null ? ordinal : Math.max(dayState.count, ordinal);
            return new CheckInResult(ordinal, count, player.streak, player.total, false, false, day);
        }
        if (dayState != null && dayState.order.containsKey(id)) {
            int ordinal = dayState.order.get(id);
            int streak = player == null ? 1 : player.streak;
            int total = player == null ? 1 : player.total;
            return new CheckInResult(ordinal, dayState.count, streak, total, false, false, day);
        }

        // 只有本次在这个分支里新建玩家记录才算首次进库；已有记录跨日打卡不算。
        boolean firstEver = player == null;
        PlayerState previousPlayer = player == null ? null : player.copy();
        DayState previousDay = dayState == null ? null : dayState.copy();

        if (player == null) {
            player = new PlayerState();
            players.put(id, player);
        }
        if (dayState == null) {
            dayState = new DayState();
            days.put(day, dayState);
        }
        int streak = CheckInRules.nextStreak(player.lastDay, player.streak, day);
        int total = player.total + 1;
        dayState.count += 1;
        int ordinal = dayState.count;
        dayState.order.put(id, ordinal);
        player.name = playerName == null ? "" : playerName;
        player.streak = streak;
        player.total = total;
        player.lastDay = day;
        player.lastOrdinal = ordinal;
        prune(day);

        try {
            save();
        } catch (IOException ex) {
            // 写入失败时恢复内存状态，避免提示未计入但内存已经计数。
            if (previousPlayer == null) {
                players.remove(id);
            } else {
                players.put(id, previousPlayer);
            }
            if (previousDay == null) {
                days.remove(day);
            } else {
                days.put(day, previousDay);
            }
            throw ex;
        }
        return new CheckInResult(ordinal, dayState.count, streak, total, true, firstEver, day);
    }

    @Override
    public synchronized int todayCount(String day) {
        DayState state = days.get(day);
        return state == null ? 0 : state.count;
    }

    /**
     * 在现有 synchronized 监视器内复制统计模型并立即释放锁；不写 YAML、不调用 save 或 prune。
     */
    @Override
    public synchronized StatsSnapshot snapshot(UUID uuid, String fallbackName, String today) throws Exception {
        String id = uuid.toString();
        PlayerState mine = players.get(id);
        String displayName = fallbackName == null ? "" : fallbackName;
        if (mine != null && mine.name != null && !mine.name.isEmpty()) {
            displayName = mine.name;
        }
        StatsSnapshot.Self self;
        if (mine == null) {
            self = new StatsSnapshot.Self(id, displayName, 0, 0, null, 0, 0, false);
        } else {
            self = new StatsSnapshot.Self(id, displayName, mine.total, mine.streak, mine.lastDay, mine.lastOrdinal,
                    StatsRules.effectiveStreak(mine.streak, mine.lastDay, today), today.equals(mine.lastDay));
        }
        List<StatsSnapshot.RankEntry> candidates = new ArrayList<StatsSnapshot.RankEntry>();
        for (Map.Entry<String, PlayerState> entry : players.entrySet()) {
            PlayerState state = entry.getValue();
            if (state == null) {
                continue;
            }
            candidates.add(new StatsSnapshot.RankEntry(entry.getKey(), state.name, state.total,
                    StatsRules.effectiveStreak(state.streak, state.lastDay, today), state.lastDay));
        }
        List<StatsSnapshot.RankEntry> totalTop = StatsRules.rankTotal(candidates, StatsRules.BOARD_LIMIT);
        List<StatsSnapshot.RankEntry> streakTop = StatsRules.rankStreak(candidates, StatsRules.BOARD_LIMIT);
        int window = StatsRules.clampHistoryDays(historyDays);
        List<String> dates = StatsRules.recentDates(today, window);
        List<StatsSnapshot.DailyCounts> history = new ArrayList<StatsSnapshot.DailyCounts>();
        for (String date : dates) {
            DayState state = days.get(date);
            int count = state == null ? 0 : state.count;
            Map<String, Integer> byServer = new LinkedHashMap<String, Integer>();
            byServer.put("本服", count);
            history.add(new StatsSnapshot.DailyCounts(date, byServer, count));
        }
        List<String> servers = Collections.singletonList("本服");
        // 活跃人数只读内存打卡明细，不写回文件、不补造记录；每日为今日打卡的不同玩家，月度为本自然月并集。
        DayState todayState = days.get(today);
        int dailyActive = todayState == null ? 0 : Math.max(0, todayState.order.size());
        String month = today.length() >= 7 ? today.substring(0, 7) : today;
        HashSet<String> monthlyPlayers = new HashSet<String>();
        for (Map.Entry<String, DayState> entry : days.entrySet()) {
            String date = entry.getKey();
            DayState state = entry.getValue();
            if (state != null && date != null && date.length() >= 7 && date.startsWith(month + "-")) {
                monthlyPlayers.addAll(state.order.keySet());
            }
        }
        int monthlyActive = monthlyPlayers.size();
        Map<String, Integer> dailyByServer = new LinkedHashMap<String, Integer>();
        dailyByServer.put("本服", Integer.valueOf(dailyActive));
        Map<String, Integer> monthlyByServer = new LinkedHashMap<String, Integer>();
        monthlyByServer.put("本服", Integer.valueOf(monthlyActive));
        StatsSnapshot.Activity activity = new StatsSnapshot.Activity(today, dailyByServer, dailyActive, monthlyByServer, monthlyActive,
                StatsRules.monthRetentionComplete(historyDays, today));
        TreeSet<String> checkedDates = new TreeSet<String>();
        for (Map.Entry<String, DayState> entry : days.entrySet()) {
            if (entry.getValue() != null && entry.getValue().order.containsKey(id)) {
                checkedDates.add(entry.getKey());
            }
        }
        StatsSnapshot.CheckInCalendar calendar = new StatsSnapshot.CheckInCalendar(today, checkedDates,
                StatsRules.earliestCompleteMonth(today, historyDays));
        return new StatsSnapshot(false, today, window, System.currentTimeMillis(), servers, self, history, totalTop, streakTop, activity, calendar);
    }

    @Override
    public void close() {
        // 每次打卡已立即落盘，无需额外关闭。
    }

    private void load() {
        if (!dataFile.isFile()) {
            return;
        }
        try {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(dataFile);
            ConfigurationSection playersSection = yaml.getConfigurationSection("players");
            if (playersSection != null) {
                for (String id : playersSection.getKeys(false)) {
                    ConfigurationSection section = playersSection.getConfigurationSection(id);
                    if (section == null) {
                        continue;
                    }
                    PlayerState state = new PlayerState();
                    state.name = section.getString("name", "");
                    state.total = section.getInt("total", 0);
                    state.streak = section.getInt("streak", 0);
                    state.lastDay = section.getString("last-day", null);
                    state.lastOrdinal = section.getInt("last-ordinal", 0);
                    players.put(id, state);
                }
            }
            ConfigurationSection daysSection = yaml.getConfigurationSection("days");
            if (daysSection != null) {
                for (String day : daysSection.getKeys(false)) {
                    ConfigurationSection section = daysSection.getConfigurationSection(day);
                    if (section == null) {
                        continue;
                    }
                    DayState state = new DayState();
                    state.count = section.getInt("count", 0);
                    ConfigurationSection orderSection = section.getConfigurationSection("order");
                    if (orderSection != null) {
                        for (String id : orderSection.getKeys(false)) {
                            state.order.put(id, orderSection.getInt(id, 0));
                        }
                    }
                    days.put(day, state);
                }
            }
        } catch (Exception ex) {
            logger.log(Level.SEVERE, "读取本地打卡数据失败，将使用空数据启动: " + dataFile, ex);
            players.clear();
            days.clear();
        }
    }

    private void save() throws IOException {
        YamlConfiguration yaml = new YamlConfiguration();
        ConfigurationSection playersSection = yaml.createSection("players");
        for (Map.Entry<String, PlayerState> entry : players.entrySet()) {
            PlayerState state = entry.getValue();
            ConfigurationSection section = playersSection.createSection(entry.getKey());
            section.set("name", state.name);
            section.set("total", state.total);
            section.set("streak", state.streak);
            section.set("last-day", state.lastDay);
            section.set("last-ordinal", state.lastOrdinal);
        }
        ConfigurationSection daysSection = yaml.createSection("days");
        for (Map.Entry<String, DayState> entry : days.entrySet()) {
            DayState state = entry.getValue();
            ConfigurationSection section = daysSection.createSection(entry.getKey());
            section.set("count", state.count);
            ConfigurationSection orderSection = section.createSection("order");
            for (Map.Entry<String, Integer> order : state.order.entrySet()) {
                orderSection.set(order.getKey(), order.getValue());
            }
        }
        File parent = dataFile.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("无法创建数据目录: " + parent);
        }
        File temp = new File(parent, dataFile.getName() + ".tmp");
        yaml.save(temp);
        Files.move(temp.toPath(), dataFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }

    private void prune(String today) {
        LocalDate current;
        try {
            current = LocalDate.parse(today);
        } catch (Exception ex) {
            return;
        }
        String cutoff = current.minusDays(historyDays).toString();
        List<String> expired = new ArrayList<String>();
        for (String day : days.keySet()) {
            if (day.compareTo(cutoff) < 0) {
                expired.add(day);
            }
        }
        for (String day : expired) {
            days.remove(day);
        }
    }

    private static final class PlayerState {
        String name = "";
        int total;
        int streak;
        String lastDay;
        int lastOrdinal;

        PlayerState copy() {
            PlayerState clone = new PlayerState();
            clone.name = name;
            clone.total = total;
            clone.streak = streak;
            clone.lastDay = lastDay;
            clone.lastOrdinal = lastOrdinal;
            return clone;
        }
    }

    private static final class DayState {
        int count;
        final Map<String, Integer> order = new LinkedHashMap<String, Integer>();

        DayState copy() {
            DayState clone = new DayState();
            clone.count = count;
            clone.order.putAll(order);
            return clone;
        }
    }
}
