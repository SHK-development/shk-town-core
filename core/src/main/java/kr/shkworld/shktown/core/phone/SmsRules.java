package kr.shkworld.shktown.core.phone;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 문자 규칙 (contacts.md CONTACTS-REQ-004·005, 모두 임시값): 내용 정리·길이, 보낸 사람별 1분 도배 방지.
 * 도배 방지 기록은 메모리에만 있고 호출자 스레드(메인)에서만 쓴다.
 */
public final class SmsRules {
    private static final long WINDOW_MILLIS = 60_000;

    private int maxLength;
    private int perMinute;
    private final Map<UUID, Deque<Long>> sent = new HashMap<>();

    public SmsRules(int maxLength, int perMinute) {
        limits(maxLength, perMinute);
    }

    /** 한도만 바꾼다. 최근 1분에 보낸 기록은 이어진다. */
    public void limits(int maxLength, int perMinute) {
        if (maxLength < 1 || perMinute < 1) {
            throw new IllegalArgumentException("문자 길이와 분당 개수는 1 이상이어야 합니다");
        }
        this.maxLength = maxLength;
        this.perMinute = perMinute;
    }

    public int maxLength() {
        return maxLength;
    }

    /** 제어 문자를 공백으로 바꾸고 앞뒤 공백을 지운다. 비었거나 너무 길면 비어 있다. */
    public Optional<String> clean(String text) {
        var cleaned = text.codePoints()
                .map(c -> Character.isISOControl(c) ? ' ' : c)
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
                .toString().strip();
        if (cleaned.isEmpty() || cleaned.length() > maxLength) {
            return Optional.empty();
        }
        return Optional.of(cleaned);
    }

    /** 최근 1분에 보낸 수가 한도 아래면 이번 것을 기록하고 true. */
    public boolean tryAcquire(UUID sender, long now) {
        var times = sent.computeIfAbsent(sender, id -> new ArrayDeque<>());
        while (!times.isEmpty() && times.peekFirst() <= now - WINDOW_MILLIS) {
            times.pollFirst();
        }
        if (times.size() >= perMinute) {
            return false;
        }
        times.addLast(now);
        return true;
    }

    public void forget(UUID sender) {
        sent.remove(sender);
    }
}
