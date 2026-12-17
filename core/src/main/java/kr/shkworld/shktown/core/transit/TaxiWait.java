package kr.shkworld.shktown.core.transit;

/**
 * 택시를 탄다고 고른 뒤 이동하기 전까지의 대기 판정 (TRANSIT-DEC-004 임시 결정 2026-12-18). 움직이거나 피해를 입거나
 * 이용할 수 없는 상태가 되거나 접속을 끊으면 대기를 취소한다. 요금은 대기가 끝난 뒤 이동할 때만 받으므로 취소해도 돈은
 * 오가지 않는다. Bukkit에 의존하지 않으며 호출자가 일정 간격으로 {@link #check}를 부른다.
 */
public final class TaxiWait {
    /** 대기 중인 플레이어의 자리. */
    public record Spot(String world, double x, double y, double z) {
    }

    public enum Result {
        /** 계속 기다린다. */
        WAITING,
        /** 대기를 마쳤다. 이동한다. */
        READY,
        MOVED, DAMAGED, BLOCKED, OFFLINE;

        public boolean cancelled() {
            return this != WAITING && this != READY;
        }

        /** messages.yml 키 조각 (소문자). */
        public String key() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    private final Spot origin;
    private final int durationTicks;
    private final double tolerance;
    private final boolean cancelOnDamage;

    public TaxiWait(Spot origin, int durationTicks, double tolerance, boolean cancelOnDamage) {
        this.origin = origin;
        this.durationTicks = Math.max(0, durationTicks);
        this.tolerance = tolerance;
        this.cancelOnDamage = cancelOnDamage;
    }

    public int durationTicks() {
        return durationTicks;
    }

    /**
     * @param elapsedTicks 대기를 시작한 뒤 지난 틱
     * @param damaged      대기 중 피해를 입었는가
     * @param blocked      이용 불가 상태(기절·도축 세션 등)에 들어갔는가
     * 취소 사유가 대기 완료보다 먼저 판단된다 (마지막 순간에 움직였다면 취소).
     */
    public Result check(int elapsedTicks, Spot now, boolean damaged, boolean online, boolean blocked) {
        if (!online) {
            return Result.OFFLINE;
        }
        if (blocked) {
            return Result.BLOCKED;
        }
        if (cancelOnDamage && damaged) {
            return Result.DAMAGED;
        }
        if (!now.world().equals(origin.world()) || distance(now) > tolerance) {
            return Result.MOVED;
        }
        return elapsedTicks >= durationTicks ? Result.READY : Result.WAITING;
    }

    /** 남은 시간(초, 올림). */
    public int remainingSeconds(int elapsedTicks) {
        return (int) Math.ceil(Math.max(0, durationTicks - elapsedTicks) / 20.0);
    }

    private double distance(Spot now) {
        double dx = now.x() - origin.x();
        double dy = now.y() - origin.y();
        double dz = now.z() - origin.z();
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
}
