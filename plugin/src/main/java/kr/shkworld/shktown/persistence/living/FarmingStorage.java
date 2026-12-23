package kr.shkworld.shktown.persistence.living;

import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;
import kr.shkworld.shktown.persistence.SqlSchema;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 농지 소유와 재배 기록 (farming.md 4장). 수확 보상의 근거는 이 기록이다 (FARMING-DEC-001): 기록을 1행 지운 수확만
 * 경험치·보상을 받는다. CustomCrops 블록 데이터가 비정상 종료로 되돌아가도 같은 작물을 두 번 수확할 수 없다.
 */
public final class FarmingStorage {
    public record Pos(String world, int x, int y, int z) {}

    public record Owner(UUID player, int slot) {}

    /** @param seedKept 심을 때 씨앗 소모 방지로 씨앗을 이미 돌려받았다. 자라던 작물을 부숴도 다시 주지 않는다 */
    public record CropRecord(Pos pos, String plot, UUID player, String crop, long plantedAt, boolean seedKept) {}

    /** 수확 결과: 실제 적립 경험치(0 이상)와 적립 후 진행도. */
    public record Harvest(int granted, LifeLicenseRepository.Progress progress) {}

    public enum Claim { CLAIMED, NO_LICENSE, LOW_GRADE, PLOT_TAKEN, SLOT_USED }

    private final LifeLicenseRepository licenses;

    public FarmingStorage(LifeLicenseRepository licenses) {
        this.licenses = licenses;
    }

    public void initialize(DataSource source) throws IOException, SQLException {
        SqlSchema.run(source, List.of("/db/farm_plot_owners.sql", "/db/farm_crops.sql"));
    }

    public Map<String, Owner> owners(Connection connection) throws SQLException {
        var owners = new HashMap<String, Owner>();
        try (var statement = connection.prepareStatement("SELECT plot_id, player_uuid, slot FROM farm_plot_owners");
             var rows = statement.executeQuery()) {
            while (rows.next()) {
                owners.put(rows.getString(1), new Owner(UUID.fromString(rows.getString(2)), rows.getInt(3)));
            }
        }
        return owners;
    }

    public List<CropRecord> crops(Connection connection) throws SQLException {
        var crops = new ArrayList<CropRecord>();
        try (var statement = connection.prepareStatement(
                "SELECT world, x, y, z, plot_id, player_uuid, crop_id, planted_at, seed_kept FROM farm_crops");
             var rows = statement.executeQuery()) {
            while (rows.next()) {
                crops.add(new CropRecord(new Pos(rows.getString(1), rows.getInt(2), rows.getInt(3), rows.getInt(4)),
                        rows.getString(5), UUID.fromString(rows.getString(6)), rows.getString(7), rows.getLong(8),
                        rows.getBoolean(9)));
            }
        }
        return crops;
    }

    /**
     * 농지 등록 (FARMING-REQ-002). 같은 트랜잭션에서 라이선스·등급을 다시 확인한다. 밭(PK)과 (플레이어, 슬롯)(UNIQUE)이
     * 최종 경합 방지선이다: 두 요청이 같은 밭이나 같은 슬롯을 동시에 등록해도 하나만 성공한다.
     */
    public Claim claim(Connection connection, String plot, UUID player, int slot, int requiredGrade, long now)
            throws SQLException {
        connection.setAutoCommit(false);
        try {
            var progress = licenses.findProgress(connection, player, LicenseType.FARMING);
            Claim result;
            if (progress.isEmpty()) {
                result = Claim.NO_LICENSE;
            } else if (progress.get().grade() > requiredGrade) {
                result = Claim.LOW_GRADE;
            } else if (exists(connection, "SELECT 1 FROM farm_plot_owners WHERE plot_id = ?", plot)) {
                result = Claim.PLOT_TAKEN;
            } else if (exists(connection, "SELECT 1 FROM farm_plot_owners WHERE player_uuid = ? AND slot = ?",
                    player.toString(), slot)) {
                result = Claim.SLOT_USED;
            } else {
                try (var statement = connection.prepareStatement(
                        "INSERT INTO farm_plot_owners (plot_id, player_uuid, slot, acquired_at) VALUES (?, ?, ?, ?)")) {
                    statement.setString(1, plot);
                    statement.setString(2, player.toString());
                    statement.setInt(3, slot);
                    statement.setLong(4, now);
                    statement.executeUpdate();
                    result = Claim.CLAIMED;
                } catch (SQLException conflict) {
                    if (!isDuplicate(conflict)) {
                        throw conflict;
                    }
                    connection.rollback();
                    // 동시에 들어온 다른 등록이 먼저 커밋됨: 어느 제약에 걸렸는지 다시 읽어 알린다.
                    return exists(connection, "SELECT 1 FROM farm_plot_owners WHERE plot_id = ?", plot)
                            ? Claim.PLOT_TAKEN : Claim.SLOT_USED;
                }
            }
            connection.commit();
            return result;
        } catch (SQLException | RuntimeException error) {
            connection.rollback();
            throw error;
        }
    }

    /** 심기 기록. 같은 위치의 남은 기록(실제 작물이 없어진 고아 기록)은 지우고 새로 넣는다. */
    public void plant(Connection connection, CropRecord record) throws SQLException {
        connection.setAutoCommit(false);
        try {
            delete(connection, record.pos());
            try (var statement = connection.prepareStatement("""
                    INSERT INTO farm_crops (world, x, y, z, plot_id, player_uuid, crop_id, planted_at, seed_kept)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """)) {
                bind(statement, record.pos());
                statement.setString(5, record.plot());
                statement.setString(6, record.player().toString());
                statement.setString(7, record.crop());
                statement.setLong(8, record.plantedAt());
                statement.setBoolean(9, record.seedKept());
                statement.executeUpdate();
            }
            connection.commit();
        } catch (SQLException | RuntimeException error) {
            connection.rollback();
            throw error;
        }
    }

    /**
     * 수확 (FARMING-REQ-005): 그 심기 기록(위치·소유자·심은 시각이 모두 같음)을 1행 지우고 같은 트랜잭션에서 경험치를
     * 더한 뒤 실제 적립량(현재 등급 승급 기준까지, 이미 기준이면 0)과 현재 진행도를 돌려준다. 기록이 없거나(이미 수확)
     * 라이센스 기록이 없으면 아무것도 바꾸지 않고 비어 있다.
     */
    public Optional<Harvest> harvest(Connection connection, CropRecord record, int xp)
            throws SQLException {
        connection.setAutoCommit(false);
        try {
            int deleted;
            try (var statement = connection.prepareStatement("""
                    DELETE FROM farm_crops
                    WHERE world = ? AND x = ? AND y = ? AND z = ? AND player_uuid = ? AND planted_at = ?
                    """)) {
                bind(statement, record.pos());
                statement.setString(5, record.player().toString());
                statement.setLong(6, record.plantedAt());
                deleted = statement.executeUpdate();
            }
            int granted = deleted == 1 ? licenses.grantExperience(connection, record.player(), LicenseType.FARMING, xp) : -1;
            if (granted < 0) {
                connection.rollback();
                return Optional.empty();
            }
            var progress = licenses.findProgress(connection, record.player(), LicenseType.FARMING);
            connection.commit();
            return progress.map(p -> new Harvest(granted, p));
        } catch (SQLException | RuntimeException error) {
            connection.rollback();
            throw error;
        }
    }

    /** 심기 저장 실패·정리용: 그 위치의 기록만 지운다 (심은 시각이 같을 때). */
    public void forget(Connection connection, CropRecord record) throws SQLException {
        try (var statement = connection.prepareStatement(
                "DELETE FROM farm_crops WHERE world = ? AND x = ? AND y = ? AND z = ? AND planted_at = ?")) {
            bind(statement, record.pos());
            statement.setLong(5, record.plantedAt());
            statement.executeUpdate();
        }
    }

    /**
     * 농지 회수 (FARMING-DEC-013): 소유권과 그 밭의 재배 기록을 한 트랜잭션에서 지운다. 실제 작물은 호출자가 이어서
     * 메인 스레드에서 제거한다. 지운 소유자를 돌려준다 (없으면 비어 있음, 아무것도 바꾸지 않음).
     */
    public Optional<Owner> revoke(Connection connection, String plot) throws SQLException {
        connection.setAutoCommit(false);
        try {
            Optional<Owner> owner = Optional.empty();
            try (var statement = connection.prepareStatement(
                    "SELECT player_uuid, slot FROM farm_plot_owners WHERE plot_id = ?")) {
                statement.setString(1, plot);
                try (var rows = statement.executeQuery()) {
                    if (rows.next()) {
                        owner = Optional.of(new Owner(UUID.fromString(rows.getString(1)), rows.getInt(2)));
                    }
                }
            }
            if (owner.isEmpty()) {
                connection.rollback();
                return owner;
            }
            try (var statement = connection.prepareStatement("DELETE FROM farm_crops WHERE plot_id = ?")) {
                statement.setString(1, plot);
                statement.executeUpdate();
            }
            try (var statement = connection.prepareStatement("DELETE FROM farm_plot_owners WHERE plot_id = ?")) {
                statement.setString(1, plot);
                statement.executeUpdate();
            }
            connection.commit();
            return owner;
        } catch (SQLException | RuntimeException error) {
            connection.rollback();
            throw error;
        }
    }

    private static void delete(Connection connection, Pos pos) throws SQLException {
        try (var statement = connection.prepareStatement(
                "DELETE FROM farm_crops WHERE world = ? AND x = ? AND y = ? AND z = ?")) {
            bind(statement, pos);
            statement.executeUpdate();
        }
    }

    private static void bind(java.sql.PreparedStatement statement, Pos pos) throws SQLException {
        statement.setString(1, pos.world());
        statement.setInt(2, pos.x());
        statement.setInt(3, pos.y());
        statement.setInt(4, pos.z());
    }

    private static boolean exists(Connection connection, String sql, Object... args) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                statement.setObject(i + 1, args[i]);
            }
            try (var rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    /** MySQL 1062 / SQLState 23000, H2 23505. */
    private static boolean isDuplicate(SQLException error) {
        return error.getErrorCode() == 1062 || "23505".equals(error.getSQLState())
                || (error.getSQLState() != null && error.getSQLState().startsWith("23"));
    }
}
