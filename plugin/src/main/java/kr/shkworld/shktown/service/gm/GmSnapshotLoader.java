package kr.shkworld.shktown.service.gm;

import kr.shkworld.shktown.core.civil.CivilRules;
import kr.shkworld.shktown.core.gm.GmSnapshot;
import kr.shkworld.shktown.core.license.LicenseCategory;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.persistence.bank.BankStorage;
import kr.shkworld.shktown.persistence.civil.CivilStorage;
import kr.shkworld.shktown.persistence.credit.CreditStorage;
import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;
import kr.shkworld.shktown.persistence.license.ProfessionalProgressRepository;
import kr.shkworld.shktown.persistence.premium.PremiumStorage;
import kr.shkworld.shktown.persistence.vitals.PlayerVitalsStorage;
import kr.shkworld.shktown.service.license.ProfessionalLicenseService;

import javax.sql.DataSource;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * GM 조회용 {@link GmSnapshot}을 기존 저장소에서 읽는다 (T-CORE-037). 읽기만 하며 아무것도 쓰지 않는다.
 * 비동기 스레드에서 부른다: Bukkit API를 쓰지 않으므로, 접속 상태와 Vault 잔액은 메인 스레드에서 읽어 {@link Live}로 넘긴다.
 *
 * <p>섹션 하나가 실패(테이블 없음 등)해도 나머지는 채운다. 실패한 섹션은 {@link GmSnapshot#failed}에 남고 그 값은 빈 문자열이다.
 * 접속 중인 대상의 저장 전 변경(보관함 등)은 DB에 아직 없을 수 있다.
 */
public final class GmSnapshotLoader {
    /** 메인 스레드에서 읽은 값: 접속 여부, 마지막 접속 시각(밀리초), Vault 잔액(경제 서비스가 없으면 비어 있다). */
    public record Live(boolean online, OptionalLong lastSeenMillis, OptionalLong balance) {}

    private final DataSource database;
    private final BankStorage bank;
    private final CreditStorage credits;
    private final PremiumStorage premium;
    private final LifeLicenseRepository life;
    private final ProfessionalProgressRepository professional;
    private final ProfessionalLicenseService slots;
    private final CivilStorage civil;
    private final PlayerVitalsStorage vitals;
    private final Supplier<CivilRules> civilRules;
    private final Function<LicenseType, String> licenseName;
    private final Logger logger;

    /**
     * @param slots 전문 슬롯 서비스. 설정이 없으면 null (슬롯·장착 목록만 비운다)
     * @param civilRules 공무직 규칙. 공무직이 꺼져 있으면 null을 돌려준다 (코드 그대로 보여 준다)
     * @param licenseName 라이센스의 표시 이름
     */
    public GmSnapshotLoader(DataSource database, BankStorage bank, CreditStorage credits, PremiumStorage premium,
                            LifeLicenseRepository life, ProfessionalProgressRepository professional,
                            ProfessionalLicenseService slots, CivilStorage civil, PlayerVitalsStorage vitals,
                            Supplier<CivilRules> civilRules, Function<LicenseType, String> licenseName, Logger logger) {
        this.database = database;
        this.bank = bank;
        this.credits = credits;
        this.premium = premium;
        this.life = life;
        this.professional = professional;
        this.slots = slots;
        this.civil = civil;
        this.vitals = vitals;
        this.civilRules = civilRules;
        this.licenseName = licenseName;
        this.logger = logger;
    }

    public GmSnapshot load(UUID target, Live live) {
        var failed = new HashSet<String>();
        var ledger = OptionalLong.empty();
        var credit = OptionalLong.empty();
        var premiumUntil = OptionalLong.empty();
        var lifeLicenses = new LinkedHashMap<String, GmSnapshot.Life>();
        var professionals = new LinkedHashMap<String, GmSnapshot.Professional>();
        var civilAgency = "";
        var civilRank = "";
        var vitalValues = new HashMap<String, Double>();
        try (var connection = database.getConnection()) {
            ledger = section(failed, GmSnapshot.LEDGER, OptionalLong.empty(), () -> bank.ledgerBalance(connection, target)
                    .map(value -> OptionalLong.of(value.setScale(0, RoundingMode.FLOOR).longValueExact()))
                    .orElse(OptionalLong.empty()));
            credit = section(failed, GmSnapshot.CREDIT, OptionalLong.empty(),
                    () -> OptionalLong.of(credits.balance(connection, target)));
            premiumUntil = section(failed, GmSnapshot.PREMIUM, OptionalLong.empty(),
                    () -> premium.expiresAt(connection, target));
            section(failed, GmSnapshot.LIFE, null, () -> {
                lifeLicenses.putAll(lifeLicenses(connection, target));
                return null;
            });
            section(failed, GmSnapshot.PROFESSIONAL, null, () -> {
                professionals.putAll(professionals(connection, target));
                return null;
            });
            var member = section(failed, GmSnapshot.CIVIL, java.util.Optional.<CivilStorage.Member>empty(),
                    () -> civil.member(connection, target));
            if (member.isPresent()) {
                var rules = civilRules.get();
                var agency = rules == null ? java.util.Optional.<CivilRules.Agency>empty() : rules.agency(member.get().agency());
                civilAgency = agency.map(CivilRules.Agency::name).orElse(member.get().agency());
                civilRank = agency.flatMap(a -> a.rank(member.get().rank())).map(CivilRules.Rank::name)
                        .orElse(member.get().rank());
            }
            vitalValues.putAll(section(failed, GmSnapshot.VITALS, java.util.Map.<String, Double>of(),
                    () -> vitals.load(connection, target)));
        } catch (SQLException | RuntimeException error) {
            // 연결을 얻지 못했다: 읽지 못한 섹션은 모두 실패로 남긴다.
            logger.log(Level.WARNING, "GM 조회: DB 연결을 쓰지 못했습니다 (" + target + ")", error);
            failed.addAll(List.of(GmSnapshot.LEDGER, GmSnapshot.CREDIT, GmSnapshot.PREMIUM, GmSnapshot.LIFE,
                    GmSnapshot.PROFESSIONAL, GmSnapshot.CIVIL, GmSnapshot.VITALS));
        }
        // 전문 슬롯 서비스는 스스로 연결을 연다: 위 연결을 닫은 뒤에 부른다 (작업 하나가 연결 둘을 잡지 않는다).
        int slotUsed = 0;
        int slotCapacity = 0;
        var equipped = new ArrayList<String>();
        if (slots != null && !failed.contains(GmSnapshot.PROFESSIONAL)) {
            try {
                var usage = slots.getSlotUsage(target);
                slotUsed = usage.used();
                slotCapacity = usage.capacity();
                for (var license : slots.getEquippedLicenses(target)) {
                    equipped.add(LicenseType.byId(license.licenseId()).map(licenseName).orElse(license.licenseId()));
                }
            } catch (SQLException | RuntimeException error) {
                logger.log(Level.WARNING, "GM 조회: 전문 슬롯을 읽지 못했습니다 (" + target + ")", error);
                failed.add(GmSnapshot.PROFESSIONAL);
            }
        }
        return new GmSnapshot(live.online(), live.lastSeenMillis(), live.balance(), ledger, credit, premiumUntil,
                lifeLicenses, professionals, slotUsed, slotCapacity, equipped, civilAgency, civilRank, vitalValues,
                failed);
    }

    @FunctionalInterface
    private interface Read<T> {
        T get() throws SQLException;
    }

    /** 섹션 하나를 읽는다. 실패하면 이름을 남기고 대신 값을 돌려준다. */
    private <T> T section(java.util.Set<String> failed, String name, T fallback, Read<T> read) {
        try {
            return read.get();
        } catch (SQLException | RuntimeException error) {
            logger.log(Level.WARNING, "GM 조회: " + name + "을(를) 읽지 못했습니다", error);
            failed.add(name);
            return fallback;
        }
    }

    private java.util.Map<String, GmSnapshot.Life> lifeLicenses(Connection connection, UUID target) throws SQLException {
        var result = new LinkedHashMap<String, GmSnapshot.Life>();
        for (var type : LicenseType.values()) {
            if (type.getCategory() == LicenseCategory.LIFE) {
                var progress = life.findProgress(connection, target, type);
                progress.ifPresent(value -> result.put(type.getId(), new GmSnapshot.Life(value.grade(), value.experience())));
            }
        }
        return result;
    }

    private java.util.Map<String, GmSnapshot.Professional> professionals(Connection connection, UUID target)
            throws SQLException {
        var result = new LinkedHashMap<String, GmSnapshot.Professional>();
        for (var type : LicenseType.values()) {
            if (type.getCategory() == LicenseCategory.PROFESSIONAL) {
                var progress = professional.find(connection, target, type);
                if (progress.isPresent() && progress.get().owned()) {
                    var value = progress.get();
                    result.put(type.getId(),
                            new GmSnapshot.Professional(value.grade().label(), value.experience(), value.active()));
                }
            }
        }
        return result;
    }
}
