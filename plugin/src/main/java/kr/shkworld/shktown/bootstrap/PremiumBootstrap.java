package kr.shkworld.shktown.bootstrap;

import kr.shkworld.shktown.command.premium.PremiumCommands;
import kr.shkworld.shktown.config.reload.LiveConfigs;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.listener.premium.PremiumEnder;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.credit.CreditStorage;
import kr.shkworld.shktown.persistence.premium.PremiumStorage;
import kr.shkworld.shktown.service.premium.PremiumPurchase;
import kr.shkworld.shktown.service.premium.PremiumStatus;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.logging.Level;

/** 프리미엄 상태와 전용 엔더창고 (premium.md). 테이블을 만들지 못하면 예외 (프리미엄만 끈다). */
public final class PremiumBootstrap {
    /** 크레딧 기획서 §3.바: 30일 1,250 CD. */
    static final long DEFAULT_PRICE = 1_250;
    static final int DEFAULT_DAYS = 30;
    private final PremiumStatus status;
    private final PremiumEnder ender;

    private PremiumBootstrap(PremiumStatus status, PremiumEnder ender) {
        this.status = status;
        this.ender = ender;
    }

    public static PremiumBootstrap start(JavaPlugin plugin, DataSource database, Messages messages, ServiceGate gate,
                                         kr.shkworld.shktown.service.audit.AdminAudit audit, LiveConfigs configs) throws IOException, SQLException {
        var storage = new PremiumStorage();
        storage.initialize(database);
        var tasks = new PlayerTasks(plugin, database);
        var status = new PremiumStatus(plugin, tasks, storage, messages, Clock.systemUTC(), BankBootstrap.ZONE);
        status.enable();
        var blocked = ExtraInventoryBootstrap.blockedItems(plugin.getConfig());
        var ender = new PremiumEnder(plugin, database, storage, status, tasks, gate, messages, blocked);
        ender.enable();
        configs.registerKeys(yaml -> {
            var items = ExtraInventoryBootstrap.blockedItems(yaml);
            return LiveConfigs.Change.of(() -> ender.blocked(items));
        }, ExtraInventoryBootstrap.BLOCKED_KEYS);
        var purchase = purchase(plugin, database, storage);
        if (purchase != null) {
            status.offer(purchase::offer);
            configs.registerKeys(yaml -> {
                var offer = offer(yaml);
                return LiveConfigs.Change.of(() -> purchase.offer(offer));
            }, "premium.pass");
        }
        new PremiumCommands(plugin, tasks, storage, status, ender, purchase, messages, audit).enable();
        return new PremiumBootstrap(status, ender);
    }

    /** 이용권 구매 (설정 premium.pass). 크레딧 테이블을 만들지 못하면 구매만 막는다. */
    private static PremiumPurchase purchase(JavaPlugin plugin, DataSource database, PremiumStorage storage) {
        PremiumPurchase.Offer offer;
        try {
            offer = offer(plugin.getConfig());
        } catch (IllegalArgumentException e) {
            offer = new PremiumPurchase.Offer(DEFAULT_PRICE, Duration.ofDays(DEFAULT_DAYS));
            plugin.getLogger().warning("premium.pass가 올바르지 않아 기본값 " + DEFAULT_PRICE + "CD, " + DEFAULT_DAYS
                    + "일을 씁니다: " + e.getMessage());
        }
        try {
            var credits = new CreditStorage();
            credits.initialize(database);
            return new PremiumPurchase(database, storage, credits, offer.price(), offer.length());
        } catch (IOException | SQLException e) {
            plugin.getLogger().log(Level.SEVERE, "크레딧 테이블을 준비하지 못해 프리미엄 이용권 구매를 막습니다.", e);
            return null;
        }
    }

    /** 이용권 가격·기간 (1 이상이 아니면 예외). */
    private static PremiumPurchase.Offer offer(ConfigurationSection config) {
        return new PremiumPurchase.Offer(config.getLong("premium.pass.price-cd", DEFAULT_PRICE),
                Duration.ofDays(config.getInt("premium.pass.days", DEFAULT_DAYS)));
    }

    /** 다른 기능의 프리미엄 판정과 상태 값. */
    public PremiumStatus status() {
        return status;
    }

    /** 안전 종료 대기 조건 중 아직 저장하지 않은 엔더창고 수. */
    public int unsaved() {
        return ender.unsaved();
    }

    /** DB를 닫기 전에 부른다. */
    public void close() {
        ender.close();
    }
}
