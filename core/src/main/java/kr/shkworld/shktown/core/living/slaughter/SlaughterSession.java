package kr.shkworld.shktown.core.living.slaughter;

import kr.shkworld.shktown.core.living.slaughter.SlaughterRules.Animal;
import kr.shkworld.shktown.core.living.slaughter.SlaughterRules.Pen;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * 진행 중인 개인 도축 세션 하나 (메모리 상태, 메인 스레드 전용). 크래시하면 사라지며 입장권·입장 횟수를 돌려주지 않는다
 * (기획 §3.라.e). 끝나면 {@link #end}가 한 번만 참을 돌려줘 정리를 한 번만 하게 한다.
 */
public final class SlaughterSession {
    public enum End { CLEARED, TIMEOUT, LEFT, QUIT, DIED, SHUTDOWN }

    private final UUID id = UUID.randomUUID();
    private final UUID player;
    private final Animal animal;
    private final Pen pen;
    private final long deadlineMillis;
    private final Set<UUID> animals = new HashSet<>();
    private int health;
    private int killed;
    private End ended;

    public SlaughterSession(UUID player, Animal animal, Pen pen, int health, long deadlineMillis) {
        this.player = player;
        this.animal = animal;
        this.pen = pen;
        this.health = health;
        this.deadlineMillis = deadlineMillis;
    }

    /** 세션마다 새로 만든 ID. 동물 엔티티에 기록해 위치가 아니라 ID로 이 세션의 동물인지 가린다. */
    public UUID id() {
        return id;
    }

    public UUID player() {
        return player;
    }

    public Animal animal() {
        return animal;
    }

    public Pen pen() {
        return pen;
    }

    public int health() {
        return health;
    }

    public int killed() {
        return killed;
    }

    public Set<UUID> animals() {
        return Set.copyOf(animals);
    }

    public boolean ended() {
        return ended != null;
    }

    public void spawned(UUID entity) {
        if (ended == null) {
            animals.add(entity);
        }
    }

    public boolean owns(UUID entity) {
        return animals.contains(entity);
    }

    /** 동물에 기록된 세션 ID·소유자가 모두 이 세션과 같고, 아직 이 세션의 살아 있는 동물인가. */
    public boolean owns(UUID sessionId, UUID owner, UUID entity) {
        return id.equals(sessionId) && player.equals(owner) && animals.contains(entity);
    }

    /** 이 세션의 동물이면 처치로 세고 true. 같은 동물을 두 번 세지 않는다 (보상 중복 방지). */
    public boolean kill(UUID entity) {
        if (ended != null || !animals.remove(entity)) {
            return false;
        }
        killed++;
        return true;
    }

    /** 생성한 동물을 모두 잡았는가. 아직 생성 전(0마리 등록)이면 거짓. */
    public boolean cleared(int expected) {
        return killed >= expected && animals.isEmpty();
    }

    public boolean expired(long nowMillis) {
        return nowMillis >= deadlineMillis;
    }

    public long remainingSeconds(long nowMillis) {
        long left = deadlineMillis - nowMillis;
        return left <= 0 ? 0 : (left + 999) / 1000;
    }

    /** 동물 공격을 반영하고 즉사 조건이면 true. */
    public boolean hit(SlaughterRules rules, int attack) {
        if (ended != null) {
            return false;
        }
        health = rules.afterHit(health, attack);
        return rules.fatal(health);
    }

    /** 처음 끝낼 때만 true. */
    public boolean end(End reason) {
        if (ended != null) {
            return false;
        }
        ended = reason;
        return true;
    }

    public End endReason() {
        return ended;
    }
}
