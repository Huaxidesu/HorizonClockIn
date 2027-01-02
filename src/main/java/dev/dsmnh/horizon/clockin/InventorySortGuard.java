package dev.dsmnh.horizon.clockin;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.inventory.Inventory;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 可选的 BogoSorter 菜单整理保护。
 *
 * <p>BogoSorter 的整理动作直接修改容器槽位，不经过 Bukkit 点击事件，因此插件菜单必须把
 * 自己的底层库存从整理上下文中排除。这里只排除调用过 {@link #protect(Inventory)} 登记的菜单；
 * 其它箱子继续走此前已注册的规则（例如 HorizonClear 的肥猫大胃袋保护）。</p>
 *
 * <p>BogoSorter 的 ContainerChest 兼容规则是全局单例映射，后注册者会覆盖先注册者。本类
 * 会包裹当前已有规则而不是直接替换，并在服务端启动完成后再次检查，以兼容其它插件在
 * 本插件之后才注册规则的情况。</p>
 */
public final class InventorySortGuard {

    private final JavaPlugin plugin;
    private final Set<Object> protectedInventories = Collections
            .synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>()));
    private final Set<String> protectedTitles = Collections.synchronizedSet(new HashSet<String>());
    private final List<Integer> rewrapTasks = new ArrayList<Integer>();

    private Class<?> apiClass;
    private Object apiInstance;
    private Class<?> containerClass;
    private Map<Object, Object> compatMap;
    private Method addCompatMethod;
    private volatile boolean installed;

    public InventorySortGuard(JavaPlugin plugin) {
        this.plugin = plugin;
        try {
            apiClass = Class.forName("com.cleanroommc.bogosorter.BogoSortAPI");
            apiInstance = apiClass.getField("INSTANCE").get(null);
            containerClass = Class.forName("net.minecraft.inventory.ContainerChest");
            Field mapField = apiClass.getDeclaredField("COMPAT_MAP");
            mapField.setAccessible(true);
            compatMap = castMap(mapField.get(apiInstance));
            addCompatMethod = apiClass.getMethod("addCompat", Class.class, BiConsumer.class);
            installed = true;
            registerWrapper();
            plugin.getLogger().info("[菜单保护] 已启用 HorizonClockIn 菜单整理保护（仅排除本插件界面，其它容器沿用原有规则）");
        } catch (ClassNotFoundException e) {
            plugin.getLogger().info("[菜单保护] 未检测到 BogoSorter，跳过菜单整理保护");
        } catch (Throwable t) {
            installed = false;
            plugin.getLogger().warning("[菜单保护] 菜单整理保护初始化失败，仅此功能不可用: " + t);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<Object, Object> castMap(Object value) {
        return (Map<Object, Object>) value;
    }

    public boolean isInstalled() {
        return installed;
    }

    /**
     * 在创建箱子后、打开给玩家前登记该页。底层库存按对象身份比较，不依赖物品名称或内容。
     */
    public void protect(Inventory inventory) {
        if (!installed || inventory == null) {
            return;
        }
        try {
            Object inner = null;
            for (Method method : inventory.getClass().getMethods()) {
                if (method.getParameterTypes().length != 0) {
                    continue;
                }
                Class<?> returnType = method.getReturnType();
                if (returnType.getName().endsWith(".IInventory")
                        && ("getInventory".equals(method.getName()) || returnType.getName().endsWith(".IInventory"))) {
                    method.setAccessible(true);
                    inner = method.invoke(inventory);
                    if (inner != null) {
                        break;
                    }
                }
            }
            if (inner != null) {
                protectedInventories.add(inner);
            }
            String title = inventory.getTitle();
            if (title != null) {
                protectedTitles.add(ChatColor.stripColor(title).trim().toLowerCase(Locale.ROOT));
            }
            if (inner == null) {
                plugin.getLogger().warning("[菜单保护] 未能取得菜单底层库存，将只尝试标题识别");
            }
        } catch (Throwable t) {
            plugin.getLogger().warning("[菜单保护] 登记受保护菜单失败: " + t);
        }
    }

    public void scheduleRewrap() {
        if (!installed) {
            return;
        }
        try {
            rewrapTasks.add(Bukkit.getScheduler().runTaskLater(plugin, new Runnable() {
                @Override
                public void run() {
                    rewrap();
                }
            }, 100L).getTaskId());
            rewrapTasks.add(Bukkit.getScheduler().runTaskLater(plugin, new Runnable() {
                @Override
                public void run() {
                    rewrap();
                }
            }, 1200L).getTaskId());
        } catch (Throwable t) {
            plugin.getLogger().warning("[菜单保护] 安排整理规则复查任务失败: " + t);
        }
    }

    /** 若其它插件在启动后期重新注册了 ContainerChest 规则，则把它的规则包进本插件的规则里。 */
    private void rewrap() {
        if (!installed) {
            return;
        }
        try {
            registerWrapper();
        } catch (Throwable t) {
            plugin.getLogger().warning("[菜单保护] 重新包裹整理规则失败: " + t);
        }
    }

    private boolean registerWrapper() throws Exception {
        Object existing = compatMap.get(containerClass);
        if (existing instanceof GuardRule) {
            plugin.getLogger().info("[菜单保护] 当前 ContainerChest 规则已是本插件的保护规则");
            return false;
        }
        BiConsumer<Object, Object> previous = null;
        if (existing instanceof BiConsumer) {
            @SuppressWarnings("unchecked")
            BiConsumer<Object, Object> cast = (BiConsumer<Object, Object>) existing;
            previous = cast;
        }
        GuardRule rule = new GuardRule(this, previous);
        addCompatMethod.invoke(apiInstance, containerClass, rule);
        plugin.getLogger().info("[菜单保护] 已注册菜单整理保护规则"
                + (previous == null ? "" : "（包裹已有规则 " + previous.getClass().getName() + "）"));
        return true;
    }

    public void shutdown() {
        for (Integer id : rewrapTasks) {
            try {
                Bukkit.getScheduler().cancelTask(id.intValue());
            } catch (Throwable ignored) {
            }
        }
        rewrapTasks.clear();
    }

    private Object lowerInventory(Object container) {
        if (container == null) {
            return null;
        }
        try {
            Method method = container.getClass().getMethod("getLowerChestInventory");
            method.setAccessible(true);
            Object value = method.invoke(container);
            if (value != null) {
                return value;
            }
        } catch (Throwable ignored) {
        }
        for (Class<?> type = container.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                if (field.getType().getName().endsWith(".IInventory")) {
                    try {
                        field.setAccessible(true);
                        Object value = field.get(container);
                        if (value != null) {
                            return value;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return null;
    }

    private boolean isProtected(Object container) {
        Object lower = lowerInventory(container);
        if (lower == null) {
            return false;
        }
        if (protectedInventories.contains(lower)) {
            return true;
        }
        try {
            Method method = lower.getClass().getMethod("getInventoryName");
            method.setAccessible(true);
            Object value = method.invoke(lower);
            if (value != null && protectedTitles.contains(
                    ChatColor.stripColor(String.valueOf(value)).trim().toLowerCase(Locale.ROOT))) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static final class GuardRule implements BiConsumer<Object, Object> {
        private final InventorySortGuard guard;
        private final BiConsumer<Object, Object> previous;

        private GuardRule(InventorySortGuard guard, BiConsumer<Object, Object> previous) {
            this.guard = guard;
            this.previous = previous;
        }

        @Override
        public void accept(Object container, Object builder) {
            if (guard.isProtected(container)) {
                // 不添加受保护菜单的槽位组，BogoSorter 就无法整理或移动该页内容。
                return;
            }
            if (previous != null) {
                // 其它插件（例如 HorizonClear 的大胃袋）的排除规则与默认普通箱子规则继续生效。
                previous.accept(container, builder);
                return;
            }
            try {
                builder.getClass().getMethod("addGenericSlotGroup").invoke(builder);
            } catch (Throwable t) {
                guard.plugin.getLogger().warning("[菜单保护] 普通箱子分组失败，保持模组默认行为: " + t);
            }
        }
    }
}
