package kr.shkworld.shktown.core.living.farming;

import kr.shkworld.shktown.core.vitals.BuffMath;
import kr.shkworld.shktown.core.vitals.WorkBuffs;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.random.RandomGenerator;

/**
 * 농사 규칙 (docs/specs/living/farming.md). 서버 시작 시 {@code farming.yml}을 한 번 읽고 검증한다. 잘못되면 예외를
 * 던져 농사만 꺼진다 (다른 생활 직업은 그대로, OPERATIONS-DEC-003 (3)).
 *
 * @param crops   CustomCrops 작물 ID → 작물 (FARMING-REQ-004)
 * @param chances 등급별 2배 수확 만분율 (FARMING-REQ-006)
 * @param sickles 수확을 허용하는 낫 CraftEngine ID → 추가 획득 만분율 (FARMING-DEC-006)
 * @param deeds   농지 슬롯(1, 2) → 구매 서류 (FARMING-REQ-002)
 * @param zone    농사 구역 (보호·심기 범위). 설정이 없으면 null: 어디서도 심을 수 없다
 * @param plots   밭 목록 (5×5, 가운데 1칸은 물)
 * @param potSoil 농지를 등록할 때 화분·물로 바꿔도 되는 바닥 블록: 바닐라 종류 이름({@code FARMLAND}) 또는 CraftEngine 블록 ID
 * @param syncSeconds 작물 외형 단계를 맞추는 주기 (초)
 */
public record FarmingRules(Map<String, Crop> crops, Map<Integer, Integer> chances, Map<String, Integer> sickles,
                           Map<Integer, Deed> deeds, Zone zone, List<Plot> plots, Set<String> potSoil,
                           int syncSeconds) {
    public static final int MIN_GRADE = 5;
    public static final int MAX_GRADE = 9;
    public static final int SCALE = 10_000;
    public static final int PLOT_SIZE = 5;

    /**
     * @param grade   이 등급(숫자) 이하에서 심을 수 있다 (9급 콩 → 9, 5급 감자 → 5). 상위 등급도 하위 작물을 계속 재배한다
     * @param seconds 심은 뒤 다 자랄 때까지 (현실 시간, 오프라인·서버 정지 중에도 흐른다)
     */
    public record Crop(String id, String seed, String item, int grade, long seconds, int xp) {}

    public record Deed(int slot, String item, int price, int grade) {}

    public record Zone(String world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        public boolean contains(String world, int x, int y, int z) {
            return this.world.equals(world) && x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
        }
    }

    /** 경작지 층(y)과 작물 층(y+1), x·z 방향 5칸. id는 운영·로그용 (예: A1). */
    public record Plot(String id, String world, int x, int y, int z) {
        public boolean containsColumn(String world, int bx, int bz) {
            return this.world.equals(world) && bx >= x && bx < x + PLOT_SIZE && bz >= z && bz < z + PLOT_SIZE;
        }

        /** 밭 가운데 칸의 열. 물을 두는 자리라 심을 수 없다 (심는 칸은 24칸). */
        public boolean waterColumn(int bx, int bz) {
            return bx == x + PLOT_SIZE / 2 && bz == z + PLOT_SIZE / 2;
        }

        /** 경작지 또는 작물 블록. */
        public boolean contains(String world, int bx, int by, int bz) {
            return containsColumn(world, bx, bz) && (by == y || by == y + 1);
        }

        public boolean overlaps(Plot other) {
            return world.equals(other.world) && x < other.x + PLOT_SIZE && other.x < x + PLOT_SIZE
                    && z < other.z + PLOT_SIZE && other.z < z + PLOT_SIZE && Math.abs(y - other.y) <= 1;
        }
    }

    /** 확률(%, 소수 둘째 자리까지)을 만분율로. 만분율로 나타낼 수 없는 값은 반올림하지 않고 거부한다. */
    public static int basisPoints(String path, double percent) {
        double scaled = percent * 100;
        long rounded = Math.round(scaled);
        if (!(percent >= 0 && percent <= 100) || Math.abs(scaled - rounded) > 1e-6) {
            throw new IllegalArgumentException("농사 확률은 0~100%, 소수 둘째 자리까지입니다: " + path + " = " + percent);
        }
        return (int) rounded;
    }

    public static int clamp(int grade) {
        return Math.min(MAX_GRADE, Math.max(MIN_GRADE, grade));
    }

    public Optional<Crop> crop(String id) {
        return Optional.ofNullable(crops.get(id));
    }

    /** 해금 등급 이상이면 심을 수 있다. 상위 등급(숫자가 작음)도 하위 작물을 계속 재배한다 (기획 §3.가.c). */
    public static boolean canPlant(int grade, Crop crop) {
        return grade <= crop.grade();
    }

    public boolean isSickle(String item) {
        return sickles.containsKey(item);
    }

    /** 위치가 속한 밭 (경작지 층 또는 작물 층). */
    public Optional<Plot> plotAt(String world, int x, int y, int z) {
        return plots.stream().filter(plot -> plot.contains(world, x, y, z)).findFirst();
    }

    /** 높이와 무관하게 x·z 열로 찾는다 (서류 사용 위치). */
    public Optional<Plot> plotAtColumn(String world, int x, int z) {
        return plots.stream().filter(plot -> plot.containsColumn(world, x, z)).findFirst();
    }

    public Optional<Plot> plot(String id) {
        return plots.stream().filter(plot -> plot.id().equals(id)).findFirst();
    }

    public boolean inZone(String world, int x, int y, int z) {
        return zone != null && zone.contains(world, x, y, z);
    }

    /**
     * 수확 수량 (FARMING-DEC-007, 개발자 2026-12-09): 기본 1개 → 낫 추가 획득이면 +1 → 등급 2배 수확이면 ×2.
     * 둘 다 일어나면 4개. 경험치는 수량과 무관하게 1회분이다.
     */
    public static int amount(boolean sickleExtra, boolean doubled) {
        return (1 + (sickleExtra ? 1 : 0)) * (doubled ? 2 : 1);
    }

    public int amount(int grade, String sickle, RandomGenerator random) {
        return amount(grade, sickle, WorkBuffs.NONE, random);
    }

    /** 버프를 더한 수확 수량 (core/buffs.md). 추가 획득은 낫 확률에, 2배 획득은 등급 확률에 더해 각각 한 번만 판정한다. */
    public int amount(int grade, String sickle, WorkBuffs buffs, RandomGenerator random) {
        boolean extra = random.nextInt(SCALE) < BuffMath.addBasisPoints(sickles.getOrDefault(sickle, 0),
                buffs.value(WorkBuffs.Part.EXTRA));
        boolean doubled = random.nextInt(SCALE) < BuffMath.addBasisPoints(chances.get(clamp(grade)),
                buffs.value(WorkBuffs.Part.DOUBLE));
        return amount(extra, doubled);
    }

    public static boolean ripe(long plantedAtMillis, long nowMillis, Crop crop) {
        return nowMillis - plantedAtMillis >= crop.seconds() * 1000;
    }

    /** 남은 시간(초, 올림). 다 자랐으면 0. */
    public static long remainingSeconds(long plantedAtMillis, long nowMillis, Crop crop) {
        long left = crop.seconds() * 1000 - (nowMillis - plantedAtMillis);
        return left <= 0 ? 0 : (left + 999) / 1000;
    }

    /**
     * 외형 단계 (CustomCrops 점수): 경과 비율 × maxPoints를 내림, 다 자라면 maxPoints. 마지막 단계는 다 자란 뒤에만
     * 보인다 (경과가 성장 시간보다 짧으면 maxPoints − 1 이하).
     */
    public static int visualPoint(long plantedAtMillis, long nowMillis, Crop crop, int maxPoints) {
        if (ripe(plantedAtMillis, nowMillis, crop)) {
            return maxPoints;
        }
        long elapsed = Math.max(0, nowMillis - plantedAtMillis);
        return (int) Math.min(maxPoints - 1L, elapsed * maxPoints / (crop.seconds() * 1000));
    }
}
