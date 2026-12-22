package kr.shkworld.shktown.core.transit;

import java.util.Locale;
import java.util.Optional;

/**
 * 요금을 내고 타기 전까지 기다리는 사람이 자리를 지키는가 (TRANSIT-REQ-083·088·090). 버스와 VIP 택시는 신청한 자리에서 움직이지
 * 않아야 하고, 일반 택시는 승차장 표지판에서 정한 거리 안에 있으면 된다. 보는 방향은 상관없다.
 */
public record RideWait(Spot origin, double range) {
    /** 제자리로 보는 오차(블록). */
    public static final double STILL = 0.1;

    public record Spot(String world, double x, double y, double z) {
    }

    /** 이용자 쪽 사정으로 대기가 끝난 까닭. */
    public enum Cancel {
        MOVED,
        /** 다른 플레이어나 몹에게 맞았다. */
        DAMAGED,
        /** 이용할 수 없는 상태가 되었다. */
        BLOCKED,
        SNEAK,
        /** 화면이나 명령으로 취소했다. */
        CHOSEN,
        QUIT;

        /** 문구 키와 이용 기록에 쓰는 이름. */
        public String key() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    public Optional<Cancel> check(Spot now, boolean blocked) {
        if (blocked) {
            return Optional.of(Cancel.BLOCKED);
        }
        double dx = now.x() - origin.x();
        double dy = now.y() - origin.y();
        double dz = now.z() - origin.z();
        boolean inside = now.world().equals(origin.world()) && dx * dx + dy * dy + dz * dz <= range * range;
        return inside ? Optional.empty() : Optional.of(Cancel.MOVED);
    }
}
