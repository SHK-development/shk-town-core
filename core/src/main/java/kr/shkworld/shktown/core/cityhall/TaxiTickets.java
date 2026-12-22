package kr.shkworld.shktown.core.cityhall;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 시청 택시권 사용 규칙 (CITYHALL-REQ-016). 우클릭 한 번이 시작해도 되는지와, 이동이 끝나기 전의 진행·쿨다운 상태를 정한다.
 * Bukkit을 모른다: 근무 중인지·대기구역이 정해져 있는지는 호출한 쪽이 넘기고, 시각도 넘겨받는다. 메인 스레드에서만 쓴다.
 *
 * <p>소모와 이동의 순서는 호출한 쪽이 정한다: {@link #begin}이 {@link Started}를 주면 택시권 1장을 먼저 빼고 이동을 시작하며,
 * 이동이 끝나면 {@link #finish}가 true일 때만 결과(안내·환불)를 처리한다. 이동 도중 접속을 끊으면 {@link #quit}가 true를
 * 돌려주고 그때 호출한 쪽이 택시권을 돌려준다 (그 뒤의 {@link #finish}는 false라 두 번 처리되지 않는다).
 *
 * <p>쿨다운은 시작할 때(거절되지 않은 시도마다) 걸리고 이동이 실패해도 풀리지 않는다: 안전한 자리가 없을 때 연타로
 * 청크를 계속 불러오지 않게 한다. 거절된 시도(근무 아님·대기구역 없음·진행 중·쿨다운)는 쿨다운을 건드리지 않는다.
 */
public final class TaxiTickets {
    public enum Reason { NOT_ON_DUTY, NO_DESTINATION, BUSY, COOLDOWN }

    public sealed interface Decision permits Started, Refused {}

    /** 시작해도 된다. {@code token}은 이 시도를 가리키며 {@link #finish}에 그대로 넘긴다. */
    public record Started(long token) implements Decision {}

    /** @param cooldownLeftMillis 쿨다운 사유일 때 남은 시간(밀리초), 그 밖은 0 */
    public record Refused(Reason reason, long cooldownLeftMillis) implements Decision {}

    private long cooldownMillis;
    /** 이동이 끝나지 않은 플레이어 → 시도 토큰. */
    private final Map<UUID, Long> pending = new HashMap<>();
    /** 플레이어 → 쿨다운이 끝나는 시각. */
    private final Map<UUID, Long> cooldownUntil = new HashMap<>();
    private long nextToken = 1;

    /** @param cooldownMillis 한 번 쓴 뒤 다시 쓸 수 있을 때까지의 시간. 0이면 쿨다운 없음 */
    public TaxiTickets(long cooldownMillis) {
        cooldown(cooldownMillis);
    }

    /** 다음 사용부터 쓸 쿨다운. 이미 걸린 쿨다운은 그대로 둔다. */
    public void cooldown(long cooldownMillis) {
        if (cooldownMillis < 0) {
            throw new IllegalArgumentException("쿨다운은 0 이상이어야 합니다: " + cooldownMillis);
        }
        this.cooldownMillis = cooldownMillis;
    }

    /**
     * 사용을 시작해도 되는지 판정한다. 통과하면 진행 중으로 표시하고 쿨다운을 건다. 사유 우선순위는 근무 → 대기구역 → 진행 중 → 쿨다운.
     *
     * @param destinationReady 시청 대기구역이 설정돼 있다 (안전한 자리가 있는지는 이동이 판단한다)
     */
    public Decision begin(UUID player, long now, boolean onDuty, boolean destinationReady) {
        if (!onDuty) {
            return new Refused(Reason.NOT_ON_DUTY, 0);
        }
        if (!destinationReady) {
            return new Refused(Reason.NO_DESTINATION, 0);
        }
        if (pending.containsKey(player)) {
            return new Refused(Reason.BUSY, 0);
        }
        long until = cooldownUntil.getOrDefault(player, 0L);
        if (until > now) {
            return new Refused(Reason.COOLDOWN, until - now);
        }
        long token = nextToken++;
        pending.put(player, token);
        cooldownUntil.put(player, now + cooldownMillis);
        return new Started(token);
    }

    /** 이동이 끝났다. 이 시도가 아직 진행 중이면 true (그때만 결과를 처리한다). 접속 종료로 이미 정리됐으면 false. */
    public boolean finish(UUID player, long token) {
        return pending.remove(player, token);
    }

    /** 접속 종료. 이동이 끝나지 않았으면 true: 호출한 쪽이 소모한 택시권을 돌려준다. 쿨다운 기록도 지운다. */
    public boolean quit(UUID player) {
        cooldownUntil.remove(player);
        return pending.remove(player) != null;
    }

    /** 이동이 끝나지 않은 플레이어 수 (점검·테스트용). */
    public int pendingCount() {
        return pending.size();
    }
}
