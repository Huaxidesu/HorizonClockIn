package dev.dsmnh.horizon.clockin;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/**
 * 只在玩家进服时触发打卡。
 */
public final class JoinListener implements Listener {
    private final HorizonClockInPlugin plugin;

    public JoinListener(HorizonClockInPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        plugin.handleJoin(player.getUniqueId(), player.getName(), player);
    }
}
