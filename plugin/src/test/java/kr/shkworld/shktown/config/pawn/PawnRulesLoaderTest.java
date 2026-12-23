package kr.shkworld.shktown.config.pawn;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.*;

/** 기본 pawnshop.yml이 전당포 기획서(12-02/03) 수치와 같은지. */
class PawnRulesLoaderTest {
    private YamlConfiguration bundled() throws Exception {
        try (var reader = new InputStreamReader(Objects.requireNonNull(getClass().getResourceAsStream("/pawnshop.yml")),
                StandardCharsets.UTF_8)) {
            return YamlConfiguration.loadConfiguration(reader);
        }
    }

    @Test
    void bundledRulesMatchThePlan() throws Exception {
        var rules = PawnRulesLoader.load(bundled());
        assertEquals(8, rules.prices().size(), "정상 도난품 8종");
        assertEquals(20_000, rules.prices().get("shktown:recycling_battery"));
        assertEquals(80_000, rules.prices().get("shktown:recycling_camera"));
        assertFalse(rules.prices().containsKey("shktown:recycling_broken_camera"), "고장품 제외");

        var small = rules.cash().get("shktown:theft_cash_small");
        var medium = rules.cash().get("shktown:theft_cash_medium");
        assertEquals(16, small.principals().size());
        assertEquals(9, medium.principals().size());
        assertEquals(160_000, small.payout(200_000));
        assertEquals(200_000, medium.payout(250_000), "기획서 예시: 25만 → 20만");
        assertEquals(100_000, medium.principals().getFirst().value(), "중형 최소 원금 10만 (D-014: 전당포 표 그대로)");
        double smallMean = small.principals().stream().mapToDouble(r -> r.value() * r.percent() / 100).sum();
        assertEquals(96_500, smallMean, 1e-6);

        var bag = rules.appraisals().get("shktown:theft_vinyl_bag");
        var goods = bag.independent().stream().filter(p -> !p.item().equals("shktown:mod_booster")).toList(); // 촉진제는 임시로 더한 줄
        assertEquals(8, goods.size(), "통조림이 황도·꽁치 두 줄이 됐다 (POL-103)");
        assertEquals(22, goods.stream().mapToInt(p -> p.rolls()).sum(), "총 판정 22회 (통조림 3회가 두 품목 3회씩)");
        assertEquals(60.0, bag.independent().stream().filter(p -> p.item().startsWith("shktown:facility_") && p.item().endsWith("_can"))
                .mapToDouble(p -> p.percent() * p.rolls()).sum(), 1e-9, "통조림 기대 개수는 옛 20%x3과 같다");
        var smallGoods = rules.appraisals().get("shktown:theft_small_goods");
        var mediumGoods = rules.appraisals().get("shktown:theft_medium_goods");
        assertEquals(1, smallGoods.draws());
        assertEquals(2, mediumGoods.draws());
        assertTrue(smallGoods.table().stream().anyMatch(r -> r.value() == null && r.percent() == 15), "소형 꽝 15%");
        assertTrue(mediumGoods.table().stream().noneMatch(r -> r.value() == null), "중형은 꽝 없음");
        var cans = smallGoods.table().stream().filter(r -> r.value() != null && r.value().item().startsWith("shktown:facility_") && r.value().item().endsWith("_can")).toList();
        assertEquals(java.util.List.of("shktown:facility_peach_can", "shktown:facility_saury_can"),
                cans.stream().map(r -> r.value().item()).toList(), "황도·꽁치 통조림");
        assertTrue(cans.stream().allMatch(r -> r.value().amount() == 5), "통조림 5개");
        assertEquals(5.0, cans.stream().mapToDouble(r -> r.percent()).sum(), 1e-9, "통조림 당첨 합 5%는 그대로");
        assertEquals(100.0, smallGoods.table().stream().mapToDouble(r -> r.percent()).sum(), 1e-9, "소형 도난품 표 합 100%");
    }

    @Test
    void bundledAppraisalMatchesTheDesign() throws Exception {
        // 전당포 기획서 12-18 3.라·마 (확정): 대리 500원, 3초, 돋보기 5개 1,000원, 대상별 성공·파괴율
        var yaml = bundled();
        var appraisal = PawnRulesLoader.loadAppraisal(yaml, PawnRulesLoader.load(yaml));
        assertEquals("shktown:crafting_magnifier", appraisal.magnifierItem());
        assertEquals(500, appraisal.proxyFee());
        assertEquals(3, appraisal.seconds(), 1e-9);
        assertEquals(1, appraisal.failureXp());
        assertEquals(new kr.shkworld.shktown.core.pawn.AppraisalRules.Bundle(5, 1000), appraisal.shop());
        assertEquals(new kr.shkworld.shktown.core.pawn.AppraisalRules.Odds(70, 10, 30, 2),
                appraisal.odds().get("shktown:theft_vinyl_bag"));
        assertEquals(new kr.shkworld.shktown.core.pawn.AppraisalRules.Odds(65, 15, 35, 3),
                appraisal.odds().get("shktown:theft_small_goods"));
        assertEquals(new kr.shkworld.shktown.core.pawn.AppraisalRules.Odds(60, 20, 40, 4),
                appraisal.odds().get("shktown:theft_medium_goods"));

        var missing = bundled();
        missing.set("appraisal.targets.shktown:theft_vinyl_bag", null);
        assertThrows(IllegalArgumentException.class, () -> PawnRulesLoader.loadAppraisal(missing, PawnRulesLoader.load(missing)));
        var over = bundled();
        over.set("appraisal.targets.shktown:theft_small_goods.success", 120);
        assertThrows(IllegalArgumentException.class, () -> PawnRulesLoader.loadAppraisal(over, PawnRulesLoader.load(over)));
    }

    @Test
    void malformedValuesAreRejected() throws Exception {
        var price = bundled();
        price.set("prices.shktown:recycling_usb", "3만");
        assertThrows(IllegalArgumentException.class, () -> PawnRulesLoader.load(price));
        var sum = bundled();
        sum.set("cash", null);
        sum.set("cash.x.payout-percent", 80);
        sum.set("cash.x.principals", java.util.List.of(java.util.Map.of("amount", 1000, "percent", 50)));
        var error = assertThrows(IllegalArgumentException.class, () -> PawnRulesLoader.load(sum));
        assertTrue(error.getMessage().contains("cash.x"), error.getMessage());
        var fraction = bundled();
        fraction.set("appraisals.shktown:theft_vinyl_bag.independent",
                java.util.List.of(java.util.Map.of("item", "a", "percent", 10, "rolls", 1.5)));
        assertThrows(IllegalArgumentException.class, () -> PawnRulesLoader.load(fraction));
    }
}
