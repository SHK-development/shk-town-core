package kr.shkworld.shktown.core.license;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** /shkpro grade 의 등급 입력: 코드(대소문자 무시) 또는 이름. 숫자는 생활 등급과 거꾸로라 받지 않는다. */
class ProfessionalGradeParseTest {
    @Test
    void acceptsEveryCodeAndLabel() {
        for (var grade : ProfessionalGrade.values()) {
            assertEquals(Optional.of(grade), ProfessionalGrade.parse(grade.code()), grade.code());
            assertEquals(Optional.of(grade), ProfessionalGrade.parse(grade.code().toUpperCase()), "코드는 대소문자 무시");
            assertEquals(Optional.of(grade), ProfessionalGrade.parse(grade.label()), grade.label());
        }
    }

    @Test
    void rejectsNumbersAndUnknownText() {
        for (var text : new String[]{"1", "3", "5", "0", "", " ", "grade_4", "준3급", "gradE 3"}) {
            assertEquals(Optional.empty(), ProfessionalGrade.parse(text), "'" + text + "'");
        }
    }
}
