package dev.dsmnh.horizon.clockin;

import java.util.List;
import java.util.UUID;
import java.util.logging.Level;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * 只读统计菜单：主面板、28 天分页历史、累计榜、当前连续榜共用加载/失败/刷新状态机。
 * 所有异步结果只在主线程且仍由当前菜单持有顶部库存时应用。
 */
final class StatsMenu extends BaseMenu {
    private static final int[] HISTORY_SLOTS = {
        10, 11, 12, 13, 14, 15, 16,
        19, 20, 21, 22, 23, 24, 25,
        28, 29, 30, 31, 32, 33, 34,
        37, 38, 39, 40, 41, 42, 43
    };
    private static final int[] BOARD_SLOTS = {11, 12, 13, 14, 15, 20, 21, 22, 23, 24};
    private static final int PAGE_SIZE = HISTORY_SLOTS.length;

    private enum View { MAIN, HISTORY, TOTAL_BOARD, STREAK_BOARD, ACTIVITY, CALENDAR }

    private final UUID viewerId;
    private View requestedView = View.MAIN;
    private String selectedMonth;
    private int historyPage;
    private StatsSnapshot snapshot;
    private boolean loading;
    private String errorCode;
    private long requestSequence;
    private boolean closed;

    StatsMenu(HorizonClockInPlugin plugin, Player viewer) {
        super(plugin, viewer, StatsText.MENU_TITLE);
        this.viewerId = viewer.getUniqueId();
        String today = plugin.getClockSettings().today();
        this.selectedMonth = today.length() >= 7 ? today.substring(0, 7) : null;
        this.refresh();
    }

    /**
     * 刷新保留当前子视图与页码。加载中忽略重复点击；刷新时先按最新配置检查入口，
     * 请求序号在提交前递增，过期结果或失败无法覆盖新状态。
     */
    private void refresh() {
        if (closed || loading) {
            return;
        }
        ClockSettings settings = plugin.getClockSettings();
        requestSequence++;
        final long sequence = requestSequence;
        if (!settings.statsEnabled) {
            snapshot = null;
            errorCode = "DISABLED";
            loading = false;
            render();
            return;
        }
        StatsQueryService service = plugin.getStatsQueryService();
        if (service == null) {
            snapshot = null;
            errorCode = "FAILED";
            loading = false;
            render();
            return;
        }
        snapshot = null;
        errorCode = null;
        loading = true;
        render();
        service.request(viewerId, viewer.getName(), settings.today(), new StatsQueryService.Callback() {
            @Override
            public void onResult(StatsSnapshot result) {
                if (closed || sequence != requestSequence) {
                    return;
                }
                loading = false;
                errorCode = null;
                snapshot = result;
                selectedMonth = StatsRules.clampMonth(selectedMonth, result.checkInCalendar.earliestMonth, result.checkInCalendar.latestMonth);
                historyPage = Math.min(Math.max(0, historyPage), pageCount(result) - 1);
                render();
                if (viewer.isOnline()) {
                    viewer.updateInventory();
                }
            }

            @Override
            public void onFailure(Throwable error) {
                if (closed || sequence != requestSequence) {
                    return;
                }
                loading = false;
                snapshot = null;
                errorCode = "FAILED";
                plugin.getLogger().log(Level.WARNING, "玩家 " + StatsText.sanitizeData(viewer.getName(), 32) + " 读取打卡统计失败（界面已降级为可重试提示）", error);
                render();
                if (viewer.isOnline()) {
                    viewer.updateInventory();
                }
            }
        });
    }

    @Override
    void handleClose() {
        if (!closed) {
            closed = true;
            requestSequence++;
            loading = false;
        }
    }

    @Override
    void onClick(int slot) {
        if (loading) {
            if (slot == 49) {
                closeViewer();
            }
            return;
        }
        if (errorCode != null) {
            if (slot == 53) {
                refresh();
            } else if (slot == 49) {
                closeViewer();
            }
            return;
        }
        if (snapshot == null) {
            return;
        }
        if (requestedView == View.MAIN) {
            if (slot == 29) {
                requestedView = View.HISTORY;
                historyPage = 0;
                render();
            } else if (slot == 31) {
                requestedView = View.TOTAL_BOARD;
                render();
            } else if (slot == 33) {
                requestedView = View.STREAK_BOARD;
                render();
            } else if (slot == 35) {
                requestedView = View.ACTIVITY;
                render();
            } else if (slot == 27) {
                selectedMonth = snapshot.checkInCalendar.latestMonth;
                requestedView = View.CALENDAR;
                render();
            } else if (slot == 49) {
                closeViewer();
            } else if (slot == 53) {
                refresh();
            }
            return;
        }
        if (requestedView == View.CALENDAR) {
            handleCalendarClick(slot);
            return;
        }
        if (slot == 45) {
            requestedView = View.MAIN;
            render();
            return;
        }
        if (slot == 53) {
            refresh();
            return;
        }
        if (requestedView == View.HISTORY) {
            if (slot == 48) {
                if (historyPage > 0) {
                    historyPage--;
                    render();
                }
            } else if (slot == 50) {
                if (historyPage + 1 < pageCount(snapshot)) {
                    historyPage++;
                    render();
                }
            }
        }
    }

    private void closeViewer() {
        if (viewer.isOnline()) {
            viewer.closeInventory();
        } else {
            handleClose();
        }
    }

    private static int pageCount(StatsSnapshot state) {
        return Math.max(1, (state.historyWindowDays + PAGE_SIZE - 1) / PAGE_SIZE);
    }

    private void render() {
        if (closed) {
            return;
        }
        if (loading) {
            renderLoading();
            return;
        }
        if (errorCode != null) {
            renderError();
            return;
        }
        if (snapshot == null) {
            renderLoading();
            return;
        }
        if (requestedView == View.MAIN) {
            renderMain();
        } else if (requestedView == View.HISTORY) {
            renderHistory();
        } else if (requestedView == View.ACTIVITY) {
            renderActivity();
        } else if (requestedView == View.CALENDAR) {
            renderCalendar();
        } else {
            renderBoard();
        }
    }

    private void renderLoading() {
        clearAndBorder();
        put(22, GuiIcons.make(Material.PAPER, (short) 0, StatsText.color(StatsText.LOADING_NAME), StatsText.loadingLore()));
        put(49, GuiIcons.make(Material.REDSTONE_BLOCK, (short) 0, StatsText.closeName(), StatsText.closeLore()));
    }

    private void renderError() {
        clearAndBorder();
        boolean disabled = "DISABLED".equals(errorCode);
        put(22, GuiIcons.make(Material.REDSTONE_BLOCK, (short) 0,
                StatsText.color(disabled ? StatsText.DISABLED_NAME : StatsText.FAILED_NAME), disabled ? StatsText.disabledLore() : StatsText.failedLore()));
        put(49, GuiIcons.make(Material.REDSTONE_BLOCK, (short) 0, StatsText.closeName(), StatsText.closeLore()));
        put(53, GuiIcons.make(Material.FEATHER, (short) 0, StatsText.refreshName(), StatsText.refreshLore()));
    }

    private void renderMain() {
        clearAndBorder();
        ClockSettings settings = plugin.getClockSettings();
        put(11, GuiIcons.make(Material.BOOK, (short) 0, StatsText.selfTitle(), StatsText.selfLore(snapshot.self)));
        put(15, GuiIcons.make(Material.WATCH, (short) 0, StatsText.todayName(snapshot.today), StatsText.todayLore(snapshot, settings)));
        put(27, GuiIcons.make(Material.BOOK_AND_QUILL, (short) 0, StatsText.calendarButtonName(), StatsText.calendarButtonLore(snapshot)));
        put(29, GuiIcons.make(Material.MAP, (short) 0, StatsText.historyButtonName(), StatsText.historyButtonLore(snapshot)));
        put(31, GuiIcons.make(Material.GOLD_INGOT, (short) 0, StatsText.totalBoardButtonName(), StatsText.totalBoardButtonLore()));
        put(33, GuiIcons.make(Material.DIAMOND, (short) 0, StatsText.streakBoardButtonName(), StatsText.streakBoardButtonLore()));
        put(35, GuiIcons.make(Material.EMERALD, (short) 0, StatsText.activityButtonName(), StatsText.activityButtonLore(snapshot)));
        put(45, GuiIcons.make(Material.PAPER, (short) 0, StatsText.notesTitle(), StatsText.notesLore(snapshot)));
        put(49, GuiIcons.make(Material.REDSTONE_BLOCK, (short) 0, StatsText.closeName(), StatsText.closeLore()));
        put(53, GuiIcons.make(Material.FEATHER, (short) 0, StatsText.refreshName(), StatsText.refreshLore()));
    }

    private void renderHistory() {
        clearAndBorder();
        ClockSettings settings = plugin.getClockSettings();
        int pages = pageCount(snapshot);
        historyPage = Math.min(Math.max(0, historyPage), pages - 1);
        int start = historyPage * PAGE_SIZE;
        for (int index = 0; index < PAGE_SIZE; index++) {
            int source = start + index;
            if (source >= snapshot.historyNewestFirst.size()) {
                break;
            }
            StatsSnapshot.DailyCounts day = snapshot.historyNewestFirst.get(source);
            put(HISTORY_SLOTS[index], GuiIcons.make(Material.PAPER, (short) 0,
                    StatsText.historyDateName(day.date, snapshot.today.equals(day.date)), StatsText.historyDayLore(day, snapshot, settings)));
        }
        put(45, GuiIcons.make(Material.ARROW, (short) 0, StatsText.backName(), StatsText.backLore()));
        if (historyPage > 0) {
            put(48, GuiIcons.make(Material.PAPER, (short) 0, StatsText.prevName(), StatsText.pagerLore("早")));
        } else {
            put(48, GuiIcons.make(Material.PAPER, (short) 0, StatsText.disabledPagerName(), StatsText.disabledPagerLore()));
        }
        put(49, GuiIcons.make(Material.PAPER, (short) 0, StatsText.pageInfoName(historyPage + 1, pages, snapshot), StatsText.pageInfoLore(snapshot)));
        if (historyPage + 1 < pages) {
            put(50, GuiIcons.make(Material.PAPER, (short) 0, StatsText.nextName(), StatsText.pagerLore("新")));
        } else {
            put(50, GuiIcons.make(Material.PAPER, (short) 0, StatsText.disabledPagerName(), StatsText.disabledPagerLore()));
        }
        put(53, GuiIcons.make(Material.FEATHER, (short) 0, StatsText.refreshName(), StatsText.refreshLore()));
    }

    /** 每日活跃（今天）与每月活跃（自然月至今）；返回、刷新沿用子页通用处理，不改变只读边界。 */
    private void renderActivity() {
        clearAndBorder();
        ClockSettings settings = plugin.getClockSettings();
        put(20, GuiIcons.make(Material.DAYLIGHT_DETECTOR, (short) 0, StatsText.activityDailyName(snapshot), StatsText.activityDailyLore(snapshot, settings)));
        put(24, GuiIcons.make(Material.EMERALD, (short) 0, StatsText.activityMonthlyName(snapshot), StatsText.activityMonthlyLore(snapshot, settings)));
        put(40, GuiIcons.make(Material.PAPER, (short) 0, StatsText.activityNotesTitle(snapshot), StatsText.activityNotesLore(snapshot)));
        put(45, GuiIcons.make(Material.ARROW, (short) 0, StatsText.backName(), StatsText.backLore()));
        put(53, GuiIcons.make(Material.FEATHER, (short) 0, StatsText.refreshName(), StatsText.refreshLore()));
    }

    private void handleCalendarClick(int slot) {
        if (slot == 0) {
            requestedView = View.MAIN;
            render();
        } else if (slot == 1) {
            changeMonth(-1);
        } else if (slot == 2) {
            String current = snapshot.checkInCalendar.latestMonth;
            if (!current.equals(selectedMonth)) {
                selectedMonth = current;
                render();
            }
        } else if (slot == 6) {
            refresh();
        } else if (slot == 7) {
            changeMonth(1);
        } else if (slot == 8) {
            closeViewer();
        }
    }

    private void changeMonth(int delta) {
        StatsSnapshot.CheckInCalendar calendar = snapshot.checkInCalendar;
        String target = StatsRules.shiftMonth(selectedMonth, delta);
        if (target.compareTo(calendar.earliestMonth) >= 0 && target.compareTo(calendar.latestMonth) <= 0) {
            selectedMonth = target;
            render();
        }
    }

    static Material calendarDayIcon(boolean checked) {
        return checked ? Material.EMERALD : Material.PAPER;
    }

    /** 第 index 天（0 起）的固定槽位：七列日历，第一行从槽10开始；最多31天占用槽10-48。 */
    static int calendarDaySlot(int index) {
        if (index < 0 || index >= 35) {
            throw new IllegalArgumentException("calendar index out of range: " + index);
        }
        int row = index / 7;
        int column = index % 7;
        return 9 * (row + 1) + column + 1;
    }

    /** 查看者本人的只读月历：默认当月，按钮数等于该自然月天数；已打卡/未打卡采用不同物品。 */
    private void renderCalendar() {
        clearAndBorder();
        StatsSnapshot.CheckInCalendar calendar = snapshot.checkInCalendar;
        selectedMonth = StatsRules.clampMonth(selectedMonth, calendar.earliestMonth, calendar.latestMonth);
        boolean canPrev = selectedMonth.compareTo(calendar.earliestMonth) > 0;
        boolean canNext = selectedMonth.compareTo(calendar.latestMonth) < 0;
        boolean atCurrent = selectedMonth.equals(calendar.latestMonth);
        put(0, GuiIcons.make(Material.ARROW, (short) 0, StatsText.backName(), StatsText.backLore()));
        put(1, GuiIcons.make(Material.PAPER, (short) 0, StatsText.calendarPrevName(canPrev), StatsText.calendarPrevLore(canPrev)));
        put(2, GuiIcons.make(Material.WATCH, (short) 0, StatsText.calendarCurrentName(atCurrent), StatsText.calendarCurrentLore(atCurrent)));
        put(4, GuiIcons.make(Material.BOOK, (short) 0, StatsText.calendarTitle(snapshot, selectedMonth), StatsText.calendarTitleLore(snapshot, selectedMonth)));
        put(6, GuiIcons.make(Material.FEATHER, (short) 0, StatsText.refreshName(), StatsText.refreshLore()));
        put(7, GuiIcons.make(Material.PAPER, (short) 0, StatsText.calendarNextName(canNext), StatsText.calendarNextLore(canNext)));
        put(8, GuiIcons.make(Material.REDSTONE_BLOCK, (short) 0, StatsText.closeName(), StatsText.closeLore()));
        int days = StatsRules.daysInMonth(selectedMonth);
        for (int index = 0; index < days; index++) {
            int dayOfMonth = index + 1;
            String date = selectedMonth + "-" + (dayOfMonth < 10 ? "0" : "") + dayOfMonth;
            boolean checked = calendar.isChecked(date);
            put(calendarDaySlot(index), GuiIcons.make(calendarDayIcon(checked), (short) 0,
                    StatsText.calendarDayName(dayOfMonth, checked), StatsText.calendarDayLore(date, snapshot, checked)));
        }
    }

    private void renderBoard() {
        clearAndBorder();
        boolean cumulative = requestedView == View.TOTAL_BOARD;
        List<StatsSnapshot.RankEntry> entries = cumulative ? snapshot.totalTop : snapshot.streakTop;
        if (entries.isEmpty()) {
            put(22, GuiIcons.make(Material.PAPER, (short) 0, StatsText.color(StatsText.EMPTY_BOARD_NAME), StatsText.emptyBoardLore(cumulative)));
        } else {
            for (int i = 0; i < entries.size() && i < BOARD_SLOTS.length; i++) {
                StatsSnapshot.RankEntry entry = entries.get(i);
                String name = StatsText.boardEntryName(i + 1, entry, viewerId.toString());
                List<String> lore = StatsText.boardEntryLore(entry, cumulative);
                ItemStack head = null;
                try {
                    head = GuiIcons.skull(entry.name, name, lore);
                } catch (Throwable ignoredHeadFailure) {
                    head = null;
                }
                if (head == null || head.getType() == Material.AIR || head.getItemMeta() == null) {
                    // 头颅纹理或元数据失败时保留排名内容，不因皮肤问题使整页打不开。
                    head = GuiIcons.make(Material.PAPER, (short) 0, name, lore);
                }
                put(BOARD_SLOTS[i], head);
            }
        }
        put(40, GuiIcons.make(Material.PAPER, (short) 0,
                StatsText.color(cumulative ? "&e&l累计榜规则" : "&b&l连续榜规则"),
                cumulative ? StatsText.totalBoardRulesLore() : StatsText.streakBoardRulesLore()));
        put(45, GuiIcons.make(Material.ARROW, (short) 0, StatsText.backName(), StatsText.backLore()));
        put(53, GuiIcons.make(Material.FEATHER, (short) 0, StatsText.refreshName(), StatsText.refreshLore()));
    }
}
