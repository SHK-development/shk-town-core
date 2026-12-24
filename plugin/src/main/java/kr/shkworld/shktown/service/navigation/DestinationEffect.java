package kr.shkworld.shktown.service.navigation;

import kr.shkworld.shktown.core.navigation.NavGuide.Waypoint;
import org.bukkit.Particle;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;

import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * 안내 지점에 세우는 파티클 기둥 (navigation.yml destination-effect). 안내받는 본인에게만, 가까이 왔을 때만 보낸다.
 *
 * @param distance 이 거리(블록) 안에서만 보인다. 0이면 쓰지 않는다
 * @param height   기둥 높이 (블록)
 * @param pillar   기둥 파티클. 비어 있으면 기둥을 세우지 않는다
 * @param base     바닥 파티클. 비어 있으면 바닥에 뿌리지 않는다
 */
record DestinationEffect(double distance, double height, Optional<Particle> pillar, Optional<Particle> base) {
    static final DestinationEffect OFF = new DestinationEffect(0, 0, Optional.empty(), Optional.empty());
    private static final String SECTION = "destination-effect.";
    private static final double MAX_DISTANCE = 128;
    private static final double MAX_HEIGHT = 20;
    private static final double STEP = 0.5;

    /** 없는 줄은 {@code yaml}의 기본값(JAR의 navigation.yml)을 쓴다. 틀린 파티클 이름은 알리고 그 파티클만 뺀다. */
    static DestinationEffect parse(ConfigurationSection yaml, Consumer<String> warn) {
        return new DestinationEffect(Math.clamp(yaml.getDouble(SECTION + "distance"), 0, MAX_DISTANCE),
                Math.clamp(yaml.getDouble(SECTION + "height"), 0, MAX_HEIGHT),
                particle(yaml, SECTION + "pillar", warn), particle(yaml, SECTION + "base", warn));
    }

    private static Optional<Particle> particle(ConfigurationSection yaml, String key, Consumer<String> warn) {
        // getString에 기본값을 직접 주면 JAR 기본값이 무시된다.
        var name = Objects.requireNonNullElse(yaml.getString(key), "").strip();
        if (name.isEmpty()) {
            return Optional.empty();
        }
        // 색이나 블록을 함께 정해야 하는 파티클은 이름만으로 보낼 수 없다.
        var found = Arrays.stream(Particle.values())
                .filter(particle -> particle.name().equalsIgnoreCase(name) && particle.getDataType() == Void.class).findFirst();
        if (found.isEmpty()) {
            warn.accept(key + ": 쓸 수 없는 파티클이라 보이지 않습니다: " + name);
        }
        return found;
    }

    boolean enabled() {
        return distance > 0 && (pillar.isPresent() || base.isPresent());
    }

    boolean reaches(Waypoint point, double x, double y, double z) {
        return enabled() && point.distanceSquared(x, y, z) <= distance * distance;
    }

    /** 가까이 있으면 한 번 보낸다. 안내 지점은 플레이어와 같은 월드에 있어야 한다. 메인 스레드. */
    void show(Player player, Waypoint point) {
        var at = player.getLocation();
        if (!reaches(point, at.getX(), at.getY(), at.getZ())) {
            return;
        }
        // 기둥 끝이 32블록보다 멀어도 보이도록 마지막 값(force)을 켠다.
        pillar.ifPresent(particle -> {
            for (double up = 0; up <= height; up += STEP) {
                player.spawnParticle(particle, point.x(), point.y() + up, point.z(), 1, 0.1, 0.1, 0.1, 0.01, null, true);
            }
        });
        base.ifPresent(particle ->
                player.spawnParticle(particle, point.x(), point.y(), point.z(), 5, 0.3, 0.1, 0.3, 0, null, true));
    }
}
