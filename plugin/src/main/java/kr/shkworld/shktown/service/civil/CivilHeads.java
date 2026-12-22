package kr.shkworld.shktown.service.civil;

import java.util.function.Supplier;
import kr.shkworld.shktown.core.civil.CivilRules;
import kr.shkworld.shktown.persistence.civil.CivilStorage;
import kr.shkworld.shktown.service.license.ProfessionalLicenseService;

/**
 * 공무직 소속에서 기관장을 판정한다 (POLICIES-POL-106). 기관장의 전문 슬롯 점유는 이 판정에서 파생하므로
 * 임명·해임·직급 변경·DB 복원·재시작 뒤에도 따로 맞출 상태가 없다.
 */
public final class CivilHeads {
    private CivilHeads() {}

    /** 호출한 연결에서 소속을 읽는다. 소속이 없거나 설정에 없는 기관·직급이면 기관장이 아니다. */
    public static ProfessionalLicenseService.HeadCheck check(Supplier<CivilRules> rules, CivilStorage storage) {
        return (connection, playerId) -> storage.member(connection, playerId)
                .map(member -> rules.get().isHead(member.agency(), member.rank())).orElse(false);
    }
}
