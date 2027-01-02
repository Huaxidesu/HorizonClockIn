package dev.dsmnh.horizon.clockin;

import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/** 玩家入口 /clockin；旧管理命令不在此处处理。 */
public final class ClockInCommand implements CommandExecutor {
    private final HorizonClockInPlugin plugin;

    public ClockInCommand(HorizonClockInPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage(StatsText.color("&c打卡统计菜单只能由玩家打开。"));
            return true;
        }
        Player player = (Player) sender;
        if (!player.hasPermission("horizonclockin.use")) {
            player.sendMessage(StatsText.color("&c你没有权限使用打卡统计菜单。"));
            return true;
        }
        plugin.openStatsMenu(player);
        return true;
    }
}
