package kr.shkworld.shktown.core.vitals;

import java.util.UUID;

/** 판정 시점에 버프 값을 읽는 창구 (요리 명세 COOK-REQ-040~045). 메인 스레드에서 부른다. */
public interface BuffLookup {
    /** 버프가 없는 환경(능력치 기능이 꺼졌거나 테스트). */
    BuffLookup NONE = new BuffLookup() {
        @Override
        public double total(UUID player, BuffEffect effect) {
            return 0;
        }

        @Override
        public void spendUse(UUID player, BuffEffect effect) {
        }
    };

    /**
     * 지금 켜진 그 효과 버프 값의 합. 같은 종류·다른 수치는 겹치는 동안 더해진다 (COOK-REQ-045). 없으면 0.
     */
    double total(UUID player, BuffEffect effect);

    /**
     * 횟수 한도가 있는 그 효과 버프를 각각 한 번 쓴다 (농사 한도 칸, COOK-REQ-040: 성공 여부와 관계없이 칸마다 차감).
     * 한도가 없는 버프는 그대로 둔다.
     */
    void spendUse(UUID player, BuffEffect effect);
}
