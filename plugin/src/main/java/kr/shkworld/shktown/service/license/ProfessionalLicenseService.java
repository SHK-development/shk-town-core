package kr.shkworld.shktown.service.license;

import kr.shkworld.shktown.core.license.ProfessionalSlotSettings;

import kr.shkworld.shktown.core.license.LicenseCategory;
import kr.shkworld.shktown.core.license.LicenseType;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

public final class ProfessionalLicenseService {
    private static final java.util.logging.Logger LOGGER =
            java.util.logging.Logger.getLogger(ProfessionalLicenseService.class.getName());

    public enum Result {
        ACTIVATED,
        ALREADY_ACTIVE,
        RELINQUISHED,
        ALREADY_INACTIVE,
        NOT_OWNED,
        NOT_PROFESSIONAL,
        SLOTS_FULL,
        /** 기관장은 전문 슬롯을 전부 점유해 장착할 수 없다 (POLICIES-POL-106). */
        HEAD_RESERVED
    }

    /**
     * 기관장 판정 (POLICIES-POL-106). 소속은 공무직 테이블에 한 곳만 저장하고, 기관장의 점유 칸은 슬롯을 계산할 때마다 여기서
     * 파생한다(별도로 저장하지 않으므로 임명·해임·복원·재시작 뒤에도 항상 같다). 호출한 연결(트랜잭션)에서 읽는다.
     */
    @FunctionalInterface
    public interface HeadCheck {
        boolean isHead(Connection connection, UUID playerId) throws SQLException;
    }

    private final DataSource dataSource;
    private volatile ProfessionalSlotSettings settings;
    /** 장착·해제·확장이 커밋된 뒤 부른다 (수첩 칸 캐시 비우기, L4 D7). 커밋한 스레드에서 불린다. */
    private volatile java.util.function.Consumer<UUID> slotsChanged = id -> { };
    /** 공무직이 꺼져 있으면 기관장이 없다. */
    private volatile HeadCheck headCheck = (connection, playerId) -> false;

    public ProfessionalLicenseService(DataSource dataSource, ProfessionalSlotSettings settings) {
        this.dataSource = Objects.requireNonNull(dataSource);
        this.settings = Objects.requireNonNull(settings);
    }

    /** @param head 기관장이라 칸을 전부 점유 중이다 (POLICIES-POL-106) */
    public record SlotUsage(int used, int capacity, boolean head) {
        public SlotUsage(int used, int capacity) {
            this(used, capacity, false);
        }

        public int available() {
            return Math.max(0, capacity - used);
        }
    }

    public SlotUsage getSlotUsage(UUID playerId) throws SQLException {
        Objects.requireNonNull(playerId);

        String sql = """
            SELECT a.license_id, slots.extra_slots
            FROM (
                SELECT COALESCE(
                    (SELECT extra_slots
                     FROM professional_license_slots
                     WHERE player_uuid = ?),
                    0
                ) AS extra_slots
            ) slots
            LEFT JOIN active_professional_licenses a ON a.player_uuid = ?
            """;

        try (var connection = dataSource.getConnection()) {
            if (headCheck.isHead(connection, playerId)) {
                int head = settings.headOccupancy();
                return new SlotUsage(head, head, true);
            }
            try (var statement = connection.prepareStatement(sql)) {
                statement.setString(1, playerId.toString());
                statement.setString(2, playerId.toString());

                try (var rows = statement.executeQuery()) {
                    rows.next();
                    int capacity = settings.capacity(rows.getInt("extra_slots"));
                    return new SlotUsage(sumSlotCosts(rows), capacity);
                }
            }
        }
    }

    /** 기관장을 맡거나 그만둔 뒤에 부른다: 수첩 칸 캐시를 비운다. 커밋 뒤 아무 스레드에서나 부를 수 있다. */
    public void headChanged(UUID playerId) {
        notifySlotsChanged(Objects.requireNonNull(playerId));
    }

    /** 기관장 판정을 연결한다 (POLICIES-POL-106). 공무직을 켤 때 한 번 부른다. */
    public void headCheck(HeadCheck check) {
        headCheck = Objects.requireNonNull(check);
    }

    /**
     * 기관장 임명 전 확인 (POLICIES-POL-106): 장착 중인 전문 라이센스 ID. 비어 있어야 임명할 수 있다 (자동 해제하면
     * 자격증이 사라지므로 임명을 거부한다). 슬롯 행을 잠가 동시에 하는 장착을 기다리게 하므로 <b>임명하는 트랜잭션의 첫 문장</b>으로
     * 부르고, 임명 기록(소속 저장)을 같은 트랜잭션에서 한다. 그러면 이 뒤의 장착은 기관장 판정에서 막힌다.
     */
    public List<String> equippedForAppointment(Connection connection, UUID playerId) throws SQLException {
        Objects.requireNonNull(playerId);
        lockSlots(connection, playerId);
        try (var statement = connection.prepareStatement(
                "SELECT license_id FROM active_professional_licenses WHERE player_uuid = ? ORDER BY license_id")) {
            statement.setString(1, playerId.toString());
            try (var rows = statement.executeQuery()) {
                var equipped = new ArrayList<String>();
                while (rows.next()) {
                    equipped.add(rows.getString(1));
                }
                return List.copyOf(equipped);
            }
        }
    }

    public record EquippedLicense(String licenseId, String gradeCode, int experience) {}

    public List<EquippedLicense> getEquippedLicenses(UUID playerId) throws SQLException {
        Objects.requireNonNull(playerId);

        String sql = """
            SELECT a.license_id, p.grade_code, p.experience
            FROM active_professional_licenses a
            LEFT JOIN professional_license_progress p
              ON p.player_uuid = a.player_uuid
             AND p.license_id = a.license_id
            WHERE a.player_uuid = ?
            ORDER BY a.license_id
            """;

        try (var connection = dataSource.getConnection();
             var statement = connection.prepareStatement(sql)) {
            statement.setString(1, playerId.toString());

            try (var rows = statement.executeQuery()) {
                var equipped = new ArrayList<EquippedLicense>();

                while (rows.next()) {
                    String licenseId = rows.getString("license_id");
                    String gradeCode = rows.getString("grade_code");

                    if (gradeCode == null) {
                        throw new SQLException("장착된 전문 자격의 성장 기록이 없습니다. player=" + playerId + ", license=" + licenseId);
                    }

                    equipped.add(new EquippedLicense(licenseId, gradeCode, rows.getInt("experience")));
                }

                return List.copyOf(equipped);
            }
        }
    }

    public Result activate(UUID playerId, LicenseType type) throws SQLException {
        return change(playerId, type.getId(), type.getCategory(), true);
    }

    /** 장착 결과. SLOTS_FULL이면 shortage가 부족한 칸수다 (안내용). */
    public record Equip(Result result, int shortage) {}

    /** 자격증 우클릭 장착. 슬롯이 부족하면 장착하지 않고 부족한 칸수를 돌려준다 (자격증 소모 여부는 호출자가 결과로 정한다). */
    public Equip equip(UUID playerId, LicenseType type) throws SQLException {
        var result = activate(playerId, type);
        if (result != Result.SLOTS_FULL) {
            return new Equip(result, 0);
        }
        var usage = getSlotUsage(playerId);
        return new Equip(result, Math.max(1, usage.used() + settings.occupancy(type.getId()) - usage.capacity()));
    }

    /** 장착·해제·확장이 커밋될 때 알림을 받는다. 리스너는 어느 스레드에서든 불릴 수 있다. */
    public void onSlotsChanged(java.util.function.Consumer<UUID> listener) {
        slotsChanged = Objects.requireNonNull(listener);
    }

    /** 커밋 뒤에 부른다. 알림이 실패해도 이미 커밋된 결과를 실패로 바꾸지 않는다 (캐시는 3초 뒤 저절로 다시 읽는다). */
    private void notifySlotsChanged(UUID playerId) {
        try {
            slotsChanged.accept(playerId);
        } catch (RuntimeException failure) {
            LOGGER.log(java.util.logging.Level.WARNING, "전문 라이센스 칸 변경 알림 실패: " + playerId, failure);
        }
    }

    public int occupancy(LicenseType type) {
        return settings.occupancy(type.getId());
    }

    public Result relinquish(UUID playerId, LicenseType type) throws SQLException {
        return change(playerId, type.getId(), type.getCategory(), false);
    }

    public boolean hasEverAcquired(UUID playerId, LicenseType type) throws SQLException {
        Objects.requireNonNull(playerId);
        if (type.getCategory() != LicenseCategory.PROFESSIONAL) {
            throw new IllegalArgumentException("전문 라이선스만 취득 이력을 조회할 수 있습니다.");
        }

        try (var connection = dataSource.getConnection()) {
            return hasEverAcquired(connection, playerId, type);
        }
    }

    private boolean hasEverAcquired(Connection connection, UUID playerId, LicenseType type) throws SQLException {
        // 최초 취득 시 3급 성장 기록이 생기며, 해제 후에도 남는다.
        String sql = """
                SELECT 1 FROM professional_license_progress
                WHERE player_uuid = ? AND license_id = ?
                """;
        try (var statement = connection.prepareStatement(sql)) {
            statement.setString(1, playerId.toString());
            statement.setString(2, type.getId());
            try (var rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    // 공개 진입점은 LicenseType에서 ID와 분류를 함께 가져온다.
    // 같은 패키지의 DB 테스트는 아직 출시하지 않은 전문 자격 ID를 사용할 수 있다.
    Result change(UUID playerId, String licenseId, LicenseCategory category, boolean activate) throws SQLException {
        Objects.requireNonNull(playerId);
        if (category != LicenseCategory.PROFESSIONAL) {
            return Result.NOT_PROFESSIONAL;
        }

        try (var connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                int extraSlots = lockSlots(connection, playerId);
                // 슬롯 행을 잠근 뒤에 소속을 읽는다: 같은 시점의 기관장 임명(equippedForAppointment)과 직렬화된다.
                boolean head = activate && headCheck.isHead(connection, playerId);
                Result result = changeLocked(connection, playerId, licenseId, activate, settings.capacity(extraSlots), head);
                connection.commit();
                if (result == Result.ACTIVATED || result == Result.RELINQUISHED) {
                    notifySlotsChanged(playerId);
                }
                return result;
            } catch (SQLException | RuntimeException failure) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
                throw failure;
            }
        }
    }

    /** 슬롯 확장 결과 (LICENSE-REQ-014). */
    public enum Expansion {
        EXPANDED,
        /** 크레딧 부족: 아무것도 바꾸지 않았다. */
        INSUFFICIENT,
        /** 최대 칸이거나 확장 비용이 설정되지 않았다. */
        MAXED,
        /** 확인 뒤 추가 칸 수가 바뀌었다(중복 요청 등). 차감하지 않았다. */
        CHANGED,
        /** 재임 중인 기관장이다: 슬롯 9칸이 모두 열려 있어 확장할 수 없다. 아무것도 바꾸지 않았다. [임시] PM 결정 2026-12-20, T-PM-012 */
        HEAD
    }

    /** @param capacity 처리 뒤 칸 수, @param cost 이번 칸 비용(MAXED면 -1), @param balance 처리 뒤(또는 현재) CD 잔액 */
    public record SlotExpansion(Expansion result, int capacity, long cost, long balance) {}

    /** [비동기] 수첩 전문 탭 장비창 (LICENSE-REQ-033). 장착 순서는 라이센스 ID 순이다. */
    public kr.shkworld.shktown.core.license.ProfessionalSlotBoard slotBoard(UUID playerId) throws SQLException {
        int extra;
        boolean head;
        try (var connection = dataSource.getConnection()) {
            head = headCheck.isHead(connection, playerId);
            try (var statement = connection.prepareStatement(
                    "SELECT extra_slots FROM professional_license_slots WHERE player_uuid = ?")) {
                statement.setString(1, playerId.toString());
                try (var rows = statement.executeQuery()) {
                    extra = rows.next() ? rows.getInt(1) : 0;
                }
            }
        }
        var settings = this.settings;
        var equipped = getEquippedLicenses(playerId).stream().map(EquippedLicense::licenseId).toList();
        if (head) {
            return kr.shkworld.shktown.core.license.ProfessionalSlotBoard.reserved(equipped, settings::occupancy,
                    settings.maximum());
        }
        return kr.shkworld.shktown.core.license.ProfessionalSlotBoard.of(equipped, settings::occupancy,
                settings.capacity(extra), settings.maximum(), settings.nextExpansionCost(extra));
    }

    /** 확장 확인 화면용: 현재 추가 칸 수, 칸 수, 다음 비용(-1이면 불가), CD 잔액, 재임 중인 기관장 여부(확장 거부). */
    public record ExpansionQuote(int extraSlots, int capacity, long nextCost, long balance, boolean head) {}

    /** 다시 읽기(/shktown reload config). 이미 장착한 라이센스는 그대로 두고 다음 장착·확장부터 새 값을 쓴다. */
    public void reload(ProfessionalSlotSettings settings) {
        this.settings = Objects.requireNonNull(settings);
    }

    public ProfessionalSlotSettings settings() {
        return settings;
    }

    /** [비동기] 확장 안내에 쓸 현재 상태. 슬롯 행이 없으면 추가 0칸. */
    public ExpansionQuote quoteExpansion(UUID playerId, kr.shkworld.shktown.persistence.credit.CreditStorage credits)
            throws SQLException {
        var settings = this.settings;
        try (var connection = dataSource.getConnection()) {
            if (headCheck.isHead(connection, playerId)) {
                return new ExpansionQuote(0, settings.maximum(), -1, credits.balance(connection, playerId), true);
            }
            int extra = 0;
            try (var statement = connection.prepareStatement(
                    "SELECT extra_slots FROM professional_license_slots WHERE player_uuid = ?")) {
                statement.setString(1, playerId.toString());
                try (var rows = statement.executeQuery()) {
                    if (rows.next()) {
                        extra = rows.getInt(1);
                    }
                }
            }
            return new ExpansionQuote(extra, settings.capacity(extra), settings.nextExpansionCost(extra),
                    credits.balance(connection, playerId), false);
        }
    }

    /**
     * [비동기] 추가 칸이 {@code expectedExtra}개이고 비용이 안내한 {@code expectedCost} 그대로일 때 한 칸을 크레딧으로 늘린다 (크레딧 기획서 §3.라).
     * 슬롯 행 잠금 → 비용 확인 → CD 차감 → 추가 칸 +1을 한 트랜잭션으로 처리한다(둘 다 되거나 둘 다 안 된다).
     * 같은 칸은 장부 참조({@code proslot:<uuid>:<n>})와 {@code expectedExtra} 조건 때문에 한 번만 결제된다.
     */
    public SlotExpansion expand(UUID playerId, int expectedExtra, long expectedCost,
                                kr.shkworld.shktown.persistence.credit.CreditStorage credits) throws SQLException {
        Objects.requireNonNull(playerId);
        var settings = this.settings;
        try (var connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                int extra = lockSlots(connection, playerId);
                long cost = settings.nextExpansionCost(extra);
                SlotExpansion outcome;
                // 슬롯 행을 잠근 같은 연결에서 다시 확인한다: 견적과 확정 사이에 기관장이 된 경우도 막는다.
                if (headCheck.isHead(connection, playerId)) {
                    outcome = new SlotExpansion(Expansion.HEAD, settings.maximum(), cost,
                            credits.balance(connection, playerId));
                } else if (extra != expectedExtra) {
                    outcome = new SlotExpansion(Expansion.CHANGED, settings.capacity(extra), cost,
                            credits.balance(connection, playerId));
                } else if (cost < 0) {
                    outcome = new SlotExpansion(Expansion.MAXED, settings.capacity(extra), cost,
                            credits.balance(connection, playerId));
                } else if (cost != expectedCost) {
                    outcome = new SlotExpansion(Expansion.CHANGED, settings.capacity(extra), cost,
                            credits.balance(connection, playerId));
                } else {
                    int capacity = settings.capacity(extra + 1);
                    var spent = credits.spend(connection, playerId, cost, kr.shkworld.shktown.core.credit.CreditTypes.Kind.SPEND,
                            "proslot:" + playerId + ":" + (extra + 1), "player:" + playerId,
                            "전문 라이센스 슬롯 " + capacity + "칸", System.currentTimeMillis());
                    if (spent.outcome() == kr.shkworld.shktown.core.credit.CreditTypes.Outcome.INSUFFICIENT) {
                        outcome = new SlotExpansion(Expansion.INSUFFICIENT, settings.capacity(extra), cost, spent.balance());
                    } else if (!spent.applied()) {
                        outcome = new SlotExpansion(Expansion.CHANGED, settings.capacity(extra), cost, spent.balance());
                    } else {
                        try (var statement = connection.prepareStatement("""
                                UPDATE professional_license_slots SET extra_slots = extra_slots + 1
                                WHERE player_uuid = ? AND extra_slots = ?""")) {
                            statement.setString(1, playerId.toString());
                            statement.setInt(2, extra);
                            if (statement.executeUpdate() != 1) {
                                throw new SQLException("슬롯 행이 잠금 중에 바뀌었습니다: " + playerId);
                            }
                        }
                        outcome = new SlotExpansion(Expansion.EXPANDED, capacity, cost, spent.balance());
                    }
                }
                if (outcome.result() == Expansion.EXPANDED) {
                    connection.commit();
                    notifySlotsChanged(playerId);
                } else {
                    connection.rollback();
                }
                return outcome;
            } catch (SQLException | RuntimeException failure) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
                throw failure;
            }
        }
    }

    private int lockSlots(Connection connection, UUID playerId) throws SQLException {
        String ensureRow = """
                INSERT INTO professional_license_slots (player_uuid)
                VALUES (?)
                ON DUPLICATE KEY UPDATE
                    player_uuid = professional_license_slots.player_uuid
                """;
        try (var statement = connection.prepareStatement(ensureRow)) {
            statement.setString(1, playerId.toString());
            statement.executeUpdate();
        }

        String lockRow = """
                SELECT extra_slots FROM professional_license_slots
                WHERE player_uuid = ? FOR UPDATE
                """;
        try (var statement = connection.prepareStatement(lockRow)) {
            statement.setString(1, playerId.toString());
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) {
                    throw new SQLException("슬롯 관리 행을 찾을 수 없습니다: " + playerId);
                }
                return rows.getInt("extra_slots");
            }
        }
    }

    private Result changeLocked(Connection connection, UUID playerId, String licenseId, boolean activate, int capacity,
                                boolean head) throws SQLException {
        // 보유한 자격 중 요청한 자격 한 개를 조회하고 활성 여부도 함께 확인한다.
        String find = """
                SELECT a.license_id AS active_id
                FROM player_licenses p
                LEFT JOIN active_professional_licenses a
                  ON a.player_uuid = p.player_uuid AND a.license_id = p.license_id
                WHERE p.player_uuid = ? AND p.license_id = ?
                """;
        boolean active;
        try (var statement = connection.prepareStatement(find)) {
            statement.setString(1, playerId.toString());
            statement.setString(2, licenseId);
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return Result.NOT_OWNED;
                }
                active = rows.getString("active_id") != null;
            }
        }

        if (activate && active) {
            return Result.ALREADY_ACTIVE;
        }
        if (!activate && !active) {
            return Result.ALREADY_INACTIVE;
        }
        if (activate && head) {
            return Result.HEAD_RESERVED;
        }
        if (activate && usedSlots(connection, playerId) + settings.occupancy(licenseId) > capacity) {
            return Result.SLOTS_FULL;
        }

        if (activate) {
            try (var statement = connection.prepareStatement("""
            INSERT INTO active_professional_licenses (player_uuid, license_id)
            VALUES (?, ?)
            """)) {
                statement.setString(1, playerId.toString());
                statement.setString(2, licenseId);
                statement.executeUpdate();
            }
            return Result.ACTIVATED;
        }

        try (var statement = connection.prepareStatement("""
        DELETE FROM active_professional_licenses
        WHERE player_uuid = ? AND license_id = ?
        """)) {
            statement.setString(1, playerId.toString());
            statement.setString(2, licenseId);
            if (statement.executeUpdate() != 1) {
                throw new SQLException("직접 해제할 전문 자격의 활성 기록이 없습니다.");
            }
        }

        try (var statement = connection.prepareStatement("""
        DELETE FROM player_licenses
        WHERE player_uuid = ? AND license_id = ?
        """)) {
            statement.setString(1, playerId.toString());
            statement.setString(2, licenseId);
            if (statement.executeUpdate() != 1) {
                throw new SQLException("직접 해제할 전문 자격의 보유 기록이 없습니다.");
            }
        }

        return Result.RELINQUISHED;
    }

    private int usedSlots(Connection connection, UUID playerId) throws SQLException {
        String sql = """
                SELECT license_id FROM active_professional_licenses WHERE player_uuid = ?
                """;
        try (var statement = connection.prepareStatement(sql)) {
            statement.setString(1, playerId.toString());
            try (var rows = statement.executeQuery()) {
                return rows.next() ? sumSlotCosts(rows) : 0;
            }
        }
    }

    private int sumSlotCosts(ResultSet rows) throws SQLException {
        int used = 0;
        do {
            String id = rows.getString("license_id");
            if (id != null) {
                used += settings.occupancy(id);
            }
        } while (rows.next());
        return used;
    }

    /**
     * 칸을 잠그고 선행 이력({@link LicenseType#requiredHistory()})을 확인한 뒤 보유를 기록하는 취득 계약.
     * 지금은 main 코드에서 부르는 곳이 없다(테스트 전용): 플레이어 구매는 ProfessionCommands, 운영진 지급 /shkpro grant는
     * 복구·시험용 예외라 progress.grant를 곧바로 쓴다(PM 12-19). 퀘스트 보상처럼 조건을 지키는 지급 경로가 생기면 이것을 쓴다.
     */
    public void acquire(UUID playerId, LicenseType type) throws SQLException {
        Objects.requireNonNull(type);

        if (type.getCategory() != LicenseCategory.PROFESSIONAL) {
            throw new IllegalArgumentException("전문 라이선스만 취득할 수 있습니다.");
        }

        acquireProfessional(playerId, type.getId());
    }

    void acquireProfessional(UUID playerId, String licenseId) throws SQLException {
        Objects.requireNonNull(playerId);
        Objects.requireNonNull(licenseId);

        try (var connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                lockSlots(connection, playerId);
                var required = LicenseType.byId(licenseId).flatMap(LicenseType::requiredHistory);
                if (required.isPresent() && !hasEverAcquired(connection, playerId, required.get())) {
                    throw new IllegalStateException(licenseId + "을(를) 취득하려면 " + required.get().getId() + " 취득 이력이 필요합니다.");
                }

                String grant = """
                    INSERT INTO player_licenses (player_uuid, license_id)
                    VALUES (?, ?)
                    ON DUPLICATE KEY UPDATE license_id = player_licenses.license_id
                    """;
                try (var statement = connection.prepareStatement(grant)) {
                    statement.setString(1, playerId.toString());
                    statement.setString(2, licenseId);
                    statement.executeUpdate();
                }

                String initializeProgress = """
                    INSERT INTO professional_license_progress
                        (player_uuid, license_id, grade_code, experience)
                    VALUES (?, ?, 'grade_3', 0)
                    ON DUPLICATE KEY UPDATE
                        license_id = professional_license_progress.license_id
                    """;
                try (var statement = connection.prepareStatement(initializeProgress)) {
                    statement.setString(1, playerId.toString());
                    statement.setString(2, licenseId);
                    statement.executeUpdate();
                }

                connection.commit();
            } catch (SQLException | RuntimeException failure) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
                throw failure;
            }
        }
    }
}
