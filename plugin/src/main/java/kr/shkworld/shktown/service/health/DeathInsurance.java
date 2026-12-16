package kr.shkworld.shktown.service.health;

import java.util.UUID;

/**
 * 생명보험(의료보험, POL-045) 훅: 가입자는 사망 페널티를 면제한다. 보험 기능은 아직 없어 기본은 아무도 면제하지 않는다.
 * 보험을 구현하면 이 인터페이스를 구현해 {@code DeathPenaltyService}에 넘긴다. 메인 스레드에서 부른다.
 */
@FunctionalInterface
public interface DeathInsurance {
    DeathInsurance NONE = player -> false;

    boolean covers(UUID player);
}
