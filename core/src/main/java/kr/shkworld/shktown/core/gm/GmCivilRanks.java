package kr.shkworld.shktown.core.gm;

import kr.shkworld.shktown.core.civil.CivilRules;

/**
 * GM 직급 선택 화면의 값 (T-CORE-037, UI/UX 기관별 메뉴 {@code shk-gm-civil-rank-<기관>}). 키는 {@code gm_civil_ranks_}를 뺀 이름이다.
 * 조회 대상과 상관없이 civil-service.yml의 기관·직급을 설정 순서대로 보여 준다.
 *
 * <ul>
 *   <li>{@code <기관>_count}: 직급 수</li>
 *   <li>{@code <기관>_<n>_name}, {@code <기관>_<n>_code}: n번째 직급(1부터). n이 직급 수보다 크면 빈 값 (빈 칸을 숨긴다)</li>
 * </ul>
 * 메뉴 단추는 {@code shkgm act civil-appoint <기관> <코드>}를 부른다.
 */
public final class GmCivilRanks {
    private GmCivilRanks() {
    }

    /** @return 모르는 기관·형식이면 null. 공무직 설정이 없으면(rules null) 기관을 알 수 없으므로 null */
    public static String value(CivilRules rules, String key) {
        if (rules == null) {
            return null;
        }
        CivilRules.Agency agency = null;
        for (var candidate : rules.agencies().values()) { // 기관 ID에 밑줄이 들어갈 수 있어 가장 긴 일치를 고른다
            if (key.startsWith(candidate.id() + "_") && (agency == null || candidate.id().length() > agency.id().length())) {
                agency = candidate;
            }
        }
        if (agency == null) {
            return null;
        }
        var rest = key.substring(agency.id().length() + 1);
        if (rest.equals("count")) {
            return Integer.toString(agency.ranks().size());
        }
        int cut = rest.indexOf('_');
        if (cut < 1) {
            return null;
        }
        var field = rest.substring(cut + 1);
        if (!field.equals("name") && !field.equals("code")) {
            return null;
        }
        int slot;
        try {
            slot = Integer.parseInt(rest.substring(0, cut));
        } catch (NumberFormatException e) {
            return null;
        }
        if (slot < 1) {
            return null;
        }
        if (slot > agency.ranks().size()) {
            return "";
        }
        var rank = agency.ranks().get(slot - 1);
        return field.equals("name") ? rank.name() : rank.code();
    }
}
