package kr.shkworld.shktown.core.workbench;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * 제작 도면 규칙 (제작 기획서 CRAFT-REQ-014·017·018). 도면은 아이템마다 남은 기회를 갖고, 성공하면 소모하며 실패하면 기회가
 * 1 줄어 0이 되면 파괴된다. 도면 보호권은 실패 때 기회 차감만 막는다. 인벤토리·아이템 데이터 접근은 플러그인이 하고,
 * 이 클래스는 "어느 도면을 쓰는가"와 "쓴 뒤 무엇이 되는가"만 판정한다.
 *
 * <p>[임시, CRAFT-OPEN-001 개발자 확인 대기] 전용 투입 슬롯이 폐기됐으므로(POL-054) 도면은 인벤토리에서 자동으로 고르고
 * 보호권은 GUI 토글이 켜진 때만 쓴다. 원문의 "슬롯에 등록 = 사용 의사"와 다른 Core 제안이다.
 */
public final class Blueprints {
    private Blueprints() {}

    /** 같은 품목 도면이 여럿일 때 고르는 순서 (설정 {@code blueprint.pick}). */
    public enum Pick {
        /** 남은 기회가 적은 도면부터 (기본). 기회가 얼마 안 남은 도면을 먼저 쓴다. */
        FEWEST_FIRST("fewest-first"),
        /** 남은 기회가 많은 도면부터. */
        MOST_FIRST("most-first");

        private final String code;

        Pick(String code) {
            this.code = code;
        }

        public String code() {
            return code;
        }

        public static Pick ofCode(String code) {
            for (var pick : values()) {
                if (pick.code.equals(code.toLowerCase(Locale.ROOT))) {
                    return pick;
                }
            }
            throw new IllegalArgumentException("알 수 없는 도면 선택 규칙입니다: " + code + " (fewest-first, most-first)");
        }
    }

    /**
     * 직업 설정의 도면 규칙.
     *
     * @param chances        기회 정보가 없는 새 도면의 기본 기회 수 (기획서: 최초 3회)
     * @param pick           도면이 여럿일 때 고르는 순서
     * @param protectionItem 도면 보호권 아이템 ID
     */
    public record Rules(int chances, Pick pick, String protectionItem) {
        public Rules {
            Objects.requireNonNull(pick, "pick");
            Objects.requireNonNull(protectionItem, "protectionItem");
            if (chances < 1 || chances > 100) {
                throw new IllegalArgumentException("도면 기본 기회는 1~100이어야 합니다: " + chances);
            }
            if (protectionItem.isBlank()) {
                throw new IllegalArgumentException("도면 보호권 아이템 ID가 필요합니다.");
            }
        }
    }

    /** 인벤토리에 있는 도면 하나. {@code slot}은 찾은 칸 번호, {@code chances}는 남은 기회. */
    public record Candidate(int slot, int chances) {}

    /** 쓸 도면을 고른다. 순서가 같으면 앞 칸이 먼저다. 후보가 없으면 비어 있다. */
    public static Optional<Candidate> select(List<Candidate> candidates, Pick pick) {
        var byChances = Comparator.comparingInt(Candidate::chances);
        if (pick == Pick.MOST_FIRST) {
            byChances = byChances.reversed();
        }
        return candidates.stream().min(byChances.thenComparingInt(Candidate::slot));
    }

    /** 한 번 제작한 뒤 도면이 어떻게 되는가. */
    public sealed interface Use {
        /** 성공: 도면 1개를 소모한다 (남은 기회와 무관). 보호권은 쓰지 않는다. */
        record Consumed() implements Use {}

        /** 실패했지만 보호권 1개로 지켰다: 보호권만 소모하고 도면 기회는 그대로다. */
        record Protected() implements Use {}

        /** 실패: 기회가 1 줄어 {@code remaining}회가 됐다. */
        record Lowered(int remaining) implements Use {}

        /** 실패해 마지막 기회를 잃었다: 도면 1개를 파괴한다. */
        record Destroyed() implements Use {}
    }

    /**
     * @param chances 제작 전 도면의 남은 기회 (1 이상)
     * @param success 제작 성공 여부
     * @param protect 보호권을 쓸 수 있다 (토글이 켜져 있고 보호권이 있다). 성공에는 쓰지 않는다.
     */
    public static Use apply(int chances, boolean success, boolean protect) {
        if (chances < 1) {
            throw new IllegalArgumentException("남은 기회가 없는 도면은 쓸 수 없습니다: " + chances);
        }
        if (success) {
            return new Use.Consumed();
        }
        if (protect) {
            return new Use.Protected();
        }
        return chances > 1 ? new Use.Lowered(chances - 1) : new Use.Destroyed();
    }
}
