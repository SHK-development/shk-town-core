package kr.shkworld.shktown.listener.equipment;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.ToDoubleFunction;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.common.Won;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.equipment.EquipmentItems;
import kr.shkworld.shktown.service.equipment.EquipmentItems.Gear;
import kr.shkworld.shktown.service.equipment.EquipmentService;
import kr.shkworld.shktown.service.equipment.GearTray.Spot;
import kr.shkworld.shktown.service.equipment.ScrollItems;
import kr.shkworld.shktown.service.equipment.ScrollItems.Book;
import kr.shkworld.shktown.service.repair.RepairPaymentService.ItemUntouchedException;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 마법부여장 (enchant-mod.md 2절): 장비와 개봉한 서적을 올리고 결과물이나 단추를 누르면 몇 초 뒤 반드시 성공한다. 비용은 끝날 때 내고, 그 전에 창을
 * 닫으면 장비와 서적, 비용이 모두 그대로다. 끝난 장비는 결과 칸에 있고 누르거나 창을 닫으면 가방으로 온다.
 */
public final class EnchantBench extends GearBench {
    private static final int GEAR = 10;
    private static final int BOOK = 12;
    private static final int RESULT = 14;
    private static final int START = 16;

    private final GearPayments payments;
    private final ToDoubleFunction<Player> balance;

    /** @param balance 지금 잔액. 시작할 때 미리 알려 주는 데만 쓰고, 실제 확인은 결제가 한다 */
    public EnchantBench(JavaPlugin plugin, Messages messages, EquipmentService equipment, ServiceGate gate, GearPayments payments,
                        ToDoubleFunction<Player> balance) {
        super(plugin, messages, equipment, gate, 27);
        this.payments = payments;
        this.balance = balance;
    }

    public void open(Player player) {
        show(player, begin(player), null);
    }

    private Book book(Player player) {
        return ScrollItems.book(tray.get(player, Spot.BOOK), equipment.options()).orElse(null);
    }

    // ---------------------------------------------------------------- 그리기

    @Override
    protected Component frame(Component title) {
        return messages.get("enchant-bench.frame", "text", title);
    }

    @Override
    protected Component idleTitle(Player player) {
        var book = book(player);
        return gear(player) == null || book == null ? messages.get("enchant-bench.title")
                : messages.get("enchant-bench.title-fee", "fee", Won.format(equipment.options().fee(book.grade()).amount()));
    }

    @Override
    protected void draw(Player player, Session session) {
        var gear = gear(player);
        var book = book(player);
        var result = tray.get(player, Spot.RESULT);
        session.put(GEAR, tray.get(player, Spot.GEAR));
        session.put(BOOK, tray.get(player, Spot.BOOK));
        if (result != null) {
            session.put(RESULT, described(result, List.of(messages.get("gear-bench.take"))));
        } else if (gear != null && book != null && !session.working()) {
            session.put(RESULT, described(tray.get(player, Spot.GEAR), List.of(
                    equipment.tooltip().enchant(Component.text(book.title())),
                    equipment.tooltip().enchant(equipment.tooltip().range(book.enchant().effect(), book.enchant().range(book.grade()))),
                    messages.get("enchant-bench.fee", "fee", Won.format(equipment.options().fee(book.grade()).amount())),
                    messages.get("enchant-bench.start-here"))));
        }
        if (!session.working()) {
            session.put(START, button("shktown:enchant_start", Material.ANVIL, messages.get("enchant-bench.start"),
                    gear == null || book == null ? List.of() : List.of(messages.get("enchant-bench.fee", "fee",
                            Won.format(equipment.options().fee(book.grade()).amount())))));
        }
    }

    // ---------------------------------------------------------------- 누르기

    @Override
    protected void press(Player player, Session session, int slot, boolean shift) {
        switch (slot) {
            case GEAR -> back(player, session, Spot.GEAR);
            case BOOK -> back(player, session, Spot.BOOK);
            case RESULT -> {
                if (tray.count(player, Spot.RESULT) > 0) {
                    back(player, session, Spot.RESULT);
                } else if (gear(player) != null && book(player) != null) {
                    start(player, session);
                }
            }
            case START -> start(player, session);
            default -> { }
        }
    }

    private void back(Player player, Session session, Spot spot) {
        if (tray.count(player, spot) > 0) {
            tray.giveBack(player, spot);
            show(player, session, null);
        }
    }

    @Override
    protected void pick(Player player, Session session, int inventorySlot, ItemStack item) {
        var picked = ScrollItems.book(item, equipment.options()).orElse(null);
        if (picked != null) {
            var gear = gear(player);
            if (gear != null && gear.type().category() != picked.category()) {
                show(player, session, messages.get("enchant-bench.wrong-book", "category",
                        equipment.tooltip().category(gear.type().category())));
                return;
            }
            place(player, Spot.BOOK, inventorySlot);
            show(player, session, null);
            return;
        }
        var gear = equipment.gear(item).orElse(null);
        if (gear == null) {
            show(player, session, messages.get("gear-bench.not-gear"));
            return;
        }
        var refusal = refusal(gear, book(player));
        if (refusal != null) {
            show(player, session, refusal);
            return;
        }
        tray.giveBack(player, Spot.RESULT);
        placeGear(player, inventorySlot, gear);
        show(player, session, null);
    }

    /** 이 장비에 마법부여할 수 없으면 이유, 할 수 있으면 null. */
    private Component refusal(Gear gear, Book book) {
        if (!equipment.customizable(gear)) {
            return messages.get("gear-bench.not-allowed");
        }
        if (gear.broken()) {
            return brokenNotice(gear);
        }
        if (gear.state().enchant() != null) {
            return messages.get("enchant-bench.already");
        }
        return book != null && book.category() != gear.type().category()
                ? messages.get("enchant-bench.wrong-gear", "category", equipment.tooltip().category(book.category())) : null;
    }

    // ---------------------------------------------------------------- 마법부여

    private void start(Player player, Session session) {
        var gear = gear(player);
        var book = book(player);
        if (gear == null || book == null) {
            show(player, session, messages.get("enchant-bench.empty"));
            return;
        }
        var refusal = refusal(gear, book);
        if (refusal != null) {
            show(player, session, refusal);
            return;
        }
        if (!accepting(player, session)) {
            return;
        }
        var fee = equipment.options().fee(book.grade());
        if (!payments.available()) {
            show(player, session, messages.get("gear-bench.unavailable"));
            return;
        }
        if (balance.applyAsDouble(player) < fee.amount()) {
            show(player, session, messages.get("enchant-bench.no-money", "fee", Won.format(fee.amount())));
            return;
        }
        tray.giveBack(player, Spot.RESULT);
        work(player, session, START, equipment.options().enchantSeconds(), messages.get("enchant-bench.working"),
                () -> pay(player, session, gear, book));
    }

    private void pay(Player player, Session session, Gear gear, Book book) {
        var fee = equipment.options().fee(book.grade());
        session.settling(true);
        payments.charge(player, "equipment-enchant", gear.type().itemId(), gear.state().durability(), fee.amount(), fee.treasury(),
                txId -> enchant(player, session, gear, book, fee.amount(), txId), (outcome, recorded, txId) -> {
                    session.settling(false);
                    var key = switch (outcome) {
                        case APPLIED -> "enchant-bench.done";
                        case UNAVAILABLE -> "gear-bench.unavailable";
                        case BUSY -> "gear-bench.busy";
                        case CANCELLED -> "enchant-bench.no-money";
                        case REFUNDED -> "gear-bench.refunded";
                        case HELD -> "gear-bench.held";
                    };
                    if (!recorded) {
                        key = "gear-bench.record-failed";
                    }
                    var title = messages.get(key, "fee", Won.format(fee.amount()));
                    boolean unsettled = !recorded || outcome == GearPayments.Outcome.HELD;
                    if (unsettled) {
                        messages.tellPayment(player, txId, recorded ? "repair.held" : "repair.record-failed");
                    }
                    if (open(player, session)) {
                        show(player, session, title);
                    } else if (unsettled) {
                        return;
                    } else if (outcome != GearPayments.Outcome.APPLIED || !recorded) {
                        messages.show(player, title);
                    }
                });
    }

    /** 출금이 확인된 뒤 한 번 붙인다. 창이 닫혔거나 올린 것이 달라졌으면 아무것도 바꾸지 않고 환불한다. */
    private String enchant(Player player, Session session, Gear before, Book book, long fee, UUID txId) {
        var gear = gear(player);
        var held = book(player);
        if (!open(player, session) || !before.equals(gear) || held == null || !held.uid().equals(book.uid())) {
            throw new ItemUntouchedException("올려 둔 장비나 서적이 달라졌습니다");
        }
        var next = gear.with(gear.state().enchanted(book.enchant().roll(book.grade(), ThreadLocalRandom.current())));
        var item = tray.get(player, Spot.GEAR);
        EquipmentItems.write(item, next, equipment.tooltip());
        tray.set(player, Spot.GEAR, null);
        tray.set(player, Spot.BOOK, null);
        tray.set(player, Spot.RESULT, item);
        player.saveData();
        plugin.getLogger().info("[장비] ENCHANT player=" + player.getUniqueId() + ", item=" + gear.type().itemId() + ", uid=" + gear.uid()
                + ", " + gear.state() + " → " + next.state() + ", fee=" + fee + ", tx=" + txId);
        return book.title();
    }
}
