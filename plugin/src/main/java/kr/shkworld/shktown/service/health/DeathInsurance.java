package kr.shkworld.shktown.service.health;

import java.util.UUID;

/**
 * 생명보험(의료보험, POL-045) 훅: true면 그 사망의 페널티를 면제한다. 서버는 {@code LifeInsurance.consume}을 넘긴다
 * (보험 1개 소모). {@link #NONE}은 테스트·보험 없음용. 메인 스레드에서 부른다.
 */
@FunctionalInterface
public interface DeathInsurance {
    DeathInsurance NONE = player -> false;

    boolean covers(UUID player);
}
