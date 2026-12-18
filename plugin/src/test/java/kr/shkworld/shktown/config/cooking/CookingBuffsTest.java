package kr.shkworld.shktown.config.cooking;

import kr.shkworld.shktown.config.vitals.VitalsConfig;
import kr.shkworld.shktown.core.vitals.BuffEffect;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 구조화한 cooking.yml buffs가 구조화 전 설명문·지속·농사 한도와 1:1로 같은지 (COOK-REQ-040~045), 섭취 데이터가 맞는지 (COOK-REQ-030~032).
 * 기존 54행은 {@code cooking-buff-source.tsv}(옮기기 전 cooking.yml의 buff·buff-minutes·farm-limit)에 그대로 남겨 두었다.
 */
class CookingBuffsTest {
    /** 옮기기 전 설명문 → vitals.yml 버프 ID. 설명문에서 읽을 수 있는 효과·수치가 버프 종류와 같은지 아래에서 다시 확인한다. */
    private static final Map<String, String> ID_OF = Map.ofEntries(
            Map.entry("도축 기본 고기 추가 획득 +3.5%p", "extra_slaughter_35"), Map.entry("도축 기본 고기 추가 획득 +6%p", "extra_slaughter_60"),
            Map.entry("농작물 추가 획득 +3.5%p", "extra_farm_35"), Map.entry("농작물 추가 획득 +6%p", "extra_farm_60"),
            Map.entry("벌목 기본 목재 추가 획득 +3.5%p", "extra_wood_35"), Map.entry("벌목 기본 목재 추가 획득 +6%p", "extra_wood_60"),
            Map.entry("채광 기본 산출물 추가 획득 +3.5%p", "extra_mine_35"), Map.entry("채광 기본 산출물 추가 획득 +6%p", "extra_mine_60"),
            Map.entry("낚시 기본 물고기 추가 획득 +3.5%p", "extra_fish_35"), Map.entry("낚시 기본 물고기 추가 획득 +6%p", "extra_fish_60"),
            Map.entry("제작 성공률 +2%p", "success_craft_2"), Map.entry("가공 성공률 +2%p", "success_process_2"),
            Map.entry("제련 성공률 +2%p", "success_smelt_2"), Map.entry("제작 성공률 +3%p", "success_craft_3"),
            Map.entry("가공 성공률 +3%p", "success_process_3"), Map.entry("제련 성공률 +3%p", "success_smelt_3"),
            Map.entry("가공 파괴 방지 +3%p", "protect_process_3"), Map.entry("제련 파괴 방지 +3%p", "protect_smelt_3"),
            Map.entry("가공 파괴 방지 +5%p", "protect_process_5"), Map.entry("제련 파괴 방지 +5%p", "protect_smelt_5"),
            Map.entry("제작 파괴 방지 +4%p", "protect_craft_4"), Map.entry("이동속도 증가 +0.001", "speed_1"),
            Map.entry("이동속도 증가 +0.002", "speed_2"), Map.entry("이동속도 증가 +0.003", "speed_3"),
            Map.entry("절도 보상 1개 추가 3.5%", "extra_theft_35"), Map.entry("요리 성공 시 완성 음식 1개 추가 5%", "extra_cooking_5"),
            Map.entry("벌목 작업 시간 −3%", "worktime_wood_3"), Map.entry("채광 작업 시간 −3%", "worktime_mine_3"),
            Map.entry("낚시 미니게임 등장 대기 −3%", "fish_wait_3"), Map.entry("벌목 작업 시간 −5%", "worktime_wood_5"),
            Map.entry("채광 작업 시간 −5%", "worktime_mine_5"), Map.entry("낚시 미니게임 등장 대기 −5%", "fish_wait_5"));
    /** 설명문 앞부분(어느 판정인지) → 효과. 버프 종류의 effect와 맞는지 본다. */
    private static final Map<String, BuffEffect> EFFECT_OF_PREFIX = Map.ofEntries(
            Map.entry("도축 기본 고기 추가", BuffEffect.EXTRA_SLAUGHTER), Map.entry("농작물 추가", BuffEffect.EXTRA_FARM),
            Map.entry("벌목 기본 목재 추가", BuffEffect.EXTRA_WOOD), Map.entry("채광 기본 산출물 추가", BuffEffect.EXTRA_MINE),
            Map.entry("낚시 기본 물고기 추가", BuffEffect.EXTRA_FISH), Map.entry("제작 성공률", BuffEffect.SUCCESS_CRAFT),
            Map.entry("가공 성공률", BuffEffect.SUCCESS_PROCESS), Map.entry("제련 성공률", BuffEffect.SUCCESS_SMELT),
            Map.entry("가공 파괴 방지", BuffEffect.PROTECT_PROCESS), Map.entry("제련 파괴 방지", BuffEffect.PROTECT_SMELT),
            Map.entry("제작 파괴 방지", BuffEffect.PROTECT_CRAFT), Map.entry("이동속도 증가", BuffEffect.SPEED),
            Map.entry("절도 보상", BuffEffect.EXTRA_THEFT), Map.entry("요리 성공 시", BuffEffect.EXTRA_COOKING),
            Map.entry("벌목 작업 시간", BuffEffect.WORKTIME_WOOD), Map.entry("채광 작업 시간", BuffEffect.WORKTIME_MINE),
            Map.entry("낚시 미니게임 등장 대기", BuffEffect.FISH_WAIT));

    private record Row(String recipe, String description, int minutes, int farmLimit) {}

    private static YamlConfiguration bundled(String name) {
        var stream = Objects.requireNonNull(CookingBuffsTest.class.getResourceAsStream("/" + name), name);
        return YamlConfiguration.loadConfiguration(new InputStreamReader(stream, StandardCharsets.UTF_8));
    }

    private static List<Row> source() throws Exception {
        try (var stream = CookingBuffsTest.class.getResourceAsStream("/cooking-buff-source.tsv")) {
            return new String(Objects.requireNonNull(stream).readAllBytes(), StandardCharsets.UTF_8).lines()
                    .filter(line -> !line.startsWith("#") && !line.isBlank())
                    .map(line -> line.split("\t"))
                    .map(f -> new Row(f[0], f[1], Integer.parseInt(f[2]), Integer.parseInt(f[3]))).toList();
        }
    }

    @Test
    void everyBuffRowMovedOverOneToOne() throws Exception {
        var cooking = CookingConfig.load(bundled("cooking.yml"));
        var vitals = VitalsConfig.load(bundled("vitals.yml"));
        var rows = source();
        assertEquals(54, rows.size(), "종합표에서 옮긴 버프 행 수");
        var covered = new HashSet<String>();
        for (var row : rows) {
            var food = cooking.food(row.recipe()).orElseThrow(() -> new AssertionError("레시피 없음: " + row.recipe()));
            assertEquals(1, food.buffs().size(), row.recipe() + " 버프 수");
            var buff = food.buffs().get(0);
            assertEquals(ID_OF.get(row.description()), buff.id(), row.recipe() + " 버프 ID (" + row.description() + ")");
            assertEquals(row.minutes(), buff.minutes(), row.recipe() + " 지속(분)");
            assertEquals(row.farmLimit() == 0 ? null : (Integer) row.farmLimit(), buff.uses(), row.recipe() + " 농사 한도");
            // 설명문에서 읽은 효과·수치가 vitals.yml 버프 종류와 같다
            var kind = vitals.buffs().get(buff.id());
            assertNotNull(kind, buff.id());
            assertEquals(effectOf(row.description()), kind.effect(), row.description());
            assertEquals(lastNumber(row.description()), kind.value(), 1e-9, row.description());
            covered.add(row.recipe());
        }
        var withBuff = cooking.foods().entrySet().stream().filter(e -> !e.getValue().buffs().isEmpty())
                .map(Map.Entry::getKey).collect(java.util.stream.Collectors.toSet());
        assertEquals(covered, withBuff, "옛 행에 없던 버프가 새로 생기거나 빠지지 않았다");
        cooking.validateBuffs(vitals.buffs().keySet());
    }

    @Test
    void farmBuffsKeepCellLimitsOnly() {
        var cooking = CookingConfig.load(bundled("cooking.yml"));
        cooking.foods().values().forEach(food -> food.buffs().forEach(buff -> {
            if (buff.id().startsWith("extra_farm_")) {
                assertNotNull(buff.uses(), "농사 버프는 칸 한도가 있다 (COOK-REQ-040)");
            } else {
                assertNull(buff.uses(), buff.id() + "는 횟수 한도가 없다");
            }
        }));
        // 농어 8·잉어 24·연어 48칸, 준2급 +3.5%p / 2급 정식 +6%p
        assertEquals(8, cooking.food("perch_braised_beans").orElseThrow().buffs().get(0).uses());
        assertEquals(24, cooking.food("carp_braised_beans").orElseThrow().buffs().get(0).uses());
        assertEquals(48, cooking.food("salmon_braised_beans").orElseThrow().buffs().get(0).uses());
        assertEquals("extra_farm_60", cooking.food("perch_braised_beans_set").orElseThrow().buffs().get(0).id());
        assertEquals(8, cooking.food("perch_braised_beans_set").orElseThrow().buffs().get(0).uses());
    }

    @Test
    void grilledMeatKeepsVitalsValuesAndIsNotAppliedTwice() {
        // C-2: 구운 고기는 vitals.yml(12/15/18)을 유지한다. cooking.yml 값은 데이터로만 두고 섭취에서는 뺀다
        var cooking = CookingConfig.load(bundled("cooking.yml"));
        var vitals = VitalsConfig.load(bundled("vitals.yml"));
        var restore = new HashSet<String>();
        var hungerOf = new java.util.HashMap<String, Integer>();
        vitals.vitals().forEach(rule -> {
            restore.addAll(rule.restore().keySet());
            if (rule.id().equals("hunger")) {
                hungerOf.putAll(rule.restore());
            }
        });
        assertEquals(12, hungerOf.get("shktown:slaughter_cooked_chicken"));
        assertEquals(15, hungerOf.get("shktown:slaughter_cooked_pork"));
        assertEquals(18, hungerOf.get("shktown:slaughter_cooked_beef"));
        var overlap = new HashSet<>(cooking.meals().keySet());
        overlap.retainAll(restore);
        assertEquals(java.util.Set.of("shktown:slaughter_cooked_chicken", "shktown:slaughter_cooked_pork",
                "shktown:slaughter_cooked_beef"), overlap, "겹치는 아이템은 구운 고기 3종뿐");
        var meals = cooking.mealsExcept(restore);
        assertTrue(Collections.disjoint(meals.keySet(), restore));
        assertEquals(cooking.meals().size() - 3, meals.size());
    }

    @Test
    void bowlsAreReturnedOnlyForRecipesThatConsumeOne() {
        var cooking = CookingConfig.load(bundled("cooking.yml"));
        var meals = cooking.meals();
        // 정식(세트)은 그릇이 들어가고 음료·통조림 가공품은 그릇이 없다
        assertTrue(meals.get("shktown:cooking_perch_braised_beans_set").bowl());
        assertEquals(cooking.eating().bowlItem(), "shktown:crafting_ceramic_bowl");
        assertEquals(90, cooking.eating().bowlReturnPercent());
        assertEquals("shktown:recycling_empty_tin", cooking.eating().returns().get("shktown:cooking_canned_beans").item());
        long bowlFoods = meals.values().stream().filter(CookingConfig.Meal::bowl).count();
        assertTrue(bowlFoods > 0 && bowlFoods < meals.size(), "그릇 음식 수 " + bowlFoods);
    }

    @Test
    void hungerAndThirstStayWithinBounds() {
        var cooking = CookingConfig.load(bundled("cooking.yml"));
        cooking.foods().values().forEach(f -> {
            assertTrue(f.hunger() >= -100 && f.hunger() <= 100);
            assertTrue(f.thirst() >= -100 && f.thirst() <= 100);
        });
    }

    @Test
    void unknownBuffIdIsAStartupError() {
        var cooking = CookingConfig.load(bundled("cooking.yml"));
        var error = assertThrows(IllegalArgumentException.class, () -> cooking.validateBuffs(java.util.Set.of("extra_wood_35")));
        assertTrue(error.getMessage().contains("vitals.yml buffs에 없는"), error.getMessage());
    }

    @Test
    void breakProtectionDurationStaysMarkedAsProposal() throws Exception {
        // COOK-REQ-042: 파괴 방지 10분은 [적용안]. 설정 파일에 표시가 남아 있어야 한다
        var stream = Objects.requireNonNull(CookingBuffsTest.class.getResourceAsStream("/cooking.yml"));
        var lines = new String(stream.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
        int protect = 0;
        for (var line : lines) {
            if (line.contains("id: protect_")) {
                protect++;
                assertTrue(line.contains("[적용안]"), line);
            }
        }
        assertEquals(5, protect, "파괴 방지 음식 행 수");
    }

    private static BuffEffect effectOf(String description) {
        return EFFECT_OF_PREFIX.entrySet().stream().filter(e -> description.startsWith(e.getKey()))
                .map(Map.Entry::getValue).findFirst().orElseThrow(() -> new AssertionError(description));
    }

    private static double lastNumber(String description) {
        var matcher = Pattern.compile("[0-9]+(?:\\.[0-9]+)?").matcher(description);
        String last = null;
        while (matcher.find()) {
            last = matcher.group();
        }
        return Double.parseDouble(Objects.requireNonNull(last));
    }
}
