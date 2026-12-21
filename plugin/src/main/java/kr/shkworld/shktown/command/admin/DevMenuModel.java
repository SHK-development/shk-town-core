package kr.shkworld.shktown.command.admin;

import org.bukkit.Material;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;

/**
 * 개발 GUI(/shkdev)의 화면 구성과 클릭 처리. 인벤토리를 만들거나 서버를 건드리지 않아 서버 없이 시험할 수 있다
 * ({@link DevMenu}가 이 상태를 인벤토리로 그리고 클릭을 넘겨 준다). 버튼이 부르는 동작은 {@link DevActions} 하나뿐이며,
 * 명령과 같은 메서드이므로 사유·운영 행위 기록도 같은 경로를 탄다.
 *
 * <p>화면: 메인 → 아이템 지급(페이지) / 돈 / 등급 / 인벤토리 채우기·비우기 / 일일 제한 초기화.
 */
final class DevMenuModel {
    enum Screen { MAIN, ITEMS, MONEY, GRADE }

    /** 클릭 방식. 일반 클릭 한 번, Shift 클릭 한 번. 그 밖의 클릭(숫자키·드롭 등)은 {@link DevMenu}가 걸러 내 여기에 오지 않는다. */
    enum ClickKind { NORMAL, SHIFT }

    /** 클릭 뒤에 화면을 어떻게 갱신할지. */
    enum Refresh { NONE, REDRAW, REOPEN }

    /** 운영자가 바꿀 값 (config.yml dev-commands.gui). */
    record Settings(List<Long> moneySteps, int itemAmount, int shiftAmount, String itemPrefix) {
        static final int MAX_MONEY_STEPS = 8;

        Settings {
            moneySteps = moneySteps.stream().filter(step -> step > 0).limit(MAX_MONEY_STEPS).toList();
            itemAmount = Math.max(1, itemAmount);
            shiftAmount = Math.max(1, shiftAmount);
            itemPrefix = itemPrefix == null ? "" : itemPrefix;
        }

        static Settings defaults() {
            return new Settings(List.of(1_000L, 10_000L, 100_000L, 1_000_000L), 1, 64, "shktown:");
        }
    }

    /** 칸 하나. title이 null이면 아이템 본래 이름을 쓴다. 문구는 messages.yml 키이며 args는 이름·값 쌍이다. */
    record Button(int slot, Material icon, String itemId, int amount, String title, List<Object> args, String lore,
                  Act act) {
    }

    @FunctionalInterface
    interface Act {
        void run(Player player, ClickKind kind);
    }

    static final int MAIN_SIZE = 27;
    static final int ITEMS_SIZE = 54;
    static final int MONEY_SIZE = 36;
    static final int GRADE_SIZE = 54;
    /** 아이템 화면에서 아이템이 놓이는 칸 수 (아래 한 줄은 조작 버튼). */
    static final int ITEMS_PER_PAGE = 45;
    static final int MAX_JOB_ROWS = 5;

    static final int MAIN_ITEMS = 10;
    static final int MAIN_MONEY = 11;
    static final int MAIN_GRADE = 12;
    static final int MAIN_FILL = 14;
    static final int MAIN_EMPTY = 15;
    static final int MAIN_RESET_DAILY = 16;
    static final int ITEMS_PREV = 45;
    static final int ITEMS_UNTRADABLE = 47;
    static final int ITEMS_BACK = 49;
    static final int ITEMS_PAGE = 51;
    static final int ITEMS_NEXT = 53;
    static final int MONEY_BACK = 31;
    static final int GRADE_BACK = 49;
    static final List<String> MONEY_MODES = List.of("add", "take", "set");

    private final DevActions actions;
    private final Settings settings;
    private final List<String> itemIds;
    private Screen screen = Screen.MAIN;
    private int page;
    private boolean untradable;

    /** itemIds: 지급할 수 있는 CraftEngine 아이템 ID (열 때의 목록, 접두사 걸러내기는 여기서 한다). */
    DevMenuModel(DevActions actions, Settings settings, List<String> itemIds) {
        this.actions = actions;
        this.settings = settings;
        this.itemIds = itemIds.stream().filter(id -> id.startsWith(settings.itemPrefix())).toList();
    }

    Screen screen() {
        return screen;
    }

    int page() {
        return page;
    }

    boolean untradable() {
        return untradable;
    }

    int pages() {
        return Math.max(1, (itemIds.size() + ITEMS_PER_PAGE - 1) / ITEMS_PER_PAGE);
    }

    int size() {
        return switch (screen) {
            case MAIN -> MAIN_SIZE;
            case ITEMS -> ITEMS_SIZE;
            case MONEY -> MONEY_SIZE;
            case GRADE -> GRADE_SIZE;
        };
    }

    String titleKey() {
        return switch (screen) {
            case MAIN -> "dev-gui.title.main";
            case ITEMS -> "dev-gui.title.items";
            case MONEY -> "dev-gui.title.money";
            case GRADE -> "dev-gui.title.grade";
        };
    }

    List<Object> titleArgs() {
        return screen == Screen.ITEMS ? List.of("page", page + 1, "pages", pages()) : List.of();
    }

    /** 지금 화면의 칸들. 빈 칸은 없다. */
    List<Button> buttons() {
        return switch (screen) {
            case MAIN -> mainButtons();
            case ITEMS -> itemButtons();
            case MONEY -> moneyButtons();
            case GRADE -> gradeButtons();
        };
    }

    /** 칸을 눌렀을 때의 처리. 버튼이 없는 칸이면 아무 일도 없다. */
    Refresh click(Player player, int slot, ClickKind kind) {
        var before = screen;
        int beforePage = page;
        boolean beforeUntradable = untradable;
        buttons().stream().filter(button -> button.slot() == slot).findFirst()
                .ifPresent(button -> button.act().run(player, kind));
        if (screen != before) {
            return Refresh.REOPEN;
        }
        return page != beforePage || untradable != beforeUntradable ? Refresh.REDRAW : Refresh.NONE;
    }

    private void go(Screen next) {
        screen = next;
        page = 0;
    }

    private static Button button(int slot, Material icon, String title, String lore, Act act) {
        return new Button(slot, icon, null, 1, title, List.of(), lore, act);
    }

    private List<Button> mainButtons() {
        return List.of(
                button(MAIN_ITEMS, Material.CHEST, "dev-gui.main.items", "dev-gui.main.items-lore", (p, k) -> go(Screen.ITEMS)),
                button(MAIN_MONEY, Material.GOLD_INGOT, "dev-gui.main.money", "dev-gui.main.money-lore", (p, k) -> go(Screen.MONEY)),
                button(MAIN_GRADE, Material.EXPERIENCE_BOTTLE, "dev-gui.main.grade", "dev-gui.main.grade-lore", (p, k) -> go(Screen.GRADE)),
                button(MAIN_FILL, Material.DIRT, "dev-gui.main.fill", "dev-gui.main.fill-lore", (p, k) -> actions.fill(p)),
                button(MAIN_EMPTY, Material.BARREL, "dev-gui.main.empty", "dev-gui.main.empty-lore", (p, k) -> actions.empty(p)),
                button(MAIN_RESET_DAILY, Material.CLOCK, "dev-gui.main.reset-daily", "dev-gui.main.reset-daily-lore",
                        (p, k) -> actions.resetDaily(p)));
    }

    private Button back(int slot) {
        return button(slot, Material.ARROW, "dev-gui.back", null, (p, k) -> go(Screen.MAIN));
    }

    private List<Button> itemButtons() {
        var out = new ArrayList<Button>();
        int from = page * ITEMS_PER_PAGE;
        for (int slot = 0; slot < ITEMS_PER_PAGE && from + slot < itemIds.size(); slot++) {
            var id = itemIds.get(from + slot);
            out.add(new Button(slot, Material.PAPER, id, 1, null, List.of("id", id, "one", settings.itemAmount(),
                    "many", settings.shiftAmount()), "dev-gui.items.entry-lore",
                    (p, k) -> actions.giveItem(p, id, k == ClickKind.SHIFT ? settings.shiftAmount() : settings.itemAmount(),
                            untradable)));
        }
        if (page > 0) {
            out.add(button(ITEMS_PREV, Material.ARROW, "dev-gui.items.prev", null, (p, k) -> page--));
        }
        out.add(button(ITEMS_UNTRADABLE, untradable ? Material.LIME_DYE : Material.GRAY_DYE,
                untradable ? "dev-gui.items.untradable-on" : "dev-gui.items.untradable-off", "dev-gui.items.untradable-lore",
                (p, k) -> untradable = !untradable));
        out.add(back(ITEMS_BACK));
        out.add(new Button(ITEMS_PAGE, Material.BOOK, null, 1, "dev-gui.items.page",
                List.of("page", page + 1, "pages", pages(), "count", itemIds.size()), null, (p, k) -> { }));
        if (page + 1 < pages()) {
            out.add(button(ITEMS_NEXT, Material.ARROW, "dev-gui.items.next", null, (p, k) -> page++));
        }
        return out;
    }

    private List<Button> moneyButtons() {
        var out = new ArrayList<Button>();
        for (int row = 0; row < MONEY_MODES.size(); row++) {
            var mode = MONEY_MODES.get(row);
            var amounts = new ArrayList<Long>();
            if (mode.equals("set")) {
                amounts.add(0L);
            }
            amounts.addAll(settings.moneySteps());
            var icon = switch (mode) {
                case "add" -> Material.EMERALD;
                case "take" -> Material.REDSTONE;
                default -> Material.GOLD_INGOT;
            };
            for (int column = 0; column < amounts.size() && column < 9; column++) {
                long amount = amounts.get(column);
                out.add(new Button(row * 9 + column, icon, null, 1, "dev-gui.money." + mode,
                        List.of("amount", String.format("%,d", amount)), "dev-gui.money.lore",
                        (p, k) -> actions.adjustMoney(p, mode, amount)));
            }
        }
        out.add(back(MONEY_BACK));
        return out;
    }

    private List<Button> gradeButtons() {
        var out = new ArrayList<Button>();
        var jobs = DevCommands.JOBS;
        for (int row = 0; row < jobs.size() && row < MAX_JOB_ROWS; row++) {
            var job = jobs.get(row);
            var icon = switch (job) {
                case "woodcutting" -> Material.IRON_AXE;
                case "mining" -> Material.IRON_PICKAXE;
                case "fishing" -> Material.FISHING_ROD;
                case "farming" -> Material.IRON_HOE;
                case "skinning" -> Material.IRON_SWORD;
                default -> Material.PAPER;
            };
            for (int grade = 1; grade <= 9; grade++) {
                int value = grade;
                out.add(new Button(row * 9 + grade - 1, icon, null, grade, "dev-gui.grade.job." + job,
                        List.of("grade", grade), "dev-gui.grade.lore",
                        (p, k) -> actions.setGrade(p, job, value)));
            }
        }
        out.add(back(GRADE_BACK));
        return out;
    }
}
