package kr.shkworld.shktown.persistence.audit;

import kr.shkworld.shktown.core.audit.AdminAction;
import kr.shkworld.shktown.core.audit.AdminAction.Actor;
import kr.shkworld.shktown.core.audit.AdminAction.ActorType;
import kr.shkworld.shktown.persistence.SqlSchema;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 관리 행위 기록 (operations.md 8.2, POL-101). 추가만 하고 고치거나 지우지 않는다.
 *
 * <p>DB를 바꾸는 행위는 그 변경과 같은 트랜잭션에서 {@link #record}를 불러, 기록이 실패하면 변경도 되돌린다.
 * 긴 값은 열 길이에 맞춰 자르고 끝에 {@code …}를 붙인다 ({@link #fit}).
 */
public final class AdminActionStorage {
    static final int NAME_LENGTH = 64;
    static final int DETAIL_LENGTH = 200;
    static final int VALUE_LENGTH = 500;

    public void initialize(DataSource source) throws IOException, SQLException {
        SqlSchema.run(source, List.of("/db/admin_actions.sql"));
    }

    /** 기록하고 번호를 돌려준다. */
    public long record(Connection c, AdminAction a) throws SQLException {
        try (var statement = c.prepareStatement("""
                INSERT INTO admin_actions (actor_type, actor_uuid, actor_name, source, action, target_uuid, target,
                    detail, before_value, after_value, reason, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", java.sql.Statement.RETURN_GENERATED_KEYS)) {
            statement.setString(1, a.actor().type().name());
            setNullable(statement, 2, a.actor().id() == null ? null : a.actor().id().toString());
            statement.setString(3, fit(a.actor().name(), NAME_LENGTH));
            statement.setString(4, a.source());
            statement.setString(5, a.action());
            setNullable(statement, 6, a.targetId() == null ? null : a.targetId().toString());
            setNullable(statement, 7, fit(a.target(), NAME_LENGTH));
            statement.setString(8, fit(a.detail(), DETAIL_LENGTH));
            setNullable(statement, 9, fit(a.before(), VALUE_LENGTH));
            setNullable(statement, 10, fit(a.after(), VALUE_LENGTH));
            statement.setString(11, kr.shkworld.shktown.core.audit.AdminReason.normalize(a.reason()));
            statement.setLong(12, a.createdAt());
            statement.executeUpdate();
            try (var keys = statement.getGeneratedKeys()) {
                return keys.next() ? keys.getLong(1) : -1;
            }
        }
    }

    /** 대상 플레이어의 최근 기록. 최근 것이 먼저. */
    public List<AdminAction> recentForTarget(Connection c, UUID target, int limit) throws SQLException {
        var out = new ArrayList<AdminAction>();
        try (var statement = c.prepareStatement("""
                SELECT actor_type, actor_uuid, actor_name, source, action, target_uuid, target, detail,
                    before_value, after_value, reason, created_at
                FROM admin_actions WHERE target_uuid = ? ORDER BY created_at DESC, action_id DESC LIMIT ?""")) {
            statement.setString(1, target.toString());
            statement.setInt(2, limit);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    var actorId = rows.getString(2);
                    var targetId = rows.getString(6);
                    out.add(new AdminAction(
                            new Actor(ActorType.valueOf(rows.getString(1)),
                                    actorId == null ? null : UUID.fromString(actorId), rows.getString(3)),
                            rows.getString(4), rows.getString(5), targetId == null ? null : UUID.fromString(targetId),
                            rows.getString(7), rows.getString(8), rows.getString(9), rows.getString(10),
                            rows.getString(11), rows.getLong(12)));
                }
            }
        }
        return out;
    }

    /**
     * UTF-16 단위로 자른다: MySQL(utf8mb4, 코드 포인트)과 H2(UTF-16) 어느 쪽 열 길이도 넘지 않는다. 이모지 등
     * 대리 쌍은 가운데에서 끊지 않는다.
     */
    static String fit(String value, int length) {
        if (value == null || value.length() <= length) {
            return value;
        }
        int cut = length - 1;
        if (Character.isHighSurrogate(value.charAt(cut - 1))) {
            cut--;
        }
        return value.substring(0, cut) + "…";
    }

    private static void setNullable(java.sql.PreparedStatement statement, int index, String value)
            throws SQLException {
        if (value == null) {
            statement.setNull(index, Types.VARCHAR);
        } else {
            statement.setString(index, value);
        }
    }
}
