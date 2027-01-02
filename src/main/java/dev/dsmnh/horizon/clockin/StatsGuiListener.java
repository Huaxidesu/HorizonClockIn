package dev.dsmnh.horizon.clockin;

import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryCreativeEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

/** 以 InventoryHolder 识别本插件菜单，取消全部可能改变库存或光标的操作。 */
public final class StatsGuiListener implements Listener {
    @EventHandler(priority = EventPriority.LOWEST)
    public void onClick(InventoryClickEvent event) {
        Inventory top = event.getView().getTopInventory();
        InventoryHolder holder = top == null ? null : top.getHolder();
        if (!(holder instanceof BaseMenu)) {
            return;
        }
        if (event instanceof InventoryCreativeEvent) {
            event.setCancelled(true);
            event.setResult(Event.Result.DENY);
            try {
                ((InventoryCreativeEvent) event).setCursor(null);
            } catch (Throwable ignored) {
            }
            ((BaseMenu) holder).resyncLater();
            return;
        }
        ((BaseMenu) holder).handleClick(event);
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        Inventory top = event.getView().getTopInventory();
        InventoryHolder holder = top == null ? null : top.getHolder();
        if (holder instanceof BaseMenu) {
            ((BaseMenu) holder).handleDrag(event);
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        Inventory top = event.getView() == null ? null : event.getView().getTopInventory();
        InventoryHolder holder = top == null && event.getInventory() != null ? event.getInventory().getHolder() : (top == null ? null : top.getHolder());
        if (holder instanceof BaseMenu) {
            ((BaseMenu) holder).handleClose();
        }
    }
}
