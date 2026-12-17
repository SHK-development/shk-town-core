package kr.shkworld.shktown.core.living.slaughter;

import java.util.Optional;

/**
 * 도축장 입장 판정 (SLTITEM-REQ-002~005, slaughter-ticket-item.md). 판정만 하고 아무것도 바꾸지 않는다.
 *
 * <p>입장 순서는 오늘 입장 횟수 → 예전 DB 도전권 잔액({@code passes}) → 가방의 추가 도전권 아이템이다.
 * 어느 경우에도 동물 입장권은 동물별 장수만큼 따로 쓴다. 추가 도전권은 "입장 횟수"만 더하며 동물 입장권을 대신하지 않는다.
 */
public final class SlaughterEntryPlan {
    private SlaughterEntryPlan() {}

    /** 이번 입장이 쓰는 입장 횟수의 출처. */
    public enum Source {
        /** 오늘 하루 입장 횟수(기본 3회). */
        DAILY,
        /** 예전 DB 추가 도전권 잔액. 새로 쌓지 않으며 아이템보다 먼저 쓴다. */
        LEGACY_PASS,
        /** 가방의 {@code shktown:slaughter_ticket_extra} 아이템 1장. */
        EXTRA_ITEM
    }

    public enum Refusal {
        /** 동물 입장권이 모자란다. 도전권이 있어도 입장할 수 없다. */
        NO_TICKETS,
        /** 오늘 입장 횟수와 도전권을 모두 썼다. */
        NO_ENTRIES
    }

    /**
     * 입장하면 쓰는 것. 동물 입장권은 항상 쓴다.
     *
     * @param animalTickets 차감할 동물 입장권 수 (닭 1·돼지 2·소 3)
     * @param dailyEntries  늘어나는 오늘 입장 횟수 (DAILY일 때만 1, 도전권 입장은 0이라 하루 3회 카운트가 늘지 않는다)
     * @param legacyPasses  차감할 예전 DB 도전권 수 (LEGACY_PASS일 때만 1)
     * @param extraItems    차감할 추가 도전권 아이템 수 (EXTRA_ITEM일 때만 1, 입장 1회당 1장)
     */
    public record Plan(Source source, int animalTickets, int dailyEntries, int legacyPasses, int extraItems) {}

    /** 입장 가능하면 plan, 아니면 이유. 둘 중 하나만 있다. */
    public record Decision(Optional<Plan> plan, Optional<Refusal> refusal) {
        public boolean allowed() {
            return plan.isPresent();
        }
    }

    /**
     * @param animalCost   이 동물의 입장권 수
     * @param animalOwned  가진 동물 입장권 수
     * @param dailyLeft    오늘 남은 입장 횟수 (음수면 0으로 본다)
     * @param legacyPasses 예전 DB 도전권 잔액
     * @param extraItems   가방의 추가 도전권 수
     */
    public static Decision decide(int animalCost, int animalOwned, int dailyLeft, int legacyPasses, int extraItems) {
        if (animalOwned < animalCost) {
            return refused(Refusal.NO_TICKETS);
        }
        if (dailyLeft > 0) {
            return allowed(new Plan(Source.DAILY, animalCost, 1, 0, 0));
        }
        if (legacyPasses > 0) {
            return allowed(new Plan(Source.LEGACY_PASS, animalCost, 0, 1, 0));
        }
        if (extraItems > 0) {
            return allowed(new Plan(Source.EXTRA_ITEM, animalCost, 0, 0, 1));
        }
        return refused(Refusal.NO_ENTRIES);
    }

    /** 표시 값 {@code %shktown_skinning_passes%}: 예전 DB 잔액과 가방 속 추가 도전권의 합 (SLTITEM-REQ-008). */
    public static int displayedPasses(int legacyPasses, int extraItems) {
        return Math.max(0, legacyPasses) + Math.max(0, extraItems);
    }

    private static Decision allowed(Plan plan) {
        return new Decision(Optional.of(plan), Optional.empty());
    }

    private static Decision refused(Refusal refusal) {
        return new Decision(Optional.empty(), Optional.of(refusal));
    }
}
