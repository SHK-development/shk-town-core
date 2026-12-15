package kr.shkworld.shktown.persistence.living;

import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;
import kr.shkworld.shktown.persistence.SqlSchema;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class LivingDeliveryStorage {
    public record Legacy(int grade, int xp, Map<String, Long> delivered) {
        static final Legacy EMPTY = new Legacy(0, 0, Map.of());
    }

    private static final String WOODCUTTING = LicenseType.WOODCUTTING.getId();

    private final LifeLicenseRepository licenses;
    private final JavaPlugin plugin;
    private final Set<UUID> imported = ConcurrentHashMap.newKeySet();

    public LivingDeliveryStorage(JavaPlugin plugin, LifeLicenseRepository licenses) {
        this.plugin = plugin;
        this.licenses = licenses;
    }

    /** 기존 {@code woodcutting_deliveries}는 이전 기록의 원본으로만 남긴다 (삭제하지 않음, 새 기록은 쓰지 않음). */
    public void initialize(DataSource source) throws IOException, SQLException {
        SqlSchema.run(source, List.of("/db/woodcutting_deliveries.sql", "/db/woodcutting_imports.sql",
                "/db/life_deliveries.sql"));
    }

    /**
     * 기존 벌목 납품 기록을 {@code life_deliveries}로 복사하고 누락이 없는지 확인한다. 새 테이블에 없는 키만 넣고
     * 덮어쓰지 않으므로 여러 번 실행해도 결과가 같다 (새 테이블의 값이 최신). 실패하면 예외를 던지고 아무것도 바꾸지
     * 않는다. 호출자는 이때 납품 기능을 켜지 않는다.
     *
     * @return 이번에 복사한 행 수
     */
    public int copyWoodcuttingDeliveries(DataSource source) throws SQLException {
        try (var connection = source.getConnection()) {
            connection.setAutoCommit(false);
            try {
                int copied = update(connection, """
                        INSERT INTO life_deliveries (player_uuid, license_id, tier, day_number)
                        SELECT w.player_uuid, ?, w.tier, w.day_number FROM woodcutting_deliveries w
                        WHERE NOT EXISTS (SELECT 1 FROM life_deliveries l
                                          WHERE l.player_uuid = w.player_uuid AND l.license_id = ? AND l.tier = w.tier)
                        """, WOODCUTTING, WOODCUTTING);
                try (var statement = connection.prepareStatement("""
                        SELECT COUNT(*) FROM woodcutting_deliveries w
                        WHERE NOT EXISTS (SELECT 1 FROM life_deliveries l
                                          WHERE l.player_uuid = w.player_uuid AND l.license_id = ? AND l.tier = w.tier)
                        """)) {
                    statement.setString(1, WOODCUTTING);
                    try (var rows = statement.executeQuery()) {
                        rows.next();
                        long missing = rows.getLong(1);
                        if (missing != 0) {
                            throw new SQLException("벌목 납품 기록 복사 후 누락 " + missing + "건");
                        }
                    }
                }
                connection.commit();
                return copied;
            } catch (SQLException | RuntimeException error) {
                connection.rollback();
                throw error;
            }
        }
    }

    /** Skript 이전 데이터는 벌목에만 있다 (RESOURCE-NODE-OPEN-003). 다른 직업은 항상 비어 있다. */
    public LifeLicenseRepository licenses() {
        return licenses;
    }

    public Legacy legacyFor(LicenseType type, UUID id) {
        return type == LicenseType.WOODCUTTING ? readLegacy(id) : Legacy.EMPTY;
    }

    public Optional<LifeLicenseRepository.Progress> progress(Connection connection, UUID id, LicenseType type, Legacy old)
            throws SQLException {
        if (type == LicenseType.WOODCUTTING && (old.grade() != 0 || !old.delivered().isEmpty())) {
            importWoodcutting(connection, id, old);
            imported.add(id);
        }
        return licenses.findProgress(connection, id, type);
    }

    private void importWoodcutting(Connection connection, UUID id, Legacy old) throws SQLException {
        connection.setAutoCommit(false);
        try {
            // The primary key locks this player's import until the transaction commits.
            update(connection, """
                    INSERT INTO woodcutting_imports (player_uuid, imported) VALUES (?, FALSE)
                    ON DUPLICATE KEY UPDATE imported = woodcutting_imports.imported
                    """, id.toString());
            if (update(connection, "UPDATE woodcutting_imports SET imported = TRUE WHERE player_uuid = ? AND imported = FALSE",
                    id.toString()) == 1) {
                if (old.grade() != 0) {
                    // 옛 경험치도 현재 급수 상한까지만 가져온다 (개발자 확정 2026-12-16: 초과분은 상한으로, 이월 없음)
                    int limit = licenses.experienceLimit(LicenseType.WOODCUTTING, old.grade());
                    int xp = limit >= 0 ? Math.min(old.xp(), limit) : old.xp();
                    licenses.grantIfMissing(connection, id, LicenseType.WOODCUTTING, old.grade(), xp);
                    update(connection, """
                            UPDATE life_license_progress SET experience = ?, grade = ?
                            WHERE player_uuid = ? AND license_id = 'woodcutting'
                              AND (grade > ? OR (grade = ? AND experience < ?))
                            """, xp, old.grade(), id.toString(), old.grade(), old.grade(), xp);
                }
                for (var delivery : old.delivered().entrySet()) {
                    reserveDay(connection, id, LicenseType.WOODCUTTING, delivery.getKey(), delivery.getValue());
                }
            }
            connection.commit();
        } catch (SQLException | RuntimeException error) {
            connection.rollback();
            throw error;
        } finally {
            connection.setAutoCommit(true);
        }
    }

    /** 직업·퀘스트별 하루 1회 (POLICIES-POL-026). 같은 날 이미 예약했으면 false. */
    public boolean reserveDay(Connection connection, UUID id, LicenseType type, String tier, long day) throws SQLException {
        update(connection, """
                INSERT INTO life_deliveries (player_uuid, license_id, tier, day_number) VALUES (?, ?, ?, -1)
                ON DUPLICATE KEY UPDATE day_number = life_deliveries.day_number
                """, id.toString(), type.getId(), tier);
        return update(connection, """
                UPDATE life_deliveries SET day_number = ?
                WHERE player_uuid = ? AND license_id = ? AND tier = ? AND day_number < ?
                """, day, id.toString(), type.getId(), tier, day) == 1;
    }

    /** 오늘 이미 완료했는지만 읽는다 (예약하지 않음). 재료 부족보다 먼저 "완료"를 안내하는 데 쓴다. */
    public boolean doneToday(Connection connection, UUID id, LicenseType type, String tier, long day) throws SQLException {
        try (var statement = connection.prepareStatement("""
                SELECT 1 FROM life_deliveries WHERE player_uuid = ? AND license_id = ? AND tier = ? AND day_number >= ?
                """)) {
            statement.setString(1, id.toString());
            statement.setString(2, type.getId());
            statement.setString(3, tier);
            statement.setLong(4, day);
            try (var rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    public void releaseDay(Connection connection, UUID id, LicenseType type, String tier, long day) throws SQLException {
        update(connection, """
                DELETE FROM life_deliveries WHERE player_uuid = ? AND license_id = ? AND tier = ? AND day_number = ?
                """, id.toString(), type.getId(), tier, day);
    }

    private static int update(Connection connection, String sql, Object... args) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < args.length; index++) {
                statement.setObject(index + 1, args[index]);
            }
            return statement.executeUpdate();
        }
    }

    public Legacy readLegacy(UUID id) {
        if (imported.contains(id)) {
            return Legacy.EMPTY;
        }
        var skript = plugin.getServer().getPluginManager().getPlugin("Skript");
        if (skript == null || !skript.isEnabled()) {
            return Legacy.EMPTY;
        }
        try {
            var type = Class.forName("ch.njol.skript.variables.Variables", false, skript.getClass().getClassLoader());
            var getter = type.getMethod("getVariable", String.class, org.bukkit.event.Event.class, boolean.class);
            var oldGrade = getter.invoke(null, "shklogging.rank::" + id, null, false);
            var oldXp = getter.invoke(null, "shklogging.xp::" + id, null, false);
            var days = new HashMap<String, Long>();
            for (String tier : new String[]{"e", "d", "c"}) {
                if (getter.invoke(null, "shklogging.daily-delivery::" + id + "::" + tier, null, false) instanceof Number day) {
                    days.put(tier, day.longValue());
                }
            }
            int grade = oldGrade instanceof Number number ? number.intValue() : 0;
            int xp = oldXp instanceof Number number ? number.intValue() : 0;
            return new Legacy(grade >= 5 && grade <= 9 ? grade : 0, Math.max(0, xp), Map.copyOf(days));
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("기존 벌목 변수를 읽을 수 없습니다.", error);
        }
    }
}
