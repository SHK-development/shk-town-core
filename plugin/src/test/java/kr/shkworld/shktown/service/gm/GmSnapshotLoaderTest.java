package kr.shkworld.shktown.service.gm;

import kr.shkworld.shktown.core.credit.CreditTypes.Kind;
import kr.shkworld.shktown.core.gm.GmSnapshot;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.bank.BankStorage;
import kr.shkworld.shktown.persistence.civil.CivilStorage;
import kr.shkworld.shktown.persistence.credit.CreditStorage;
import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;
import kr.shkworld.shktown.persistence.license.LifeLicenseSchema;
import kr.shkworld.shktown.persistence.license.ProfessionalLicenseSchema;
import kr.shkworld.shktown.persistence.license.ProfessionalProgressRepository;
import kr.shkworld.shktown.persistence.premium.PremiumStorage;
import kr.shkworld.shktown.persistence.vitals.PlayerVitalsStorage;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.time.Duration;
import java.time.ZoneId;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** GM 조회: 저장소에서 읽은 값이 스냅샷에 들어가고, 한 섹션이 실패해도 나머지는 채워진다. 아무것도 쓰지 않는다. */
class GmSnapshotLoaderTest {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final long NOW = 1_800_000_000_000L;

    private final BankStorage bank = new BankStorage();
    private final CreditStorage credits = new CreditStorage();
    private final PremiumStorage premium = new PremiumStorage();
    private final LifeLicenseRepository life = new LifeLicenseRepository();
    private final ProfessionalProgressRepository professional = new ProfessionalProgressRepository();
    private final CivilStorage civil = new CivilStorage();
    private final PlayerVitalsStorage vitals = new PlayerVitalsStorage();
    private final UUID target = UUID.randomUUID();
    private DataSource db;

    @BeforeEach
    void setUp() throws Exception {
        var h2 = new JdbcDataSource();
        h2.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        db = h2;
        bank.initialize(db);
        credits.initialize(db);
        premium.initialize(db);
        LifeLicenseSchema.initialize(db);
        ProfessionalLicenseSchema.initialize(db);
        civil.initialize(db);
    }

    private GmSnapshotLoader loader() {
        return new GmSnapshotLoader(db, bank, credits, premium, life, professional, null, civil, vitals, () -> null,
                type -> type.getId(), Logger.getAnonymousLogger());
    }

    private GmSnapshotLoader.Live live() {
        return new GmSnapshotLoader.Live(true, OptionalLong.of(NOW), OptionalLong.of(5_000));
    }

    private void seed() throws Exception {
        try (var c = db.getConnection(); var st = c.prepareStatement(
                "INSERT INTO money_ledger_balance (player_uuid, balance, updated_at) VALUES (?, 1234567.90, 1)")) {
            st.setString(1, target.toString());
            st.executeUpdate();
        }
        JdbcTransaction.run(db, c -> credits.grant(c, target, 30, Kind.GRANT, "seed", "test", null, NOW));
        JdbcTransaction.run(db, c -> premium.extend(c, target, Duration.ofDays(1), NOW));
        JdbcTransaction.run(db, c -> life.grantIfMissing(c, target, LicenseType.FISHING, 3, 120));
        JdbcTransaction.run(db, c -> professional.grant(c, target, LicenseType.COOKING));
        JdbcTransaction.run(db, c -> {
            civil.put(c, new CivilStorage.Member(target, "대상", "police", "officer"), "test", NOW);
            return null;
        });
    }

    @Test
    void readsEverySectionFromTheStores() throws Exception {
        seed();
        try (var c = db.getConnection()) {
            vitals.initialize(db);
            vitals.save(c, target, java.util.Map.of("hunger", 74.6), NOW);
        }

        var snapshot = loader().load(target, live());

        assertTrue(snapshot.failed().isEmpty(), () -> "failed=" + snapshot.failed());
        assertEquals("5,000", snapshot.value("balance", SEOUL, NOW));
        assertEquals("1,234,567", snapshot.value("ledger", SEOUL, NOW));
        assertEquals("30", snapshot.value("credit", SEOUL, NOW));
        assertEquals("이용 중", snapshot.value("premium", SEOUL, NOW));
        assertEquals("3급 (120)", snapshot.value("life_fishing", SEOUL, NOW));
        assertTrue(snapshot.value("pro_cooking", SEOUL, NOW).contains("(0)"));
        assertEquals("police", snapshot.value("civil_agency", SEOUL, NOW));
        assertEquals("officer", snapshot.value("civil_rank", SEOUL, NOW));
        assertEquals("75", snapshot.value("vital_hunger", SEOUL, NOW));
    }

    @Test
    void unknownPlayerHasEmptyValuesNotZero() {
        var snapshot = loader().load(UUID.randomUUID(), live());

        assertEquals("", snapshot.value("ledger", SEOUL, NOW));
        assertEquals("0", snapshot.value("credit", SEOUL, NOW));
        assertEquals("없음", snapshot.value("premium", SEOUL, NOW));
        assertEquals("", snapshot.value("life_fishing", SEOUL, NOW));
    }

    @Test
    void oneFailedSectionLeavesTheOthersFilled() throws Exception {
        seed();
        // 능력치 테이블을 만들지 않았다: 그 섹션만 실패한다.

        var snapshot = loader().load(target, live());

        assertEquals(java.util.Set.of(GmSnapshot.VITALS), snapshot.failed());
        assertEquals("", snapshot.value("vital_hunger", SEOUL, NOW));
        assertEquals("1,234,567", snapshot.value("ledger", SEOUL, NOW));
        assertEquals("30", snapshot.value("credit", SEOUL, NOW));
    }

    @Test
    void loadingWritesNothing() throws Exception {
        seed();

        loader().load(target, live());

        try (var c = db.getConnection()) {
            assertEquals(30, credits.balance(c, target));
            assertEquals(1, bank.ledgerBalance(c, target).orElseThrow().compareTo(java.math.BigDecimal.ONE));
        }
    }
}
