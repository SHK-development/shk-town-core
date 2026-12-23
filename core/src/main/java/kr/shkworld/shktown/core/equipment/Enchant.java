package kr.shkworld.shktown.core.equipment;

import java.util.List;
import java.util.Map;
import java.util.random.RandomGenerator;

import kr.shkworld.shktown.core.vitals.BuffEffect;

/**
 * 인첸트 한 종류 (ENCH-REQ-010·011).
 *
 * @param grades 등급별 수치 확률표. 첫 번째가 I이다
 * @param chance 등급이 나올 확률표 (1부터)
 */
public record Enchant(String id, String name, BuffEffect effect, List<Weighted<Double>> grades, Weighted<Integer> chance) {
    private static final List<String> ROMAN = List.of("I", "II", "III", "IV", "V");

    public Enchant {
        grades = List.copyOf(grades);
        if (grades.isEmpty() || grades.size() > ROMAN.size()) {
            throw new IllegalArgumentException("등급은 1~" + ROMAN.size() + "개여야 합니다: " + grades.size());
        }
    }

    public int maxGrade() {
        return grades.size();
    }

    /** "체력 III" */
    public String title(int grade) {
        return name + " " + ROMAN.get(grade - 1);
    }

    /** 장비에 남는 ID. 등급까지 담아 나중에 이름을 다시 만들 수 있다. */
    public String optionId(int grade) {
        return id + ":" + grade;
    }

    /** 붙이는 순간 수치를 정한다. */
    public EquipOption roll(int grade, RandomGenerator random) {
        return new EquipOption(optionId(grade), Map.of(effect, grades.get(grade - 1).roll(random)));
    }

    /** 이 등급에서 나올 수 있는 수치 범위. 페널티는 음수다. */
    public BuffRange range(int grade) {
        var values = grades.get(grade - 1).chances().keySet();
        return new BuffRange(java.math.BigDecimal.valueOf(values.stream().mapToDouble(Double::doubleValue).min().orElseThrow()),
                java.math.BigDecimal.valueOf(values.stream().mapToDouble(Double::doubleValue).max().orElseThrow()));
    }
}
