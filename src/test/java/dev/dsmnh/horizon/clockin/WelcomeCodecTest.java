package dev.dsmnh.horizon.clockin;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Test;

/** 欢迎彩字跨服协议：纯 JVM 的往返、外层封装、子通道隔离与坏帧拒绝。 */
public class WelcomeCodecTest {
    private static final List<String> DEFAULT_LINES = Arrays.asList(
            "§8[§6§l深空矩阵·新视野§8] §6§l入职通知",
            "§e欢迎 §b§lHuaxidesu §e入职§6§l深空矩阵§e，§f你准备好寻找§6戴§c墨§9镜§5的§e大§a头§f隐藏的§b真§c相§f了吗？");

    @Test
    public void frameRoundTripPreservesColoredLinesAndMetadata() {
        WelcomeCodec.Frame source = new WelcomeCodec.Frame(123456789012345L, 1767225600123L, "gtnh2", DEFAULT_LINES);
        byte[] encoded = WelcomeCodec.encodeFrame(source);
        assertEquals("HCIW", new String(encoded, 0, 4, StandardCharsets.US_ASCII));
        WelcomeCodec.Frame decoded = WelcomeCodec.decodeFrame(encoded);
        assertNotNull(decoded);
        assertEquals(source.id, decoded.id);
        assertEquals("原创建帧时间戳应往返保留", 1767225600123L, decoded.sentAtMillis);
        assertEquals("gtnh2", decoded.originId);
        assertEquals(DEFAULT_LINES, decoded.lines);
        assertArrayEquals(encoded, WelcomeCodec.encodeFrame(decoded));
    }

    @Test
    public void eightColoredLinesFitAtBoundary() {
        List<String> lines = new ArrayList<String>();
        StringBuilder text = new StringBuilder("§a");
        for (int i = 0; i < 200; i++) {
            text.append((char) ('一' + (i % 50)));
        }
        for (int i = 0; i < 8; i++) {
            lines.add(text.toString());
        }
        WelcomeCodec.Frame frame = new WelcomeCodec.Frame(Long.MAX_VALUE, "backend-一号", lines);
        byte[] encoded = WelcomeCodec.encodeFrame(frame);
        assertTrue(encoded.length <= WelcomeCodec.MAX_FRAME);
        WelcomeCodec.Frame decoded = WelcomeCodec.decodeFrame(encoded);
        assertNotNull(decoded);
        assertEquals("backend-一号", decoded.originId);
        assertEquals(lines, decoded.lines);
    }

    @Test
    public void wrapForwardWritesBungeeForwardAllEnvelope() throws Exception {
        byte[] frame = WelcomeCodec.encodeFrame(new WelcomeCodec.Frame(42L, "gtnh1", DEFAULT_LINES));
        byte[] wrapped = WelcomeCodec.wrapForward(frame);
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(wrapped));
        assertEquals("Forward", in.readUTF());
        assertEquals("ALL", in.readUTF());
        assertEquals("horizonclockin", in.readUTF());
        int length = in.readUnsignedShort();
        assertEquals(frame.length, length);
        byte[] payload = new byte[length];
        in.readFully(payload);
        assertEquals(0, in.available());
        assertArrayEquals(frame, payload);
        // 代理转发给后端时去掉 Forward/ALL，只保留 子通道+short长度+帧。
        assertNull("出站包装不能当作入站载荷解析", WelcomeCodec.unwrapForward(wrapped));
        byte[] incoming = downstream("horizonclockin", payload);
        assertArrayEquals(frame, WelcomeCodec.unwrapForward(incoming));
        WelcomeCodec.Frame decoded = WelcomeCodec.decodeProxy(incoming);
        assertNotNull(decoded);
        assertEquals(42L, decoded.id);
        assertEquals(DEFAULT_LINES, decoded.lines);
    }

    private static byte[] downstream(String subchannel, byte[] payload) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeUTF(subchannel);
        out.writeShort(payload.length);
        out.write(payload);
        out.flush();
        return bytes.toByteArray();
    }

    @Test
    public void unwrapIgnoresOtherSubchannels() throws Exception {
        byte[] frame = WelcomeCodec.encodeFrame(new WelcomeCodec.Frame(1L, "gtnh1", DEFAULT_LINES));
        assertNull(WelcomeCodec.unwrapForward(downstream("gtnchat", frame)));
        assertNull(WelcomeCodec.unwrapForward(downstream("GetServer", new byte[0])));
        assertNull(WelcomeCodec.unwrapForward(downstream("BungeeCord", frame)));
        assertNull(WelcomeCodec.unwrapForward(new byte[0]));
        assertNull(WelcomeCodec.unwrapForward(null));
        assertNull(WelcomeCodec.unwrapForward(new byte[] {0}));
        byte[] valid = downstream("horizonclockin", frame);
        assertNull(WelcomeCodec.unwrapForward(Arrays.copyOf(valid, valid.length - 1)));
        assertNull(WelcomeCodec.decodeProxy(downstream("gtnchat", frame)));
    }

    @Test
    public void wrapperLengthMustMatchPayloadAndFitLimit() throws Exception {
        byte[] frame = WelcomeCodec.encodeFrame(new WelcomeCodec.Frame(1L, "gtnh1", DEFAULT_LINES));
        byte[] valid = downstream("horizonclockin", frame);
        int lenOffset = 2 + "horizonclockin".length();
        assertEquals(frame.length, ((valid[lenOffset] & 0xFF) << 8) | (valid[lenOffset + 1] & 0xFF));
        byte[] shortDeclared = valid.clone();
        shortDeclared[lenOffset] = 0;
        shortDeclared[lenOffset + 1] = 10;
        assertNull(WelcomeCodec.unwrapForward(shortDeclared));
        byte[] overLimit = valid.clone();
        overLimit[lenOffset] = (byte) ((WelcomeCodec.MAX_FRAME + 1) >> 8);
        overLimit[lenOffset + 1] = (byte) (WelcomeCodec.MAX_FRAME + 1);
        assertNull(WelcomeCodec.unwrapForward(overLimit));
        assertNull(WelcomeCodec.unwrapForward(new byte[] {0, 14, 'h'}));
    }

    @Test
    public void malformedFramesAreRejected() {
        byte[] valid = WelcomeCodec.encodeFrame(new WelcomeCodec.Frame(7L, "gtnh1", DEFAULT_LINES));
        byte[] wrongMagic = valid.clone();
        wrongMagic[0] = 'X';
        assertNull(WelcomeCodec.decodeFrame(wrongMagic));
        byte[] wrongVersion = valid.clone();
        wrongVersion[4] = 2;
        assertNull(WelcomeCodec.decodeFrame(wrongVersion));
        int timestampOffset = 4 + 1 + 8;
        byte[] zeroTimestamp = valid.clone();
        Arrays.fill(zeroTimestamp, timestampOffset, timestampOffset + 8, (byte) 0);
        assertNull("零时间戳应拒绝", WelcomeCodec.decodeFrame(zeroTimestamp));
        int countOffset = 4 + 1 + 8 + 8 + 2 + "gtnh1".length();
        byte[] zeroLines = valid.clone();
        zeroLines[countOffset] = 0;
        zeroLines[countOffset + 1] = 0;
        assertNull(WelcomeCodec.decodeFrame(zeroLines));
        byte[] nineLines = valid.clone();
        nineLines[countOffset] = 0;
        nineLines[countOffset + 1] = 9;
        assertNull(WelcomeCodec.decodeFrame(nineLines));
        assertNull(WelcomeCodec.decodeFrame(Arrays.copyOf(valid, valid.length - 1)));
        byte[] extra = Arrays.copyOf(valid, valid.length + 1);
        assertNull(WelcomeCodec.decodeFrame(extra));
        assertNull(WelcomeCodec.decodeFrame(new byte[0]));
        assertNull(WelcomeCodec.decodeFrame(null));
        assertNull(WelcomeCodec.decodeFrame(new byte[WelcomeCodec.MAX_FRAME + 1]));
        assertNull(WelcomeCodec.decodeFrame("NOPE".getBytes(StandardCharsets.US_ASCII)));
    }

    @Test
    public void encodeRejectsOversizeAndInvalidInput() {
        StringBuilder heavy = new StringBuilder();
        for (int i = 0; i < 1000; i++) {
            heavy.append("§a");
        }
        heavy.append('x');
        List<String> fat = Collections.nCopies(8, heavy.toString());
        try {
            WelcomeCodec.encodeFrame(new WelcomeCodec.Frame(1L, "gtnh1", fat));
            fail("颜色码膨胀后超 8192 字节应拒绝");
        } catch (IllegalArgumentException expected) {
        }
        assertTrue(heavy.length() * 8 > WelcomeCodec.MAX_FRAME);
        try {
            WelcomeCodec.encodeFrame(new WelcomeCodec.Frame(1L, "gtnh1", Collections.<String>emptyList()));
            fail("零行应拒绝");
        } catch (IllegalArgumentException expected) {
        }
        try {
            WelcomeCodec.encodeFrame(new WelcomeCodec.Frame(1L, "gtnh1", Collections.nCopies(9, "x")));
            fail("九行应拒绝");
        } catch (IllegalArgumentException expected) {
        }
        try {
            WelcomeCodec.encodeFrame(new WelcomeCodec.Frame(1L, "gtnh1", Arrays.asList("ok", "bad\nline")));
            fail("换行应拒绝");
        } catch (IllegalArgumentException expected) {
        }
        try {
            WelcomeCodec.encodeFrame(new WelcomeCodec.Frame(1L, "gtnh1", Arrays.asList((String) null)));
            fail("null 行应拒绝");
        } catch (IllegalArgumentException expected) {
        }
        try {
            WelcomeCodec.encodeFrame(new WelcomeCodec.Frame(1L, "gtnh1", Arrays.asList(repeat('x', 257))));
            fail("超过 256 可见字符应拒绝");
        } catch (IllegalArgumentException expected) {
        }
        try {
            WelcomeCodec.encodeFrame(new WelcomeCodec.Frame(1L, "bad\norigin", DEFAULT_LINES));
            fail("来源标识含控制字符应拒绝");
        } catch (IllegalArgumentException expected) {
        }
        try {
            WelcomeCodec.wrapForward(new byte[WelcomeCodec.MAX_FRAME + 1]);
            fail("包装超限帧应拒绝");
        } catch (IllegalArgumentException expected) {
        }
    }

    @Test
    public void encodedFrameCarriesSendTimeAndRejectsInvalidTimestamp() {
        WelcomeCodec.Frame frame = new WelcomeCodec.Frame(99L, 1700000000123L, "gtnh1", DEFAULT_LINES);
        byte[] encoded = WelcomeCodec.encodeFrame(frame);
        WelcomeCodec.Frame decoded = WelcomeCodec.decodeFrame(encoded);
        assertNotNull(decoded);
        assertEquals(1700000000123L, decoded.sentAtMillis);
        try {
            WelcomeCodec.encodeFrame(new WelcomeCodec.Frame(99L, 0L, "gtnh1", DEFAULT_LINES));
            fail("零时间戳不能编码");
        } catch (IllegalArgumentException expected) {
        }
    }

    @Test
    public void freshnessAcceptsLiveFramesAndRejectsDelayedReplay() {
        long now = 2000000000000L;
        assertTrue(WelcomeRelay.isFreshFrame(new WelcomeCodec.Frame(1L, now, "gtnh1", DEFAULT_LINES), now));
        assertTrue(WelcomeRelay.isFreshFrame(new WelcomeCodec.Frame(1L, now - WelcomeRelay.MAX_FRAME_AGE_MS, "gtnh1", DEFAULT_LINES), now));
        assertFalse("超过新鲜窗口的代理积压帧必须丢弃", WelcomeRelay.isFreshFrame(new WelcomeCodec.Frame(1L, now - WelcomeRelay.MAX_FRAME_AGE_MS - 1L, "gtnh1", DEFAULT_LINES), now));
        assertTrue("容忍小幅时钟超前", WelcomeRelay.isFreshFrame(new WelcomeCodec.Frame(1L, now + 5000L, "gtnh1", DEFAULT_LINES), now));
        assertFalse("明显来自未来的异常时间戳应丢弃", WelcomeRelay.isFreshFrame(new WelcomeCodec.Frame(1L, now + WelcomeRelay.MAX_FUTURE_SKEW_MS + 1L, "gtnh1", DEFAULT_LINES), now));
        assertFalse(WelcomeRelay.isFreshFrame(null, now));
    }

    private static String repeat(char c, int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) {
            b.append(c);
        }
        return b.toString();
    }
}
