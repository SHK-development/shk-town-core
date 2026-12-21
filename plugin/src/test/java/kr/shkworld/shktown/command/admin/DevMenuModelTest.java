package kr.shkworld.shktown.command.admin;

import kr.shkworld.shktown.command.admin.DevMenuModel.ClickKind;
import kr.shkworld.shktown.command.admin.DevMenuModel.Refresh;
import kr.shkworld.shktown.command.admin.DevMenuModel.Screen;
import kr.shkworld.shktown.message.Messages;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 개발 GUI 화면 구성과 클릭 → DevActions 호출 매핑 (서버 없이). 인벤토리를 그리는 DevMenu는 인게임(L4)에서 확인한다. */
class DevMenuModelTest {
    private static final DevMenuModel.Settings SETTINGS = new DevMenuModel.Settings(List.of(1_000L, 50_000L), 1, 64, "shktown:");

    private static final class Recorder implements DevActions {
        final List<String> calls = new ArrayList<>();

        @Override
        public void giveItem(org.bukkit.entity.Player player, String itemId, int amount, boolean untradable) {
            calls.add("give " + itemId + " " + amount + (untradable ? " untradable" : ""));
        }

        @Override
        public void adjustMoney(org.bukkit.entity.Player player, String mode, long amount) {
            calls.add("money " + mode + " " + amount);
        }

        @Override
        public void setGrade(org.bukkit.entity.Player player, String job, int grade) {
            calls.add("grade " + job + " " + grade);
        }

        @Override
        public void fill(org.bukkit.entity.Player player) {
            calls.add("fill");
        }

        @Override
        public void empty(org.bukkit.entity.Player player) {
            calls.add("empty");
        }

        @Override
        public void resetDaily(org.bukkit.entity.Player player) {
            calls.add("reset-daily");
        }
    }

    private final Recorder actions = new Recorder();

    private DevMenuModel model(List<String> ids) {
        return new DevMenuModel(actions, SETTINGS, ids);
    }

    private static List<String> ids(int count) {
        return IntStream.range(0, count).mapToObj(i -> "shktown:item_%03d".formatted(i)).toList();
    }

    private static DevMenuModel.Button at(DevMenuModel model, int slot) {
        return model.buttons().stream().filter(button -> button.slot() == slot).findFirst().orElse(null);
    }

    @Test
    void mainScreenLeadsToEachScreenAndRunsTheDevTools() {
        var model = model(ids(3));
        assertEquals(Screen.MAIN, model.screen());
        assertEquals(DevMenuModel.MAIN_SIZE, model.size());
        assertEquals(Refresh.REOPEN, model.click(null, DevMenuModel.MAIN_ITEMS, ClickKind.NORMAL));
        assertEquals(Screen.ITEMS, model.screen());
        assertEquals(Refresh.REOPEN, model.click(null, DevMenuModel.ITEMS_BACK, ClickKind.NORMAL));
        assertEquals(Screen.MAIN, model.screen());
        assertEquals(Refresh.REOPEN, model.click(null, DevMenuModel.MAIN_MONEY, ClickKind.NORMAL));
        assertEquals(Screen.MONEY, model.screen());
        model.click(null, DevMenuModel.MONEY_BACK, ClickKind.NORMAL);
        assertEquals(Refresh.REOPEN, model.click(null, DevMenuModel.MAIN_GRADE, ClickKind.NORMAL));
        assertEquals(Screen.GRADE, model.screen());
        model.click(null, DevMenuModel.GRADE_BACK, ClickKind.NORMAL);

        assertEquals(Refresh.NONE, model.click(null, DevMenuModel.MAIN_FILL, ClickKind.NORMAL));
        model.click(null, DevMenuModel.MAIN_EMPTY, ClickKind.NORMAL);
        model.click(null, DevMenuModel.MAIN_RESET_DAILY, ClickKind.NORMAL);
        assertEquals(List.of("fill", "empty", "reset-daily"), actions.calls);
    }

    @Test
    void emptySlotsDoNothing() {
        var model = model(ids(3));
        assertEquals(Refresh.NONE, model.click(null, 0, ClickKind.NORMAL));
        assertEquals(Refresh.NONE, model.click(null, 26, ClickKind.SHIFT));
        assertEquals(Refresh.NONE, model.click(null, 999, ClickKind.NORMAL));
        assertTrue(actions.calls.isEmpty());
    }

    @Test
    void itemClickGivesOneAndShiftClickGivesSixtyFourOfTheClickedItemOnly() {
        var model = model(List.of("default:topaz", "shktown:slaughter_ticket", "shktown:fishing_rod_basic"));
        model.click(null, DevMenuModel.MAIN_ITEMS, ClickKind.NORMAL);
        assertEquals(2, model.buttons().stream().filter(b -> b.itemId() != null).count(), "shktown: 접두사만 나열");
        assertEquals("shktown:slaughter_ticket", at(model, 0).itemId());
        model.click(null, 0, ClickKind.NORMAL);
        model.click(null, 1, ClickKind.SHIFT);
        assertEquals(List.of("give shktown:slaughter_ticket 1", "give shktown:fishing_rod_basic 64"), actions.calls);
    }

    @Test
    void untradableToggleAppliesToLaterGivesAndRedrawsTheScreen() {
        var model = model(ids(2));
        model.click(null, DevMenuModel.MAIN_ITEMS, ClickKind.NORMAL);
        assertEquals(Material.GRAY_DYE, at(model, DevMenuModel.ITEMS_UNTRADABLE).icon());
        assertEquals(Refresh.REDRAW, model.click(null, DevMenuModel.ITEMS_UNTRADABLE, ClickKind.NORMAL));
        assertTrue(model.untradable());
        assertEquals(Material.LIME_DYE, at(model, DevMenuModel.ITEMS_UNTRADABLE).icon());
        model.click(null, 0, ClickKind.NORMAL);
        model.click(null, DevMenuModel.ITEMS_UNTRADABLE, ClickKind.NORMAL);
        model.click(null, 0, ClickKind.NORMAL);
        assertEquals(List.of("give shktown:item_000 1 untradable", "give shktown:item_000 1"), actions.calls);
    }

    @Test
    void itemsArePagedAndNavigationButtonsAppearOnlyWhereTheyApply() {
        var model = model(ids(100));
        model.click(null, DevMenuModel.MAIN_ITEMS, ClickKind.NORMAL);
        assertEquals(3, model.pages());
        assertNull(at(model, DevMenuModel.ITEMS_PREV));
        assertEquals(Refresh.REDRAW, model.click(null, DevMenuModel.ITEMS_NEXT, ClickKind.NORMAL));
        assertEquals(1, model.page());
        assertEquals("shktown:item_045", at(model, 0).itemId());
        model.click(null, DevMenuModel.ITEMS_NEXT, ClickKind.NORMAL);
        assertEquals("shktown:item_090", at(model, 0).itemId());
        assertEquals(10, model.buttons().stream().filter(b -> b.itemId() != null).count());
        assertNull(at(model, DevMenuModel.ITEMS_NEXT), "마지막 쪽에는 다음 버튼 없음");
        assertEquals(Refresh.NONE, model.click(null, DevMenuModel.ITEMS_NEXT, ClickKind.NORMAL));
        model.click(null, DevMenuModel.ITEMS_PREV, ClickKind.NORMAL);
        assertEquals(1, model.page());
        assertEquals(List.of("page", 2, "pages", 3), model.titleArgs());
    }

    @Test
    void emptyItemListStillShowsAScreenWithBackButton() {
        var model = model(List.of("default:topaz"));
        model.click(null, DevMenuModel.MAIN_ITEMS, ClickKind.NORMAL);
        assertEquals(1, model.pages());
        assertEquals(0, model.buttons().stream().filter(b -> b.itemId() != null).count());
        assertEquals(Refresh.REOPEN, model.click(null, DevMenuModel.ITEMS_BACK, ClickKind.NORMAL));
    }

    @Test
    void moneyButtonsMapToModeAndConfiguredAmounts() {
        var model = model(List.of());
        model.click(null, DevMenuModel.MAIN_MONEY, ClickKind.NORMAL);
        model.click(null, 0, ClickKind.NORMAL);   // add 첫 칸
        model.click(null, 1, ClickKind.NORMAL);   // add 둘째 칸
        model.click(null, 9, ClickKind.NORMAL);   // take 첫 칸
        model.click(null, 18, ClickKind.NORMAL);  // set 첫 칸 = 0
        model.click(null, 20, ClickKind.NORMAL);  // set 셋째 칸 = 둘째 단계
        model.click(null, 2, ClickKind.NORMAL);   // 단계가 둘뿐이라 빈 칸
        assertEquals(List.of("money add 1000", "money add 50000", "money take 1000", "money set 0", "money set 50000"),
                actions.calls);
        assertEquals(Screen.MONEY, model.screen(), "돈 조정 뒤에도 화면에 머문다");
    }

    @Test
    void settingsClampOperatorValues() {
        var settings = new DevMenuModel.Settings(List.of(5L, 0L, -3L, 1L, 2L, 3L, 4L, 6L, 7L, 8L, 9L), 0, -1, null);
        assertEquals(DevMenuModel.Settings.MAX_MONEY_STEPS, settings.moneySteps().size());
        assertTrue(settings.moneySteps().stream().allMatch(step -> step > 0));
        assertEquals(1, settings.itemAmount());
        assertEquals(1, settings.shiftAmount());
        assertEquals("", settings.itemPrefix());
        assertEquals(List.of(1_000L, 10_000L, 100_000L, 1_000_000L), DevMenuModel.Settings.defaults().moneySteps());
    }

    @Test
    void everyLifeJobHasGradeOneToNineButtonsThatSetThatGrade() {
        assertTrue(DevCommands.JOBS.size() <= DevMenuModel.MAX_JOB_ROWS, "직업이 늘면 등급 화면 줄 수를 늘려야 한다");
        var model = model(List.of());
        model.click(null, DevMenuModel.MAIN_GRADE, ClickKind.NORMAL);
        assertEquals(DevCommands.JOBS.size() * 9 + 1, model.buttons().size());
        var expected = new ArrayList<String>();
        for (int row = 0; row < DevCommands.JOBS.size(); row++) {
            for (int grade = 1; grade <= 9; grade++) {
                model.click(null, row * 9 + grade - 1, ClickKind.NORMAL);
                expected.add("grade " + DevCommands.JOBS.get(row) + " " + grade);
            }
        }
        assertEquals(expected, actions.calls);
        assertEquals(5, at(model, 4).amount());
    }

    @Test
    void everyButtonOfEveryScreenStaysInsideItsInventoryAndOverlapsNothing() {
        var model = model(ids(100));
        for (var entry : List.of(DevMenuModel.MAIN_ITEMS, DevMenuModel.MAIN_MONEY, DevMenuModel.MAIN_GRADE)) {
            var screen = model(ids(100));
            assertSlots(screen);
            screen.click(null, entry, ClickKind.NORMAL);
            assertSlots(screen);
        }
        model.click(null, DevMenuModel.MAIN_ITEMS, ClickKind.NORMAL);
        model.click(null, DevMenuModel.ITEMS_NEXT, ClickKind.NORMAL);
        assertSlots(model);
    }

    private static void assertSlots(DevMenuModel model) {
        var seen = new HashSet<Integer>();
        for (var button : model.buttons()) {
            assertTrue(button.slot() >= 0 && button.slot() < model.size(), model.screen() + " 칸 범위 밖: " + button.slot());
            assertTrue(seen.add(button.slot()), model.screen() + " 칸 겹침: " + button.slot());
        }
    }

    @Test
    void everyMessageKeyTheScreensUseIsInMessagesYml() {
        var known = Messages.defaults().keys();
        var missing = new java.util.TreeSet<String>();
        var model = model(ids(100));
        collect(model, known, missing);
        model.click(null, DevMenuModel.MAIN_ITEMS, ClickKind.NORMAL);
        model.click(null, DevMenuModel.ITEMS_UNTRADABLE, ClickKind.NORMAL);
        model.click(null, DevMenuModel.ITEMS_NEXT, ClickKind.NORMAL);
        collect(model, known, missing);
        model.click(null, DevMenuModel.ITEMS_BACK, ClickKind.NORMAL);
        model.click(null, DevMenuModel.MAIN_MONEY, ClickKind.NORMAL);
        collect(model, known, missing);
        model.click(null, DevMenuModel.MONEY_BACK, ClickKind.NORMAL);
        model.click(null, DevMenuModel.MAIN_GRADE, ClickKind.NORMAL);
        collect(model, known, missing);
        assertTrue(missing.isEmpty(), "messages.yml에 없는 키: " + missing);
        assertFalse(known.isEmpty());
    }

    private static void collect(DevMenuModel model, java.util.Set<String> known, java.util.Set<String> missing) {
        var keys = new ArrayList<String>();
        keys.add(model.titleKey());
        for (var button : model.buttons()) {
            keys.add(button.title());
            keys.add(button.lore());
        }
        keys.stream().filter(java.util.Objects::nonNull).filter(key -> !known.contains(key)).forEach(missing::add);
    }

    private static void assertNull(Object value, String... message) {
        org.junit.jupiter.api.Assertions.assertNull(value, message.length > 0 ? message[0] : null);
    }
}
