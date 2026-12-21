package kr.shkworld.shktown.service.license;

import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.core.license.TutorialLicenseGrantSettings;
import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;
import kr.shkworld.shktown.persistence.license.LifeLicenseSchema;
import kr.shkworld.shktown.persistence.license.PlayerLicenseRepository;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 튜토리얼 마침 여부 (VITAL-REQ-010): 튜토리얼 완료 명령이 주는 최초 생활 라이센스를 가졌는지로 안다. */
class TutorialProgressTest {
    private final PlayerLicenseRepository owned = new PlayerLicenseRepository();
    private final LifeLicenseRepository life = new LifeLicenseRepository();
    private JdbcDataSource db;

    @BeforeEach
    void schema() throws Exception {
        db = new JdbcDataSource();
        db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        LifeLicenseSchema.initialize(db);
    }

    private TutorialProgress progress(LicenseType... types) {
        return new TutorialProgress(owned, new TutorialLicenseGrantSettings(List.of(types), 1, 0));
    }

    private void grant(UUID player, LicenseType type) throws Exception {
        try (var c = db.getConnection()) {
            c.setAutoCommit(false);
            life.grantIfMissing(c, player, type, 1, 0);
            c.commit();
        }
    }

    @Test
    void notCompletedWithoutTheInitialLicenses() throws Exception {
        try (var c = db.getConnection()) {
            assertFalse(progress(LicenseType.WOODCUTTING, LicenseType.MINING).completed(c, UUID.randomUUID()));
        }
    }

    @Test
    void completedAfterTheCompleteCommandGrantedThem() throws Exception {
        var player = UUID.randomUUID();
        grant(player, LicenseType.WOODCUTTING);
        grant(player, LicenseType.MINING);
        try (var c = db.getConnection()) {
            assertTrue(progress(LicenseType.WOODCUTTING, LicenseType.MINING).completed(c, player));
        }
    }

    @Test
    void anotherPlayersLicenseDoesNotCount() throws Exception {
        grant(UUID.randomUUID(), LicenseType.WOODCUTTING);
        try (var c = db.getConnection()) {
            assertFalse(progress(LicenseType.WOODCUTTING).completed(c, UUID.randomUUID()));
        }
    }

    @Test
    void licenseOutsideTheInitialGrantDoesNotCount() throws Exception {
        var player = UUID.randomUUID();
        grant(player, LicenseType.FISHING);
        try (var c = db.getConnection()) {
            assertFalse(progress(LicenseType.WOODCUTTING).completed(c, player));
        }
    }

    @Test
    void emptyGrantListMeansUnknownSoNeverPaused() throws Exception {
        try (var c = db.getConnection()) {
            assertTrue(progress().completed(c, UUID.randomUUID()));
        }
    }
}
