package dev.dsmnh.horizon.clockin;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

/** 仅使用 1.7.10 原版物品与显示名的菜单图标工厂。 */
final class GuiIcons {
    private GuiIcons() {
    }

    static ItemStack border() {
        return make(Material.STAINED_GLASS_PANE, (short) 15, " ", Collections.<String>emptyList());
    }

    static ItemStack glass(Material material, short data, String name, List<String> lore) {
        return make(material, data, name, lore);
    }

    static ItemStack make(Material material, short data, String name, List<String> lore) {
        ItemStack item = new ItemStack(material, 1, data);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(name == null ? " " : name);
            if (lore != null && !lore.isEmpty()) {
                meta.setLore(new ArrayList<String>(lore));
            }
            item.setItemMeta(meta);
        }
        return item;
    }

    /**
     * 以玩家名请求头颅纹理。名字已经过显示清洗；皮肤服务失败或玩家离线时保留默认头颅，
     * 名称、名次与 lore 不依赖纹理请求结果。
     */
    static ItemStack skull(String owner, String name, List<String> lore) {
        ItemStack item = new ItemStack(Material.SKULL_ITEM, 1, (short) 3);
        try {
            SkullMeta meta = (SkullMeta) item.getItemMeta();
            if (meta != null) {
                meta.setDisplayName(name == null ? " " : name);
                if (lore != null && !lore.isEmpty()) {
                    meta.setLore(new ArrayList<String>(lore));
                }
                String safeOwner = StatsText.sanitizeData(owner, 32);
                if (!safeOwner.isEmpty()) {
                    try {
                        meta.setOwner(safeOwner);
                    } catch (Throwable ignoredTextureLookup) {
                        // 纹理解析失败不能导致排行页打不开。
                    }
                }
                item.setItemMeta(meta);
            }
        } catch (Throwable ignoredSkull) {
            // 极端情况下回退为其他物品仍保留排名内容由调用方决定；此处默认头颅本身有效。
        }
        return item;
    }
}
