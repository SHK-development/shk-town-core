package kr.shkworld.shktown.service.health;

import org.bukkit.entity.Player;

/** 가상 사망 페널티 (POLICIES-POL-048 개발자 결정 2026-12-16 ④). 메인 스레드에서 부른다. 접속 종료 중일 수 있다. */
@FunctionalInterface
public interface DeathPenalty {
    DeathPenalty NONE = (player, cause) -> {};

    /** @param cause 기록용 사망 원인 (예: faint-expired, faint-damage, quit-while-fainted, crash-while-fainted) */
    void apply(Player player, String cause);
}
