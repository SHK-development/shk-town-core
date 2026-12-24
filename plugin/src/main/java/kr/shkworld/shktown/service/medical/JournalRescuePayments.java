package kr.shkworld.shktown.service.medical;

import kr.shkworld.shktown.core.common.Won;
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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * {@link RescuePayments}의 서버 구현: {@link RescuePaymentService}를 비동기 스레드에서 부르고 결과를 메인 스레드로
 * 돌려준다. 열린 신고(대상)마다 보관 중인 선결제({@link Escrow})를 기억한다. 환불·정산 결과는 여기서 알린다.
 *
 * <p>기동 복구({@link #recover})가 끝나기 전에는 {@link #available()}이 false라 신고를 받지 않는다. 복구를 하지 못했으면
 * {@link #available()}이 다시 시작한다.
 */
public final class JournalRescuePayments implements RescuePayments {
    /** 로그 머리말과 안내 문구 키. 응급구조와 일반 치료가 같은 구현을 쓴다. */
    public record Texts(String tag, String refundedKey, String payoutHeldKey) {
        public static final Texts RESCUE = new Texts("[119]", "medical.closed-refund", "medical.payout-held");
        public static final Texts TREATMENT =
                new Texts("[치료]", "medical.treatment-refunded", "medical.treatment-payout-held");
    }

    private final JavaPlugin plugin;
    private final DataSource database;
    private final RescuePaymentService service;
    private final MoneyLedger ledger;
    private final Messages messages;
    private final String currency;
    private final Texts texts;
    private final Map<UUID, Escrow> escrows = new ConcurrentHashMap<>();
    private volatile boolean recovered;
    private final AtomicBoolean recovering = new AtomicBoolean();
    private volatile Instant startedAt;

    @FunctionalInterface
    private interface Work<T> {
        T run(Connection connection) throws SQLException;
    }

    public JournalRescuePayments(JavaPlugin plugin, DataSource database, RescuePaymentService service,
                                 MoneyLedger ledger, Messages messages, String currency) {
        this(plugin, database, service, ledger, messages, currency, Texts.RESCUE);
    }

    public JournalRescuePayments(JavaPlugin plugin, DataSource database, RescuePaymentService service,
                                 MoneyLedger ledger, Messages messages, String currency, Texts texts) {
        this.texts = java.util.Objects.requireNonNull(texts, "texts");
        this.plugin = plugin;
        this.database = database;
        this.service = service;
        this.ledger = ledger;
        this.messages = messages;
        this.currency = currency;
    }

    /**
     * 기동 복구가 끝났고 Provider를 쓸 수 있으면 true. 복구를 아직 못 했으면(기동 때 Provider가 없었거나 DB 오류) 여기서
     * 다시 시작하고 이번에는 false다 (QA F3 2026-12-17: 복구 없이 신고를 받으면 이전 회차 선결제가 환불되지 않고 남는다).
     */
    @Override
    public boolean available() {
        if (recovered) {
            return service.available();
        }
        if (startedAt != null && service.available()) {
            startRecovery();
        }
        return false;
    }

    /** [메인에서 호출] 서버가 꺼진 동안 남은 선결제를 정리한 뒤 신고를 받는다. startedAt은 이 서버의 시작 시각. */
    public void recover(Instant startedAt) {
        this.startedAt = startedAt;
        service.onRecoveryFailure((tx, e) ->
                plugin.getLogger().log(Level.SEVERE, texts.tag() + " 기동 복구 중 오류, 이 거래는 미종료로 남김: tx=" + tx, e));
        startRecovery();
    }

    private void startRecovery() {
        if (!recovering.compareAndSet(false, true)) {
            return;
        }
        async(c -> service.recover(c, startedAt), report -> {
            recovering.set(false);
            if (!report.ran()) {
                plugin.getLogger().warning(texts.tag() + " 기동 복구 보류: 결제 Provider를 쓸 수 없음. 쓸 수 있게 되면 신고 때 다시 한다.");
                return;
            }
            recovered = true;
            if (report.examined() > 0) {
                var line = texts.tag() + " 기동 복구: " + report;
                if (report.held() > 0 || report.failed() > 0) {
                    plugin.getLogger().warning(line + " (보류 건은 /shktx pending, 영수증 확인 후 관리자 해소."
                            + " 오류 건은 다음 기동 때 다시 복구)");
                } else {
                    plugin.getLogger().info(line);
                }
            }
        }, () -> {
            recovering.set(false);
            plugin.getLogger().severe(texts.tag() + " 기동 복구 실패: 신고를 받지 않습니다. 다음 신고 때 다시 시도합니다 (DB 확인).");
        });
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
                    plugin.getLogger().severe(texts.tag() + " 선결제 출금 결과 모름, 보류: tx=" + unknown.txId());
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
            plugin.getLogger().severe(texts.tag() + " 환불할 선결제를 찾지 못했습니다(관리자 확인): " + call);
            return;
        }
        var work = ledger.begin(escrow.payer());
        async(c -> service.refund(c, escrow, "신고 종료"), result -> {
            work.close();
            switch (result) {
                case REFUNDED -> {
                    ledger.committed(escrow.payer());
                    send(escrow.payer(), messages.get(texts.refundedKey(), "fee", won(escrow.fee())));
                }
                case HELD -> {
                    plugin.getLogger().severe(texts.tag() + " 환불 확인 안 됨, 보류: tx=" + escrow.txId());
                    sendHeld(escrow.payer(), escrow.txId(), messages.get("medical.refund-held", "fee", won(escrow.fee())));
                }
                default -> plugin.getLogger().warning(texts.tag() + " 환불하지 않음(" + result + "): tx=" + escrow.txId());
            }
        }, () -> {
            work.close();
            plugin.getLogger().severe(texts.tag() + " 환불 기록 실패, 거래가 INTENT로 남음(다음 기동 때 복구): tx=" + escrow.txId());
            sendHeld(escrow.payer(), escrow.txId(), messages.get("medical.refund-held", "fee", won(escrow.fee())));
        });
    }

    @Override
    public void settle(Call call, UUID medic, Split split) {
        var escrow = escrows.remove(call.target());
        if (escrow == null) {
            plugin.getLogger().severe(texts.tag() + " 정산할 선결제를 찾지 못했습니다(관리자 확인): " + call);
            return;
        }
        var work = ledger.begin(medic);
        async(c -> service.beginPayout(c, escrow, medic), begun -> {
            if (begun.isEmpty()) {
                work.close();
                plugin.getLogger().severe(texts.tag() + " 정산 시작 실패(이미 닫힘): tx=" + escrow.txId());
                return;
            }
            var paying = begun.get();
            var result = service.payout(paying, medic, split, this::deposit);
            async(c -> service.finishPayout(c, paying, medic, split, result), recorded -> {
                work.close();
                if (recorded == Result.CONFIRMED) {
                    ledger.committed(medic);
                } else {
                    plugin.getLogger().severe(texts.tag() + " 구급대원 지급 " + result + ", 보류: tx=" + escrow.txId());
                    sendHeld(medic, escrow.txId(), messages.get(texts.payoutHeldKey(), "share", won(split.medic())));
                }
            }, () -> {
                work.close();
                plugin.getLogger().severe(texts.tag() + " 정산 기록 실패(관리자 확인): tx=" + escrow.txId() + " " + result);
            });
        }, () -> {
            work.close();
            plugin.getLogger().severe(texts.tag() + " 정산 시작 기록 실패, 거래가 INTENT로 남음(다음 기동 때 환불): tx="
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
                plugin.getLogger().log(Level.SEVERE, texts.tag() + " 결제 작업 실패", e);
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
            messages.tell(online, message);
        }
    }

    private void sendHeld(UUID player, UUID txId, Component message) {
        var online = plugin.getServer().getPlayer(player);
        if (online != null) {
            messages.tellPayment(online, txId, message);
        }
    }

    private static String won(long amount) {
        return Won.format(amount);
    }
}
