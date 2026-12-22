package kr.shkworld.shktown.core.cityhall;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 시청 도움 요청 목록 (POLICIES-POL-053: {@code /시청도움}으로 등록, 근무 중 직원이 이동권으로 목록을 연다).
 * 메인 스레드 전용, 메모리만 쓴다(서버 재시작·접속 종료로 사라진다). 요청 시각은 처음 등록한 시각을 그대로 둔다.
 * 1인 1건, 오래된 요청부터, 최대 {@link #DEFAULT_MAX}건 (POLICIES-POL-090 OPEN-029). 가득 차면 새 요청을 받지 않는다.
 */
public final class HelpRequests {
    /** @param requestedAt 처음 등록한 시각(epoch ms). 중복 요청으로 바뀌지 않는다 */
    public record Request(UUID playerId, String name, long requestedAt) {
        public Request {
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(name, "name");
        }
    }

    public sealed interface Registered {
        record Added(Request request) implements Registered {}

        /** 이미 요청 중이다. 등록 시각은 바꾸지 않는다. */
        record Already(Request request) implements Registered {}

        /** 목록이 가득 찼다 (최대 건수). */
        record Full(int max) implements Registered {}
    }

    public static final int DEFAULT_MAX = 50;

    private final Map<UUID, Request> requests = new LinkedHashMap<>();
    private int max;

    public HelpRequests() {
        this(DEFAULT_MAX);
    }

    public HelpRequests(int max) {
        max(max);
    }

    /** 최대 건수를 바꾼다. 이미 등록된 요청은 새 최대보다 많아도 지우지 않는다. */
    public void max(int max) {
        if (max < 1) {
            throw new IllegalArgumentException("도움 요청 최대 건수는 1 이상이어야 합니다: " + max);
        }
        this.max = max;
    }

    public int max() {
        return max;
    }

    public Registered register(UUID playerId, String name, long now) {
        var existing = requests.get(playerId);
        if (existing != null) {
            return new Registered.Already(existing);
        }
        if (requests.size() >= max) {
            return new Registered.Full(max);
        }
        var request = new Request(playerId, name, now);
        requests.put(playerId, request);
        return new Registered.Added(request);
    }

    public Optional<Request> get(UUID playerId) {
        return Optional.ofNullable(requests.get(playerId));
    }

    /** @return 지웠으면 true */
    public boolean remove(UUID playerId) {
        return requests.remove(playerId) != null;
    }

    /** 오래된 요청부터. */
    public List<Request> list() {
        var all = new ArrayList<>(requests.values());
        all.sort(Comparator.comparingLong(Request::requestedAt));
        return List.copyOf(all);
    }

    public Collection<UUID> players() {
        return List.copyOf(requests.keySet());
    }

    public int size() {
        return requests.size();
    }
}
