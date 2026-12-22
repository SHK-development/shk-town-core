package kr.shkworld.shktown.service.license;

import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.core.license.TutorialLicenseGrantSettings;
import kr.shkworld.shktown.persistence.license.PlayerLicenseRepository;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

/**
 * 튜토리얼을 마쳤는지 알려 준다. 튜토리얼 완료는 따로 저장하는 상태가 없고, 완료 명령({@code shktown-tutorial-complete})이 주는
 * 최초 생활 라이센스({@code license.life.tutorial-grant.types})를 가졌는지로 판단한다. 그 라이센스는 튜토리얼 말고는 얻는 길이 없다
 * ("living.job.how-to-get.tutorial"). 지급 목록이 비어 있으면 알 수 없으므로 마친 것으로 본다(멈추지 않는다).
 * 조회만 하며 스레드는 호출자가 정한다.
 */
public final class TutorialProgress {
    private final PlayerLicenseRepository licenses;
    private volatile List<LicenseType> grantTypes;

    public TutorialProgress(PlayerLicenseRepository licenses, TutorialLicenseGrantSettings settings) {
        this.licenses = licenses;
        this.grantTypes = settings.types();
    }

    /** 다시 읽기(/shktown reload config). */
    public void reload(TutorialLicenseGrantSettings settings) {
        this.grantTypes = settings.types();
    }

    /** 튜토리얼이 지급한 라이센스 중 하나라도 있으면 마친 것이다. */
    public boolean completed(Connection connection, UUID player) throws SQLException {
        var grantTypes = this.grantTypes;
        if (grantTypes.isEmpty()) {
            return true;
        }
        for (var type : grantTypes) {
            if (licenses.owns(connection, player, type)) {
                return true;
            }
        }
        return false;
    }
}
