package dev.dsmnh.horizon.clockin;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import org.bukkit.entity.Player;
import org.bukkit.plugin.messaging.PluginMessageListener;

/**
 * 经 BungeeCord 内置 Forward/ALL 子通道 horizonclockin 同步彩字欢迎。
 *
 * <p>本类同时是 Bukkit 的入站 PluginMessageListener：代理转发的载荷到达后端时，
 * 先拆出 {@code writeUTF(子通道)+writeShort(len)+帧}，仅接收本插件的子通道。
 * 收到的帧回主线程后逐行 sendMessage，颜色码原样交给客户端，不灰化、不加来源前缀。
 * HorizonChat 的 gtnchat 帧和 BungeeCord 自有子通道均被忽略。</p>
 */
public final class WelcomeRelay implements PluginMessageListener {
    public static final String PROXY_CHANNEL = "BungeeCord";
    /** 帧从生成到被目标后端接收的最大允许时延；超过视为代理积压的过期公告。 */
    public static final long MAX_FRAME_AGE_MS = 10000L;
    /** 允许的发送端时钟超前上限，防止把明显来自未来的异常时间戳当成新鲜帧。 */
    public static final long MAX_FUTURE_SKEW_MS = 60000L;
    private static final int SENT_ID_CAPACITY = 128;

    /** 一次跨服投递的结果，用于日志和状态输出。 */
    public enum SendStatus {
        SENT("已交给代理"),
        NOT_REGISTERED("通道未注册，仅本服"),
        WRONG_THREAD("不在主线程，已跳过跨服"),
        NO_CARRIER("没有在线玩家作为载体，仅本服"),
        EMPTY("文案为空，未发送"),
        TOO_LARGE("超过帧上限，仅本服"),
        INVALID("帧内容非法，仅本服"),
        FAILED("发送异常，仅本服");

        private final String label;

        SendStatus(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    private final HorizonClockInPlugin plugin;
    private final AtomicLong nextMessageId = new AtomicLong(System.nanoTime());
    private final Map<Long, Boolean> sentIds = Collections.synchronizedMap(new LinkedHashMap<Long, Boolean>(32, 0.75f, false) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, Boolean> eldest) {
            return size() > SENT_ID_CAPACITY;
        }
    });
    private final AtomicInteger warningCount = new AtomicInteger();
    private final AtomicInteger droppedFrames = new AtomicInteger();
    private final AtomicInteger staleFrames = new AtomicInteger();
    private volatile boolean outgoingRegistered;
    private volatile boolean incomingRegistered;
    private volatile boolean accepting;
    private volatile String lastError = "";

    public WelcomeRelay(HorizonClockInPlugin plugin) {
        this.plugin = plugin;
    }

    /** 在 onEnable 调用：注册出站与入站 BungeeCord 插件消息通道，失败只告警不抛出。 */
    public void register() {
        accepting = true;
        try {
            plugin.getServer().getMessenger().registerOutgoingPluginChannel(plugin, PROXY_CHANNEL);
            outgoingRegistered = true;
        } catch (Throwable t) {
            outgoingRegistered = false;
            recordError("注册 BungeeCord 出站通道失败", t);
        }
        try {
            plugin.getServer().getMessenger().registerIncomingPluginChannel(plugin, PROXY_CHANNEL, this);
            incomingRegistered = true;
        } catch (Throwable t) {
            incomingRegistered = false;
            recordError("注册 BungeeCord 入站监听失败", t);
        }
        if (outgoingRegistered && incomingRegistered) {
            plugin.getLogger().info("跨服彩字通道已注册：BungeeCord/horizonclockin");
        } else {
            plugin.getLogger().warning("跨服彩字通道注册不完整（出站=" + outgoingRegistered + "，入站=" + incomingRegistered + "），仅本服公告仍可用");
        }
    }

    /** 在 onDisable 调用：注销通道并停止接收，可重复调用。 */
    public void unregister() {
        accepting = false;
        if (incomingRegistered) {
            try {
                plugin.getServer().getMessenger().unregisterIncomingPluginChannel(plugin, PROXY_CHANNEL, this);
            } catch (Throwable t) {
                plugin.getLogger().log(Level.WARNING, "注销 BungeeCord 入站通道失败", t);
            }
            incomingRegistered = false;
        }
        if (outgoingRegistered) {
            try {
                plugin.getServer().getMessenger().unregisterOutgoingPluginChannel(plugin, PROXY_CHANNEL);
            } catch (Throwable t) {
                plugin.getLogger().log(Level.WARNING, "注销 BungeeCord 出站通道失败", t);
            }
            outgoingRegistered = false;
        }
    }

    public boolean isRegistered() {
        return accepting && outgoingRegistered && incomingRegistered;
    }

    public boolean isOutgoingRegistered() {
        return outgoingRegistered;
    }

    public boolean isIncomingRegistered() {
        return incomingRegistered;
    }

    public String getLastError() {
        return lastError;
    }

    public int getDroppedFrames() {
        return droppedFrames.get();
    }

    public int getStaleFrames() {
        return staleFrames.get();
    }

    /**
     * 判断收到的帧是否足够新鲜。BungeeCord 在目标后端无人在线时可能积压 Forward，
     * 等后一个玩家登录才送达；此类帧针对的是过去时刻的在线玩家，必须丢弃，
     * 否则迟到者会被展示一条不属于当前时刻的欢迎，甚至新玩家换到空后端时自己再收一次。
     */
    static boolean isFreshFrame(WelcomeCodec.Frame frame, long nowMillis) {
        if (frame == null || frame.sentAtMillis <= 0) {
            return false;
        }
        long age = nowMillis - frame.sentAtMillis;
        return age <= MAX_FRAME_AGE_MS && age >= -MAX_FUTURE_SKEW_MS;
    }

    /**
     * 主线程调用：把已渲染的两行彩色公告封帧并经任一在线玩家的 BungeeCord 连接交给代理。
     * 优先使用新人自己的连接，其次使用当前任一在线玩家。无回执，返回 SENT 仅表示交给代理。
     */
    public SendStatus send(List<String> coloredLines, Player preferredCarrier) {
        if (!accepting || !outgoingRegistered) {
            return SendStatus.NOT_REGISTERED;
        }
        if (coloredLines == null || coloredLines.isEmpty()) {
            return SendStatus.EMPTY;
        }
        try {
            if (!plugin.getServer().isPrimaryThread()) {
                return SendStatus.WRONG_THREAD;
            }
            Player carrier = pickCarrier(preferredCarrier);
            if (carrier == null) {
                return SendStatus.NO_CARRIER;
            }
            ClockSettings current = plugin.getClockSettings();
            String origin = safeOrigin(current == null ? null : current.serverId);
            long id = nextMessageId.incrementAndGet();
            final byte[] frame;
            try {
                frame = WelcomeCodec.encodeFrame(new WelcomeCodec.Frame(id, System.currentTimeMillis(), origin, coloredLines));
            } catch (IllegalArgumentException ex) {
                lastError = safeMessage(ex.getMessage());
                SendStatus status = ex.getMessage() != null && ex.getMessage().contains("字节") && ex.getMessage().contains("超过")
                        ? SendStatus.TOO_LARGE : SendStatus.INVALID;
                warnThrottled("[欢迎] 无法编码跨服彩字帧（" + status.label() + "）: " + lastError, null);
                return status;
            }
            final byte[] wrapped;
            try {
                wrapped = WelcomeCodec.wrapForward(frame);
            } catch (IllegalArgumentException ex) {
                lastError = safeMessage(ex.getMessage());
                warnThrottled("[欢迎] 无法包装跨服彩字帧: " + lastError, null);
                return SendStatus.TOO_LARGE;
            }
            sentIds.put(Long.valueOf(id), Boolean.TRUE);
            try {
                carrier.sendPluginMessage(plugin, PROXY_CHANNEL, wrapped);
                return SendStatus.SENT;
            } catch (Throwable t) {
                sentIds.remove(Long.valueOf(id));
                recordError("发送 BungeeCord 彩字欢迎失败", t);
                return SendStatus.FAILED;
            }
        } catch (Throwable t) {
            recordError("发送彩字欢迎时发生异常", t);
            return SendStatus.FAILED;
        }
    }

    private Player pickCarrier(Player preferred) {
        if (preferred != null && preferred.isOnline()) {
            return preferred;
        }
        for (Player online : plugin.getServer().getOnlinePlayers()) {
            if (online != null && online.isOnline()) {
                return online;
            }
        }
        return null;
    }

    /**
     * 代理转发到后端时的回调，运行在网络线程：只做解包/回环过滤，再调度回主线程显示。
     */
    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!accepting || !PROXY_CHANNEL.equals(channel) || message == null) {
            return;
        }
        final WelcomeCodec.Frame frame;
        try {
            frame = WelcomeCodec.decodeProxy(message);
        } catch (Throwable t) {
            droppedFrames.incrementAndGet();
            return;
        }
        if (frame == null) {
            // 其它插件/代理自有的 BungeeCord 子通道消息或坏帧，静默忽略。
            droppedFrames.incrementAndGet();
            return;
        }
        if (sentIds.containsKey(Long.valueOf(frame.id))) {
            // Forward/ALL 也可能把本机发出的帧送回发送端：按消息 id 丢弃。
            return;
        }
        long nowMillis = System.currentTimeMillis();
        if (!isFreshFrame(frame, nowMillis)) {
            // 代理积压后迟到：当时本后端没有应显示的在线玩家，或消息已过期。
            staleFrames.incrementAndGet();
            plugin.getLogger().info("[欢迎] 忽略过期的跨服彩字公告（发出后 " + (nowMillis - frame.sentAtMillis) + " ms 才到达）");
            return;
        }
        try {
            plugin.getServer().getScheduler().runTask(plugin, new Runnable() {
                @Override
                public void run() {
                    if (!accepting) {
                        return;
                    }
                    deliver(frame);
                }
            });
        } catch (Throwable t) {
            recordError("调度收到的彩字欢迎显示失败", t);
        }
    }

    private void deliver(WelcomeCodec.Frame frame) {
        try {
            for (Player online : plugin.getServer().getOnlinePlayers()) {
                if (online == null) {
                    continue;
                }
                for (String line : frame.lines) {
                    try {
                        // 行内已是 § 颜色码：原样发送，不再 colorize、不 stripColors。
                        online.sendMessage(line);
                    } catch (Throwable t) {
                        warnThrottled("[欢迎] 向玩家发送跨服欢迎行失败", t);
                    }
                }
            }
            plugin.getLogger().info("[欢迎] 收到来自 " + logSafe(frame.originId) + " 的欢迎公告 " + frame.lines.size() + " 行");
        } catch (Throwable t) {
            recordError("显示跨服彩字欢迎失败", t);
        }
    }

    private void recordError(String what, Throwable t) {
        lastError = safeMessage(t == null ? "" : String.valueOf(t.getMessage()));
        String detail = what + (lastError.isEmpty() ? "" : ": " + lastError);
        int count = warningCount.incrementAndGet();
        if (count <= 3 || count % 20 == 0) {
            plugin.getLogger().log(Level.WARNING, detail + "（第 " + count + " 次）", t);
        }
    }

    private void warnThrottled(String message, Throwable t) {
        int count = warningCount.incrementAndGet();
        if (count <= 3 || count % 20 == 0) {
            if (t == null) {
                plugin.getLogger().warning(message + "（第 " + count + " 次）");
            } else {
                plugin.getLogger().log(Level.WARNING, message + "（第 " + count + " 次）", t);
            }
        }
    }

    /** server-id 仅作为日志来源标识；清理控制字符并限制长度，绝不作为认证依据。 */
    static String safeOrigin(String raw) {
        if (raw == null) {
            return "unknown";
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < raw.length() && out.length() < WelcomeCodec.MAX_ORIGIN_CHARS; i++) {
            char c = raw.charAt(i);
            if (c >= 0x20 && c != 0x7F) {
                out.append(c);
            } else if (out.length() > 0 && out.charAt(out.length() - 1) != ' ') {
                out.append(' ');
            }
        }
        String value = out.toString().trim();
        return value.isEmpty() ? "unknown" : value;
    }

    private static String logSafe(String raw) {
        if (raw == null) {
            return "unknown";
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c >= 0x20 && c != 0x7F) {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static String safeMessage(String raw) {
        if (raw == null) {
            return "";
        }
        String oneLine = raw.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ');
        return oneLine.length() > 200 ? oneLine.substring(0, 200) + "…" : oneLine;
    }
}
