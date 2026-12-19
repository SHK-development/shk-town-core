package kr.shkworld.shktown.service.health;

import kr.shkworld.shktown.config.health.HealthConfig.Spot;

import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * 사망 부활 병원 선택 (Bukkit 없음). 순서: 죽은 월드의 병원 중 가장 가까운 곳 → 대체 월드의 병원 중 설정 순서가 가장 앞선 곳.
 * 대체 월드는 죽은 위치와 좌표가 이어지지 않아 거리 비교를 하지 않는다 (가장 단순한 규칙).
 */
final class HospitalChoice {
    private HospitalChoice() {
    }

    /**
     * @param fallbackWorld 대체 병원 월드 (빈 문자열이면 쓰지 않는다)
     * @param loaded        월드가 불러와져 있는지
     * @return 고른 병원. 비어 있으면 죽은 월드의 스폰으로 보낸다.
     */
    static Optional<Spot> choose(List<Spot> hospitals, String deathWorld, double x, double y, double z,
                                 String fallbackWorld, Predicate<String> loaded) {
        Spot best = null;
        double bestSquared = Double.MAX_VALUE;
        for (var spot : hospitals) {
            if (!spot.world().equals(deathWorld)) {
                continue;
            }
            double dx = spot.x() - x;
            double dy = spot.y() - y;
            double dz = spot.z() - z;
            double squared = dx * dx + dy * dy + dz * dz;
            if (best == null || squared < bestSquared) {
                best = spot;
                bestSquared = squared;
            }
        }
        if (best != null || fallbackWorld.isBlank() || !loaded.test(fallbackWorld)) {
            return Optional.ofNullable(best);
        }
        return hospitals.stream().filter(spot -> spot.world().equals(fallbackWorld)).findFirst();
    }
}
