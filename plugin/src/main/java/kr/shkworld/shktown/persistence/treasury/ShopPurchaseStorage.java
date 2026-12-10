package kr.shkworld.shktown.persistence.treasury;

import kr.shkworld.shktown.core.treasury.RevenueShare;
import kr.shkworld.shktown.core.treasury.TreasuryTypes;
import kr.shkworld.shktown.core.treasury.TreasuryTypes.Kind;
import kr.shkworld.shktown.persistence.SqlSchema;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;

/**
 * 재고 상점 구매액의 주간 누적과 국고 정산 (S14). 확정 정책: 유저가 재고 상점에서 살 때의 금액 중 일정 비율(기본 10%)을
 * 국고에 넣는다. 판매·재고 상한 초과분은 대상이 아니다. 주는 월요일 00:00(KST)에 시작하며 끝난 주만 정산한다.
 * commit/rollback은 호출자가 한다 ({@code JdbcTransaction}).
 */
public final class ShopPurchaseStorage {
    public static final String SOURCE = "SHOP_PURCHASE";
    private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");

    public record Week(String start, long bought) {}

    public static String weekStart(long epochMillis) {
        return Instant.ofEpochMilli(epochMillis).atZone(ZONE).toLocalDate()
                .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).toString();
    }

    public void initialize(DataSource source) throws IOException, SQLException {
        SqlSchema.run(source, List.of("/db/shop_purchase_weeks.sql"));
    }

    /** 구매 금액을 그 시각의 주에 더한다. 이미 정산된 주이면 바꾸지 않고 false. */
    public boolean add(Connection c, long amount, long now) throws SQLException {
        if (amount <= 0) {
            throw new IllegalArgumentException("구매 금액은 1 이상이어야 합니다: " + amount);
        }
        var week = weekStart(now);
        try (var insert = c.prepareStatement(
                "INSERT IGNORE INTO shop_purchase_weeks (week_start, bought_total) VALUES (?, 0)")) {
            insert.setString(1, week);
            insert.executeUpdate();
        }
        try (var update = c.prepareStatement(
                "UPDATE shop_purchase_weeks SET bought_total = bought_total + ? WHERE week_start = ? AND settled_at IS NULL")) {
            update.setLong(1, amount);
            update.setString(2, week);
            return update.executeUpdate() == 1;
        }
    }

    public List<Week> unsettled(Connection c) throws SQLException {
        return weeks(c, "SELECT week_start, bought_total FROM shop_purchase_weeks WHERE settled_at IS NULL ORDER BY week_start");
    }

    /**
     * 이번 주 이전의 미정산 주를 국고에 넣고 정산 완료로 표시한다. 반드시 하나의 트랜잭션에서 부른다.
     *
     * @return 국고에 넣은 합계
     */
    public long settle(Connection c, TreasuryStorage treasury, RevenueShare share, long now) throws SQLException {
        if (c.getAutoCommit()) {
            throw new IllegalStateException("정산은 트랜잭션 안에서 해야 합니다.");
        }
        var current = weekStart(now);
        long total = 0;
        for (var week : weeks(c, "SELECT week_start, bought_total FROM shop_purchase_weeks "
                + "WHERE settled_at IS NULL ORDER BY week_start FOR UPDATE")) {
            if (week.start().compareTo(current) >= 0) {
                continue;
            }
            long amount = share.amount(SOURCE, java.math.BigDecimal.valueOf(week.bought()));
            if (amount > 0) {
                var result = treasury.deposit(c, TreasuryTypes.STATE, amount, Kind.DEPOSIT, "shopweek:" + week.start(),
                        "system", "재고 상점 구매 " + week.bought() + " 중 국고분", now);
                if (result.outcome() == TreasuryTypes.Outcome.NO_ACCOUNT) {
                    throw new IllegalStateException("국고 계정이 없습니다.");
                }
                total += amount;
            }
            try (var update = c.prepareStatement(
                    "UPDATE shop_purchase_weeks SET deposited = ?, settled_at = ? WHERE week_start = ?")) {
                update.setLong(1, amount);
                update.setLong(2, now);
                update.setString(3, week.start());
                update.executeUpdate();
            }
        }
        return total;
    }

    private static List<Week> weeks(Connection c, String sql) throws SQLException {
        var weeks = new ArrayList<Week>();
        try (var statement = c.prepareStatement(sql); var rows = statement.executeQuery()) {
            while (rows.next()) {
                weeks.add(new Week(rows.getString(1), rows.getLong(2)));
            }
        }
        return weeks;
    }
}
