package kr.shkworld.shktown.service.medical;

import kr.shkworld.shktown.core.medical.EmergencyCalls.Call;
import kr.shkworld.shktown.core.medical.MedicalFees.Split;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.bank.MoneyLedger;
import kr.shkworld.shktown.service.medical.RescuePaymentService.Escrow;
import kr.shkworld.shktown.service.medical.RescuePaymentService.Prepay;
import kr.shkworld.shktown.service.medical.RescuePaymentService.Result;
import net.kyori.adventure.text.Component;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * {@link RescuePayments}의 서버 구현: {@link RescuePaymentService}를 비동기 스레드에서 부르고 결과를 메인 스레드로
 * 돌려준다. 열린 신고(대상)마다 보관 중인 선결제({@link Escrow})를 기억한다. 환불·정산 결과는 여기서 알린다.
 *
 * <p>기동 복구({@link #recover})가 끝나기 전에는 {@link #available()}이 false라 신고를 받지 않는다.
 */
public final class JournalRescuePayments implements RescuePayments {
    private final JavaPlugin plugin;
    private final DataSource database;
    private final RescuePaymentService service;
    private final MoneyLedger ledger;
    private final Messages messages;
    private final String currency;
    private final Map<UUID, Escrow> escrows = new ConcurrentHashMap<>();
    private volatile boolean recovered;

    @FunctionalInterface
    private interface Work<T> {
        T run(Connection connection) throws SQLException;
    }

    public JournalRescuePayments(JavaPlugin plugin, DataSource database, RescuePaymentService service,
                                 MoneyLedger ledger, Messages messages, String currency) {
        this.plugin = plugin;
        this.database = database;
        this.service = service;
        this.ledger = ledger;
        this.messages = messages;
        this.currency = currency;
    }

    @Override
    public boolean available() {
        return recovered && service.available();
    }

    /** [메인에서 호출] 서버가 꺼진 동안 남은 선결제를 정리한 뒤 신고를 받는다. startedAt은 이 서버의 시작 시각. */
    public void recover(Instant startedAt) {
        async(c -> service.recover(c, startedAt), report -> {
            recovered = true;
            if (report.examined() > 0) {
                var line = "[119] 기동 복구: " + report;
                if (report.held() > 0) {
                    plugin.getLogger().warning(line + " (보류 건은 /shktx pending, 영수증 확인 후 관리자 해소)");
                } else {
                    plugin.getLogger().info(line);
                }
            }
        }, () -> plugin.getLogger().severe("[119] 기동 복구 실패: 신고를 받지 않습니다 (DB 확인 후 재시작)."));
    }

    @Override
    public void prepay(UUID target, UUID reporter, long fee, Consumer<Prepaid> done) {
        var targetWork = ledger.begin(target);
        var reporterWork = ledger.begin(reporter);
        Runnable close = () -> {
            targetWork.close();
            reporterWork.close();
        };
        async(c -> service.prepay(c, target, reporter, fee, currency), prepay -> {
            close.run();
            done.accept(switch (prepay) {
                case Prepay.Paid paid -> {
                    escrows.put(target, paid.escrow());
                    ledger.committed(paid.escrow().payer());
                    yield new Prepaid.Paid(paid.escrow().payer());
                }
                case Prepay.Insufficient ignored -> new Prepaid.Insufficient();
                case Prepay.Busy ignored -> new Prepaid.Failed("같은 대상의 미종료 선결제가 있음");
                case Prepay.Unknown unknown -> {
                    plugin.getLogger().severe("[119] 선결제 출금 결과 모름, 보류: tx=" + unknown.txId());
                    yield new Prepaid.Failed("출금 결과 모름 tx=" + unknown.txId());
                }
            });
        }, () -> {
            close.run();
            done.accept(new Prepaid.Failed("DB 오류"));
        });
    }

    @Override
    public void refund(Call call) {
        var escrow = escrows.remove(call.target());
        if (escrow == null) {
            plugin.getLogger().severe("[119] 환불할 선결제를 찾지 못했습니다(관리자 확인): " + call);
            return;
        }
        var work = ledger.begin(escrow.payer());
        async(c -> service.refund(c, escrow, "신고 종료"), result -> {
            work.close();
            switch (result) {
                case REFUNDED -> {
                    ledger.committed(escrow.payer());
                    send(escrow.payer(), messages.get("medical.closed-refund", "fee", won(escrow.fee())));
                }
                case HELD -> {
                    plugin.getLogger().severe("[119] 환불 확인 안 됨, 보류: tx=" + escrow.txId());
                    send(escrow.payer(), messages.get("medical.refund-held", "fee", won(escrow.fee())));
                }
                default -> plugin.getLogger().warning("[119] 환불하지 않음(" + result + "): tx=" + escrow.txId());
            }
        }, () -> {
            work.close();
            plugin.getLogger().severe("[119] 환불 기록 실패, 거래가 INTENT로 남음(다음 기동 때 복구): tx=" + escrow.txId());
            send(escrow.payer(), messages.get("medical.refund-held", "fee", won(escrow.fee())));
        });
    }

    @Override
    public void settle(Call call, UUID medic, Split split) {
        var escrow = escrows.remove(call.target());
        if (escrow == null) {
            plugin.getLogger().severe("[119] 정산할 선결제를 찾지 못했습니다(관리자 확인): " + call);
            return;
        }
        var work = ledger.begin(medic);
        async(c -> service.beginPayout(c, escrow, medic), begun -> {
            if (begun.isEmpty()) {
                work.close();
                plugin.getLogger().severe("[119] 정산 시작 실패(이미 닫힘): tx=" + escrow.txId());
                return;
            }
            var paying = begun.get();
            var result = service.payout(paying, medic, split, this::deposit);
            async(c -> service.finishPayout(c, paying, medic, split, result), recorded -> {
                work.close();
                if (recorded == Result.CONFIRMED) {
                    ledger.committed(medic);
                } else {
                    plugin.getLogger().severe("[119] 구급대원 지급 " + result + ", 보류: tx=" + escrow.txId());
                    send(medic, messages.get("medical.payout-held", "share", won(split.medic())));
                }
            }, () -> {
                work.close();
                plugin.getLogger().severe("[119] 정산 기록 실패(관리자 확인): tx=" + escrow.txId() + " " + result);
            });
        }, () -> {
            work.close();
            plugin.getLogger().severe("[119] 정산 시작 기록 실패, 거래가 INTENT로 남음(다음 기동 때 환불): tx="
                    + escrow.txId());
        });
    }

    private boolean deposit(UUID medic, long amount) {
        var registration = plugin.getServer().getServicesManager().getRegistration(Economy.class);
        var vault = registration == null ? null : registration.getProvider();
        if (vault == null) {
            return false;
        }
        return vault.depositPlayer(plugin.getServer().getOfflinePlayer(medic), amount).transactionSuccess();
    }

    private <T> void async(Work<T> work, Consumer<T> done, Runnable failed) {
        var scheduler = plugin.getServer().getScheduler();
        scheduler.runTaskAsynchronously(plugin, () -> {
            T result;
            try (var connection = database.getConnection()) {
                result = work.run(connection);
            } catch (SQLException | RuntimeException e) {
                plugin.getLogger().log(Level.SEVERE, "[119] 결제 작업 실패", e);
                runMain(failed);
                return;
            }
            runMain(() -> done.accept(result));
        });
    }

    private void runMain(Runnable task) {
        if (plugin.isEnabled()) {
            plugin.getServer().getScheduler().runTask(plugin, task);
        }
    }

    private void send(UUID player, Component message) {
        var online = plugin.getServer().getPlayer(player);
        if (online != null) {
            online.sendMessage(message);
        }
    }

    private static String won(long amount) {
        return String.format("%,d", amount);
    }
}
