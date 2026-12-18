package kr.shkworld.shktown.listener.pawn;

import org.bukkit.Location;
import org.bukkit.event.block.Action;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 감정 중 순간이동 판별: 이동 잠금이 넉백을 되돌리는 순간이동은 취소 사유가 아니다 (QA L2 결함 B). */
class AppraisalSessionsTest {
    private static final Location ANCHOR = new Location(null, 10.5, 64, -3.5);

    @Test
    void lockCorrectionBackToAnchorIsNotACancel() {
        // 목적: 넉백·물살로 밀린 뒤 이동 잠금이 제자리로 되돌리는 순간이동(낙하 중 포함)을 체포 대용 취소로 오인하지 않는다.
        assertTrue(AppraisalSessions.returnsToAnchor(ANCHOR.clone(), ANCHOR));
        assertTrue(AppraisalSessions.returnsToAnchor(new Location(null, 10.7, 64, -3.3), ANCHOR));
        assertTrue(AppraisalSessions.returnsToAnchor(new Location(null, 10.5, 61, -3.5), ANCHOR), "낙하는 허용");
    }

    @Test
    void realTeleportElsewhereCancels() {
        // 목적: 다른 자리·위쪽·없는 시작 자리로의 순간이동은 그대로 취소한다.
        assertFalse(AppraisalSessions.returnsToAnchor(new Location(null, 11.1, 64, -3.5), ANCHOR));
        assertFalse(AppraisalSessions.returnsToAnchor(new Location(null, 10.5, 66, -3.5), ANCHOR));
        assertFalse(AppraisalSessions.returnsToAnchor(new Location(null, 10.5, 64, -3.5), null));
        assertFalse(AppraisalSessions.returnsToAnchor(null, ANCHOR));
    }

    @Test
    void 돋보기는_쓰는_블록을_웅크리지_않고_누르면_블록에_넘긴다() {
        assertTrue(AppraisalSessions.opensAppraisal(Action.RIGHT_CLICK_AIR, false, false));
        assertFalse(AppraisalSessions.opensAppraisal(Action.RIGHT_CLICK_BLOCK, true, false)); // 상자 열기
        assertTrue(AppraisalSessions.opensAppraisal(Action.RIGHT_CLICK_BLOCK, true, true)); // 웅크려 상자: 감정
        assertTrue(AppraisalSessions.opensAppraisal(Action.RIGHT_CLICK_BLOCK, false, false)); // 돌 등: 감정
        assertFalse(AppraisalSessions.opensAppraisal(Action.LEFT_CLICK_AIR, false, false));
        assertFalse(AppraisalSessions.opensAppraisal(Action.PHYSICAL, true, true));
    }
}
