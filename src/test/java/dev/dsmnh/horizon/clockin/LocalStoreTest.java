package dev.dsmnh.horizon.clockin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class LocalStoreTest {
    private File dir;
    private File dataFile;
    private LocalStore store;
    private static final Logger LOGGER = Logger.getLogger("HorizonClockInTest");
    private final UUID alice = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private final UUID bob = UUID.fromString("00000000-0000-0000-0000-000000000002");

    @Before
    public void setUp() throws Exception {
        dir = Files.createTempDirectory("horizon-clockin-test").toFile();
        dataFile = new File(dir, "data.yml");
        store = new LocalStore(dataFile, 60, LOGGER);
    }

    @After
    public void tearDown() {
        if (dataFile != null && dataFile.exists()) {
            dataFile.delete();
        }
        if (dir != null) {
            File[] files = dir.listFiles();
            if (files != null) {
                for (File f : files) {
                    f.delete();
                }
            }
            dir.delete();
        }
    }

    @Test
    public void firstCheckInAndRepeatSameDay() throws Exception {
        CheckInResult first = store.checkIn(alice, "Alice", "2026-12-23");
        assertTrue(first.firstToday);
        assertTrue("首次建库应为 firstEver", first.firstEver);
        assertEquals(1, first.ordinal);
        assertEquals(1, first.todayCount);
        assertEquals(1, first.streak);
        assertEquals(1, first.total);

        CheckInResult second = store.checkIn(bob, "Bob", "2026-12-23");
        assertTrue("另一位新玩家首次建库应为 firstEver", second.firstEver);
        assertEquals(2, second.ordinal);
        assertEquals(2, second.todayCount);
        assertEquals(1, second.streak);
        assertEquals(1, second.total);

        CheckInResult repeat = store.checkIn(alice, "Alice", "2026-12-23");
        assertFalse(repeat.firstToday);
        assertFalse("同日重复不应是 firstEver", repeat.firstEver);
        assertEquals(1, repeat.ordinal);
        assertEquals(2, repeat.todayCount);
        assertEquals(1, repeat.streak);
        assertEquals(1, repeat.total);
        assertEquals(2, store.todayCount("2026-12-23"));
    }

    @Test
    public void streakTotalAndGapRules() throws Exception {
        store.checkIn(alice, "Alice", "2026-12-23");
        CheckInResult nextDay = store.checkIn(alice, "Alice", "2026-12-24");
        assertTrue(nextDay.firstToday);
        assertFalse("跨日打卡仍是已有玩家", nextDay.firstEver);
        assertEquals(1, nextDay.ordinal);
        assertEquals(2, nextDay.streak);
        assertEquals(2, nextDay.total);

        CheckInResult afterGap = store.checkIn(alice, "Alice", "2026-12-26");
        assertTrue(afterGap.firstToday);
        assertFalse("断签回来仍是已有玩家", afterGap.firstEver);
        assertEquals(1, afterGap.streak);
        assertEquals(3, afterGap.total);
    }

    @Test
    public void dataSurvivesReload() throws Exception {
        store.checkIn(alice, "Alice", "2026-12-23");
        store.checkIn(bob, "Bob", "2026-12-23");
        LocalStore reloaded = new LocalStore(dataFile, 60, LOGGER);
        assertEquals(2, reloaded.todayCount("2026-12-23"));
        CheckInResult repeat = reloaded.checkIn(alice, "Alice", "2026-12-23");
        assertFalse(repeat.firstToday);
        assertFalse(repeat.firstEver);
        assertEquals(1, repeat.ordinal);
        assertEquals(2, repeat.todayCount);
        CheckInResult bobNext = reloaded.checkIn(bob, "Bob", "2026-12-24");
        assertTrue(bobNext.firstToday);
        assertFalse(bobNext.firstEver);
        assertEquals(1, bobNext.ordinal);
        assertEquals(2, bobNext.streak);
        assertEquals(2, bobNext.total);
    }

    @Test
    public void oldDailyDetailsArePrunedButTotalsRemain() throws Exception {
        store.checkIn(alice, "Alice", "2026-10-01");
        CheckInResult result = store.checkIn(alice, "Alice", "2026-12-23");
        assertEquals(2, result.total);
        assertEquals(1, result.streak);
        assertFalse("跨日首次打卡不应是 firstEver", result.firstEver);
        LocalStore reloaded = new LocalStore(dataFile, 60, LOGGER);
        assertEquals(0, reloaded.todayCount("2026-10-01"));
        CheckInResult repeat = reloaded.checkIn(alice, "Alice", "2026-12-23");
        assertFalse(repeat.firstToday);
        assertFalse(repeat.firstEver);
        assertEquals(2, repeat.total);
        assertEquals(1, repeat.streak);
        assertEquals(1, repeat.ordinal);
    }

    @Test
    public void firstEverIsFalseForExistingRecordAfterReload() throws Exception {
        store.checkIn(alice, "Alice", "2026-12-23");
        LocalStore reloaded = new LocalStore(dataFile, 60, LOGGER);
        assertFalse(reloaded.checkIn(alice, "Alice", "2026-12-23").firstEver);
        assertFalse(reloaded.checkIn(alice, "Alice", "2026-12-24").firstEver);
        CheckInResult bobFirst = reloaded.checkIn(bob, "Bob", "2026-12-24");
        assertTrue(bobFirst.firstEver);
        assertTrue(bobFirst.firstToday);
    }

    @Test
    public void failedSaveKeepsFirstEverForRetry() throws Exception {
        File blocked = new File(dir, "blocked");
        assertTrue(blocked.mkdirs());
        File keep = new File(blocked, "keep");
        assertTrue(keep.createNewFile());
        LocalStore blockedStore = new LocalStore(blocked, 60, LOGGER);
        try {
            blockedStore.checkIn(alice, "Alice", "2026-12-23");
            fail("目标路径是目录时保存必须失败");
        } catch (IOException expected) {
            // 失败后内存应回滚，不把尚未计入的玩家留作老玩家。
        }
        assertEquals(0, blockedStore.todayCount("2026-12-23"));
        assertTrue(keep.delete());
        assertTrue(blocked.delete());
        CheckInResult retry = blockedStore.checkIn(alice, "Alice", "2026-12-23");
        assertTrue("失败回滚后的首次成功仍应公告", retry.firstEver);
        assertTrue(retry.firstToday);
        assertEquals(1, retry.total);
        assertEquals(1, retry.ordinal);
    }
}
