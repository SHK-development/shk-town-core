package kr.shkworld.shktown.core.workbench;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 제작 도면 규칙 (CRAFT-REQ-014·017): 성공 소모, 실패 시 기회 차감, 0이면 파괴, 보호권. */
class BlueprintsTest {
    private static final List<Blueprints.Candidate> BAG = List.of(
            new Blueprints.Candidate(7, 3), new Blueprints.Candidate(2, 1), new Blueprints.Candidate(4, 1),
            new Blueprints.Candidate(9, 2));

    @Test
    void fewestFirstPicksLowestChancesThenEarliestSlot() {
        assertEquals(new Blueprints.Candidate(2, 1), Blueprints.select(BAG, Blueprints.Pick.FEWEST_FIRST).orElseThrow());
    }

    @Test
    void mostFirstPicksHighestChances() {
        assertEquals(new Blueprints.Candidate(7, 3), Blueprints.select(BAG, Blueprints.Pick.MOST_FIRST).orElseThrow());
    }

    @Test
    void noCandidateMeansNoBlueprint() {
        assertTrue(Blueprints.select(List.of(), Blueprints.Pick.FEWEST_FIRST).isEmpty());
    }

    @Test
    void successConsumesBlueprintWhateverTheChancesAndNeverSpendsTicket() {
        assertInstanceOf(Blueprints.Use.Consumed.class, Blueprints.apply(3, true, false));
        assertInstanceOf(Blueprints.Use.Consumed.class, Blueprints.apply(1, true, true), "성공에는 보호권을 쓰지 않는다");
    }

    @Test
    void failureLowersChancesByOne() {
        assertEquals(new Blueprints.Use.Lowered(2), Blueprints.apply(3, false, false));
        assertEquals(new Blueprints.Use.Lowered(1), Blueprints.apply(2, false, false));
    }

    @Test
    void failureOnLastChanceDestroysBlueprint() {
        assertInstanceOf(Blueprints.Use.Destroyed.class, Blueprints.apply(1, false, false));
    }

    @Test
    void protectionKeepsChancesEvenOnLastChance() {
        assertInstanceOf(Blueprints.Use.Protected.class, Blueprints.apply(1, false, true));
        assertInstanceOf(Blueprints.Use.Protected.class, Blueprints.apply(3, false, true));
    }

    @Test
    void blueprintWithoutChancesIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> Blueprints.apply(0, false, false));
    }

    @Test
    void rulesAndPickParsingAreValidated() {
        assertThrows(IllegalArgumentException.class, () -> new Blueprints.Rules(0, Blueprints.Pick.FEWEST_FIRST, "x"));
        assertThrows(IllegalArgumentException.class, () -> new Blueprints.Rules(3, Blueprints.Pick.FEWEST_FIRST, " "));
        assertEquals(Blueprints.Pick.MOST_FIRST, Blueprints.Pick.ofCode("Most-First"));
        assertThrows(IllegalArgumentException.class, () -> Blueprints.Pick.ofCode("random"));
    }
}
