package kr.shkworld.shktown.core.mapsetup;

import java.util.Set;
import java.util.regex.Pattern;

/**
 * 운영진이 찍은 좌표를 farming.yml·skinning.yml에 붙여 넣을 YAML 조각으로 만든다 (S14). 맵 좌표는 미확정이므로
 * 설정 파일을 직접 고치지 않고 출력만 한다. 형식은 두 설정 파일의 주석 예시와 같다.
 */
public final class MapSnippets {
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_-]{0,31}");
    private static final Pattern WORLD = Pattern.compile("[A-Za-z0-9_. -]{1,64}");
    /** 도축 동물 ID는 skinning.yml의 animal 값과 같아야 한다. */
    private static final Set<String> ANIMALS = Set.of("chicken", "pig", "cow");

    private MapSnippets() {}

    public record Block(int x, int y, int z) {}

    public record Spot(int x, int y, int z, int yaw) {}

    public static boolean validId(String id) {
        return id != null && ID.matcher(id).matches();
    }

    public static boolean validAnimal(String animal) {
        return animal != null && ANIMALS.contains(animal);
    }

    /** farming.yml {@code zone:} — 두 모서리를 정규화(min ≤ max)해 출력한다. */
    public static String zone(String world, Block a, Block b) {
        requireWorld(world);
        return "zone:\n  world: '" + world + "'\n  min: [" + Math.min(a.x(), b.x()) + ", " + Math.min(a.y(), b.y()) + ", "
                + Math.min(a.z(), b.z()) + "]\n  max: [" + Math.max(a.x(), b.x()) + ", " + Math.max(a.y(), b.y()) + ", "
                + Math.max(a.z(), b.z()) + "]";
    }

    /** farming.yml {@code plots:} 항목 — 5×5 경작지 층의 북서쪽(최소 x·z) 모서리 블록. */
    public static String plot(String id, Block corner) {
        requireId(id);
        return "- {id: " + id + ", x: " + corner.x() + ", y: " + corner.y() + ", z: " + corner.z() + "}";
    }

    /** skinning.yml {@code pens:} 항목. spread는 0~16. */
    public static String pen(String id, String animal, String world, Block spawn, int spread, Spot entry, Spot exit) {
        requireId(id);
        requireWorld(world);
        if (!validAnimal(animal)) {
            throw new IllegalArgumentException("동물은 chicken·pig·cow 중 하나여야 합니다: " + animal);
        }
        if (spread < 0 || spread > 16) {
            throw new IllegalArgumentException("spread는 0~16이어야 합니다: " + spread);
        }
        return "- {id: " + id + ", animal: " + animal + ", world: " + world + ", spawn: [" + spawn.x() + ", " + spawn.y()
                + ", " + spawn.z() + "], spread: " + spread + ", entry: " + spot(entry) + ", exit: " + spot(exit) + "}";
    }

    private static String spot(Spot s) {
        return "[" + s.x() + ", " + s.y() + ", " + s.z() + ", " + s.yaw() + "]";
    }

    private static void requireId(String id) {
        if (!validId(id)) {
            throw new IllegalArgumentException("ID는 영문·숫자·_·- 1~32자여야 합니다: " + id);
        }
    }

    /** 월드 이름은 YAML에 그대로 들어가므로 따옴표·줄바꿈 같은 문자를 막는다. */
    private static void requireWorld(String world) {
        if (world == null || !WORLD.matcher(world).matches()) {
            throw new IllegalArgumentException("월드 이름이 올바르지 않습니다: " + world);
        }
    }
}
