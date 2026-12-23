package kr.shkworld.shktown.core.living.resource;

import kr.shkworld.shktown.core.vitals.BuffMath;
import kr.shkworld.shktown.core.vitals.WorkBuffs;
import kr.shkworld.shktown.core.license.LicenseType;

import java.util.List;
import java.util.Map;

public record ResourceNodeRules(LicenseType license, String mob, String tag, int min, int max, long respawnMillis,
                      double reach, double cancelDistance, int releaseGraceTicks, double halfLength, double halfWidth, double height, int ticks, int rankSpeed,
                      int xp, int hitInterval, String hitSound, String finishSound, String progressPrefix, String hintModel,
                      Map<String, Tool> tools, List<String> drops, Map<Integer, List<Integer>> weights,
                      Map<String, Integer> extras) {
    /** 추가 아이템 확률의 분모: 값은 만분율(0.01% 단위)이다. */
    public static final int EXTRA_SCALE = 10_000;

    public record Tool(int speed, int extraPercent) {}

    /**
     * 성공적으로 완료된 작업(채광·벌목) 1회당 경험치. 이전 키 {@code harvest.xp-per-item}은 서버 데이터 폴더에 이미 저장된
     * 설정 파일을 위해 읽기만 지원한다 (새 키가 없을 때만 사용, 파일은 수정하지 않는다).
     */

    public static int percent(int value) {
        if (value < 0 || value > 100) {
            throw new IllegalArgumentException("확률은 0에서 100 사이여야 합니다.");
        }
        return value;
    }

    /**
     * 추가 아이템 확률(퍼센트, 소수 둘째 자리까지)을 만분율로 바꾼다. 설정의 정수 10은 그대로 10%이고(이전 설정 호환),
     * 0.4는 0.4%다. 0.005처럼 만분율로 나타낼 수 없는 값은 조용히 반올림하지 않고 거부한다.
     */
    public static int basisPoints(String id, double percent) {
        double scaled = percent * 100;
        long rounded = Math.round(scaled);
        if (!(percent >= 0 && percent <= 100) || Math.abs(scaled - rounded) > 1e-6) {
            throw new IllegalArgumentException("추가 아이템 확률은 0~100%, 소수 둘째 자리까지입니다: " + id + " = " + percent);
        }
        return (int) rounded;
    }

    /** 추가 아이템 판정. roll은 0 이상 {@link #EXTRA_SCALE} 미만이며 만분율 확률 미만이면 준다. */
    public static boolean extraDrops(int basisPoints, int roll) {
        return roll < basisPoints;
    }

    /** 도구의 추가 획득 판정. roll은 0~99이며 extraPercent 미만이면 자원을 1개 더 준다. */
    public int quantity(int roll, Tool tool) {
        return roll < tool.extraPercent() ? 2 : 1;
    }

    /**
     * 버프를 더한 추가 획득 판정 (COOK-REQ-040). roll은 0 이상 만분율 눈금({@link BuffMath#SCALE}) 미만이고, 도구 확률에
     * 버프 %p를 더한 하나의 확률로 한 번 판정한다 (추가는 최대 1개).
     */
    public int quantity(int roll, Tool tool, double buffPercent) {
        return roll < BuffMath.addBasisPoints(tool.extraPercent() * (BuffMath.SCALE / 100), buffPercent) ? 2 : 1;
    }

    /** 자원 노드 수확 1회의 경험치. 추가 획득으로 늘지 않는다 (POLICIES-POL-032). */
    public int experience() {
        return xp;
    }

    /** 작업 시간(틱). 버프로 줄이는 시간은 {@link WorkBuffs#ticks}가 이 값에서 계산한다. */
    public int duration(int grade, Tool tool) {
        return ticks - (9 - Math.max(5, grade)) * rankSpeed - tool.speed();
    }

    public String drop(int grade, int roll) {
        var values = weights.get(Math.max(5, grade));
        for (int index = 0; index < values.size(); index++) {
            roll -= values.get(index);
            if (roll < 0) {
                return drops.get(index);
            }
        }
        throw new IllegalArgumentException("광물 판정 값이 범위를 벗어났습니다.");
    }
}
