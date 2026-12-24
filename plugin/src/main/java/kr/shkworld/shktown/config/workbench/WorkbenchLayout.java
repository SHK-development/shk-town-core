package kr.shkworld.shktown.config.workbench;

import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

/**
 * Core 작업대 화면의 칸 배치 (workbench.yml {@code gui.layouts.<직업>}). 생산 로직과 무관한 표시 설정이다. 한 인벤토리에서
 * 생산 화면과 전체 레시피 화면을 바꿔 그린다. 버튼과 진행 막대는 여러 칸을 가질 수 있다 (여러 칸 = 같은 동작).
 *
 * <p><b>기본 배치는 UI 시안을 옮긴 임시값이며 확정된 디자인이 아니다.</b>
 *
 * @param rows          인벤토리 줄 수 (1~6). 두 화면이 같은 인벤토리를 쓴다
 * @param icons         버튼·장식 아이템 ({@link #DEFAULT_ICONS}의 키)
 * @param lockedModel   잠긴 레시피 아이콘에 지정할 item_model. {@code {recipe}}는 레시피 ID로 바뀐다. 비면 지정하지 않는다
 * @param favoriteModel 즐겨찾기한 레시피의 빠른 접근 아이콘에 지정할 item_model (형식은 {@code lockedModel}과 같다)
 * @param shortModel    보유 수량이 모자란 재료 칸에 지정할 item_model. {@code {item}}은 재료 ID의 콜론 뒤 부분이다. 비면 지정하지 않는다
 * @param shortItems    {@code shortModel}이 있는 재료 ID 목록. 비면 모든 재료에 적용하고, 목록에 없는 재료는 기존 아이콘을 유지한다
 * @param blankModel    여러 칸 버튼에서 가운데가 아닌 칸에 지정할 item_model. 비면 모든 칸에 같은 아이콘을 보인다
 */
public record WorkbenchLayout(int rows, ProductionScreen production, RecipeScreen list, Map<String, Icon> icons,
                              String lockedModel, String favoriteModel, String shortModel,
                              List<String> shortItems, String blankModel) {
    public static final int MAX_INPUTS = 10;

    /**
     * 생산 화면.
     *
     * @param quick       빠른 접근(즐겨찾기·최근 사용) 칸. 앞 칸부터 채운다
     * @param openList    전체 레시피 화면으로 가는 버튼
     * @param inputs      재료 칸 (레시피 설정 순서, 최대 {@link #MAX_INPUTS})
     * @param output      결과 칸. 확률 보상 레시피(재활용)는 나올 물건을 한 칸에 하나씩 보인다
     * @param bar         진행 막대 칸. 진행률만큼 앞 칸부터 채운다
     * @param favorite    선택한 레시피의 즐겨찾기 등록·해제 버튼
     * @param start       시작 버튼. {@code stop}과 겹치면 겹친 칸은 대기 중에는 시작, 생산 중에는 중단이다
     * @param blueprint   도면이 필요한 레시피(제작)를 골랐을 때만 그리는 도면 상태 칸 (남은 기회)
     * @param protect     도면 보호권 토글 칸 (도면이 필요한 레시피를 골랐을 때만 그린다)
     * @param titleGlyph  제목 앞에 붙일 배경 글리프 문자열. 비면 기본 제목
     */
    public record ProductionScreen(List<Integer> quick, List<Integer> openList, List<Integer> inputs,
                                   List<Integer> output, List<Integer> progress, List<Integer> bar, List<Integer> info,
                                   List<Integer> favorite, List<Integer> start, List<Integer> stop, List<Integer> close,
                                   List<Integer> blueprint, List<Integer> protect, String titleGlyph) {}

    /**
     * 전체 레시피 화면. 레시피가 {@code recipes} 칸보다 많으면 페이지를 나눈다.
     *
     * @param filterAll        "전체" 필터 버튼 (비면 그 버튼을 그리지 않는다)
     * @param filterFavorites  "즐겨찾기" 필터 버튼
     * @param filterCraftable  "제작 가능" 필터 버튼 (제작 자격과 보유 재료를 모두 갖춘 레시피)
     */
    public record RecipeScreen(List<Integer> back, List<Integer> recipes, List<Integer> prev, List<Integer> page,
                               List<Integer> next, List<Integer> filterAll, List<Integer> filterFavorites,
                               List<Integer> filterCraftable, String titleGlyph) {}

    /** 버튼 아이템: 바닐라 재질 이름 또는 CraftEngine ID, 선택적으로 item_model. */
    public record Icon(String item, String model) {}

    public static final Map<String, Icon> DEFAULT_ICONS = Map.ofEntries(
            icon("start", "lime_concrete"), icon("stop", "red_concrete"), icon("close", "barrier"),
            icon("open-list", "book"), icon("back", "arrow"), icon("prev", "arrow"), icon("next", "arrow"),
            icon("page", "paper"), icon("favorite-on", "nether_star"), icon("favorite-off", "gray_dye"),
            icon("progress", "arrow"), icon("info", "book"), icon("bar-filled", "lime_stained_glass_pane"),
            icon("bar-empty", "gray_stained_glass_pane"),
            icon("start-disabled", "gray_concrete"), icon("filter-all", "chest"), icon("filter-favorites", "nether_star"),
            icon("filter-craftable", "crafting_table"), icon("empty", "barrier"),
            // 선택된 필터 버튼 (기본은 선택 안 된 버튼과 같은 아이템 + 반짝임, UI가 모델을 따로 지정할 수 있다)
            icon("filter-all-active", "chest"), icon("filter-favorites-active", "nether_star"),
            icon("filter-craftable-active", "crafting_table"),
            // 도면 상태·보호권 토글 (제작 [임시, CRAFT-OPEN-001 개발자 확인 대기]: 도면은 인벤토리에서 자동으로 고른다)
            icon("blueprint", "paper"), icon("protect-on", "totem_of_undying"), icon("protect-off", "gray_dye"));

    private static Map.Entry<String, Icon> icon(String key, String item) {
        return Map.entry(key, new Icon(item, ""));
    }

    public static final WorkbenchLayout DEFAULT = new WorkbenchLayout(6,
            new ProductionScreen(range(0, 6), range(7, 8), List.of(18, 19, 20, 21, 22, 27, 28, 29, 30, 31), List.of(25),
                    List.of(23), range(36, 44), List.of(), List.of(45), range(47, 51), range(47, 51), List.of(53), List.of(24),
                    List.of(26), ""),
            new RecipeScreen(range(45, 46), range(9, 44), List.of(51), List.of(52), List.of(53), range(0, 2), range(3, 5),
                    range(6, 8), ""),
            DEFAULT_ICONS, "", "", "", List.of(), "");

    public WorkbenchLayout {
        if (rows < 1 || rows > 6) {
            throw new IllegalArgumentException("rows는 1~6이어야 합니다.");
        }
        icons = Map.copyOf(icons);
        lockedModel = lockedModel == null ? "" : lockedModel;
        favoriteModel = favoriteModel == null ? "" : favoriteModel;
        shortModel = shortModel == null ? "" : shortModel;
        shortItems = shortItems == null ? List.of() : List.copyOf(shortItems);
        blankModel = blankModel == null ? "" : blankModel;
        var p = production;
        if (p.inputs().isEmpty() || p.inputs().size() > MAX_INPUTS) {
            throw new IllegalArgumentException("production.inputs는 1~" + MAX_INPUTS + "칸이어야 합니다.");
        }
        require("production", Map.of("open-list", p.openList(), "output", p.output(), "start", p.start(),
                "stop", p.stop(), "close", p.close()));
        require("list", Map.of("back", list.back(), "recipes", list.recipes(), "prev", list.prev(), "next",
                list.next()));
        var startStop = new LinkedHashSet<>(p.start());
        startStop.addAll(p.stop());
        unique("production", rows * 9, List.of(p.quick(), p.openList(), p.inputs(), p.output(), p.progress(), p.bar(),
                p.info(), p.favorite(), List.copyOf(startStop), p.close(), p.blueprint(), p.protect()));
        unique("list", rows * 9, List.of(list.back(), list.recipes(), list.prev(), list.page(), list.next(), list.filterAll(),
                list.filterFavorites(), list.filterCraftable()));
    }

    public int size() {
        return rows * 9;
    }

    private static void require(String screen, Map<String, List<Integer>> slots) {
        slots.forEach((key, value) -> {
            if (value.isEmpty()) {
                throw new IllegalArgumentException(screen + "." + key + " 칸이 필요합니다.");
            }
        });
    }

    private static void unique(String screen, int size, List<List<Integer>> groups) {
        var used = new HashSet<Integer>();
        for (var group : groups) {
            for (int slot : group) {
                if (slot < 0 || slot >= size || !used.add(slot)) {
                    throw new IllegalArgumentException(screen + " 화면의 칸 번호는 0~" + (size - 1)
                            + "이고 겹치지 않아야 합니다: " + slot);
                }
            }
        }
    }

    /** 지정하지 않은 항목은 {@link #DEFAULT}를 쓴다. 빈 목록({@code []})은 그 항목을 없앤다. */
    static WorkbenchLayout load(ConfigurationSection s) {
        if (s == null) {
            throw new IllegalArgumentException("항목 형식이 잘못되었습니다.");
        }
        var p = s.getConfigurationSection("production");
        var l = s.getConfigurationSection("list");
        if (p == null && l == null && (s.contains("inputs") || s.contains("recipes"))) {
            throw new IllegalArgumentException("이전(45칸) 형식은 더 이상 쓰지 않습니다. 새 형식으로 바꾸거나 지우세요.");
        }
        var dp = DEFAULT.production;
        var dl = DEFAULT.list;
        var production = new ProductionScreen(slots(p, "quick", dp.quick()), slots(p, "open-list", dp.openList()),
                slots(p, "inputs", dp.inputs()), slots(p, "output", dp.output()), slots(p, "progress", dp.progress()),
                slots(p, "bar", dp.bar()), slots(p, "info", dp.info()), slots(p, "favorite", dp.favorite()),
                slots(p, "start", dp.start()), slots(p, "stop", dp.stop()), slots(p, "close", dp.close()),
                slots(p, "blueprint", dp.blueprint()), slots(p, "protect", dp.protect()),
                p == null ? "" : p.getString("title-glyph", ""));
        var list = new RecipeScreen(slots(l, "back", dl.back()), slots(l, "recipes", dl.recipes()),
                slots(l, "prev", dl.prev()), slots(l, "page", dl.page()), slots(l, "next", dl.next()),
                slots(l, "filter-all", dl.filterAll()), slots(l, "filter-favorites", dl.filterFavorites()),
                slots(l, "filter-craftable", dl.filterCraftable()),
                l == null ? "" : l.getString("title-glyph", ""));
        var icons = new LinkedHashMap<>(DEFAULT_ICONS);
        var custom = s.getConfigurationSection("icons");
        if (custom != null) {
            for (var key : custom.getKeys(false)) {
                var fallback = DEFAULT_ICONS.get(key);
                if (fallback == null) {
                    throw new IllegalArgumentException("icons에 알 수 없는 이름이 있습니다: " + key);
                }
                var section = custom.getConfigurationSection(key);
                icons.put(key, section == null ? new Icon(custom.getString(key), "")
                        : new Icon(section.getString("item", fallback.item()), section.getString("model", "")));
            }
        }
        return new WorkbenchLayout(kr.shkworld.shktown.config.ConfigInts.optional(s, "rows", DEFAULT.rows), production, list, icons,
                s.getString("locked-model", ""), s.getString("favorite-model", ""), s.getString("short-model", ""),
                s.getStringList("short-items"), s.getString("blank-model", ""));
    }

    private static List<Integer> slots(ConfigurationSection s, String key, List<Integer> fallback) {
        if (s == null || !s.contains(key)) {
            return fallback;
        }
        var value = s.get(key);
        if (value instanceof Integer slot) {
            return List.of(slot);
        }
        if (value instanceof List<?> raw) {
            var result = new ArrayList<Integer>();
            for (var element : raw) {
                if (element instanceof Integer slot) {
                    result.add(slot);
                } else {
                    throw new IllegalArgumentException(key + "는 칸 번호 또는 칸 번호 목록이어야 합니다.");
                }
            }
            return List.copyOf(result);
        }
        throw new IllegalArgumentException(key + "는 칸 번호 또는 칸 번호 목록이어야 합니다.");
    }

    private static List<Integer> range(int from, int to) {
        return IntStream.rangeClosed(from, to).boxed().toList();
    }
}
