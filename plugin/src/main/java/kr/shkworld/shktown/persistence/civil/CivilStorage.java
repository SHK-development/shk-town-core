package kr.shkworld.shktown.persistence.civil;

import kr.shkworld.shktown.persistence.SqlSchema;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;

/**
 * 공무직 소속·근무일·기관 설정 (docs/specs/public/civil-service.md). 출근 여부는 메모리에만 있다.
 */
public final class CivilStorage {
    public record Member(UUID id, String name, String agency, String rank) {}

    /** 근무일 기록. 행이 없으면 0시간·미지급·미승인. */
    public record WorkDay(long workedSeconds, int paidHours, boolean overtimeApproved) {
        public static final WorkDay EMPTY = new WorkDay(0, 0, false);
    }

    public void initialize(DataSource source) throws IOException, SQLException {
        SqlSchema.run(source, List.of("/db/civil_members.sql", "/db/civil_work_days.sql", "/db/civil_agency_settings.sql",
                "/db/civil_alert_levels.sql", "/db/civil_rank_quotas.sql", "/db/civil_armory_log.sql"));
    }

    public Optional<Member> member(Connection c, UUID id) throws SQLException {
        try (var st = c.prepareStatement("SELECT player_uuid, player_name, agency, rank_code FROM civil_members WHERE player_uuid = ?")) {
            st.setString(1, id.toString());
            try (var rs = st.executeQuery()) {
                return rs.next() ? Optional.of(member(rs)) : Optional.empty();
            }
        }
    }

    /** 기관 안에서 이름으로 찾는다 (대소문자 무시). */
    public Optional<Member> memberByName(Connection c, String agency, String name) throws SQLException {
        try (var st = c.prepareStatement("SELECT player_uuid, player_name, agency, rank_code FROM civil_members "
                + "WHERE agency = ? AND LOWER(player_name) = LOWER(?)")) {
            st.setString(1, agency);
            st.setString(2, name);
            try (var rs = st.executeQuery()) {
                return rs.next() ? Optional.of(member(rs)) : Optional.empty();
            }
        }
    }

    public List<Member> members(Connection c, String agency) throws SQLException {
        try (var st = c.prepareStatement("SELECT player_uuid, player_name, agency, rank_code FROM civil_members "
                + "WHERE agency = ? ORDER BY rank_code, player_name")) {
            st.setString(1, agency);
            try (var rs = st.executeQuery()) {
                var list = new ArrayList<Member>();
                while (rs.next()) {
                    list.add(member(rs));
                }
                return list;
            }
        }
    }

    /**
     * 그 직급 인원을 세면서 해당 행을 잠근다. 정원 검사 뒤 넣기·바꾸기를 할 때 쓴다: 같은 직급을 동시에 채우면
     * 뒤 트랜잭션이 앞 트랜잭션 커밋을 기다리거나(행이 있을 때) 교착으로 되돌려져(빈 범위일 때) 정원을 넘지 않는다.
     */
    public int countForUpdate(Connection c, String agency, String rank) throws SQLException {
        try (var st = c.prepareStatement("SELECT player_uuid FROM civil_members WHERE agency = ? AND rank_code = ? FOR UPDATE")) {
            st.setString(1, agency);
            st.setString(2, rank);
            try (var rs = st.executeQuery()) {
                int count = 0;
                while (rs.next()) {
                    count++;
                }
                return count;
            }
        }
    }

    public int count(Connection c, String agency, String rank) throws SQLException {
        try (var st = c.prepareStatement("SELECT COUNT(*) FROM civil_members WHERE agency = ? AND rank_code = ?")) {
            st.setString(1, agency);
            st.setString(2, rank);
            try (var rs = st.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    /** 소속·직급을 정한다 (없으면 넣고, 있으면 바꾼다). */
    public void put(Connection c, Member member, String by, long now) throws SQLException {
        try (var st = c.prepareStatement("""
                INSERT INTO civil_members (player_uuid, player_name, agency, rank_code, updated_by, updated_at)
                VALUES (?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE player_name = ?, agency = ?, rank_code = ?, updated_by = ?, updated_at = ?""")) {
            st.setString(1, member.id().toString());
            for (int offset : new int[] {1, 6}) {
                st.setString(offset + 1, member.name());
                st.setString(offset + 2, member.agency());
                st.setString(offset + 3, member.rank());
                st.setString(offset + 4, by);
                st.setLong(offset + 5, now);
            }
            st.executeUpdate();
        }
    }

    /** @return 지웠으면 true */
    public boolean remove(Connection c, UUID id) throws SQLException {
        try (var st = c.prepareStatement("DELETE FROM civil_members WHERE player_uuid = ?")) {
            st.setString(1, id.toString());
            return st.executeUpdate() > 0;
        }
    }

    public WorkDay day(Connection c, UUID id, LocalDate day) throws SQLException {
        try (var st = c.prepareStatement("SELECT worked_seconds, paid_hours, overtime_approved FROM civil_work_days "
                + "WHERE player_uuid = ? AND work_day = ?")) {
            st.setString(1, id.toString());
            st.setDate(2, Date.valueOf(day));
            try (var rs = st.executeQuery()) {
                return rs.next() ? new WorkDay(rs.getLong(1), rs.getInt(2), rs.getBoolean(3)) : WorkDay.EMPTY;
            }
        }
    }

    /** 그날의 근무 기록 한 줄 (자정 소멸 기록용). */
    public record DayRow(UUID id, String agency, WorkDay record) {}

    /** 그날 근무 기록 전체. */
    public List<DayRow> days(Connection c, LocalDate day) throws SQLException {
        try (var st = c.prepareStatement("SELECT player_uuid, agency, worked_seconds, paid_hours, overtime_approved "
                + "FROM civil_work_days WHERE work_day = ?")) {
            st.setDate(1, Date.valueOf(day));
            try (var rs = st.executeQuery()) {
                var list = new ArrayList<DayRow>();
                while (rs.next()) {
                    list.add(new DayRow(UUID.fromString(rs.getString(1)), rs.getString(2),
                            new WorkDay(rs.getLong(3), rs.getInt(4), rs.getBoolean(5))));
                }
                return list;
            }
        }
    }

    /** 승인 대기 후보: 소속과 그날 근무 기록. */
    public record Unapproved(Member member, WorkDay record) {}

    /**
     * 그날 그 기관 소속 직원 중 추가근무가 승인되지 않았고 {@code overSeconds}보다 많이 일한 기록 (승인 대기 목록, POL-090:
     * 퇴근·접속 종료 뒤에도 남고 날짜가 바뀌면 사라진다).
     */
    public List<Unapproved> unapproved(Connection c, String agency, LocalDate day, long overSeconds) throws SQLException {
        try (var st = c.prepareStatement("SELECT m.player_uuid, m.player_name, m.agency, m.rank_code, d.worked_seconds, "
                + "d.paid_hours, d.overtime_approved FROM civil_work_days d JOIN civil_members m ON m.player_uuid = d.player_uuid "
                + "WHERE d.work_day = ? AND m.agency = ? AND d.overtime_approved = FALSE AND d.worked_seconds > ?")) {
            st.setDate(1, Date.valueOf(day));
            st.setString(2, agency);
            st.setLong(3, overSeconds);
            try (var rs = st.executeQuery()) {
                var list = new ArrayList<Unapproved>();
                while (rs.next()) {
                    list.add(new Unapproved(member(rs), new WorkDay(rs.getLong(5), rs.getInt(6), rs.getBoolean(7))));
                }
                return list;
            }
        }
    }

    /** 근무 초를 더하고 그날 기록을 돌려준다. 같은 트랜잭션 안에서 부른다. */
    public WorkDay addSeconds(Connection c, UUID id, LocalDate day, String agency, long seconds, long now) throws SQLException {
        if (seconds < 0) {
            throw new IllegalArgumentException("근무 초는 음수일 수 없습니다: " + seconds);
        }
        try (var st = c.prepareStatement("""
                INSERT INTO civil_work_days (player_uuid, work_day, agency, worked_seconds, updated_at)
                VALUES (?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE worked_seconds = civil_work_days.worked_seconds + ?, updated_at = ?""")) {
            st.setString(1, id.toString());
            st.setDate(2, Date.valueOf(day));
            st.setString(3, agency);
            st.setLong(4, seconds);
            st.setLong(5, now);
            st.setLong(6, seconds);
            st.setLong(7, now);
            st.executeUpdate();
        }
        return day(c, id, day);
    }

    /**
     * {@code hour}번째 시간을 지급한 것으로 표시한다. 직전 지급 수가 {@code hour - 1}일 때만 바뀐다(같은 시간 중복 지급 방지).
     *
     * @return 표시했으면 true
     */
    public boolean markPaid(Connection c, UUID id, LocalDate day, int hour, long now) throws SQLException {
        try (var st = c.prepareStatement("UPDATE civil_work_days SET paid_hours = ?, updated_at = ? "
                + "WHERE player_uuid = ? AND work_day = ? AND paid_hours = ?")) {
            st.setInt(1, hour);
            st.setLong(2, now);
            st.setString(3, id.toString());
            st.setDate(4, Date.valueOf(day));
            st.setInt(5, hour - 1);
            return st.executeUpdate() == 1;
        }
    }

    /** 그날 추가근무를 승인한다. 근무 기록이 없어도 행을 만든다. */
    public void approveOvertime(Connection c, UUID id, LocalDate day, String agency, String by, long now) throws SQLException {
        try (var st = c.prepareStatement("""
                INSERT INTO civil_work_days (player_uuid, work_day, agency, overtime_approved, approved_by, updated_at)
                VALUES (?, ?, ?, TRUE, ?, ?)
                ON DUPLICATE KEY UPDATE overtime_approved = TRUE, approved_by = ?, updated_at = ?""")) {
            st.setString(1, id.toString());
            st.setDate(2, Date.valueOf(day));
            st.setString(3, agency);
            st.setString(4, by);
            st.setLong(5, now);
            st.setString(6, by);
            st.setLong(7, now);
            st.executeUpdate();
        }
    }

    public OptionalInt cap(Connection c, String agency) throws SQLException {
        try (var st = c.prepareStatement("SELECT duty_cap FROM civil_agency_settings WHERE agency = ?")) {
            st.setString(1, agency);
            try (var rs = st.executeQuery()) {
                return rs.next() ? OptionalInt.of(rs.getInt(1)) : OptionalInt.empty();
            }
        }
    }

    public void setCap(Connection c, String agency, int cap, String by, long now) throws SQLException {
        try (var st = c.prepareStatement("""
                INSERT INTO civil_agency_settings (agency, duty_cap, updated_by, updated_at) VALUES (?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE duty_cap = ?, updated_by = ?, updated_at = ?""")) {
            st.setString(1, agency);
            st.setInt(2, cap);
            st.setString(3, by);
            st.setLong(4, now);
            st.setInt(5, cap);
            st.setString(6, by);
            st.setLong(7, now);
            st.executeUpdate();
        }
    }

    /** 기관 위험 단계 코드 (경찰 위험 단계, 2단계 ③). 기록이 없으면 비어 있다(설정의 첫 단계). */
    /** 저장된 위험 단계와 바꾼 시각. */
    public record AlertLevel(String level, long updatedAt) {}

    /** 위험 단계 행을 잠그고 읽는다 (같은 기관 변경을 트랜잭션 순서로 세운다). */
    public Optional<AlertLevel> lockAlertLevel(Connection c, String agency) throws SQLException {
        try (var st = c.prepareStatement("SELECT level, updated_at FROM civil_alert_levels WHERE agency = ? FOR UPDATE")) {
            st.setString(1, agency);
            try (var rs = st.executeQuery()) {
                return rs.next() ? Optional.of(new AlertLevel(rs.getString(1), rs.getLong(2))) : Optional.empty();
            }
        }
    }

    public void setAlertLevel(Connection c, String agency, String level, String by, long now) throws SQLException {
        try (var st = c.prepareStatement("""
                INSERT INTO civil_alert_levels (agency, level, updated_by, updated_at) VALUES (?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE level = ?, updated_by = ?, updated_at = ?""")) {
            st.setString(1, agency);
            st.setString(2, level);
            st.setString(3, by);
            st.setLong(4, now);
            st.setString(5, level);
            st.setString(6, by);
            st.setLong(7, now);
            st.executeUpdate();
        }
    }

    /**
     * 비상 무기고 개방·폐쇄 기록 한 건 (CIVIL-REQ-028).
     *
     * @param open       true = 개방, false = 폐쇄
     * @param alertLevel 그때의 위험 단계 코드
     */
    public record ArmoryEntry(long id, String agency, UUID actor, String actorName, boolean open, String alertLevel, long at) {}

    /** 비상 무기고 개방·폐쇄를 남긴다. 가장 나중 기록이 지금 상태다. */
    public void recordArmory(Connection c, String agency, UUID actor, String actorName, boolean open, String alertLevel,
                             long now) throws SQLException {
        try (var st = c.prepareStatement("INSERT INTO civil_armory_log (agency, actor_uuid, actor_name, action, alert_level, "
                + "created_at) VALUES (?, ?, ?, ?, ?, ?)")) {
            st.setString(1, agency);
            st.setString(2, actor.toString());
            st.setString(3, actorName);
            st.setString(4, open ? "OPEN" : "CLOSE");
            st.setString(5, alertLevel);
            st.setLong(6, now);
            st.executeUpdate();
        }
    }

    /** 가장 나중 기록부터 {@code limit}건. */
    public List<ArmoryEntry> armoryLog(Connection c, String agency, int limit) throws SQLException {
        try (var st = c.prepareStatement("SELECT log_id, actor_uuid, actor_name, action, alert_level, created_at "
                + "FROM civil_armory_log WHERE agency = ? ORDER BY log_id DESC LIMIT ?")) {
            st.setString(1, agency);
            st.setInt(2, limit);
            try (var rs = st.executeQuery()) {
                var entries = new ArrayList<ArmoryEntry>();
                while (rs.next()) {
                    entries.add(new ArmoryEntry(rs.getLong(1), agency, UUID.fromString(rs.getString(2)), rs.getString(3),
                            "OPEN".equals(rs.getString(4)), rs.getString(5), rs.getLong(6)));
                }
                return entries;
            }
        }
    }

    /** 기관장이 정한 직급 정원 (의료청 계급별 정원, 2단계 ①). 없으면 설정값을 쓴다. 0은 제한 없음. */
    public OptionalInt rankQuota(Connection c, String agency, String rank) throws SQLException {
        try (var st = c.prepareStatement("SELECT quota FROM civil_rank_quotas WHERE agency = ? AND rank_code = ?")) {
            st.setString(1, agency);
            st.setString(2, rank);
            try (var rs = st.executeQuery()) {
                return rs.next() ? OptionalInt.of(rs.getInt(1)) : OptionalInt.empty();
            }
        }
    }

    public void setRankQuota(Connection c, String agency, String rank, int quota, String by, long now) throws SQLException {
        try (var st = c.prepareStatement("""
                INSERT INTO civil_rank_quotas (agency, rank_code, quota, updated_by, updated_at) VALUES (?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE quota = ?, updated_by = ?, updated_at = ?""")) {
            st.setString(1, agency);
            st.setString(2, rank);
            st.setInt(3, quota);
            st.setString(4, by);
            st.setLong(5, now);
            st.setInt(6, quota);
            st.setString(7, by);
            st.setLong(8, now);
            st.executeUpdate();
        }
    }

    private static Member member(ResultSet rs) throws SQLException {
        return new Member(UUID.fromString(rs.getString(1)), rs.getString(2), rs.getString(3), rs.getString(4));
    }
}
