package kr.shkworld.shktown.gathering;

import kr.shkworld.shktown.license.LicenseType;
import kr.shkworld.shktown.license.life.LifeLicenseRepository;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

final class GatheringStorage {
    record Legacy(int grade, int xp, Map<String, Long> delivered) {
        static final Legacy EMPTY = new Legacy(0, 0, Map.of());
    }

    private final LifeLicenseRepository licenses;
    private final JavaPlugin plugin;
    private final Set<UUID> imported = ConcurrentHashMap.newKeySet();

    GatheringStorage(JavaPlugin plugin, LifeLicenseRepository licenses) {
        this.plugin = plugin;
        this.licenses = licenses;
    }

    void initialize(DataSource source) throws IOException, SQLException {
        try (var connection = source.getConnection(); var statement = connection.createStatement()) {
            for (String path : new String[]{"/db/woodcutting_deliveries.sql", "/db/woodcutting_imports.sql"}) {
                try (var resource = GatheringStorage.class.getResourceAsStream(path)) {
                    if (resource == null) {
                        throw new IOException("생활 직업 테이블 정의가 없습니다: " + path);
                    }
                    statement.execute(new String(resource.readAllBytes(), StandardCharsets.UTF_8));
                }
            }
        }
    }

    Optional<LifeLicenseRepository.Progress> progress(Connection connection, UUID id, LicenseType type, Legacy old)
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
                    licenses.grantIfMissing(connection, id, LicenseType.WOODCUTTING, old.grade(), old.xp());
                    update(connection, """
                            UPDATE life_license_progress SET experience = ?, grade = ?
                            WHERE player_uuid = ? AND license_id = 'woodcutting'
                              AND (grade > ? OR (grade = ? AND experience < ?))
                            """, old.xp(), old.grade(), id.toString(), old.grade(), old.grade(), old.xp());
                }
                for (var delivery : old.delivered().entrySet()) {
                    reserveDay(connection, id, delivery.getKey(), delivery.getValue());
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

    boolean reserveDay(Connection connection, UUID id, String tier, long day) throws SQLException {
        update(connection, """
                INSERT INTO woodcutting_deliveries (player_uuid, tier, day_number) VALUES (?, ?, -1)
                ON DUPLICATE KEY UPDATE day_number = woodcutting_deliveries.day_number
                """, id.toString(), tier);
        return update(connection, """
                UPDATE woodcutting_deliveries SET day_number = ?
                WHERE player_uuid = ? AND tier = ? AND day_number < ?
                """, day, id.toString(), tier, day) == 1;
    }

    void releaseDay(Connection connection, UUID id, String tier, long day) throws SQLException {
        update(connection, "DELETE FROM woodcutting_deliveries WHERE player_uuid = ? AND tier = ? AND day_number = ?",
                id.toString(), tier, day);
    }

    boolean promote(Connection connection, UUID id, int grade, int requiredXp) throws SQLException {
        return update(connection, """
                UPDATE life_license_progress SET grade = grade - 1, experience = 0
                WHERE player_uuid = ? AND license_id = 'woodcutting' AND grade = ? AND experience >= ?
                """, id.toString(), grade, requiredXp) == 1;
    }

    private static int update(Connection connection, String sql, Object... args) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < args.length; index++) {
                statement.setObject(index + 1, args[index]);
            }
            return statement.executeUpdate();
        }
    }

    Legacy readLegacy(UUID id) {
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
