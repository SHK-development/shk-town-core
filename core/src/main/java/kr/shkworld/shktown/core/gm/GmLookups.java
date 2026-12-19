package kr.shkworld.shktown.core.gm;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * GM별 조회 캐시 (T-CORE-037). GM 한 명당 대상 한 명의 스냅샷만 가진다. 새 {@code /shkgm}은 이전 조회를 대신하고,
 * GM이 나가면 지운다.
 *
 * <p>조회는 비동기로 읽으므로 {@link #begin}으로 번호표를 받고 {@link #complete}로 넣는다. 그 사이에 같은 GM이 다른 대상을
 * 조회했거나 나갔다면 늦게 도착한 결과는 버린다. 스레드 안전하다 (PlaceholderAPI가 어느 스레드에서 읽을지 보장하지 않는다).
 *
 * <p>값은 {@link #viewable}로만 내준다: 조회를 연 GM 본인이고 지금 GM 권한이 있을 때만 보인다.
 */
public final class GmLookups {
    /** 한 GM의 조회 결과. {@code loadedAt}은 스냅샷을 읽은 시각(밀리초). */
    public record Lookup(UUID target, String targetName, GmSnapshot snapshot, long loadedAt) {}

    private final Map<UUID, Lookup> lookups = new ConcurrentHashMap<>();
    private final Map<UUID, Long> tickets = new ConcurrentHashMap<>();
    private final AtomicLong sequence = new AtomicLong();

    /** 조회를 시작한다. 이전에 진행 중이던 같은 GM의 조회는 무효가 된다. */
    public long begin(UUID gm) {
        long ticket = sequence.incrementAndGet();
        tickets.put(gm, ticket);
        return ticket;
    }

    /** @return 저장했으면 true, 번호표가 낡았거나(새 조회·퇴장) 없으면 false */
    public boolean complete(UUID gm, long ticket, Lookup lookup) {
        var stored = new boolean[1];
        tickets.computeIfPresent(gm, (key, current) -> {
            if (current == ticket) {
                lookups.put(gm, lookup);
                stored[0] = true;
            }
            return current;
        });
        return stored[0];
    }

    /** 가장 최근에 완료된 조회. 권한과 상관없이 돌려주므로 값 노출에는 {@link #viewable}을 쓴다. */
    public Optional<Lookup> latest(UUID gm) {
        return Optional.ofNullable(lookups.get(gm));
    }

    /**
     * 값을 보여 줄 수 있는 조회. {@code viewer}가 조회를 연 GM 본인이고 {@code holdsPermission}일 때만 있다.
     * 다른 GM·권한 없는 사람·콘솔(뷰어 없음)에게는 비어 있다.
     */
    public Optional<Lookup> viewable(UUID viewer, boolean holdsPermission) {
        if (viewer == null || !holdsPermission) {
            return Optional.empty();
        }
        return latest(viewer);
    }

    /** GM 퇴장 등으로 조회를 지운다. 진행 중이던 조회도 무효가 된다. */
    public void clear(UUID gm) {
        tickets.remove(gm);
        lookups.remove(gm);
    }

    public void clearAll() {
        tickets.clear();
        lookups.clear();
    }

    public int size() {
        return lookups.size();
    }
}
