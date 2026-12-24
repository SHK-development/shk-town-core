package kr.shkworld.shktown.core.health;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 치료 아이템 규칙 (VITAL-REQ-005~007). 값은 health.yml 기본값(붕대 20/10초, 구급상자 40/10초, 주사기 60, 119 전부)이다. */
class HealingSessionTest {
    private static final int MAX = 100;
    private static final double SEC = 20; // 틱

    private static HealingRules rules() {
        return new HealingRules(100, Map.of(
                "bandage", new HealingKind("bandage", new HealRule(0.7, 20, 10), 4),
                "first_aid_kit", new HealingKind("first_aid_kit", new HealRule(0.7, 40, 10), 8),
                "syringe", new HealingKind("syringe", new HealRule(1.0, 60, 0), 4),
                "ems_syringe", new HealingKind("ems_syringe", new HealRule(1.0, -1, 0), 4)));
    }

    private final HealingSession session = new HealingSession(rules());

    private HealingSession.Completed use(String kind, double health, long startTick) {
        assertEquals(HealingSession.StartResult.STARTED, session.start(kind, health, MAX, startTick));
        var done = session.poll(startTick + (long) (rules().kind(kind).orElseThrow().useSeconds() * SEC), health, MAX);
        return (HealingSession.Completed) done.orElseThrow();
    }

    @Test
    void 체력이_70이면_붕대를_쓸_수_없고_상태도_바뀌지_않는다() {
        assertEquals(HealingSession.StartResult.NOT_NEEDED, session.start("bandage", 70, MAX, 0));
        assertEquals(HealingSession.StartResult.NOT_NEEDED, session.start("first_aid_kit", 85, MAX, 0));
        assertTrue(session.idle());
    }

    @Test
    void 붕대는_4초_뒤_완료되고_그_전에는_완료되지_않는다() {
        session.start("bandage", 50, MAX, 100);
        assertTrue(session.poll(100 + 79, 50, MAX).isEmpty());
        assertTrue(session.using());
        var done = (HealingSession.Completed) session.poll(100 + 80, 50, MAX).orElseThrow();
        assertEquals("bandage", done.kind());
        assertFalse(session.using());
        assertTrue(session.healing());
        assertTrue(session.poll(100 + 81, 50, MAX).isEmpty(), "완료는 한 번만");
    }

    @Test
    void 진행_막대는_쓰는_동안과_지속_회복_동안_차오른다() {
        assertTrue(session.progress(0).isEmpty());
        session.start("bandage", 50, MAX, 100);
        var half = session.progress(140).orElseThrow();
        assertTrue(half.using());
        assertEquals(0.5, half.ratio(), 1e-9);
        assertEquals(2, half.remainingSeconds(), 1e-9);

        session.poll(180, 50, MAX);
        session.advance(50, 2.5, MAX);
        var healing = session.progress(180).orElseThrow();
        assertFalse(healing.using());
        assertEquals(0.25, healing.ratio(), 1e-9);
        assertEquals(7.5, healing.remainingSeconds(), 1e-9);
    }

    @Test
    void 틱마다_나눠_회복해도_상한에_정확히_멈추고_다시_쓸_수_없다() {
        use("bandage", 50, 0);
        double health = 50;
        for (int i = 0; i < 200; i++) {
            health = session.advance(health, 0.05, MAX);
        }
        assertEquals(70.0, health, 0.0, "부동소수 누적으로 69.9999…에 멈추면 붕대가 효과 없이 소모된다");
        assertFalse(session.healing());
        assertEquals(HealingSession.StartResult.NOT_NEEDED, session.start("bandage", health, MAX, 300));
        assertEquals(HealingSession.StartResult.NOT_NEEDED, session.start("bandage", 70 - 1e-12, MAX, 300));
    }

    @Test
    void 붕대는_초당_2씩_10초_동안_20을_회복한다() {
        use("bandage", 30, 0);
        double health = 30;
        for (int i = 0; i < 10; i++) {
            health = session.advance(health, 1, MAX);
        }
        assertEquals(50, health, 1e-6);
        assertFalse(session.healing());
    }

    @Test
    void 구급상자는_초당_4씩_40을_회복한다() {
        use("first_aid_kit", 20, 0);
        double health = session.advance(20, 3, MAX);
        assertEquals(32, health, 1e-6);
        health = session.advance(health, 7, MAX);
        assertEquals(60, health, 1e-6);
        assertFalse(session.healing());
    }

    @Test
    void 지속_회복은_70에서_멈추고_남은_시간을_이월하지_않는다() {
        use("first_aid_kit", 60, 0);
        double health = session.advance(60, 1, MAX);
        assertEquals(64, health, 1e-6);
        health = session.advance(health, 5, MAX);
        assertEquals(70, health, 1e-6);
        assertFalse(session.healing(), "상한에 닿으면 남은 시간과 함께 지운다");
        assertEquals(70, session.advance(70, 5, MAX), 1e-6);
    }

    @Test
    void 붕대와_구급상자가_겹친_구간은_초당_6이다() {
        use("bandage", 10, 0);
        double health = session.advance(10, 1, MAX); // 붕대만 1초: 12
        assertEquals(12, health, 1e-6);
        assertEquals(HealingSession.StartResult.STARTED, session.start("first_aid_kit", health, MAX, 100));
        var done = session.poll(100 + 160, health, MAX);
        assertTrue(done.isPresent());
        // 붕대 남은 9초, 구급상자 10초: 겹침 9초는 6씩, 그 뒤 1초는 구급상자 4
        assertEquals(66, session.advance(health, 9, MAX), 1e-6, "겹친 9초는 초당 6");
        assertEquals(1, session.status(0).overTimeRemainingSeconds().get("first_aid_kit"), 1e-6);
        assertFalse(session.status(0).overTimeRemainingSeconds().containsKey("bandage"));
    }

    @Test
    void 겹친_구간_합계_붕대_20과_구급상자_40이_모두_들어간다() {
        use("bandage", 0, 0);
        session.start("first_aid_kit", 0, MAX, 0);
        session.poll(160, 0, MAX);
        // 붕대 10초 + 구급상자 10초가 같은 시각에 시작: 10초 동안 초당 6 = 60이지만 70 상한 전에 끝난다
        assertEquals(60, session.advance(0, 10, MAX), 1e-6);
        assertFalse(session.healing());
    }

    @Test
    void 체력_65에서_두_효과가_겹치면_첫_1초에_5만_회복하고_둘_다_사라진다() {
        use("bandage", 65, 0);
        session.start("first_aid_kit", 65, MAX, 0);
        session.poll(160, 65, MAX);
        double health = session.advance(65, 1, MAX);
        assertEquals(70, health, 1e-6);
        assertFalse(session.healing());
        assertTrue(session.status(0).overTimeRemainingSeconds().isEmpty());
    }

    @Test
    void 같은_아이템을_다시_쓰면_남은_시간에_10초를_더한다() {
        use("bandage", 0, 0);
        session.advance(0, 4, MAX); // 남은 6초
        session.start("bandage", 8, MAX, 1000);
        session.poll(1000 + 80, 8, MAX);
        assertEquals(16, session.status(0).overTimeRemainingSeconds().get("bandage"), 1e-6);
        assertEquals(2, session.status(0).perSecond(), 1e-6, "같은 아이템은 초당 회복량이 늘지 않는다");
    }

    @Test
    void 구급상자_7초째_기절하면_사용이_취소되고_지속_회복이_모두_사라진다() {
        use("bandage", 10, 0);
        assertEquals(HealingSession.StartResult.STARTED, session.start("first_aid_kit", 10, MAX, 1000));
        assertTrue(session.poll(1000 + 140, 10, MAX).isEmpty(), "7초: 아직 사용 중");
        session.faint();
        assertTrue(session.idle());
        assertTrue(session.poll(1000 + 160, 10, MAX).isEmpty(), "기절 뒤에는 완료되지 않는다 (아이템 차감 없음)");
        assertEquals(10, session.advance(10, 5, MAX), 1e-6);
    }

    @Test
    void 사용_취소는_지속_회복을_건드리지_않는다() {
        use("bandage", 10, 0);
        session.start("first_aid_kit", 10, MAX, 500);
        assertTrue(session.cancelUse());
        assertFalse(session.cancelUse());
        assertTrue(session.healing());
        assertTrue(session.poll(500 + 160, 10, MAX).isEmpty());
    }

    @Test
    void 사용_중에는_다른_아이템을_시작할_수_없다() {
        session.start("bandage", 10, MAX, 0);
        assertEquals(HealingSession.StartResult.BUSY, session.start("syringe", 10, MAX, 1));
        assertEquals(HealingSession.StartResult.UNKNOWN, new HealingSession(rules()).start("nothing", 10, MAX, 0));
    }

    @Test
    void 주사기는_지속_회복_중에도_쓰고_70_상한이_없다() {
        use("bandage", 40, 0);
        var done = use("syringe", 40, 1000);
        assertEquals(100, done.health(), 1e-6, "40 + 60");
        assertTrue(session.healing(), "주사기는 지속 회복을 지우지 않는다");
    }

    @Test
    void 주사기는_최대_체력까지만_회복한다() {
        assertEquals(100, use("syringe", 75, 0).health(), 1e-6);
    }

    @Test
    void 구급대원_주사기는_빈_체력_전부를_회복한다() {
        assertEquals(100, use("ems_syringe", 12, 0).health(), 1e-6);
    }

    @Test
    void 지속_회복_상한이_이미_70_넘는_체력에서는_체력을_깎지_않는다() {
        use("bandage", 50, 0);
        assertEquals(90, session.advance(90, 3, MAX), 1e-6);
        assertFalse(session.healing());
    }

    @Test
    void 최대_체력이_늘어도_70_상한은_고정이다() {
        assertEquals(HealingSession.StartResult.NOT_NEEDED, session.start("bandage", 70, 150, 0));
        use("bandage", 60, 0);
        assertEquals(70, session.advance(60, 10, 150), 1e-6);
    }

    @Test
    void 완료_시점에_체력이_이미_70_이상이면_소모_없이_거부한다() {
        session.start("bandage", 60, MAX, 0);
        var result = session.poll(80, 75, MAX).orElseThrow();
        assertEquals(new HealingSession.Rejected("bandage"), result);
        assertTrue(session.idle());
    }

    @Test
    void 상태_조회는_사용_진행과_남은_시간을_돌려준다() {
        session.start("first_aid_kit", 10, MAX, 100);
        var status = session.status(100 + 40);
        assertTrue(status.using());
        assertEquals("first_aid_kit", status.useKind());
        assertEquals(8, status.useSeconds(), 1e-6);
        assertEquals(6, status.useRemainingSeconds(), 1e-6);
        assertFalse(status.healing());
    }
}
