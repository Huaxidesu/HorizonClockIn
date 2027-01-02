package dev.dsmnh.horizon.clockin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import java.io.File;
import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.Test;

/** 玩家入口以 /horizonclockin 为主命令，并保留旧玩家别名。 */
public class CommandMetadataTest {
    @Test
    public void unifiedPlayerEntryAndLegacyAliasesMatchApprovedCommands() {
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new File("src/main/resources/plugin.yml"));
        assertTrue(yaml.contains("commands.horizonclockin"));
        assertNull("主命令不再整体要求管理员权限，普通玩家默认可用", yaml.getString("commands.horizonclockin.permission"));
        List<String> aliases = yaml.getStringList("commands.horizonclockin.aliases");
        assertTrue("新别名 /hci", aliases.contains("hci"));
        assertTrue("新别名 /签到", aliases.contains("签到"));
        assertTrue("新别名 /打卡", aliases.contains("打卡"));
        assertTrue("兼容原 /clockin", aliases.contains("clockin"));
        assertTrue("兼容原 /daka", aliases.contains("daka"));
        assertTrue("兼容原 /dk", aliases.contains("dk"));
        assertNull("旧玩家入口合并到主命令，避免别名冲突", yaml.getConfigurationSection("commands.clockin"));
        assertEquals("玩家菜单权限默认开放", true, yaml.getBoolean("permissions.horizonclockin.use.default"));
        assertEquals("管理权限仍默认仅管理员", "op", yaml.getString("permissions.horizonclockin.admin.default"));
        assertNotNull(yaml.getString("commands.horizonclockin.usage"));
    }
}
