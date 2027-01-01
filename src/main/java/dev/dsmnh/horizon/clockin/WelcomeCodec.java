package dev.dsmnh.horizon.clockin;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 新玩家欢迎公告的 BungeeCord Forward 帧编解码。纯 JDK 实现，不依赖 Bukkit。
 *
 * <p>代理外层：{@code writeUTF("Forward") + writeUTF("ALL") + writeUTF("horizonclockin")
 * + writeShort(frame.length) + frame}。代理转发给后端时外层去掉 Forward/ALL，
 * 只保留 {@code writeUTF("horizonclockin") + writeShort(frame.length) + frame}。</p>
 *
 * <p>帧格式：ASCII 魔数 HCIW（4 字节）、协议版本 1（1 字节无符号）、消息 id（8 字节）、
 * 来源 server-id（writeUTF）、行数（2 字节无符号，1..8）、每行（writeUTF，含 § 颜色码）。
 * 整帧不超过 8192 字节；任何非法输入解码返回 null，调用方直接丢弃。</p>
 */
public final class WelcomeCodec {
    public static final String FORWARD = "Forward";
    public static final String ALL = "ALL";
    public static final String SUBCHANNEL = "horizonclockin";
    public static final byte[] MAGIC = {'H', 'C', 'I', 'W'};
    public static final int VERSION = 1;
    public static final int MAX_FRAME = 8192;
    public static final int MAX_LINES = Text.MAX_WELCOME_LINES;
    public static final int MAX_VISIBLE_CHARS = Text.MAX_WELCOME_VISIBLE_CHARS;
    public static final int MAX_ORIGIN_CHARS = 128;

    private WelcomeCodec() {
    }

    /** 一条欢迎公告帧；lines 为已渲染的带 § 颜色码文本，构造后不可修改。 */
    public static final class Frame {
        public final long id;
        /** 发送端生成帧时的墙钟毫秒时间戳，用于丢弃代理积压后才到达的过期公告。 */
        public final long sentAtMillis;
        public final String originId;
        public final List<String> lines;

        public Frame(long id, String originId, List<String> lines) {
            this(id, System.currentTimeMillis(), originId, lines);
        }

        public Frame(long id, long sentAtMillis, String originId, List<String> lines) {
            this.id = id;
            this.sentAtMillis = sentAtMillis;
            this.originId = originId;
            this.lines = lines == null ? null : Collections.unmodifiableList(new ArrayList<String>(lines));
        }
    }

    /** 编码内层帧。字段非法或帧超过 8192 字节时抛出 IllegalArgumentException。 */
    public static byte[] encodeFrame(Frame frame) {
        if (frame == null) {
            throw new IllegalArgumentException("frame 为空");
        }
        validateLines(frame.lines);
        validateOrigin(frame.originId);
        validateTimestamp(frame.sentAtMillis);
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(256);
            DataOutputStream out = new DataOutputStream(bytes);
            out.write(MAGIC);
            out.writeByte(VERSION);
            out.writeLong(frame.id);
            out.writeLong(frame.sentAtMillis);
            out.writeUTF(frame.originId);
            out.writeShort(frame.lines.size());
            for (String line : frame.lines) {
                out.writeUTF(line);
            }
            out.flush();
            byte[] encoded = bytes.toByteArray();
            if (encoded.length > MAX_FRAME) {
                throw new IllegalArgumentException("欢迎帧超过 " + MAX_FRAME + " 字节: " + encoded.length);
            }
            return encoded;
        } catch (IOException ex) {
            throw new IllegalArgumentException("编码欢迎帧失败", ex);
        }
    }

    /** 解码内层帧；魔数/版本/行数/长度/尾字节任何一项不合法均返回 null，不抛异常。 */
    public static Frame decodeFrame(byte[] raw) {
        if (raw == null || raw.length == 0 || raw.length > MAX_FRAME) {
            return null;
        }
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(raw));
            byte[] magic = new byte[MAGIC.length];
            in.readFully(magic);
            for (int i = 0; i < MAGIC.length; i++) {
                if (magic[i] != MAGIC[i]) {
                    return null;
                }
            }
            if (in.readUnsignedByte() != VERSION) {
                return null;
            }
            long id = in.readLong();
            long sentAtMillis = in.readLong();
            if (sentAtMillis <= 0) {
                return null;
            }
            String origin = in.readUTF();
            if (!isValidOrigin(origin)) {
                return null;
            }
            int count = in.readUnsignedShort();
            if (count < 1 || count > MAX_LINES) {
                return null;
            }
            List<String> lines = new ArrayList<String>(count);
            for (int i = 0; i < count; i++) {
                String line = in.readUTF();
                if (!isValidLine(line)) {
                    return null;
                }
                lines.add(line);
            }
            if (in.available() != 0) {
                return null;
            }
            return new Frame(id, sentAtMillis, origin, lines);
        } catch (EOFException ex) {
            return null;
        } catch (IOException ex) {
            return null;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** 包装为发给代理的 BungeeCord 通道载荷：Forward/ALL/horizonclockin/长度/帧。 */
    public static byte[] wrapForward(byte[] frame) {
        if (frame == null || frame.length == 0 || frame.length > MAX_FRAME) {
            throw new IllegalArgumentException("帧长度不合法");
        }
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(frame.length + 64);
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeUTF(FORWARD);
            out.writeUTF(ALL);
            out.writeUTF(SUBCHANNEL);
            out.writeShort(frame.length);
            out.write(frame);
            out.flush();
            return bytes.toByteArray();
        } catch (IOException ex) {
            throw new IllegalArgumentException("包装 Forward 失败", ex);
        }
    }

    /**
     * 从后端在 BungeeCord 通道收到的载荷中取出 horizonclockin 帧。
     * 其它子通道（GetServer、gtnchat 等）、长度不符、截断或超限均返回 null。
     */
    public static byte[] unwrapForward(byte[] message) {
        if (message == null || message.length == 0) {
            return null;
        }
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(message));
            String subchannel = in.readUTF();
            if (!SUBCHANNEL.equals(subchannel)) {
                return null;
            }
            int length = in.readUnsignedShort();
            if (length <= 0 || length > MAX_FRAME || length != in.available()) {
                return null;
            }
            byte[] frame = new byte[length];
            in.readFully(frame);
            return frame;
        } catch (IOException ex) {
            return null;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** 一步取出并解码代理转发帧，非本子通道/坏帧返回 null。 */
    public static Frame decodeProxy(byte[] message) {
        return decodeFrame(unwrapForward(message));
    }

    private static void validateLines(List<String> lines) {
        if (lines == null || lines.isEmpty()) {
            throw new IllegalArgumentException("欢迎帧至少需要一行");
        }
        if (lines.size() > MAX_LINES) {
            throw new IllegalArgumentException("欢迎帧超过 " + MAX_LINES + " 行");
        }
        for (String line : lines) {
            if (!isValidLine(line)) {
                throw new IllegalArgumentException("欢迎行非法（null、含控制字符或超过可见长度）");
            }
        }
    }

    private static void validateOrigin(String origin) {
        if (!isValidOrigin(origin)) {
            throw new IllegalArgumentException("来源标识非法");
        }
    }

    private static boolean isValidOrigin(String origin) {
        return origin != null && !origin.isEmpty() && origin.length() <= MAX_ORIGIN_CHARS
                && !containsControl(origin);
    }

    private static boolean isValidLine(String line) {
        return line != null && Text.visibleLength(line) <= MAX_VISIBLE_CHARS && !containsControl(line);
    }

    private static void validateTimestamp(long sentAtMillis) {
        if (sentAtMillis <= 0) {
            throw new IllegalArgumentException("时间戳非法");
        }
    }

    private static boolean containsControl(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                return true;
            }
        }
        return false;
    }
}
