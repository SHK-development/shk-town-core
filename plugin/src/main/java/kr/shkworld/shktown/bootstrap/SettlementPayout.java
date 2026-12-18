package kr.shkworld.shktown.bootstrap;

import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.economy.SettlementGrants;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.io.IOException;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;

/**
 * 정착 지원금 (튜토리얼을 처음 마칠 때 1회): 준비, 거래 열기, 입금과 결과 기록 ({@code SHKTown}에서 분리, T-CORE-020).
 * 거래는 비동기에서 열고, 입금은 메인 스레드에서 한 뒤 결과를 다시 비동기로 기록한다.
 */
public final class SettlementPayout {
    private final JavaPlugin plugin;
    private final Messages messages;
    private final SettlementGrants grants;

    private SettlementPayout(JavaPlugin plugin, Messages messages, SettlementGrants grants) {
        this.plugin = plugin;
        this.messages = messages;
        this.grants = grants;
    }

    /** economy.settlement-grant가 0이면(꺼짐) 또는 준비에 실패하면 null (지급 안 함, 다른 기능은 그대로). */
    public static SettlementPayout connect(JavaPlugin plugin, Messages messages, EconomyBootstrap economy,
                                           DataSource database, String currency) {
        var amount = BigDecimal.valueOf(plugin.getConfig().getLong("economy.settlement-grant", 0));
        try {
            var grants = economy.settlementGrants(database, currency, amount);
            plugin.getLogger().info(grants == null ? "정착 지원금: 꺼짐 (economy.settlement-grant 0)"
                    : "정착 지원금: " + amount.toPlainString() + "원 (튜토리얼 완료 때 1회)");
            return grants == null ? null : new SettlementPayout(plugin, messages, grants);
        } catch (IOException | SQLException | RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "정착 지원금을 준비하지 못해 지급하지 않습니다 (다른 기능은 그대로)", e);
            return null;
        }
    }

    /** 비동기 스레드: 정착 지원금 거래를 연다. 이미 받았거나 기록에 실패하면 빈 값(지급 안 함). */
    public Optional<UUID> begin(UUID playerId) {
        try {
            return grants.begin(playerId);
        } catch (SQLException | RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "정착 지원금 기록 실패, 지급하지 않음: " + playerId, e);
            return Optional.empty();
        }
    }

    /** 메인 스레드: 발행(Vault 입금) 후 결과를 비동기로 기록한다. 기록에 실패하면 거래가 미완료로 남아 점검에 잡힌다. */
    public void pay(UUID playerId, UUID tx) {
        var amount = grants.amount();
        SettlementGrants.Deposit result;
        var registration = plugin.getServer().getServicesManager().getRegistration(net.milkbowl.vault.economy.Economy.class);
        if (registration == null) {
            result = SettlementGrants.Deposit.NOT_ATTEMPTED;
        } else {
            try {
                result = registration.getProvider().depositPlayer(plugin.getServer().getOfflinePlayer(playerId), amount.doubleValue())
                        .transactionSuccess() ? SettlementGrants.Deposit.PAID : SettlementGrants.Deposit.REFUSED;
            } catch (RuntimeException e) {
                plugin.getLogger().log(Level.SEVERE, "정착 지원금 입금 중 오류 (보류): " + playerId + " tx=" + tx, e);
                result = SettlementGrants.Deposit.FAILED;
            }
        }
        if (result == SettlementGrants.Deposit.PAID) {
            plugin.getLogger().info("정착 지원금 지급: " + playerId + " " + amount.toPlainString() + "원 tx=" + tx);
        } else {
            plugin.getLogger().severe("정착 지원금 지급 실패(" + result + "): " + playerId + " tx=" + tx
                    + (result == SettlementGrants.Deposit.NOT_ATTEMPTED ? " — 다음 완료 때 다시 받을 수 있음" : " — /shktx inspect로 확인"));
        }
        var online = plugin.getServer().getPlayer(playerId);
        if (online != null) {
            online.sendMessage(result == SettlementGrants.Deposit.PAID
                    ? messages.get("tutorial.settlement", "amount", String.format("%,d", amount.longValue()))
                    : messages.get("tutorial.settlement-failed"));
        }
        var recorded = result;
        PlayerTasks.background(plugin, () -> {
            try {
                grants.finish(playerId, tx, recorded);
            } catch (SQLException | RuntimeException e) {
                plugin.getLogger().log(Level.SEVERE, "정착 지원금 결과 기록 실패(거래 미완료로 남음): " + playerId + " tx=" + tx
                        + " 결과=" + recorded, e);
            }
        });
    }
}
