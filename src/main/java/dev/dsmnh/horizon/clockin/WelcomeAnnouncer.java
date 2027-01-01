package dev.dsmnh.horizon.clockin;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.entity.Player;

/**
 * 新玩家欢迎公告：判定资格、渲染两行定稿文案、本服逐行彩字发送，并交给自有跨服通道。
 * 整个公告环节的异常均在本类隔离，绝不影响已经完成的打卡。
 */
public final class WelcomeAnnouncer {
    private final HorizonClockInPlugin plugin;
    private final AtomicInteger failureCount = new AtomicInteger();

    public WelcomeAnnouncer(HorizonClockInPlugin plugin) {
        this.plugin = plugin;
    }

    /** 只有欢迎开启、本次打卡首次建立玩家记录、且该后端此前没有该玩家数据时才公告。 */
    public static boolean shouldAnnounce(ClockSettings settings, CheckInResult result, boolean playedBefore) {
        return settings != null && result != null && settings.welcomeEnabled && result.firstEver && !playedBefore;
    }

    /** 主线程调用。先本服全部在线玩家（含新人）逐行显示，再交代理转发给其它后端。 */
    public void announce(Player newcomer, ClockSettings current) {
        if (newcomer == null || current == null) {
            return;
        }
        String playerName = newcomer.getName();
        Logger logger = plugin.getLogger();
        try {
            ZonedDateTime now = ZonedDateTime.now(current.zone);
            String time = now.format(current.timeFormatter);
            String date = now.format(current.dateFormatter);
            List<String> lines = Text.renderWelcomeLines(current.welcomeLines, playerName, time, date);
            if (lines.isEmpty()) {
                logger.warning("[欢迎] 欢迎公告文案为空，跳过对 " + logSafe(playerName) + " 的公告");
                return;
            }
            for (Player online : plugin.getServer().getOnlinePlayers()) {
                if (online == null) {
                    continue;
                }
                for (String line : lines) {
                    try {
                        online.sendMessage(line);
                    } catch (Throwable t) {
                        warnFailure("[欢迎] 向玩家发送欢迎行失败", t, logger);
                    }
                }
            }
            WelcomeRelay relay = plugin.getWelcomeRelay();
            WelcomeRelay.SendStatus relayStatus = relay == null ? WelcomeRelay.SendStatus.NOT_REGISTERED : relay.send(lines, newcomer);
            logger.info("[欢迎] 新玩家 " + logSafe(playerName) + " 首次进服（已广播 " + lines.size() + " 行，跨服 " + relayStatus.label() + "）");
        } catch (Throwable t) {
            warnFailure("[欢迎] 广播新玩家 " + logSafe(playerName) + " 欢迎时出错（不影响已完成的打卡）", t, logger);
        }
    }

    private void warnFailure(String message, Throwable t, Logger logger) {
        int count = failureCount.incrementAndGet();
        if (count <= 3 || count % 20 == 0) {
            logger.log(Level.WARNING, message + "（第 " + count + " 次）", t);
        }
    }

    private static String logSafe(String raw) {
        if (raw == null) {
            return "";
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
}
