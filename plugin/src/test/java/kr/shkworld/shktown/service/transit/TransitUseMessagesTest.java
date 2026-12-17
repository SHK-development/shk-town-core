package kr.shkworld.shktown.service.transit;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import kr.shkworld.shktown.core.transit.TaxiWait;
import kr.shkworld.shktown.message.Messages;
import org.junit.jupiter.api.Test;

class TransitUseMessagesTest {
    private static final Messages MESSAGES = Messages.defaults();

    @Test
    void everyTaxiWaitCancelReasonHasAMessage() {
        // 목적: 대기 취소 사유를 새로 더하고 문구를 빠뜨리면 플레이어가 아무 안내 없이 취소되는 것을 잡는다.
        for (var result : TaxiWait.Result.values()) {
            if (result.cancelled()) {
                assertTrue(MESSAGES.keys().contains("transit-use.taxi-cancel." + result.key()), "취소 문구 없음: " + result);
            }
        }
    }

    @Test
    void playerFlowMessagesExist() {
        for (var key : List.of("players-only", "usage", "not-here", "in-use", "taxi-wait", "taxi-countdown", "list-header",
                "list-line", "list-line-undecided", "list-more")) {
            assertTrue(MESSAGES.keys().contains("transit-use." + key), "문구 없음: " + key);
        }
    }

    @Test
    void alphaEventKindsFollowTheCollectionRule() {
        // 알파 데이터 kind는 소문자·숫자·밑줄 24자 이하 (docs/specs/core/alpha-data.md)
        for (var kind : List.of(TransitUse.EVENT_RIDE, TransitUse.EVENT_REFUSED, TransitUse.EVENT_CANCEL)) {
            assertTrue(kind.matches("[a-z0-9_]{1,24}"), kind);
        }
    }
}
