package kr.shkworld.shktown.service.health;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 서버 공통 가상 체력 (POLICIES-POL-048, 개발자 확정 2026-12-15·16: 모든 콘텐츠가 100HP 기준의 공통 가상 체력을 쓰고,
 * 바닐라 체력은 판정 기준이 아니며, 실제 Minecraft 사망을 일으키지 않는다). 공통 체력 HUD(POL-058, BetterHud
 * {@code shk_health})는 {@code %shktown_health%}·{@code _current}·{@code _max}로 이 값을 읽는다.
 *
 * <p><b>정해진 것만 구현한다.</b> 일반 기절·사망 조건, 병원 부활 회복량, 사망 페널티, 체력 저장·복구는 미결이다. 그래서
 * <ul>
 *   <li>바닐라 피해를 가상 체력으로 옮기지 않는다 (일반 피해·기절 규칙 미결). 지금 가상 체력을 깎는 곳은 도축 세션뿐이다.</li>
 *   <li>저장하지 않는다 (저장·복구 정책 미결). 기록이 없으면 최대치다.</li>
 * </ul>
 * 값은 메인 스레드가 바꾸고, PlaceholderAPI·BetterHud 스레드는 읽기만 한다.
 */
public final class VirtualHealth {
    public static final int DEFAULT_MAX = 100;

    private final int max;
    /** 최대치가 아닌 플레이어만 둔다. 없으면 최대치. */
    private final Map<UUID, Integer> current = new ConcurrentHashMap<>();

    public VirtualHealth(int max) {
        if (max <= 0) {
            throw new IllegalArgumentException("가상 체력 최대치는 1 이상이어야 합니다: " + max);
        }
        this.max = max;
    }

    public int max() {
        return max;
    }

    public int current(UUID player) {
        return current.getOrDefault(player, max);
    }

    /** 0~최대치로 맞춰 저장한다. */
    public void set(UUID player, int value) {
        int clamped = Math.max(0, Math.min(max, value));
        if (clamped == max) {
            current.remove(player);
        } else {
            current.put(player, clamped);
        }
    }

    /** 접속 종료 등으로 기록을 버린다 (저장 정책 미결: 다음 접속은 최대치). */
    public void forget(UUID player) {
        current.remove(player);
    }

    /** {@code %shktown_<key>%} 값. health = "80/100", health_current = "80", health_max = "100". 그 밖은 빈 값. */
    public String placeholder(UUID player, String key) {
        return switch (key) {
            case "health" -> current(player) + "/" + max;
            case "health_current" -> String.valueOf(current(player));
            case "health_max" -> String.valueOf(max);
            default -> "";
        };
    }
}
