package kr.shkworld.shktown.config.repair;

import kr.shkworld.shktown.core.repair.AgencyEquipment;
import kr.shkworld.shktown.core.repair.RepairProfile;
import kr.shkworld.shktown.core.vitals.Work;

import java.util.List;
import java.util.Map;

/**
 * repair.yml의 읽은 값. 시설 ID는 {@code station}·{@code merchant}와 기관 ID({@code police} 등)이며
 * {@code /shkrepair open <시설>}의 인자와 같다.
 *
 * @param openDistance       NPC에서 열 수 있는 거리(블록). refs가 있는 시설에만 적용
 * @param protectionEnabled  보호권 선택 UI·소모를 켰는지 (2단계, 기본 꺼짐)
 * @param protectionItem     보호권 CraftEngine 아이템 ID (임시)
 * @param statBonusRequested repair_3 보너스를 켜 달라는 설정 (REPAIR-REQ-036 미결정이라 적용하지 않는다)
 * @param workWear           생활 작업에 한 번 성공할 때 도구가 닳는 양 (REPAIR-REQ-055, 임시)
 */
public record RepairSettings(boolean enabled, double openDistance, Map<String, Facility> facilities,
                             boolean protectionEnabled, String protectionItem, boolean statBonusRequested,
                             AgencyEquipment equipment, Map<Work, Integer> workWear) {
    /** 수리를 받는 시설. 기관 시설은 {@code account}가 있고 수리비를 그 예산에서 직접 낸다 (REPAIR-REQ-061). */
    public record Facility(String id, RepairProfile profile, String account, List<String> refs) {
        public boolean agency() {
            return account != null;
        }
    }
}
