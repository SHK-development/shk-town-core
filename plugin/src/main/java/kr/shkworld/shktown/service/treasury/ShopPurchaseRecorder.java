package kr.shkworld.shktown.service.treasury;

import kr.shkworld.shktown.core.treasury.RevenueShare;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.treasury.ShopPurchaseStorage;
import kr.shkworld.shktown.persistence.treasury.TreasuryStorage;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.function.LongConsumer;
import java.util.logging.Level;

/**
 * 재고 상점 구매액을 비동기로 누적하고, 끝난 주를 1시간마다 국고에 정산한다. 기록은 거래 이후의 별도 작업이라
 * 그 사이 서버가 죽거나 DB가 실패하면 해당 금액은 국고에 들어가지 않는다 (유저 자산에는 영향 없음, 로그에 남김).
 */
public final class ShopPurchaseRecorder implements LongConsumer {
    /** 기본값: 기동 1분 뒤 첫 정산, 이후 1시간마다 (config.yml treasury.shop-settle-*) */
    public static final int DEFAULT_DELAY_SECONDS = 60;
    public static final int DEFAULT_PERIOD_MINUTES = 60;

    private final JavaPlugin plugin;
    private final DataSource database;
    private final ShopPurchaseStorage purchases;
    private final TreasuryStorage treasury;
    /** 비어 있으면(0%) 누적도 정산도 하지 않는다. 다시 읽기로 바뀐다. */
    private volatile RevenueShare share;
    private final int delaySeconds;
    private final int periodMinutes;

    public ShopPurchaseRecorder(JavaPlugin plugin, DataSource database, ShopPurchaseStorage purchases,
                                TreasuryStorage treasury, RevenueShare share, int delaySeconds, int periodMinutes) {
        this.delaySeconds = delaySeconds;
        this.periodMinutes = periodMinutes;
        this.plugin = plugin;
        this.database = database;
        this.purchases = purchases;
        this.treasury = treasury;
        this.share = share;
    }

    /** 다시 읽기(/shktown reload config). */
    public void reload(RevenueShare share) {
        this.share = share;
    }

    public void scheduleSettlement() {
        plugin.getServer().getScheduler().runTaskTimerAsynchronously(plugin, this::settle, 20L * delaySeconds,
                20L * 60 * periodMinutes);
    }

    @Override
    public void accept(long amount) {
        if (share.percents().isEmpty()) {
            return;
        }
        long at = System.currentTimeMillis();
        kr.shkworld.shktown.task.PlayerTasks.background(plugin, () -> {
            try {
                if (!JdbcTransaction.run(database, c -> purchases.add(c, amount, at))) {
                    plugin.getLogger().warning("[국고] 이미 정산된 주라 상점 구매액을 반영하지 못했습니다: " + amount);
                }
            } catch (SQLException | RuntimeException e) {
                plugin.getLogger().log(Level.SEVERE, "[국고] 상점 구매액 기록 실패: " + amount, e);
            }
        });
    }

    private void settle() {
        var share = this.share;
        if (share.percents().isEmpty()) {
            return;
        }
        try {
            long total = JdbcTransaction.run(database,
                    c -> purchases.settle(c, treasury, share, System.currentTimeMillis()));
            if (total > 0) {
                plugin.getLogger().info("[국고] 재고 상점 주간 정산: " + total);
            }
        } catch (SQLException | RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "[국고] 상점 주간 정산 실패 (다음 주기에 다시 시도)", e);
        }
    }
}
