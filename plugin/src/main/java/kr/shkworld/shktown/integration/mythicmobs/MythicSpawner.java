package kr.shkworld.shktown.integration.mythicmobs;

import io.lumine.mythic.api.exceptions.InvalidMobTypeException;
import io.lumine.mythic.bukkit.MythicBukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;

import java.util.Optional;

/**
 * MythicMobs 몹 생성 (도축 동물). API가 생성한 엔티티를 직접 돌려주므로 위치·주변 탐색 없이 정확히 식별한다
 * (콘솔 명령 {@code mm mobs spawn}은 결과 엔티티를 알 수 없다). MythicMobs가 켜졌을 때만 부른다.
 */
public final class MythicSpawner {
    private MythicSpawner() {}

    /** [메인] 몹 하나를 생성한다. 몹 이름이 없거나 다른 플러그인이 생성을 막으면 empty. */
    public static Optional<Entity> spawn(String mob, Location location) {
        try {
            var entity = MythicBukkit.inst().getAPIHelper().spawnMythicMob(mob, location);
            return entity != null && entity.isValid() ? Optional.of(entity) : Optional.empty();
        } catch (InvalidMobTypeException error) {
            return Optional.empty();
        }
    }
}
