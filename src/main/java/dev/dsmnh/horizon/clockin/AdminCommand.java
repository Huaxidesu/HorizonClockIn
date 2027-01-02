package dev.dsmnh.horizon.clockin;

import java.util.Locale;
import java.util.logging.Level;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;

/**
 * 统一入口 /horizonclockin：无参数玩家打开只读统计菜单，status / reload 仍需管理员权限。
 */
public final class AdminCommand implements CommandExecutor {
    private final HorizonClockInPlugin plugin;

    public AdminCommand(HorizonClockInPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            if (sender instanceof org.bukkit.entity.Player) {
                new ClockInCommand(plugin).onCommand(sender, command, label, args);
            } else if (sender.hasPermission("horizonclockin.admin")) {
                sendHelp(sender, label);
            } else {
                sender.sendMessage(Text.colorize("&c你没有权限使用管理命令。"));
            }
            return true;
        }
        if (!sender.hasPermission("horizonclockin.admin")) {
            sender.sendMessage(Text.colorize("&c你没有权限使用管理命令。"));
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if ("status".equals(sub)) {
            sendStatus(sender);
            return true;
        }
        if ("reload".equals(sub)) {
            reload(sender);
            return true;
        }
        sendHelp(sender, label);
        return true;
    }

    private void sendHelp(CommandSender sender, String label) {
        sender.sendMessage(Text.colorize("&6HorizonClockIn 管理命令"));
        sender.sendMessage(Text.colorize("&7/" + label + " status &f- 查看运行模式、数据库连接与今日打卡人数"));
        sender.sendMessage(Text.colorize("&7/" + label + " reload &f- 重新读取文案与显示配置"));
    }

    private void sendStatus(CommandSender sender) {
        ClockSettings s = plugin.getClockSettings();
        sender.sendMessage(Text.colorize("&6HorizonClockIn &7v" + plugin.getDescription().getVersion()));
        sender.sendMessage(Text.colorize("&7模式: &f" + (s.groupEnabled ? "群组服（MySQL）" : "单服（本地 data.yml）")));
        String today = s.today();
        sender.sendMessage(Text.colorize("&7时区: &f" + s.timezone + " &7| 今日: &f" + today));
        WelcomeRelay relay = plugin.getWelcomeRelay();
        int effectiveLines = Math.min(s.welcomeLines.size(), Text.MAX_WELCOME_LINES);
        String channelState;
        if (relay == null) {
            channelState = "&c未初始化（仅本服公告）";
        } else if (relay.isRegistered()) {
            channelState = "&a已注册（BungeeCord/horizonclockin）";
        } else {
            String reason = relay.getLastError();
            channelState = "&c未注册（仅本服公告）" + (reason == null || reason.isEmpty() ? "" : " &7原因: &f" + reason);
        }
        sender.sendMessage(Text.colorize("&7欢迎公告: " + (s.welcomeEnabled ? "&a开" : "&c关")
                + "&7（&f" + effectiveLines + "&7 行）&7 | 跨服彩字通道: " + channelState));
        sender.sendMessage(Text.colorize("&7跨服去重: &f" + (s.groupEnabled
                ? "群组模式（共享打卡库，全组只公告首次进服）"
                : "仅本服（无共享记录，换后端可能再次公告）")));
        if (s.groupEnabled) {
            GroupService group = plugin.getGroupService();
            ClockSettings active = group == null ? s : group.getSettings();
            boolean connected = group != null && group.isConnected();
            sender.sendMessage(Text.colorize("&7group-id: &f" + active.groupId + " &7| server-id: &f" + active.serverId));
            sender.sendMessage(Text.colorize("&7数据库: &f" + active.host + ":" + active.port + "/" + active.database
                    + " &7| 状态: " + (connected ? "&a已连接" : "&c未连接")));
            if (!connected) {
                sender.sendMessage(Text.colorize("&7数据结构版本: &f未知"));
                return;
            }
            sender.sendMessage(Text.colorize("&7数据结构版本: &f" + group.getSchemaVersion()));
            try {
                sender.sendMessage(Text.colorize("&7今日打卡人数: &e" + group.todayCount(today) + " &7人"));
            } catch (Exception ex) {
                sender.sendMessage(Text.colorize("&c读取今日打卡人数失败: " + ex.getMessage()));
            }
        } else {
            try {
                sender.sendMessage(Text.colorize("&7今日打卡人数: &e" + plugin.getStore().todayCount(today) + " &7人"));
            } catch (Exception ex) {
                sender.sendMessage(Text.colorize("&c读取今日打卡人数失败: " + ex.getMessage()));
            }
        }
    }

    private void reload(CommandSender sender) {
        ClockSettings before = plugin.getClockSettings();
        try {
            plugin.reloadClockSettings();
            sender.sendMessage(Text.colorize("&a配置已重新加载。"));
            ClockSettings after = plugin.getClockSettings();
            if (!before.sameGroupConfig(after)) {
                sender.sendMessage(Text.colorize("&e群组开关或数据库配置有变更，需要重启服务器后生效。"));
            }
        } catch (Exception ex) {
            plugin.getLogger().log(Level.WARNING, "重载配置失败", ex);
            sender.sendMessage(Text.colorize("&c配置重载失败: " + ex.getMessage()));
        }
    }
}
