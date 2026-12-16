package kr.shkworld.shktown.core.theft;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 절도 보상 지급 대기 (절도 기획서 §3.파). 성공 건마다 독립 대기시간을 두고, 체포·기절·사망·접속 종료·재시작이면 그 플레이어의
 * 대기 보상을 전부 소멸한다(메모리에만 둬서 재시작이면 자연히 소멸). 메인 스레드에서만 쓴다.
 */
public final class PendingRewards {
    public record Reward(String item, int amount, long dueAt) {}

    private final Map<UUID, List<Reward>> pending = new HashMap<>();

    public void add(UUID player, String item, int amount, long dueAt) {
        pending.computeIfAbsent(player, id -> new ArrayList<>()).add(new Reward(item, amount, dueAt));
    }

    /** 지급 시각이 지난 보상을 꺼낸다. */
    public List<Reward> due(UUID player, long now) {
        var list = pending.get(player);
        if (list == null) {
            return List.of();
        }
        var ready = new ArrayList<Reward>();
        for (Iterator<Reward> it = list.iterator(); it.hasNext(); ) {
            var reward = it.next();
            if (reward.dueAt() <= now) {
                ready.add(reward);
                it.remove();
            }
        }
        if (list.isEmpty()) {
            pending.remove(player);
        }
        return ready;
    }

    /** 대기 중인 보상을 전부 소멸하고 그 수를 돌려준다. */
    public int voidAll(UUID player) {
        var list = pending.remove(player);
        return list == null ? 0 : list.size();
    }

    public int count(UUID player) {
        var list = pending.get(player);
        return list == null ? 0 : list.size();
    }

    public java.util.Set<UUID> players() {
        return java.util.Set.copyOf(pending.keySet());
    }
}
