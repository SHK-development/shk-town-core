package kr.shkworld.shktown.core.market;

import kr.shkworld.shktown.core.market.MarketProtection.Status;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 상점 보호 기능 상태와 운영 시작 조건 (market.md MARKET-DEC-007). */
class MarketProtectionTest {
    @Test
    void startupRequiresSupportedVersionAndVault() {
        assertTrue(MarketProtection.startupProblem("5.4.0", List.of("5.4.0"), true).isEmpty());
        assertTrue(MarketProtection.startupProblem("5.2.2", List.of("5.4.0"), true).orElseThrow().contains("5.2.2"));
        assertTrue(MarketProtection.startupProblem(null, List.of("5.4.0"), true).isPresent());
        assertTrue(MarketProtection.startupProblem("5.4.0", List.of("5.4.0"), false).orElseThrow().contains("Vault"));
    }

    @Test
    void failedProtectionAdmitsOnlyBypassAndNeverGuardsTrades() {
        var failed = MarketProtection.failed("버전 불일치");
        assertFalse(failed.admits(false));
        assertTrue(failed.admits(true), "bypass는 점검용 접속만");
        assertFalse(failed.guarding(), "bypass 여부와 무관하게 거래는 취소");
        assertFalse(failed.healthy());

        var active = MarketProtection.active();
        assertTrue(active.admits(false));
        assertTrue(active.guarding());
        assertTrue(MarketProtection.notRequired().admits(false));
    }

    @Test
    void failedProtectionStillRegistersTheCancellingGuard() {
        // 회귀(S8 G8): 시작 시 보호 실패이면 리스너를 등록하지 않아 bypass 계정의 구매가 실제로 완료되었다.
        var failed = MarketProtection.failed("버전 불일치");
        assertTrue(failed.needsGuard(), "FAILED여도 취소 리스너는 등록");
        assertFalse(failed.guarding(), "등록된 리스너는 모든 거래를 취소");
        assertTrue(MarketProtection.active().needsGuard());
        assertFalse(MarketProtection.notRequired().needsGuard(), "UltimateShop이 없으면 등록할 대상이 없음");
    }

    @Test
    void runtimeFailureLatchesUntilRestart() {
        var protection = MarketProtection.active();
        assertTrue(protection.fail("리스너 해제"));
        assertFalse(protection.fail("다른 이유"), "처음 실패만 보고");
        assertEquals(Status.FAILED, protection.status());
        assertEquals("리스너 해제", protection.failure());
        assertFalse(protection.admits(false));
    }

    @Test
    void runtimeProblems() {
        assertTrue(MarketProtection.runtimeProblem(true, true, true).isEmpty());
        assertTrue(MarketProtection.runtimeProblem(false, false, true).isEmpty(), "UltimateShop이 없으면 보호할 상점도 없음");
        assertTrue(MarketProtection.runtimeProblem(true, false, true).isPresent(), "재로드·새 설치");
        assertTrue(MarketProtection.runtimeProblem(true, true, false).isPresent(), "리스너 해제");
    }
}
