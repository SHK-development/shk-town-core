package kr.shkworld.shktown.core.vitals;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * 한 플레이어의 켜진 버프와 남은 시간 (요리 기획서 3.바 "버프 표시"). 효과 판정은 요리 개편(OPEN-025)이 붙이고, 여기는 표시용
 * 데이터만 든다. 같은 버프 ID(같은 효과·수치)를 다시 받으면 남은 시간과 남은 횟수를 더한다. 표시 순서는 처음 받은 순서다.
 * 메인 스레드가 바꾸고 HUD 스레드가 읽으므로 메서드를 동기화한다.
 */
public final class BuffTimers {
    /** @param uses 농사 버프의 남은 칸 수처럼 횟수 한도가 있으면 그 값, 없으면 null */
    public record Active(String id, long endsAtMillis, Integer uses) {
        public long secondsLeft(long nowMillis) {
            return Math.max(0, (endsAtMillis - nowMillis + 999) / 1000);
        }
    }

    private final List<Active> active = new ArrayList<>();

    /** 버프를 켜거나, 같은 ID가 켜져 있으면 시간·횟수를 더한다. */
    public synchronized void add(String id, long durationMillis, Integer uses, long nowMillis) {
        Objects.requireNonNull(id, "id");
        if (durationMillis <= 0) {
            throw new IllegalArgumentException("버프 시간은 0보다 커야 합니다: " + durationMillis);
        }
        prune(nowMillis);
        for (int i = 0; i < active.size(); i++) {
            var current = active.get(i);
            if (current.id().equals(id)) {
                Integer total = current.uses() == null && uses == null ? null
                        : (current.uses() == null ? 0 : current.uses()) + (uses == null ? 0 : uses);
                active.set(i, new Active(id, current.endsAtMillis() + durationMillis, total));
                return;
            }
        }
        active.add(new Active(id, nowMillis + durationMillis, uses));
    }

    /** 켜진 버프 중 kinds가 effect로 정한 것들의 value 합 (COOK-REQ-045: 다른 수치는 겹치는 동안 더한다). */
    public synchronized double total(Function<String, BuffKind> kinds, BuffEffect effect, long nowMillis) {
        prune(nowMillis);
        double sum = 0;
        for (var buff : active) {
            var kind = kinds.apply(buff.id());
            if (kind != null && kind.effect() == effect) {
                sum += kind.value();
            }
        }
        return sum;
    }

    /** 켜진 버프 중 effect가 같고 횟수 한도가 있는 것을 각각 한 번 쓴다. */
    public synchronized void spendUses(Function<String, BuffKind> kinds, BuffEffect effect, long nowMillis) {
        prune(nowMillis);
        for (var buff : List.copyOf(active)) {
            var kind = kinds.apply(buff.id());
            if (kind != null && kind.effect() == effect && buff.uses() != null) {
                use(buff.id(), nowMillis);
            }
        }
    }

    /** 횟수 한도가 있는 버프를 한 번 쓴다. 0이 되면 끝난다 (기획 3.라 e). */
    public synchronized void use(String id, long nowMillis) {
        prune(nowMillis);
        for (int i = 0; i < active.size(); i++) {
            var current = active.get(i);
            if (current.id().equals(id) && current.uses() != null) {
                if (current.uses() <= 1) {
                    active.remove(i);
                } else {
                    active.set(i, new Active(id, current.endsAtMillis(), current.uses() - 1));
                }
                return;
            }
        }
    }

    public synchronized void clear() {
        active.clear();
    }

    /** 지금 켜진 버프 (처음 받은 순서). 끝난 것은 이때 지운다. */
    public synchronized List<Active> active(long nowMillis) {
        prune(nowMillis);
        return List.copyOf(active);
    }

    private void prune(long nowMillis) {
        active.removeIf(buff -> buff.endsAtMillis() <= nowMillis);
    }

    /** 좁은 칸에 쓰는 남은 시간: 가장 큰 단위 하나만 적는다 (1시간, 12분, 45초). */
    public static String brief(long seconds) {
        long s = Math.max(0, seconds);
        return s >= 3600 ? s / 3600 + "시간" : s >= 60 ? s / 60 + "분" : s + "초";
    }

    /** 남은 시간 표시: 1시간 미만은 m:ss, 이상은 h:mm:ss. */
    public static String clock(long seconds) {
        long s = Math.max(0, seconds);
        long hours = s / 3600;
        long minutes = (s % 3600) / 60;
        long rest = s % 60;
        return hours > 0 ? String.format("%d:%02d:%02d", hours, minutes, rest) : String.format("%d:%02d", minutes, rest);
    }
}
