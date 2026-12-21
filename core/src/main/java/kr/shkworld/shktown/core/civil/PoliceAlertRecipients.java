package kr.shkworld.shktown.core.civil;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * 경찰 신고를 받을 사람 (theft.md T-3): 지금 근무 중(출근 또는 청장)인 경찰 기관 소속원과, 운영이 따로 권한을 준 사람.
 * 같은 사람은 한 번만 받는다. 접속 중인 사람만 대상이다.
 */
public final class PoliceAlertRecipients {
    private PoliceAlertRecipients() {}

    /**
     * @param online        접속 중인 플레이어 (이 순서대로 돌려준다)
     * @param onDuty        근무 중인 경찰 기관 소속원
     * @param hasPermission 신고 권한을 가졌는지 (권한 설정이 비어 있으면 늘 false)
     */
    public static Set<UUID> of(Collection<UUID> online, Collection<UUID> onDuty, Predicate<UUID> hasPermission) {
        var working = Set.copyOf(onDuty);
        var recipients = new LinkedHashSet<UUID>();
        for (var id : online) {
            if (working.contains(id) || hasPermission.test(id)) {
                recipients.add(id);
            }
        }
        return recipients;
    }
}
