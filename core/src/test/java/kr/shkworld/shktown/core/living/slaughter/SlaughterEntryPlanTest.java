package kr.shkworld.shktown.core.living.slaughter;

import kr.shkworld.shktown.core.living.slaughter.SlaughterEntryPlan.Refusal;
import kr.shkworld.shktown.core.living.slaughter.SlaughterEntryPlan.Source;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 입장 순서와 동물 입장권 소모 (SLTITEM-AC-001·002·003·005, REQ-002~004·008). */
class SlaughterEntryPlanTest {
    @Test
    void extraItemEntersAfterDailyEntriesAreUsedAndStillConsumesAnimalTicketsWithoutGrowingEntryCount() {
        // AC-001: 동물 입장권 있음 + 오늘 3회 소진 + 도전권 1장
        var decision = SlaughterEntryPlan.decide(3, 3, 0, 0, 1);
        var plan = decision.plan().orElseThrow();
        assertEquals(Source.EXTRA_ITEM, plan.source());
        assertEquals(1, plan.extraItems(), "도전권은 입장 1회당 1장 (소 3장이어도 도전권은 1장)");
        assertEquals(3, plan.animalTickets(), "동물 입장권은 도전권으로 대신하지 않는다");
        assertEquals(0, plan.dailyEntries(), "하루 입장 3회 카운트는 늘지 않는다 (REQ-004)");
        assertEquals(0, plan.legacyPasses());
    }

    @Test
    void extraItemAloneNeverEnters() {
        // AC-002: 동물 입장권 없이 도전권만 있으면 입장 불가
        var decision = SlaughterEntryPlan.decide(1, 0, 0, 0, 5);
        assertFalse(decision.allowed());
        assertEquals(Refusal.NO_TICKETS, decision.refusal().orElseThrow());
        assertEquals(Refusal.NO_TICKETS, SlaughterEntryPlan.decide(3, 2, 0, 4, 5).refusal().orElseThrow(),
                "동물 입장권이 모자라면 예전 잔액·아이템이 있어도 입장 불가");
        assertEquals(Refusal.NO_TICKETS, SlaughterEntryPlan.decide(2, 1, 3, 0, 0).refusal().orElseThrow(),
                "오늘 입장 횟수가 남아도 입장권이 모자라면 불가");
    }

    @Test
    void dailyEntriesComeFirstAndDoNotTouchPassesOrItems() {
        // AC-003: 입장 3회 이내에는 도전권을 소모하지 않는다
        for (int left = 1; left <= 3; left++) {
            var plan = SlaughterEntryPlan.decide(1, 1, left, 4, 7).plan().orElseThrow();
            assertEquals(Source.DAILY, plan.source());
            assertEquals(1, plan.dailyEntries());
            assertEquals(0, plan.legacyPasses());
            assertEquals(0, plan.extraItems());
        }
    }

    @Test
    void legacyBalanceIsSpentBeforeTheItem() {
        // AC-005
        var first = SlaughterEntryPlan.decide(2, 2, 0, 1, 9).plan().orElseThrow();
        assertEquals(Source.LEGACY_PASS, first.source());
        assertEquals(1, first.legacyPasses());
        assertEquals(0, first.extraItems());
        assertEquals(2, first.animalTickets());

        var second = SlaughterEntryPlan.decide(2, 2, 0, 0, 9).plan().orElseThrow();
        assertEquals(Source.EXTRA_ITEM, second.source(), "예전 잔액이 없어진 뒤에야 아이템");
    }

    @Test
    void noEntriesWhenEverythingIsUsed() {
        var decision = SlaughterEntryPlan.decide(1, 10, 0, 0, 0);
        assertFalse(decision.allowed());
        assertEquals(Refusal.NO_ENTRIES, decision.refusal().orElseThrow());
        assertEquals(Refusal.NO_ENTRIES, SlaughterEntryPlan.decide(1, 10, -2, 0, 0).refusal().orElseThrow(),
                "음수 남은 횟수는 0으로 본다");
    }

    @Test
    void exactlyOneOfPlanOrRefusalIsPresent() {
        for (int owned = 0; owned <= 2; owned++) {
            for (int daily = 0; daily <= 1; daily++) {
                for (int passes = 0; passes <= 1; passes++) {
                    for (int items = 0; items <= 1; items++) {
                        var decision = SlaughterEntryPlan.decide(1, owned, daily, passes, items);
                        assertTrue(decision.plan().isPresent() ^ decision.refusal().isPresent());
                    }
                }
            }
        }
    }

    @Test
    void displayedPassesIsLegacyBalancePlusItems() {
        // REQ-008
        assertEquals(7, SlaughterEntryPlan.displayedPasses(2, 5));
        assertEquals(5, SlaughterEntryPlan.displayedPasses(0, 5));
        assertEquals(2, SlaughterEntryPlan.displayedPasses(2, 0));
        assertEquals(0, SlaughterEntryPlan.displayedPasses(-1, 0));
    }
}
