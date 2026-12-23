# HorizonClockIn

专为 **GTNH（GregTech: New Horizons）1.7.10 服务端** 设计的进服自动打卡插件。玩家功能只有一件事：进服时在聊天栏收到一张只有自己看得到的打卡卡片；可选开启群组服模式，让多个后端通过 MySQL 共享今日人数、名次、连续与累计打卡天数。

## 适用环境

- GTNH 1.7.10 服务端（Bukkit 插件加载环境）。
- 单服直接安装即可；群组服可经 BungeeCord 等代理连接多个 GTNH 后端，并在配置中开启 `group.enabled`。

## 功能

- 每个玩家每个自然日只计一次，按 UUID 统计。
- 当天第一次进服：记录名次并显示「上班打卡成功」卡片。
- 同一天再次上线或换到群组内另一个子服：不重复计数、名次与连续/累计天数不变，只刷新今日人数并显示「今日已打卡」卡片。
- 卡片只发给进服玩家本人，不广播、不发奖励、没有 GUI。
- 连续打卡：昨天打过则加 1；断签重置为 1；累计打卡只增不减。
- 日界线按配置时区（默认 `Asia/Shanghai`）每天 00:00 换日。只在进服时触发，在线跨过零点不会自动打卡。
- 单服模式数据保存在 `plugins/HorizonClockIn/data.yml`。
- 群组模式以 MySQL 为唯一数据源，按 `group-id` 汇总统计；数据库不可用时发送「打卡服务暂不可用，本次未计入」提示，不退回本地计数、不显示虚假成功。

## 安装

1. 将构建产物或 Release 中的 `HorizonClockIn-1.0.0.jar` 放入 GTNH 服务端的 `plugins/` 目录。
2. 重启服务端，首次启动会生成 `plugins/HorizonClockIn/config.yml`。
3. 默认单服模式无需额外配置；需要群组共享统计时，按下方「群组服模式」填写 `group` 与 MySQL 配置。

## 命令与权限

| 命令 | 作用 |
|---|---|
| `/horizonclockin status` | 查看运行模式、时区、群组节点、数据库连接与今日打卡人数 |
| `/horizonclockin reload` | 重载文案与显示配置；统计与群组连接不重载，群组/数据库参数变更需重启 |

- 主命令为全小写 `horizonclockin`，没有 `/hc` 或其他别名。
- 管理权限 `horizonclockin.admin`，默认仅 OP。
- 普通玩家不需要权限，进服自动触发。

## 配置

首次启动会从插件 jar 写出 `plugins/HorizonClockIn/config.yml`。默认单服模式 `group.enabled: false`，不加载数据库驱动。

卡片文案在 `card.first-join` 与 `card.already-checked` 两个列表中，支持 `&` 颜色代码和以下占位符：

| 占位符 | 含义 |
|---|---|
| `{PLAYER}` | 玩家名 |
| `{ORDINAL}` | 今天第几位打卡 |
| `{TODAY_COUNT}` | 今日已打卡人数 |
| `{STREAK}` | 连续打卡天数 |
| `{TOTAL}` | 累计打卡天数 |
| `{TIME}` / `{DATE}` | 当前时间 / 日期，格式由 `time-format`、`date-format` 决定 |

默认卡片包含标题、彩色渐变行、两条分隔线、员工打卡句式与底部彩字标语；卡片内不出现插件名。

`history-days`（默认 60）只控制每日名次明细的保留时间，过期自动清理，不影响玩家的累计与连续天数。

## 群组服模式

```yaml
group:
  enabled: true
  group-id: "main"
  server-id: "backend-1"
  mysql:
    host: "localhost"
    port: 3306
    database: "horizon_clockin"
    username: "horizon_clockin"
    password: ""
    table-prefix: "hci_"
    pool-size: 4
```

- 同一组的多个后端使用相同的 `group-id`、数据库与表前缀；每个后端必须使用不同的 `server-id`，用于记录打卡来源。
- 账号有建库权限时首次连接会自动 `CREATE DATABASE IF NOT EXISTS` 与建表；也可由管理员预先建库并授予该库必要权限。
- 数据库结构版本 1，共四张表：`<前缀>schema`（结构版本）、`<前缀>players`（每人累计、连续、上次打卡日与名次）、`<前缀>daily`（每组每天人数）、`<前缀>checkins`（每组每天明细、名次与来源服务器）。表内以 `group_id` 区分不同群组。
- 并发控制：每个打卡事务先对玩家行做 upsert 并锁定，再锁定当日计数行分配名次；同一玩家并发重复进服由玩家行锁串行化，名次唯一键再提供一层保护。遇到 MySQL 死锁或锁等待超时会自动重试，最多 3 次。
- 群组模式的数据库连接、重连与打卡事务都在异步线程执行，不阻塞服务器主线程；卡片回到主线程发送。
- 数据库断开时自动重连（每 5 秒检测一次），期间进服玩家只收到暂不可用提示，本次不计入；恢复后继续使用原数据。
- 本地模式切到群组模式不会自动导入旧 `data.yml`，群组库从空开始。需要保留旧记录时另行处理。

## 构建与测试

```bash
cd HorizonClockIn
mvn -B -DskipTests package
# 产物：target/HorizonClockIn-1.0.0.jar（已内置 MySQL Connector/J 8.0.33）
```

- 插件按 GTNH 1.7.10 服务端使用的 Bukkit 接口编译，编译期依赖 `libs/bukkit-api-1.7.10.jar`，不打进产物。
- 单元测试：`mvn -B test`，覆盖连续/累计规则、本地持久化与清理、默认卡片与占位符渲染。
- MySQL 集成测试默认跳过；通过环境变量提供测试数据库连接参数并启用后，可运行 `mvn -B test -Dtest=GroupServiceTest`。测试使用独立临时库并在结束后删除，账号需要建库权限。
- 数据库密码只放在本地配置或环境变量中，不写入仓库。

## 目录

- `src/main/java/dev/dsmnh/horizon/clockin/`：插件源码
- `src/main/resources/plugin.yml`、`config.yml`：插件描述与默认配置
- `src/test/java/`：单元测试与 MySQL 集成测试
