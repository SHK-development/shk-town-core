package kr.shkworld.shktown.core.pawn;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 전당포 플레이어 명령({@code /전당포 판매·교환·개봉})을 쓸 수 있는 사람의 판정.
 *
 * <p>명령은 누구나 칠 수 있어서, 전당포 화면을 연 적이 없는 사람이 먼 곳에서 거래하지 못하게 막는다. 규칙은 둘 다 맞아야 한다:
 * <ol>
 *   <li>최근에 전당포 화면을 열었다 ({@code shkpawn open}이 {@link #opened}로 기록한다). 쓸 때마다 갱신하므로 화면을 계속 쓰는
 *       동안은 끊기지 않고, 마지막 사용 뒤 {@code sessionMillis}가 지나면 끝난다.</li>
 *   <li>화면을 연 자리에서 {@code radius}칸 안에 있다 (같은 월드). 갱신은 시간만 하고 기준 자리는 처음 연 곳을 유지한다.
 *       그래서 화면을 열어 둔 채 멀리 가서 거래할 수 없다.</li>
 * </ol>
 * 화면 세션만 보면 열어 둔 채 순간이동한 경우를, 거리만 보면 NPC 근처에서 화면 없이 명령만 치는 경우를 막지 못해 둘을 함께 쓴다.
 * 판정은 서버 메인 스레드에서만 부른다 (그래도 값 보호는 동기화한다).
 */
public final class PawnAccess {
    /** 판정에 필요한 위치. 월드 이름과 좌표만 안다 (Bukkit에 의존하지 않는다). */
    public record Spot(String world, double x, double y, double z) {
        double distanceSquared(Spot other) {
            double dx = x - other.x, dy = y - other.y, dz = z - other.z;
            return dx * dx + dy * dy + dz * dz;
        }
    }

    public enum Verdict { OK, NO_SESSION, TOO_FAR }

    private record Session(Spot origin, long lastUsed) {}

    private long sessionMillis;
    private double radius;
    private final Map<UUID, Session> sessions = new HashMap<>();

    public PawnAccess(long sessionMillis, double radius) {
        limits(sessionMillis, radius);
    }

    /** 세션 시간·거리를 바꾼다. 이미 열린 세션도 새 값으로 판정한다. */
    public final synchronized void limits(long sessionMillis, double radius) {
        if (sessionMillis < 1 || !(radius > 0)) {
            throw new IllegalArgumentException("세션 시간과 거리는 0보다 커야 합니다: " + sessionMillis + ", " + radius);
        }
        this.sessionMillis = sessionMillis;
        this.radius = radius;
    }

    /** 전당포 화면을 열었다. 이전 세션은 새 자리·시간으로 바뀐다. */
    public synchronized void opened(UUID player, Spot at, long now) {
        sessions.put(player, new Session(at, now));
    }

    /** 명령을 써도 되는가. 통과하면 세션 시간을 갱신한다. */
    public synchronized Verdict check(UUID player, Spot at, long now) {
        var session = sessions.get(player);
        if (session == null) {
            return Verdict.NO_SESSION;
        }
        if (now - session.lastUsed() > sessionMillis) {
            sessions.remove(player);
            return Verdict.NO_SESSION;
        }
        if (!session.origin().world().equals(at.world())
                || session.origin().distanceSquared(at) > radius * radius) {
            return Verdict.TOO_FAR;
        }
        sessions.put(player, new Session(session.origin(), now));
        return Verdict.OK;
    }

    /** 접속을 끊었다. */
    public synchronized void forget(UUID player) {
        sessions.remove(player);
    }
}
