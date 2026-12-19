package kr.shkworld.shktown.service.gm;

import kr.shkworld.shktown.core.civil.CivilRules;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * GM 확인 화면에 보일 버튼 값 (T-CORE-037). 동작의 {@code names}에 따라 라이센스 ID·기관 ID·직급 코드를 한국어 이름으로
 * 바꿔 보인다: {@code 벌목}. 이름을 모르는 값은 코드 그대로 보인다. 명령 줄에는 코드만 들어간다.
 * 코드를 같이 보이지 않는 것은 확인 화면 한 줄 폭 때문이다 ("경찰청(police) 치안감(superintendent_general) 임명"은 253px로
 * 196px 줄에 들어가지 않는다, UI/UX 2026-12-19).
 */
public final class GmNames {
    private final Function<String, Optional<String>> license;
    private final Supplier<CivilRules> civil;

    /**
     * @param license 라이센스 ID의 표시 이름
     * @param civil   공무직 규칙 (공무직이 꺼져 있으면 null을 돌려준다)
     */
    public GmNames(Function<String, Optional<String>> license, Supplier<CivilRules> civil) {
        this.license = license;
        this.civil = civil;
    }

    /** @param kinds 값마다의 종류 ({@code license}, {@code agency}, {@code rank}). 모자라면 나머지는 그대로 */
    public List<String> show(List<String> kinds, List<String> args) {
        var out = new ArrayList<String>(args.size());
        Optional<CivilRules.Agency> agency = Optional.empty();
        for (int i = 0; i < args.size(); i++) {
            var value = args.get(i);
            var kind = i < kinds.size() ? kinds.get(i) : "";
            Optional<String> name = switch (kind) {
                case "license" -> license.apply(value);
                case "agency" -> {
                    var rules = civil.get();
                    agency = rules == null ? Optional.empty() : rules.agency(value);
                    yield agency.map(CivilRules.Agency::name);
                }
                case "rank" -> agency.flatMap(a -> a.rank(value)).map(CivilRules.Rank::name);
                default -> Optional.empty();
            };
            out.add(name.filter(n -> !n.isBlank()).orElse(value));
        }
        return out;
    }
}
