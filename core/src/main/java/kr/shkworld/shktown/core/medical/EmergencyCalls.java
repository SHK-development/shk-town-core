package kr.shkworld.shktown.core.medical;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 119 신고 상태 (의료대원 기획서 사, docs/specs/public/medical.md MEDICAL-REQ-001~008). 돈은 다루지 않고 "누구에게 얼마를
 * 돌려줄지·정산할지"만 정한다. 호출하는 쪽이 경제 거래로 처리한다. 스레드 안전하지 않다 (메인 스레드 전용).
 *
 * <ul>
 *   <li>구조 대상 한 명에 신고 하나. 담당 구급대원은 한 명.</li>
 *   <li>거절은 신고를 끝내고(전액 환불) 같은 대상의 재신고를 30초 막는다(⑤).</li>
 *   <li>담당자가 퇴근·접속 종료하면 담당만 풀고 다시 보낸다. 추가 비용·대기 없음(⑥).</li>
 *   <li>대상 사망·활동 대원 없음·다른 구조 등으로 끝나면 전액 환불, 구조 성공이면 정산(⑦).</li>
 * </ul>
 */
public final class EmergencyCalls {
    /** @param payer 선결제한 사람 (대상 본인 또는 대리 신고자). 환불은 이 사람에게 */
    public record Call(UUID target, UUID reporter, UUID payer, long fee, long createdAt, UUID assignee) {
        public Call {
            Objects.requireNonNull(target, "target");
            Objects.requireNonNull(reporter, "reporter");
            Objects.requireNonNull(payer, "payer");
            if (fee < 0) {
                throw new IllegalArgumentException("선결제 금액은 0 이상입니다: " + fee);
            }
        }

        public boolean assigned() {
            return assignee != null;
        }

        Call assign(UUID medic) {
            return new Call(target, reporter, payer, fee, createdAt, medic);
        }
    }

    public enum Opened { OPENED, ALREADY_OPEN, COOLDOWN }

    public enum Accepted { ACCEPTED, NO_CALL, TAKEN }

    /** 신고가 끝난 이유. {@link #RESCUED}만 정산이고 나머지는 전액 환불이다. */
    public enum End { RESCUED, REJECTED, TARGET_DIED, NO_ACTIVE_MEDIC, RESCUED_BY_OTHER, TARGET_LEFT, SERVER_STOPPED }

    /** 끝난 신고와 돈 처리. refund가 true면 payer에게 fee 전액을 돌려준다. */
    public record Closed(Call call, End reason, boolean refund) {}

    private long rejectCooldownMillis;
    private final Map<UUID, Call> calls = new HashMap<>();
    private final Map<UUID, Long> cooldownUntil = new HashMap<>();

    /** @param rejectCooldownMillis 거절 뒤 재신고 대기 (기획서 30초, 설정) */
    public EmergencyCalls(long rejectCooldownMillis) {
        rejectCooldown(rejectCooldownMillis);
    }

    /** 다음 거절부터 쓸 재신고 대기. 이미 걸린 대기는 그대로 둔다. */
    public void rejectCooldown(long rejectCooldownMillis) {
        if (rejectCooldownMillis < 0) {
            throw new IllegalArgumentException("재신고 대기는 0 이상입니다");
        }
        this.rejectCooldownMillis = rejectCooldownMillis;
    }

    /** 신고를 열 수 있는지 (선결제 전에 확인한다). */
    public Opened canOpen(UUID target, long now) {
        if (calls.containsKey(target)) {
            return Opened.ALREADY_OPEN;
        }
        Long until = cooldownUntil.get(target);
        if (until != null && now < until) {
            return Opened.COOLDOWN;
        }
        return Opened.OPENED;
    }

    /** 남은 재신고 대기(밀리초), 없으면 0. */
    public long cooldownLeft(UUID target, long now) {
        Long until = cooldownUntil.get(target);
        return until == null ? 0 : Math.max(0, until - now);
    }

    /** 선결제가 끝난 뒤 신고를 연다. 열 수 없으면 {@link #canOpen} 결과를 돌려주고 아무것도 바꾸지 않는다. */
    public Opened open(UUID target, UUID reporter, UUID payer, long fee, long now) {
        var check = canOpen(target, now);
        if (check != Opened.OPENED) {
            return check;
        }
        cooldownUntil.remove(target);
        calls.put(target, new Call(target, reporter, payer, fee, now, null));
        return Opened.OPENED;
    }

    public Optional<Call> call(UUID target) {
        return Optional.ofNullable(calls.get(target));
    }

    /** 담당자가 없는 신고 (오래된 순). 새로 출근한 대원에게 다시 보낼 때 쓴다. */
    public List<Call> unassigned() {
        return calls.values().stream().filter(call -> !call.assigned())
                .sorted(java.util.Comparator.comparingLong(Call::createdAt)).toList();
    }

    /** 접수 목록 화면에서 보는 사람 기준의 신고 상태 (폰 119 접수 목록, MEDICAL-REQ-019). */
    public enum BoardState { OPEN, MINE, TAKEN }

    /** 접수 목록: 오래된 순, 같은 시각이면 대상 UUID 순 (화면 번호가 틱마다 바뀌지 않게). */
    public List<Call> board() {
        return calls.values().stream().sorted(java.util.Comparator.comparingLong(Call::createdAt)
                .thenComparing(Call::target)).toList();
    }

    public static BoardState boardState(Call call, UUID viewer) {
        if (!call.assigned()) {
            return BoardState.OPEN;
        }
        return call.assignee().equals(viewer) ? BoardState.MINE : BoardState.TAKEN;
    }

    /** 모든 신고 (복사본). */
    public List<Call> all() {
        return List.copyOf(calls.values());
    }

    /** 담당자가 있는 신고 (복사본). */
    public List<Call> assigned() {
        return calls.values().stream().filter(Call::assigned).toList();
    }

    /** 이 대원이 맡은 신고. */
    public Optional<Call> assignedTo(UUID medic) {
        return calls.values().stream().filter(call -> medic.equals(call.assignee())).findFirst();
    }

    public Accepted accept(UUID target, UUID medic) {
        var call = calls.get(target);
        if (call == null) {
            return Accepted.NO_CALL;
        }
        if (call.assigned()) {
            return Accepted.TAKEN;
        }
        calls.put(target, call.assign(medic));
        return Accepted.ACCEPTED;
    }

    /** 거절: 신고를 끝내고 전액 환불, 같은 대상 재신고 대기 시작. */
    public Optional<Closed> reject(UUID target, long now) {
        var closed = close(target, End.REJECTED);
        closed.ifPresent(ignored -> cooldownUntil.put(target, now + rejectCooldownMillis));
        return closed;
    }

    /**
     * 담당 해제 (대원 퇴근·접속 종료). 다시 보낼 신고를 돌려준다. 비용·대기는 그대로다.
     */
    public List<Call> release(UUID medic) {
        var released = new ArrayList<Call>();
        for (var entry : calls.entrySet()) {
            if (medic.equals(entry.getValue().assignee())) {
                var call = entry.getValue().assign(null);
                entry.setValue(call);
                released.add(call);
            }
        }
        return released;
    }

    /** 신고를 끝낸다. 구조 성공만 정산이고 나머지는 전액 환불. */
    public Optional<Closed> close(UUID target, End reason) {
        var call = calls.remove(target);
        if (call == null) {
            return Optional.empty();
        }
        return Optional.of(new Closed(call, reason, reason != End.RESCUED));
    }

    /** 활동 구급대원이 모두 사라졌을 때(유예 끝 포함): 모든 신고를 끝내고 환불한다. */
    public List<Closed> closeAll(End reason) {
        var closed = new ArrayList<Closed>();
        for (var target : List.copyOf(calls.keySet())) {
            close(target, reason).ifPresent(closed::add);
        }
        return closed;
    }

    public int size() {
        return calls.size();
    }
}
