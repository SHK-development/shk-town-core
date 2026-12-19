package kr.shkworld.shktown.bootstrap;

import kr.shkworld.shktown.command.premium.PremiumCommands;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.listener.premium.PremiumEnder;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.credit.CreditStorage;
import kr.shkworld.shktown.persistence.premium.PremiumStorage;
import kr.shkworld.shktown.service.premium.PremiumPurchase;
import kr.shkworld.shktown.service.premium.PremiumStatus;
import kr.shkworld.shktown.task.PlayerTasks;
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
                                         kr.shkworld.shktown.service.audit.AdminAudit audit) throws IOException, SQLException {
        var storage = new PremiumStorage();
        storage.initialize(database);
        var tasks = new PlayerTasks(plugin, database);
        var status = new PremiumStatus(plugin, tasks, storage, messages, Clock.systemUTC(), BankBootstrap.ZONE);
        status.enable();
        var blocked = ExtraInventoryBootstrap.blockedItems(plugin);
        var ender = new PremiumEnder(plugin, database, storage, status, tasks, gate, messages, blocked);
        ender.enable();
        new PremiumCommands(plugin, tasks, storage, status, ender, purchase(plugin, database, storage), messages,
                audit).enable();
        return new PremiumBootstrap(status, ender);
    }

    /** 이용권 구매 (설정 premium.pass). 크레딧 테이블을 만들지 못하면 구매만 막는다. */
    private static PremiumPurchase purchase(JavaPlugin plugin, DataSource database, PremiumStorage storage) {
        var config = plugin.getConfig();
        long price = config.getLong("premium.pass.price-cd", DEFAULT_PRICE);
        int days = config.getInt("premium.pass.days", DEFAULT_DAYS);
        if (price < 1 || days < 1) {
            plugin.getLogger().warning("premium.pass 가격·기간은 1 이상이어야 합니다 (" + price + "CD, " + days + "일). 기본값 "
                    + DEFAULT_PRICE + "CD, " + DEFAULT_DAYS + "일을 씁니다.");
            price = DEFAULT_PRICE;
            days = DEFAULT_DAYS;
        }
        try {
            var credits = new CreditStorage();
            credits.initialize(database);
            return new PremiumPurchase(database, storage, credits, price, Duration.ofDays(days));
        } catch (IOException | SQLException e) {
            plugin.getLogger().log(Level.SEVERE, "크레딧 테이블을 준비하지 못해 프리미엄 이용권 구매를 막습니다.", e);
            return null;
        }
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
