package kr.shkworld.shktown.core.gm;

import kr.shkworld.shktown.core.audit.AdminReason;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * GM별 확인 대기 중인 동작 (T-CORE-037). 흐름: 동작 선택 → (숫자 입력) → 사유 선택·입력 → 확인 화면에서 실행.
 * GM 한 명에 하나만 있고, 새 동작을 고르면 이전 대기는 버린다. 정해진 시간이 지나면 없는 것으로 본다.
 * 채팅 입력은 비동기 스레드에서 읽으므로 여러 스레드에서 안전하다 (갱신은 GM마다 원자적으로).
 */
public final class GmPendingActions {
    /** 숫자 입력 상한. 실제 범위는 불리는 명령이 다시 확인한다. */
    static final long MAX_NUMBER = 1_000_000_000_000L;

    public enum Stage {
        /** 채팅으로 숫자를 기다린다. */
        INPUT,
        /** 사유를 기다린다 (목록에서 고르거나 채팅으로 입력). */
        REASON,
        /** 사유까지 정해져 실행할 수 있다. */
        READY
    }

    /**
     * @param typingReason 사유를 채팅으로 받는 중인가
     */
    public record Pending(GmActionSpec action, UUID target, String targetName, List<String> args, String input,
                          String reason, boolean typingReason, long expiresAt) {
        public Pending {
            Objects.requireNonNull(action, "action");
            Objects.requireNonNull(target, "target");
            Objects.requireNonNull(targetName, "targetName");
            args = List.copyOf(args);
        }

        public Stage stage() {
            if (action.input() == GmActionSpec.Input.NUMBER && input == null) {
                return Stage.INPUT;
            }
            return reason == null ? Stage.REASON : Stage.READY;
        }

        /** 다음 채팅 한 줄을 이 대기가 가져가는가. */
        public boolean awaitsChat() {
            return stage() == Stage.INPUT || typingReason;
        }

        public String content() {
            return action.describe(args, input);
        }

        public String commandLine() {
            return action.render(targetName, args, input, reason);
        }
    }

    public enum Result { OK, NONE, INVALID }

    private final Map<UUID, Pending> byGm = new ConcurrentHashMap<>();
    private volatile long lifetimeMillis;

    public GmPendingActions(long lifetimeMillis) {
        lifetime(lifetimeMillis);
    }

    /** 다음에 시작하는 대기부터 쓸 시간. 이미 시작한 대기의 끝 시각은 그대로다. */
    public void lifetime(long lifetimeMillis) {
        if (lifetimeMillis <= 0) {
            throw new IllegalArgumentException("대기 시간은 0보다 커야 합니다.");
        }
        this.lifetimeMillis = lifetimeMillis;
    }

    public Pending start(UUID gm, GmActionSpec action, UUID target, String targetName, List<String> args, long now) {
        var pending = new Pending(action, target, targetName, args, null, null, false, now + lifetimeMillis);
        byGm.put(gm, pending);
        return pending;
    }

    /** 지금 유효한 대기. 시간이 지났으면 지우고 빈 값. */
    public Optional<Pending> current(UUID gm, long now) {
        var pending = byGm.get(gm);
        if (pending != null && now >= pending.expiresAt()) {
            byGm.remove(gm, pending);
            return Optional.empty();
        }
        return Optional.ofNullable(pending);
    }

    /** 숫자 입력 ("10000", "10,000"). 1 이상 정수만 받는다. */
    public Result input(UUID gm, String text, long now) {
        var pending = current(gm, now).orElse(null);
        if (pending == null || pending.stage() != Stage.INPUT) {
            return Result.NONE;
        }
        var number = parseNumber(text);
        if (number == null) {
            return Result.INVALID;
        }
        return replace(gm, pending, new Pending(pending.action(), pending.target(), pending.targetName(), pending.args(),
                number, null, false, pending.expiresAt()));
    }

    /** 사유를 채팅으로 받기 시작한다 (사유 단계에서만). */
    public Result typeReason(UUID gm, long now) {
        var pending = current(gm, now).orElse(null);
        if (pending == null || pending.stage() == Stage.INPUT) {
            return Result.NONE;
        }
        return replace(gm, pending, new Pending(pending.action(), pending.target(), pending.targetName(), pending.args(),
                pending.input(), pending.reason(), true, pending.expiresAt()));
    }

    /** 사유를 정한다. 비었거나 너무 길면 INVALID. */
    public Result reason(UUID gm, String reason, long now) {
        var pending = current(gm, now).orElse(null);
        if (pending == null || pending.stage() == Stage.INPUT) {
            return Result.NONE;
        }
        if (AdminReason.problem(reason) != AdminReason.Problem.NONE) {
            return Result.INVALID;
        }
        return replace(gm, pending, new Pending(pending.action(), pending.target(), pending.targetName(), pending.args(),
                pending.input(), AdminReason.normalize(reason), false, pending.expiresAt()));
    }

    /** 실행할 대기를 꺼낸다 (READY일 때만, 꺼내면 지워진다). 같은 대기를 두 번 실행하지 않는다. */
    public Optional<Pending> take(UUID gm, long now) {
        var pending = current(gm, now).orElse(null);
        if (pending == null || pending.stage() != Stage.READY || !byGm.remove(gm, pending)) {
            return Optional.empty();
        }
        return Optional.of(pending);
    }

    public void cancel(UUID gm) {
        byGm.remove(gm);
    }

    public void clearAll() {
        byGm.clear();
    }

    private Result replace(UUID gm, Pending expected, Pending next) {
        return byGm.replace(gm, expected, next) ? Result.OK : Result.NONE;
    }

    /** "10,000"·" 10000 " → "10000". 1 이상 {@link #MAX_NUMBER} 이하 정수가 아니면 null. */
    static String parseNumber(String text) {
        if (text == null) {
            return null;
        }
        var digits = text.strip().replace(",", "");
        if (digits.isEmpty() || digits.length() > 13 || !digits.chars().allMatch(Character::isDigit)) {
            return null;
        }
        long value = Long.parseLong(digits);
        return value < 1 || value > MAX_NUMBER ? null : Long.toString(value);
    }

    /** 숫자 문자열이면 천 단위 쉼표를 넣는다. 아니면 그대로. */
    static String grouped(String value) {
        if (value.isEmpty() || !value.chars().allMatch(Character::isDigit) || value.length() > 18) {
            return value;
        }
        return String.format(java.util.Locale.ROOT, "%,d", Long.parseLong(value));
    }
}
