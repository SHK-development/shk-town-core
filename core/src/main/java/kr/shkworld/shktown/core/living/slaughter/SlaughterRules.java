package kr.shkworld.shktown.core.living.slaughter;

import kr.shkworld.shktown.core.vitals.BuffMath;
import kr.shkworld.shktown.core.vitals.WorkBuffs;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.random.RandomGenerator;

/**
 * 도축 규칙 (docs/specs/living/slaughter.md). 서버 시작 시 {@code skinning.yml}을 한 번 읽고 검증한다. 잘못되면 예외를
 * 던져 도축만 꺼진다 (다른 생활 직업은 그대로).
 *
 * @param animals       동물 키(chicken·pig·cow) → 동물
 * @param extraMeat     등급 → 추가 고기 1개 만분율 (SLAUGHTER-REQ-006: 9급 3% ~ 5급 15%)
 * @param tickets       입장권 구매 규칙
 * @param dailyEntries  하루 입장 횟수 (POLICIES-POL-036, 3회)
 * @param animalsPerPen 입장 시 생성하는 동물 수 (10)
 * @param seconds       제한시간 (300초)
 * @param health        도축장 안에서만 쓰는 최소 가상 체력 (SLAUGHTER-DEC-004)
 * @param experienceCap 최고 등급(5급)의 경험치 상한 (15,000에서 정지)
 * @param zone          일일 제한 기준 시간대 (Asia/Seoul). 리셋 주기는 time.yml reset.slaughter
 * @param pens          사전 제작 우리 목록 (YML 관리)
 */
public record SlaughterRules(Map<String, Animal> animals, Map<Integer, Integer> extraMeat, Tickets tickets,
                             int dailyEntries, int animalsPerPen, int seconds, Health health, int experienceCap,
                             ZoneId zone, List<Pen> pens) {
    public static final int MIN_GRADE = 5;
    public static final int MAX_GRADE = 9;
    public static final int SCALE = 10_000;

    public SlaughterRules {
        animals = Map.copyOf(animals);
        extraMeat = Map.copyOf(extraMeat);
        pens = List.copyOf(pens);
    }

    /**
     * @param mob     MythicMobs 몹 ID ({@code mm mobs spawn}으로 생성)
     * @param tag     MythicMobs가 붙이는 스코어보드 태그 (도축 동물 식별)
     * @param tickets 입장에 드는 입장권 수 (닭 1·돼지 2·소 3)
     * @param attack  플레이어 가상 체력에서 깎는 공격력 (닭 1·돼지 3·소 6)
     * @param xp      처치 경험치 (닭 2·돼지 3·소 5)
     * @param meat    확정 지급 고기 CraftEngine ID
     */
    public record Animal(String key, String name, String mob, String tag, int tickets, int attack, int xp, String meat,
                         List<ByProduct> byProducts) {
        public Animal {
            byProducts = List.copyOf(byProducts);
        }
    }

    /** 부산물: 등급과 무관한 고정 만분율로 고기와 독립 판정 (개발자 2026-12-09). */
    public record ByProduct(String item, int chance) {}

    /** 기본 구매(하루 basicDaily장까지 basicPrice), 추가 구매(무제한 extraPrice). 같은 입장권이 된다 (POL-035). */
    public record Tickets(int basicPrice, int basicDaily, int extraPrice) {}

    /** 입장 시 max에서 시작하고, 동물 공격으로 fatal 이하가 되면 즉시 사망 (기절 없음). */
    public record Health(int max, int fatal) {}

    /**
     * 미리 지어 둔 개인 우리. spawn: 동물 생성 중심, spread: 생성 중심에서 x·z로 퍼뜨리는 반경(블록, 0이면 한 점),
     * entry: 입장 텔레포트, exit: 퇴장 텔레포트. 건축물에 맞게 우리마다 반경을 정한다.
     */
    public record Pen(String id, String animal, String world, Point spawn, double spread, Point entry, Point exit) {
        /** 우리 안 판정의 여유(블록). 생성 반경·입장 위치에서 이만큼 더 넓게 본다. */
        static final double ENCLOSE_MARGIN = 1;
        /** 우리 안 판정의 높이 범위(블록, 생성 중심 y 기준 위아래). */
        static final double ENCLOSE_HEIGHT = 3;

        /**
         * 세션 없이 이 위치에 있으면 우리 안에 남은 것으로 본다 (크래시 뒤 재접속 등). 생성 중심에서 x·z로
         * max(생성 반경, 입장 위치까지 거리) + 여유 안, 높이 ±3 안. 출구가 이 범위에 들면 판정하지 않는다(옮겨도 그대로라서).
         */
        public boolean encloses(Point at) {
            double reach = Math.max(spread, Math.max(Math.abs(entry.x() - spawn.x()), Math.abs(entry.z() - spawn.z())))
                    + ENCLOSE_MARGIN;
            if (inside(exit, reach)) {
                return false;
            }
            return inside(at, reach);
        }

        private boolean inside(Point at, double reach) {
            return Math.abs(at.x() - spawn.x()) <= reach && Math.abs(at.z() - spawn.z()) <= reach
                    && Math.abs(at.y() - spawn.y()) <= ENCLOSE_HEIGHT;
        }

        /** 생성 중심에서 반경 안의 무작위 지점 (y는 중심 그대로, 지면 판정은 호출자가 한다). */
        public Point scatter(java.util.random.RandomGenerator random) {
            if (spread <= 0) {
                return spawn;
            }
            return new Point(spawn.x() + (random.nextDouble() * 2 - 1) * spread, spawn.y(),
                    spawn.z() + (random.nextDouble() * 2 - 1) * spread, spawn.yaw());
        }
    }

    public record Point(double x, double y, double z, float yaw) {}

    public Optional<Animal> animal(String key) {
        return Optional.ofNullable(animals.get(key));
    }

    /** 스코어보드 태그로 도축 동물을 찾는다. */
    public Optional<Animal> animalByTag(java.util.Set<String> tags) {
        return animals.values().stream().filter(animal -> tags.contains(animal.tag())).findFirst();
    }

    public static int clamp(int grade) {
        return Math.min(MAX_GRADE, Math.max(MIN_GRADE, grade));
    }

    /**
     * 처치 1마리 보상 (기획 §3.마): 고기 1개 확정, 등급 확률로 고기 1개 추가, 부산물은 각각 독립 판정.
     * 같은 아이템은 합친다. 순서는 고기 → 부산물 (설정 순서).
     */
    public Map<String, Integer> rewards(Animal animal, int grade, RandomGenerator random) {
        return rewards(animal, grade, WorkBuffs.NONE, random);
    }

    /**
     * 버프를 더한 보상 (core/buffs.md). 추가 획득은 고기 추가 확률에 더해 한 번 판정하고, 부산물은 기본 확률에 증가율을 곱한다.
     * 2배 획득은 얻은 종류마다 따로 판정한다.
     */
    public Map<String, Integer> rewards(Animal animal, int grade, WorkBuffs buffs, RandomGenerator random) {
        var result = new LinkedHashMap<String, Integer>();
        int extraChance = BuffMath.addBasisPoints(extraMeat.getOrDefault(clamp(grade), 0), buffs.value(WorkBuffs.Part.EXTRA));
        result.merge(animal.meat(), 1 + (random.nextInt(SCALE) < extraChance ? 1 : 0), Integer::sum);
        for (var byProduct : animal.byProducts()) {
            if (random.nextInt(SCALE) < BuffMath.scaledChance(byProduct.chance(), buffs.value(WorkBuffs.Part.BYPRODUCT))) {
                result.merge(byProduct.item(), 1, Integer::sum);
            }
        }
        return buffs.doubled(result, random);
    }

    /** 최고 등급에서만 상한이 있다. 그 아래 등급은 승급 조건을 넘어 계속 쌓인다 (다른 생활 직업과 같음). */
    public Optional<Integer> experienceCap(int grade) {
        return grade <= MIN_GRADE ? Optional.of(experienceCap) : Optional.empty();
    }

    /** 동물 공격을 받은 뒤 남는 가상 체력. 음수로 내려가지 않는다. */
    public int afterHit(int current, int attack) {
        return Math.max(0, current - Math.max(0, attack));
    }

    public boolean fatal(int current) {
        return current <= health.fatal();
    }

    /** 확률(%, 소수 둘째 자리까지)을 만분율로. 만분율로 나타낼 수 없는 값은 반올림하지 않고 거부한다. */
    public static int basisPoints(String path, double percent) {
        double scaled = percent * 100;
        long rounded = Math.round(scaled);
        if (!(percent >= 0 && percent <= 100) || Math.abs(scaled - rounded) > 1e-6) {
            throw new IllegalArgumentException("도축 확률은 0~100%, 소수 둘째 자리까지입니다: " + path + " = " + percent);
        }
        return (int) rounded;
    }
}
