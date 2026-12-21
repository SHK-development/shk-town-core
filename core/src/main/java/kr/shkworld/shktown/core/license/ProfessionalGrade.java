package kr.shkworld.shktown.core.license;

import java.util.Optional;

/**
 * 전문 라이선스 등급 (공통 라이센스 §3.사: 3급 → 준2급 → 2급 → 준1급 → 1급). DB에는 {@link #code()}로 저장한다.
 * {@link #number()}는 생활 등급처럼 "작을수록 높은 등급"인 정수로, 승급 거래(PromotionService)가 grade → grade−1로 쓴다.
 */
public enum ProfessionalGrade {
    GRADE_3("grade_3", "3급", 5),
    PRE_GRADE_2("pre_grade_2", "준2급", 4),
    GRADE_2("grade_2", "2급", 3),
    PRE_GRADE_1("pre_grade_1", "준1급", 2),
    GRADE_1("grade_1", "1급", 1);

    private final String code;
    private final String label;
    private final int number;

    ProfessionalGrade(String code, String label, int number) {
        this.code = code;
        this.label = label;
        this.number = number;
    }

    public String code() {
        return code;
    }

    public String label() {
        return label;
    }

    public int number() {
        return number;
    }

    /** 다음(한 단계 위) 등급. 1급이면 없다. */
    public Optional<ProfessionalGrade> next() {
        return number == 1 ? Optional.empty() : Optional.of(ofNumber(number - 1));
    }

    /** this가 required 이상(같거나 높은) 등급인가. */
    public boolean atLeast(ProfessionalGrade required) {
        return number <= required.number;
    }

    public static ProfessionalGrade ofCode(String code) {
        for (var grade : values()) {
            if (grade.code.equalsIgnoreCase(code)) {
                return grade;
            }
        }
        throw new IllegalArgumentException("알 수 없는 전문 등급 코드: " + code);
    }

    /** 운영 명령 입력: 코드({@code pre_grade_2}) 또는 이름({@code 준2급}). 번호는 생활 등급과 거꾸로라 받지 않는다. 모르면 빈 값. */
    public static Optional<ProfessionalGrade> parse(String text) {
        for (var grade : values()) {
            if (grade.code.equalsIgnoreCase(text) || grade.label.equals(text)) {
                return Optional.of(grade);
            }
        }
        return Optional.empty();
    }

    public static ProfessionalGrade ofNumber(int number) {
        for (var grade : values()) {
            if (grade.number == number) {
                return grade;
            }
        }
        throw new IllegalArgumentException("알 수 없는 전문 등급 번호: " + number);
    }
}
