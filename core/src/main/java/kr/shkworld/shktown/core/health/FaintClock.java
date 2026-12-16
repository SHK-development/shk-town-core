package kr.shkworld.shktown.core.health;

import java.util.Objects;

/**
 * 기절 제한시간 (의료대원 기획서 3.바 ②·③). 시간은 밀리초.
 * <ul>
 *   <li>기절할 때 활동 구급대원이 있으면 {@code withMedics}(10분), 없으면 {@code withoutMedics}(5분).</li>
 *   <li>짧은 쪽으로 시작한 뒤 구급대원이 와도 늘리지 않는다.</li>
 *   <li>긴 쪽으로 시작했는데 활동 구급대원이 모두 사라지면 기절 시점부터 짧은 쪽으로 다시 센다. 남은 시간이 {@code minGrace}(1분)
 *       미만이면(이미 짧은 쪽을 넘긴 경우 포함) 그 순간부터 {@code minGrace}를 준다. 이 단축은 한 번만 한다.</li>
 * </ul>
 * 응급구조 중 차감 중지(3.바 e)는 응급구조(공무직 작업)와 함께 붙인다.
 */
public final class FaintClock {
    private final FaintRules rules;
    private final long start;
    private long limit;
    private boolean reduced;

    private FaintClock(FaintRules rules, long start, long limit) {
        this.rules = rules;
        this.start = start;
        this.limit = limit;
    }

    public static FaintClock start(FaintRules rules, long now, int activeMedics) {
        Objects.requireNonNull(rules);
        return new FaintClock(rules, now, activeMedics > 0 ? rules.withMedicsMillis() : rules.withoutMedicsMillis());
    }

    /**
     * 서버 정지·크래시 뒤 다음 접속에서 기절을 이어 간다 (PM 판단 2026-12-16, 결정 ③ 취지 해석): 저장된 남은 시간 그대로
     * 지금부터 다시 센다. 서버가 꺼져 있던 시간은 빼지 않는다. 구급대원 수에 따른 단축은 이미 반영된 값이라 다시 하지 않는다.
     */
    public static FaintClock resume(FaintRules rules, long now, long remainingMillis) {
        Objects.requireNonNull(rules);
        var clock = new FaintClock(rules, now, Math.max(0, remainingMillis));
        clock.reduced = true;
        return clock;
    }

    /** 활동 구급대원이 0명이 됐다 (모두 AFK·퇴근). */
    public void medicsGone(long now) {
        if (reduced || limit != rules.withMedicsMillis()) {
            return;
        }
        reduced = true;
        long elapsed = Math.max(0, now - start);
        limit = rules.withoutMedicsMillis();
        if (limit - elapsed < rules.minGraceMillis()) {
            limit = elapsed + rules.minGraceMillis();
        }
    }

    public long remainingMillis(long now) {
        return Math.max(0, start + limit - now);
    }

    public boolean expired(long now) {
        return remainingMillis(now) == 0;
    }

    public long limitMillis() {
        return limit;
    }
}
