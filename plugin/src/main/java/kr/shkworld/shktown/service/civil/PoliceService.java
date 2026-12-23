package kr.shkworld.shktown.service.civil;

import kr.shkworld.shktown.core.civil.PoliceRules;
import kr.shkworld.shktown.core.civil.SystemCrimeGate;

/**
 * 경찰 기능이 다른 콘텐츠에 내주는 조회 (CIVIL-REQ-029). 시스템 범죄처럼 경찰 인원을 조건으로 삼는 기능이 부른다.
 * 메인 스레드 전용.
 */
public final class PoliceService implements SystemCrimeGate {
    private final CivilService civil;
    private volatile PoliceRules rules;

    public PoliceService(CivilService civil, PoliceRules rules) {
        this.civil = civil;
        this.rules = rules;
    }

    public void reload(PoliceRules next) {
        rules = next;
    }

    /** 무기고에만 둘 수 있는 경찰 장비인가 (CIVIL-REQ-027). */
    public boolean keptInArmory(org.bukkit.inventory.ItemStack item) {
        return item != null && !item.isEmpty()
                && rules.equipment().isEquipment(kr.shkworld.shktown.integration.craftengine.CustomItems.id(item));
    }

    /** 일반 경찰은 본부에서만 직접 출퇴근한다 (CIVIL-REQ-004). @param atHq 등록한 본부가 없으면 비어 있다 */
    public boolean canClock(CivilService.Session session, java.util.Optional<Boolean> atHq) {
        return !rules.clockAtHq() || !session.agency().id().equals(rules.agency()) || atHq.orElse(true);
    }

    /** 실제 출근 경찰 수: 청장·접속 종료 유예 중인 출근자는 넣고 AFK 중인 경찰은 뺀다 (CIVIL-REQ-029, POL-097 D-022). */
    public int onDutyCount() {
        return civil.active(rules.agency());
    }

    /** 지금 근무 중(출근 또는 청장)인 경찰 접속자: 범죄 신고 알림 대상 (theft.md T-3). AFK 경찰도 포함한다. */
    public java.util.Set<java.util.UUID> onDutyIds() {
        return civil.workingIds(rules.agency());
    }

    /**
     * 시스템 범죄를 시작할 수 있는가: 출근 경찰이 {@code police.system-crime.min-on-duty}명 이상이어야 한다. 시작할 때 한 번 확인하고,
     * 시작한 뒤 인원이 줄어도 진행 중인 범죄에는 쓰지 않는다.
     */
    public boolean canStartSystemCrime() {
        return rules.canStartSystemCrime(onDutyCount());
    }

    @Override
    public boolean canStart() {
        return canStartSystemCrime();
    }

    @Override
    public int required() {
        return rules.systemCrime().minOnDuty();
    }
}
