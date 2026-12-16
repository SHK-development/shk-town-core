package kr.shkworld.shktown.bootstrap;

import kr.shkworld.shktown.command.premium.PremiumCommands;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.listener.premium.PremiumEnder;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.premium.PremiumStorage;
import kr.shkworld.shktown.service.premium.PremiumStatus;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.SQLException;
import java.time.Clock;
import java.util.HashSet;

/** 프리미엄 상태와 전용 엔더창고 (premium.md). 테이블을 만들지 못하면 예외 (프리미엄만 끈다). */
public final class PremiumBootstrap {
    private final PremiumStatus status;
    private final PremiumEnder ender;

    private PremiumBootstrap(PremiumStatus status, PremiumEnder ender) {
        this.status = status;
        this.ender = ender;
    }

    public static PremiumBootstrap start(JavaPlugin plugin, DataSource database, Messages messages, ServiceGate gate)
            throws IOException, SQLException {
        var storage = new PremiumStorage();
        storage.initialize(database);
        var tasks = new PlayerTasks(plugin, database);
        var status = new PremiumStatus(plugin, tasks, storage, messages, Clock.systemUTC(), BankBootstrap.ZONE);
        status.enable();
        var blocked = new HashSet<>(plugin.getConfig().getStringList("premium.ender.blocked-items"));
        var ender = new PremiumEnder(plugin, database, storage, status, tasks, gate, messages, blocked);
        ender.enable();
        new PremiumCommands(plugin, tasks, storage, status, ender, messages).enable();
        return new PremiumBootstrap(status, ender);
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
