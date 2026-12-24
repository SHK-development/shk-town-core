package kr.shkworld.shktown.service.economy;

import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.UUID;

/**
 * 아이템 구매 호출부(도구·농지 서류·도축 입장권)가 공유하는 비동기 흐름: 의도 기록·출금(비동기) → 지급(메인) → 결과 기록(비동기).
 * 결과 콜백은 메인 스레드에서 불린다. 서비스를 쓸 수 없으면(MeowEco 미검증 등) 호출부는 구매를 거절한다: 기록 없는
 * Vault 직접 출금으로 팔지 않는다 (POLICIES-POL-087, D-021 A).
 */
public final class ItemPurchases {
    public enum Outcome {
        /** 출금·지급·기록 완료. */
        CONFIRMED,
        /** 출금이 일어나지 않았음이 관측됨. 아이템·돈 변화 없음. */
        CANCELLED,
        /** 출금됐을 수 있으나 지급을 확인하지 못함. 거래는 보류로 남아 운영진이 확인한다. */
        HELD,
        /** 같은 구매가 이미 진행 중이다. 아무것도 하지 않았다. */
        DUPLICATE,
        /** 지급은 끝났으나 결과 기록에 실패했다 (거래가 INTENT로 남음, 운영진 확인). */
        RECORD_FAILED,
        /** 의도 기록에 실패해 출금하지 않았다. 돈·아이템 변화 없음. */
        UNAVAILABLE
    }

    /** 메인 스레드에서 한 번 불린다. {@code txId}는 거래를 시작하지 못했으면 null이다. */
    @FunctionalInterface
    public interface Done {
        void accept(Outcome outcome, UUID txId);
    }

    private final JavaPlugin plugin;
    private final PlayerTasks tasks;
    private final ItemPurchaseService service;

    public ItemPurchases(JavaPlugin plugin, PlayerTasks tasks, ItemPurchaseService service) {
        this.plugin = plugin;
        this.tasks = tasks;
        this.service = service;
    }

    public boolean available() {
        return service.paymentsAvailable();
    }

    /** 영수증 결제로 살 수 있는가. 아니면 호출부는 {@code common.purchase-unavailable}로 거절한다 (POL-087). */
    public static boolean usable(ItemPurchases purchases) {
        return purchases != null && purchases.available();
    }

    /**
     * @param give 메인 스레드에서 호출된다. 아이템을 지급하고 저장한다 (공간 부족 시 초과분 드롭). 실패하면 예외.
     * @param done 메인 스레드에서 한 번 호출된다.
     */
    public void buy(Player player, ItemPurchaseService.Request request, Runnable give, Done done) {
        buy(player, request, give, ItemPurchaseService.Grant.NONE, done);
    }

    /** @param grant 결과 기록 트랜잭션 안(비동기)에서 지급한다. 출금이 확인되고 {@code give}가 성공한 경우에만 불린다. */
    public void buy(Player player, ItemPurchaseService.Request request, Runnable give,
                    ItemPurchaseService.Grant grant, Done done) {
        var id = player.getUniqueId();
        var delivery = new ItemPurchaseService.Delivery() {
            @Override
            public boolean online() {
                return plugin.getServer().getPlayer(id) != null;
            }

            @Override
            public void give() {
                give.run();
            }
        };
        tasks.run(id, connection -> service.start(connection, request), start -> {
            if (start instanceof ItemPurchaseService.Start.Duplicate) {
                done.accept(Outcome.DUPLICATE, null);
                return;
            }
            var started = (ItemPurchaseService.Start.Started) start;
            var settlement = service.settle(started, delivery);
            tasks.run(id, connection -> service.record(connection, started, settlement, grant), result -> {
                if (result == ItemPurchaseService.Result.HELD) {
                    plugin.getLogger().warning("아이템 구매 보류: tx=" + started.txId() + ", player=" + id + ", "
                            + settlement + ", debit=" + started.debit());
                }
                done.accept(switch (result) {
                    case CONFIRMED -> Outcome.CONFIRMED;
                    case CANCELLED -> Outcome.CANCELLED;
                    case HELD -> Outcome.HELD;
                }, started.txId());
            }, () -> {
                // 결과를 기록하지 못하면 거래는 INTENT로 남고 관리자 확인 대상이 된다. 자동 환불하지 않는다.
                plugin.getLogger().severe("아이템 구매 결과 기록 실패, 거래가 INTENT로 남음: tx=" + started.txId()
                        + ", player=" + id + ", " + settlement + ", debit=" + started.debit());
                done.accept(switch (settlement) {
                    case ItemPurchaseService.Settlement.Delivered ignored -> Outcome.RECORD_FAILED;
                    case ItemPurchaseService.Settlement.Cancel ignored -> Outcome.CANCELLED;
                    case ItemPurchaseService.Settlement.Hold ignored -> Outcome.HELD;
                }, started.txId());
            });
        }, () -> done.accept(Outcome.UNAVAILABLE, null));
    }
}
