package dev.dsmnh.horizon.clockin;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

/** 本插件自己的只读 54 格菜单基类；不引用 HorizonGacha 的类或状态。 */
abstract class BaseMenu implements InventoryHolder {
    static final int SIZE = 54;
    protected final HorizonClockInPlugin plugin;
    protected final Player viewer;
    protected final Inventory inventory;

    BaseMenu(HorizonClockInPlugin plugin, Player viewer, String title) {
        this.plugin = plugin;
        this.viewer = viewer;
        this.inventory = Bukkit.createInventory(this, SIZE, StatsText.color(title));
        InventorySortGuard guard = plugin.getSortGuard();
        if (guard != null) {
            guard.protect(inventory);
        }
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }

    void open() {
        viewer.openInventory(inventory);
    }

    /** 所有点击（包括背包区、Shift、数字键、双击、未知动作）一律取消。只有登记槽位触发导航。 */
    void handleClick(InventoryClickEvent event) {
        event.setCancelled(true);
        event.setResult(Event.Result.DENY);
        int raw = event.getRawSlot();
        if (raw >= 0 && raw < SIZE) {
            onClick(raw);
        }
        resyncLater();
    }

    abstract void onClick(int slot);

    void handleDrag(InventoryDragEvent event) {
        event.setCancelled(true);
        event.setResult(Event.Result.DENY);
        resyncLater();
    }

    void handleClose() {
    }

    void resyncLater() {
        try {
            Bukkit.getScheduler().runTask(plugin, new Runnable() {
                @Override
                public void run() {
                    if (viewer.isOnline()) {
                        viewer.updateInventory();
                    }
                }
            });
        } catch (Throwable disabledOrSchedulerClosed) {
        }
    }

    protected void clearAndBorder() {
        inventory.clear();
        for (int slot = 0; slot < SIZE; slot++) {
            inventory.setItem(slot, GuiIcons.border());
        }
    }

    protected void put(int slot, ItemStack item) {
        if (slot >= 0 && slot < SIZE) {
            inventory.setItem(slot, item);
        }
    }
}
