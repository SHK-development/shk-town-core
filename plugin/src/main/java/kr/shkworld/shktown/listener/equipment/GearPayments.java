package kr.shkworld.shktown.listener.equipment;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import kr.shkworld.shktown.service.repair.RepairPaymentService;
import kr.shkworld.shktown.service.repair.RepairPaymentService.Settlement;
import kr.shkworld.shktown.service.repair.RepairPaymentService.Start;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 장비에 돈을 받고 하는 일(수리, 인첸트 제거, 마법부여)의 영수증 결제. 출금이 확인된 뒤에만 장비를 바꾸고, 바꾸지 못했으면 환불한다
 * ({@link RepairPaymentService}). 화면 잠금과 안내는 부른 쪽이 한다. 메인 스레드에서 부르고 결과도 메인 스레드로 온다.
 */
public final class GearPayments {
    enum Outcome {
        APPLIED,
        /** 결제를 시작하지 못했다. 돈은 빠지지 않았다 */
        UNAVAILABLE, BUSY,
        /** 출금되지 않았다 (잔액 부족 등) */
        CANCELLED,
        /** 장비가 달라졌거나 접속이 끊겨 돌려주었다 */
        REFUNDED,
        /** 운영진이 확인해야 한다 */
        HELD
    }

    private final JavaPlugin plugin;
    private final RepairPaymentService payments;
    private final PlayerTasks tasks;
    private final String currency;

    /** @param payments 영수증 결제. 쓸 수 없으면 null이고 돈이 드는 일만 막힌다 */
    public GearPayments(JavaPlugin plugin, RepairPaymentService payments, PlayerTasks tasks, String currency) {
        this.plugin = plugin;
        this.payments = payments;
        this.tasks = tasks;
        this.currency = currency;
    }

    boolean available() {
        return payments != null && payments.paymentsAvailable() && !currency.isEmpty();
    }

    boolean busy(Player player) {
        return tasks.busy(player.getUniqueId());
    }

    /**
     * @param facility 기록에 남는 시설 이름
     * @param apply    거래 번호를 받아 장비를 바꾸고 기록할 요약을 돌려준다. 바꾸기 전에 포기하면 ItemUntouchedException을 던진다
     * @param done     결과. {@link Outcome#APPLIED}면 장비가 바뀐 뒤다. 기록에 실패했으면 두 번째 값이 false다. 거래를 시작하지 못했으면 거래 번호가 null이다
     */
    void charge(Player player, String facility, String itemId, long count, long fee, long treasury,
                Function<UUID, String> apply, Done done) {
        if (!available()) {
            done.accept(Outcome.UNAVAILABLE, true, null);
            return;
        }
        if (busy(player)) {
            done.accept(Outcome.BUSY, true, null);
            return;
        }
        var request = new RepairPaymentService.Request(player.getUniqueId(), facility, itemId, count, BigDecimal.valueOf(fee),
                currency, treasury);
        tasks.run(player, connection -> payments.start(connection, request), start -> {
            if (start instanceof Start.Started started) {
                settle(player, started, apply, done);
            } else {
                done.accept(Outcome.BUSY, true, null);
            }
        }, () -> done.accept(Outcome.UNAVAILABLE, true, null));
    }

    interface Done {
        void accept(Outcome outcome, boolean recorded, UUID txId);
    }

    private void settle(Player player, Start.Started started, Function<UUID, String> apply, Done done) {
        var id = player.getUniqueId();
        var settlement = payments.settle(started, new RepairPaymentService.Delivery() {
            @Override
            public boolean online() {
                return player.isOnline();
            }

            @Override
            public String apply() {
                return apply.apply(started.txId());
            }
        });
        var outcome = switch (settlement) {
            case Settlement.Applied ignored -> Outcome.APPLIED;
            case Settlement.Cancel ignored -> Outcome.CANCELLED;
            case Settlement.Refund refund -> {
                plugin.getLogger().warning("[장비] 장비를 바꾸지 못해 비용을 환불합니다: player=" + id + ", tx=" + started.txId()
                        + ", reason=" + refund.reason());
                yield Outcome.REFUNDED;
            }
            case Settlement.Hold hold -> {
                plugin.getLogger().severe("[장비] 결제 보류(운영진 확인 필요): player=" + id + ", tx=" + started.txId() + ", reason="
                        + hold.reason() + ", fee=" + started.request().fee() + ", note=" + hold.note());
                yield Outcome.HELD;
            }
        };
        Consumer<RepairPaymentService.Result> recorded = result -> done.accept(
                outcome == Outcome.REFUNDED && result != RepairPaymentService.Result.REFUNDED ? Outcome.HELD : outcome, true, started.txId());
        tasks.run(id, connection -> payments.record(connection, started, settlement), recorded, () -> {
            plugin.getLogger().severe("[장비] 결과 기록 실패(거래 점검 필요): player=" + id + ", tx=" + started.txId() + ", settlement="
                    + settlement);
            done.accept(outcome, false, started.txId());
        });
    }
}
