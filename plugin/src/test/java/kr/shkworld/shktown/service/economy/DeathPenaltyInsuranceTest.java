package kr.shkworld.shktown.service.economy;

import kr.shkworld.shktown.service.health.DeathInsurance;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 의료보험(POL-045, 크레딧 §3.마 c.사·e.라): 보험이 있으면 1개 소모로 면제, 없으면 일반 페널티, 페널티 0%면 소모하지 않는다. */
class DeathPenaltyInsuranceTest {
    private static final UUID PLAYER = UUID.randomUUID();

    private record Stub(boolean covers, AtomicInteger asked) implements DeathInsurance {
        Stub(boolean covers) {
            this(covers, new AtomicInteger());
        }

        @Override
        public boolean covers(UUID player) {
            asked.incrementAndGet();
            return covers;
        }
    }

    @Test
    void insuredDeathIsExempt() {
        var insurance = new Stub(true);
        assertEquals(DeathPenaltyService.Step.INSURED, DeathPenaltyService.decide(new BigDecimal("5"), insurance, PLAYER));
        assertEquals(1, insurance.asked().get(), "보험은 한 번만 소모를 시도한다");
    }

    @Test
    void uninsuredDeathIsCharged() {
        assertEquals(DeathPenaltyService.Step.CHARGE, DeathPenaltyService.decide(new BigDecimal("5"), new Stub(false), PLAYER));
    }

    @Test
    void zeroPercentDoesNotConsumeInsurance() {
        var insurance = new Stub(true);
        assertEquals(DeathPenaltyService.Step.NONE, DeathPenaltyService.decide(BigDecimal.ZERO, insurance, PLAYER));
        assertEquals(0, insurance.asked().get(), "페널티가 없으면 보험을 쓰지 않는다");
    }
}
