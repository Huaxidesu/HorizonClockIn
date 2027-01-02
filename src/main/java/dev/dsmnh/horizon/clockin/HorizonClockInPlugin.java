package dev.dsmnh.horizon.clockin;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.ZonedDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import org.bukkit.command.PluginCommand;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * HorizonClockIn 主类：进服自动打卡，支持单服本地存储与群组 MySQL 共享统计。
 */
public final class HorizonClockInPlugin extends JavaPlugin {
    private volatile ClockSettings settings;
    private volatile CheckInStore store;
    private volatile GroupService groupService;
    private volatile WelcomeRelay welcomeRelay;
    private volatile WelcomeAnnouncer welcomeAnnouncer;
    private volatile StatsQueryService statsQueryService;
    private volatile OnlinePresenceService onlinePresenceService;
    private volatile InventorySortGuard sortGuard;
    private ExecutorService joinExecutor;

    @Override
    public void onEnable() {
        loadSettings();
        if (settings.groupEnabled) {
            groupService = new GroupService(settings, getLogger());
            store = groupService;
            getServer().getScheduler().runTaskTimerAsynchronously(this, new Runnable() {
                @Override
                public void run() {
                    GroupService group = groupService;
                    if (group != null) {
                        group.tick();
                    }
                }
            }, 1L, 100L);
        } else {
            store = new LocalStore(new File(getDataFolder(), "data.yml"), settings.historyDays, getLogger());
        }
        statsQueryService = new StatsQueryService((StatsStore) store, new StatsQueryService.Dispatcher() {
            @Override
            public void dispatch(final Runnable task) {
                if (!isEnabled()) {
                    return;
                }
                try {
                    getServer().getScheduler().runTask(HorizonClockInPlugin.this, task);
                } catch (Throwable schedulerUnavailable) {
                    // 停服过程不再投递菜单回调。
                }
            }
        });
        try {
            sortGuard = new InventorySortGuard(this);
            sortGuard.scheduleRewrap();
        } catch (Throwable t) {
            getLogger().log(Level.WARNING, "初始化只读菜单整理保护失败，菜单仍可使用", t);
            sortGuard = null;
        }
        if (groupService != null && settings.groupEnabled) {
            OnlinePresenceService presence = new OnlinePresenceService(groupService, getLogger());
            onlinePresenceService = presence;
            presence.start(onlinePlayerIds());
        }
        try {
            welcomeRelay = new WelcomeRelay(this);
            welcomeRelay.register();
            welcomeAnnouncer = new WelcomeAnnouncer(this);
        } catch (Throwable t) {
            getLogger().log(Level.WARNING, "初始化新玩家欢迎模块失败，本服欢迎或将不可用", t);
        }
        joinExecutor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "HorizonClockIn-Join");
            thread.setDaemon(true);
            return thread;
        });
        getServer().getPluginManager().registerEvents(new JoinListener(this), this);
        getServer().getPluginManager().registerEvents(new StatsGuiListener(), this);
        PluginCommand command = getCommand("horizonclockin");
        if (command != null) {
            command.setExecutor(new AdminCommand(this));
        }
        getLogger().info("HorizonClockIn " + getDescription().getVersion() + " 已启用："
                + (settings.groupEnabled ? "群组模式（异步连接 MySQL）" : "单服模式（本地 data.yml）")
                + "，时区 " + settings.timezone
                + "，欢迎公告 " + (settings.welcomeEnabled ? "开（" + Math.min(settings.welcomeLines.size(), Text.MAX_WELCOME_LINES) + " 行）" : "关"));
    }

    @Override
    public void onDisable() {
        // 先停止统计回调，再结束心跳和进服线程，最后关闭存储；任何顺序都不得写回打卡数据。
        StatsQueryService queries = statsQueryService;
        if (queries != null) {
            try {
                queries.close();
            } catch (Throwable t) {
                getLogger().log(Level.WARNING, "关闭统计查询服务时出错", t);
            }
        }
        OnlinePresenceService presence = onlinePresenceService;
        if (presence != null) {
            try {
                presence.shutdown();
            } catch (Throwable t) {
                getLogger().log(Level.WARNING, "关闭在线人数心跳时出错", t);
            }
        }
        InventorySortGuard guard = sortGuard;
        if (guard != null) {
            try {
                guard.shutdown();
            } catch (Throwable t) {
                getLogger().log(Level.WARNING, "注销只读菜单整理保护时出错", t);
            }
        }
        WelcomeRelay relay = welcomeRelay;
        if (relay != null) {
            try {
                relay.unregister();
            } catch (Throwable t) {
                getLogger().log(Level.WARNING, "注销欢迎彩字通道时出错", t);
            }
        }
        getServer().getScheduler().cancelTasks(this);
        if (joinExecutor != null) {
            joinExecutor.shutdown();
            try {
                if (!joinExecutor.awaitTermination(2, TimeUnit.SECONDS)) {
                    getLogger().warning("等待打卡任务结束超时，未完成的进服打卡将被丢弃");
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
        CheckInStore current = store;
        if (current != null) {
            try {
                current.close();
            } catch (Throwable t) {
                getLogger().log(Level.WARNING, "关闭打卡存储时出错", t);
            }
        }
    }

    public ClockSettings getClockSettings() {
        return settings;
    }

    public CheckInStore getStore() {
        return store;
    }

    public GroupService getGroupService() {
        return groupService;
    }

    public WelcomeRelay getWelcomeRelay() {
        return welcomeRelay;
    }

    public WelcomeAnnouncer getWelcomeAnnouncer() {
        return welcomeAnnouncer;
    }

    public StatsQueryService getStatsQueryService() {
        return statsQueryService;
    }

    InventorySortGuard getSortGuard() {
        return sortGuard;
    }

    /** 玩家命令入口：每次打开都读取最新 stats.enabled；异步读取由 StatsMenu 完成。 */
    public void openStatsMenu(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        ClockSettings current = settings;
        if (current == null || !current.statsEnabled) {
            player.sendMessage(StatsText.color("&c打卡统计功能已关闭。"));
            return;
        }
        new StatsMenu(this, player).open();
    }

    /** 上线或退出后下一 tick 按服务器当时真实名单刷新本服心跳；多个事件自动合并。 */
    public void onlineRosterChanged() {
        final OnlinePresenceService presence = onlinePresenceService;
        if (presence == null || !isEnabled()) {
            return;
        }
        try {
            getServer().getScheduler().runTask(this, new Runnable() {
                @Override
                public void run() {
                    if (isEnabled()) {
                        presence.updateLocalRoster(onlinePlayerIds());
                    }
                }
            });
        } catch (Throwable disabled) {
        }
    }

    /** 主线程读取当前完整在线 UUID 名单；用于心跳与跨服切换去重。 */
    private Set<UUID> onlinePlayerIds() {
        Set<UUID> ids = new HashSet<UUID>();
        for (Player online : getServer().getOnlinePlayers()) {
            if (online != null && online.getUniqueId() != null) {
                ids.add(online.getUniqueId());
            }
        }
        return ids;
    }

    /**
     * 只重新读取配置与文案；已有统计和群组连接保持不变。
     */
    public void reloadClockSettings() {
        loadSettings();
    }

    /**
     * 玩家进服入口：本地模式在主线程完成，群组模式在单线程执行器中完成数据库事务，
     * 再把卡片发回主线程；数据库异常时只发送暂不可用提示，不计入打卡。
     */
    public void handleJoin(final UUID uuid, final String playerName, final Player player) {
        final ClockSettings current = settings;
        final boolean playedBefore = detectPlayedBefore(player, playerName);
        // 进入事件在玩家已加入在线列表后触发；这是卡片生成口径的一次本地快照。
        final int localOnline = getServer().getOnlinePlayers().size();
        final Set<UUID> localIds = onlinePlayerIds();
        if (!current.groupEnabled) {
            try {
                CheckInResult result = store.checkIn(uuid, playerName, current.today());
                deliver(player, current, result, playedBefore, OnlineCountRules.single(localOnline));
            } catch (Throwable t) {
                logJoinFailure(playerName, t);
                sendUnavailable(player, current);
            }
            return;
        }
        final ExecutorService executor = joinExecutor;
        if (executor == null) {
            return;
        }
        final StatsQueryService queries = statsQueryService;
        final CompletableFuture<Void> gate = queries == null ? null : queries.beginCheckIn(uuid);
        try {
            executor.execute(new Runnable() {
                @Override
                public void run() {
                    CheckInResult result = null;
                    boolean failed = false;
                    try {
                        try {
                            result = store.checkIn(uuid, playerName, current.today());
                        } catch (Throwable t) {
                            failed = true;
                            logJoinFailure(playerName, t);
                        } finally {
                            // 成功、失败、异常、执行器取消的所有出口都打开该玩家的统计查询闸门。
                            if (queries != null && gate != null) {
                                queries.finishCheckIn(uuid, gate);
                            }
                        }
                        final CheckInResult finalResult = result;
                        final boolean finalFailed = failed;
                        // 群组汇总查询可能访问共享库；在本进服线程完成，不占用主线程，也不阻塞检查网关。
                        final OnlineCountSnapshot online = finalFailed ? OnlineCountSnapshot.unavailable() : sampleOnline(localOnline, localIds, current);
                        if (!isEnabled()) {
                            return;
                        }
                        getServer().getScheduler().scheduleSyncDelayedTask(HorizonClockInPlugin.this, new Runnable() {
                            @Override
                            public void run() {
                                if (!player.isOnline()) {
                                    return;
                                }
                                if (finalFailed) {
                                    sendUnavailable(player, current);
                                } else {
                                    deliver(player, current, finalResult, playedBefore, online);
                                }
                            }
                        });
                    } catch (Throwable deliverySchedulingFailure) {
                        getLogger().log(Level.WARNING, "进服打卡已完成，但卡片投递调度失败", deliverySchedulingFailure);
                    }
                }
            });
        } catch (RejectedExecutionException ex) {
            if (queries != null && gate != null) {
                queries.finishCheckIn(uuid, gate);
            }
            getLogger().warning("插件正在停用，已忽略玩家 " + playerName + " 的进服打卡");
        }
    }

    /**
     * 生成单张卡片的在线人数快照。单服只取本服；群组模式查询同组其他后端的有效租约并加本服值。
     * 任何汇总失败都返回不可用（卡片显示 —），绝不把本服值当作全群组人数。
     */
    private OnlineCountSnapshot sampleOnline(int localOnline, Set<UUID> localIds, ClockSettings current) {
        if (!current.groupEnabled) {
            return OnlineCountRules.single(localOnline);
        }
        GroupService group = groupService;
        if (group == null) {
            return OnlineCountSnapshot.unavailable();
        }
        try {
            // 远端按成员 UUID 去重并剔除本服在线者：玩家刚由另一后端转来、旧租约行尚未清除时不会多算一人。
            long remote = group.remoteUniquePlayerCount(OnlinePresenceService.LEASE_TTL_MS, localIds);
            return OnlineCountRules.group(localOnline, remote);
        } catch (Throwable t) {
            getLogger().warning("读取群组在线人数汇总失败，本张打卡卡片的在线人数显示为不可用: " + t.getMessage());
            return OnlineCountSnapshot.unavailable();
        }
    }

    /**
     * 在主线程、玩家刚触发 PlayerJoinEvent 时读取历史进服标记。
     * 读取失败时保守地视为老玩家，避免向现有玩家误播；新玩家实测若恒为 true 属于前置风险。
     */
    private boolean detectPlayedBefore(Player player, String playerName) {
        try {
            return player.hasPlayedBefore();
        } catch (Throwable t) {
            getLogger().log(Level.WARNING, "读取玩家 " + playerName + " 的 hasPlayedBefore 失败，按老玩家处理不发欢迎", t);
            return true;
        }
    }

    private void deliver(final Player player, final ClockSettings current, CheckInResult result, boolean playedBefore, OnlineCountSnapshot online) {
        ZonedDateTime now = ZonedDateTime.now(current.zone);
        String time = now.format(current.timeFormatter);
        String date = now.format(current.dateFormatter);
        List<String> template = result.firstToday ? current.firstJoinCard : current.alreadyCheckedCard;
        String onlineText = online == null ? OnlineCountSnapshot.unavailable().getDisplayText() : online.getDisplayText();
        for (String line : Text.renderCard(template, player.getName(), result, time, date, onlineText)) {
            player.sendMessage(line);
        }
        if (!WelcomeAnnouncer.shouldAnnounce(current, result, playedBefore)) {
            return;
        }
        final WelcomeAnnouncer announcer = welcomeAnnouncer;
        if (announcer == null) {
            getLogger().warning("[欢迎] 欢迎模块未初始化，仅完成打卡：" + playerNameForLog(player.getName()));
            return;
        }
        try {
            // 先发原打卡卡片，再在下一 tick 的主线程广播欢迎并转发；不在进服事件分发栈里直接写代理。
            getServer().getScheduler().runTask(this, new Runnable() {
                @Override
                public void run() {
                    if (!player.isOnline()) {
                        return;
                    }
                    announcer.announce(player, current);
                }
            });
        } catch (Throwable t) {
            getLogger().log(Level.WARNING, "[欢迎] 无法为 " + playerNameForLog(player.getName()) + " 调度欢迎公告（打卡已完成）", t);
        }
    }

    private static String playerNameForLog(String raw) {
        return raw == null ? "" : raw.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ');
    }

    private void sendUnavailable(Player player, ClockSettings current) {
        String message = current.unavailableMessage;
        if (message != null && !message.isEmpty()) {
            player.sendMessage(Text.colorize(message));
        }
    }

    private void logJoinFailure(String playerName, Throwable t) {
        if (t instanceof java.sql.SQLException) {
            getLogger().warning("玩家 " + playerName + " 打卡失败（群组数据库不可用，本次未计入）: " + t.getMessage());
        } else {
            getLogger().log(Level.SEVERE, "玩家 " + playerName + " 打卡失败（本次未计入）", t);
        }
    }

    /**
     * 读取插件数据目录的 config.yml。
     *
     * <p>不使用 saveDefaultConfig()：服务端的插件类加载器可能在父加载器里优先找到
     * 其它插件的 config.yml。这里直接从本插件 jar 读取默认配置并写出。</p>
     */
    private void loadSettings() {
        File folder = getDataFolder();
        if (!folder.exists() && !folder.mkdirs()) {
            getLogger().severe("无法创建插件数据目录: " + folder);
        }
        File file = new File(folder, "config.yml");
        FileConfiguration defaults = null;
        try {
            defaults = readBundledConfig();
        } catch (Throwable t) {
            getLogger().warning("读取插件 jar 内默认配置失败: " + t);
        }
        boolean needDefault = !file.isFile();
        if (!needDefault) {
            try {
                FileConfiguration probe = YamlConfiguration.loadConfiguration(file);
                if (!probe.contains("time-zone") && !probe.contains("group")) {
                    needDefault = true;
                }
            } catch (Throwable t) {
                getLogger().warning("读取现有 config.yml 失败: " + t);
                needDefault = true;
            }
        }
        if (needDefault) {
            if (file.isFile()) {
                File backup = new File(folder, "config.yml.bak-" + System.currentTimeMillis());
                if (file.renameTo(backup)) {
                    getLogger().warning("检测到不属于本插件的 config.yml，已备份为 " + backup.getName());
                } else {
                    getLogger().warning("旧 config.yml 备份失败，将直接覆盖");
                }
            }
            copyBundledConfig(file);
        }
        FileConfiguration fileConfig = YamlConfiguration.loadConfiguration(file);
        this.settings = ClockSettings.from(fileConfig, defaults);
    }

    private FileConfiguration readBundledConfig() throws IOException {
        java.util.jar.JarFile jar = new java.util.jar.JarFile(getFile());
        try {
            java.util.zip.ZipEntry entry = jar.getEntry("config.yml");
            if (entry == null) {
                throw new IOException("插件 jar 内缺少 config.yml");
            }
            InputStream in = jar.getInputStream(entry);
            try {
                return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
            } finally {
                in.close();
            }
        } finally {
            jar.close();
        }
    }

    private void copyBundledConfig(File destination) {
        java.util.jar.JarFile jar = null;
        InputStream in = null;
        try {
            jar = new java.util.jar.JarFile(getFile());
            java.util.zip.ZipEntry entry = jar.getEntry("config.yml");
            if (entry == null) {
                getLogger().severe("插件 jar 内缺少 config.yml，无法写入默认配置");
                return;
            }
            in = jar.getInputStream(entry);
            Files.copy(in, destination.toPath(), StandardCopyOption.REPLACE_EXISTING);
            getLogger().info("已从插件 jar 写出默认 config.yml");
        } catch (Throwable t) {
            getLogger().severe("写出默认 config.yml 失败: " + t);
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
            if (jar != null) {
                try {
                    jar.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
