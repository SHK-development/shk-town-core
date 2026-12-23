package kr.shkworld.shktown.service.health;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 서버 공통 가상 체력 값 (POLICIES-POL-048: 모든 콘텐츠가 100HP 기준의 공통 가상 체력을 쓰고, 바닐라 체력은 판정 기준이 아니며,
 * 실제 Minecraft 사망을 일으키지 않는다). 피해·회복·기절 규칙은 {@link HealthService}가 맡고, 이 클래스는 값만 든다.
 *
 * <p>값은 소수로 들고(자연 회복 0.2/초, 바닐라 피해 환산) 화면에는 올림한 정수를 보인다(0보다 크면 1 이상).
 * 저장하지 않는다(저장·복구 정책 미결). 서버가 켜져 있는 동안은 접속을 끊어도 값을 유지한다 [임시, 재접속으로 회복하는 악용 방지,
 * 개발자 확인 대기]. 재기동 뒤에는 최대치다. 값은 메인 스레드가 바꾸고, PlaceholderAPI·BetterHud 스레드는 읽기만 한다.
 */
public final class VirtualHealth {
    public static final int DEFAULT_MAX = 100;

    private final int max;
    /** 최대치가 아닌 플레이어만 둔다. 없으면 최대치. */
    private final Map<UUID, Double> current = new ConcurrentHashMap<>();
    /** 플레이어별 추가 최대치 (최대 체력 증가 버프). */
    private final Map<UUID, Integer> bonus = new ConcurrentHashMap<>();

    public VirtualHealth(int max) {
        if (max <= 0) {
            throw new IllegalArgumentException("가상 체력 최대치는 1 이상이어야 합니다: " + max);
        }
        this.max = max;
    }

    public int max() {
        return max;
    }

    /** 버프를 더한 이 플레이어의 최대치. */
    public int max(UUID player) {
        return max + bonus.getOrDefault(player, 0);
    }

    /**
     * 추가 최대치를 바꾼다. 최대치가 달라지면 현재 체력의 비율을 유지한다 (POL-048). 늘렸다 줄이면 원래 값으로 돌아오므로
     * 껐다 켜며 회복할 수 없다. 음수(최대 체력 페널티)여도 최대치는 1 아래로 내려가지 않는다.
     */
    public void bonus(UUID player, int amount) {
        int before = max(player);
        bonus.put(player, Math.max(1 - max, amount));
        int after = max(player);
        if (after != before) {
            current.computeIfPresent(player, (id, value) -> value * after / before);
        }
    }

    /** 소수 값. */
    public double value(UUID player) {
        return current.getOrDefault(player, (double) max(player));
    }

    /** 화면 값: 올림한 정수. */
    public int current(UUID player) {
        return (int) Math.ceil(value(player));
    }

    /** 0~최대치로 맞춰 저장한다. */
    public void set(UUID player, double value) {
        int max = max(player);
        double clamped = Double.isNaN(value) ? max : Math.max(0, Math.min(max, value));
        if (clamped >= max) {
            current.remove(player);
        } else {
            current.put(player, clamped);
        }
    }

    /** 기록을 버린다 (다음 조회는 최대치). */
    public void forget(UUID player) {
        current.remove(player);
    }

    /** {@code %shktown_<key>%} 값. health = "80/100", health_current = "80", health_max = "100". 그 밖은 빈 값. */
    public String placeholder(UUID player, String key) {
        return switch (key) {
            case "health" -> current(player) + "/" + max(player);
            case "health_current" -> String.valueOf(current(player));
            case "health_max" -> String.valueOf(max(player));
            default -> "";
        };
    }
}
