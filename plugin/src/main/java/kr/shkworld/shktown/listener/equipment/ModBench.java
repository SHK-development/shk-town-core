package kr.shkworld.shktown.listener.equipment;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.equipment.EquipCategory;
import kr.shkworld.shktown.core.equipment.HandheldKind;
import kr.shkworld.shktown.core.equipment.EquipmentRules.Result;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.equipment.EquipmentItems;
import kr.shkworld.shktown.service.equipment.EquipmentItems.Gear;
import kr.shkworld.shktown.service.equipment.EquipmentService;
import kr.shkworld.shktown.service.equipment.EquipmentTooltip;
import kr.shkworld.shktown.service.equipment.GearTray.Spot;
import kr.shkworld.shktown.service.equipment.ScrollItems;
import kr.shkworld.shktown.service.equipment.ScrollItems.Scroll;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 개조 (enchant-mod.md 3절): 개조서를 들고 우클릭하면 열린다. 단추를 누를 때마다 몇 초 뒤 한 번 판정한다. 촉진제는 결과와 관계없이 쓰고,
 * 내구도 보호권은 최대 내구도 감소를 실제로 막았을 때만 1장을 쓴다. 판정 전에 창을 닫으면 그 시도만 취소되고 아무것도 쓰지 않는다.
 * 이미 개조한 장비는 같은 창에서 먼저 확인을 받는다. 묻는 동안에는 예와 아니오만 눌리고 올린 물건은 그대로 있다. 장비나 개조서를 바꾸면 다시 묻는다.
 */
public final class ModBench extends GearBench {
    private static final int[] TRIES = {3, 4, 5};
    private static final int SCROLL = 10;
    private static final int GEAR = 12;
    private static final int START = 16;
    /** 확인을 받는 동안에만 보이는 단추. 시작을 두 번 눌러 넘어가지 않게 시작 단추와 다른 칸이다. */
    private static final int YES = 23;
    private static final int NO = 25;
    private static final int LESS = 28;
    private static final int BOOSTER = 29;
    private static final int MORE = 30;
    private static final int TICKET = 33;
    /** Shift를 누르고 단추를 누르면 한 번에 바꾸는 촉진제 개수. */
    private static final int LEAP = 10;
    /** 촉진제 칸에 보일 수 있는 최대 개수 (바닐라 한도). */
    private static final int SHOWN = 99;

    public ModBench(JavaPlugin plugin, Messages messages, EquipmentService equipment, ServiceGate gate) {
        super(plugin, messages, equipment, gate, 45);
    }

    /** 손에 든 개조서를 올려 연다. */
    public void open(Player player, int inventorySlot) {
        var session = begin(player);
        if (scroll(player.getInventory().getItem(inventorySlot)) == null) {
            show(player, session, null);
            return;
        }
        place(player, Spot.SCROLL, inventorySlot);
        session.boosters = equipment.options().modding().boosterMax();
        fill(player, session);
        show(player, session, null);
    }

    private Scroll scroll(ItemStack item) {
        return ScrollItems.scroll(item, equipment.options()).orElse(null);
    }

    private Scroll scroll(Player player) {
        return scroll(tray.get(player, Spot.SCROLL));
    }

    private double rate(Player player) {
        return equipment.options().modding().rate(tray.count(player, Spot.BOOSTER));
    }

    // ---------------------------------------------------------------- 그리기

    @Override
    protected Component frame(Component title) {
        return messages.get("mod-bench.frame", "text", title);
    }

    @Override
    protected Component idleTitle(Player player) {
        return scroll(player) == null || !messages.showsChances() ? messages.get("mod-bench.title")
                : messages.get("mod-bench.title-rate", "rate", EquipmentTooltip.number(rate(player)));
    }

    @Override
    protected void draw(Player player, Session session) {
        var gear = gear(player);
        var scroll = scroll(player);
        int left = scroll == null ? 0 : scroll.left();
        int used = scroll == null ? session.failed : Math.max(0, equipment.options().modding().tries() - left);
        for (int i = 0; i < TRIES.length; i++) {
            if (i < left) {
                session.put(TRIES[i], button("shktown:attempt_left", Material.RED_DYE, messages.get("mod-bench.left", "left", left), List.of()));
            } else if (i < left + used) {
                session.put(TRIES[i], button("shktown:attempt_used", Material.GRAY_DYE, messages.get("mod-bench.left", "left", left), List.of()));
            }
        }
        session.put(SCROLL, tray.get(player, Spot.SCROLL));
        var item = tray.get(player, Spot.GEAR);
        session.put(GEAR, item == null || !session.tried || session.working() ? item
                : described(item, List.of(messages.get("gear-bench.take"))));
        session.put(LESS, button("shktown:equip_blank", Material.PAPER, messages.get("mod-bench.less"), List.of()));
        session.put(MORE, button("shktown:equip_blank", Material.PAPER, messages.get("mod-bench.more"), List.of()));
        session.put(BOOSTER, counted(tray.get(player, Spot.BOOSTER)));
        session.put(TICKET, tray.get(player, Spot.TICKET));
        if (session.asking) {
            session.put(START, button("shktown:mod_start", Material.SMITHING_TABLE, messages.get("mod-bench.confirm-1"),
                    List.of(messages.get("mod-bench.confirm-2"), messages.get("mod-bench.confirm-3"))));
            session.put(YES, button("shktown:mod_yes", Material.LIME_DYE, messages.get("mod-bench.confirm-yes"), List.of()));
            session.put(NO, button("shktown:mod_no", Material.RED_DYE, messages.get("mod-bench.confirm-no"), List.of()));
        } else if (!session.working()) {
            var lines = new ArrayList<Component>();
            if (gear != null && scroll != null) {
                if (messages.showsChances()) {
                    lines.add(messages.get("mod-bench.odds-success", "rate", EquipmentTooltip.number(rate(player))));
                    lines.add(messages.get("mod-bench.odds-wear", "wear",
                            EquipmentTooltip.number(equipment.options().modding().wearRate())));
                } else {
                    lines.add(EquipmentMenu.risk(messages, gear, equipment.loss(gear), tray.count(player, Spot.TICKET) > 0));
                }
            }
            boolean again = session.tried && scroll != null;
            session.put(START, button(again ? "shktown:mod_again" : "shktown:mod_start", Material.SMITHING_TABLE,
                    messages.get(again ? "mod-bench.again" : "mod-bench.start"), lines));
        }
    }

    /** 최대 스택보다 많은 개수도 그대로 보이게 한 보여 주기용 사본. */
    private static ItemStack counted(ItemStack item) {
        if (item == null) {
            return null;
        }
        var icon = item.asOne();
        icon.editMeta(meta -> meta.setMaxStackSize(SHOWN));
        icon.setAmount(Math.min(SHOWN, item.getAmount()));
        return icon;
    }

    // ---------------------------------------------------------------- 누르기

    @Override
    protected void press(Player player, Session session, int slot, boolean shift) {
        if (session.asking) {
            if (slot == YES) {
                session.asking = false;
                session.agreed = true;
                start(player, session);
            } else if (slot == NO) {
                session.asking = false;
                show(player, session, null);
            }
            return;
        }
        int max = equipment.options().modding().boosterMax();
        int now = tray.count(player, Spot.BOOSTER);
        int step = shift ? LEAP : 1;
        switch (slot) {
            case SCROLL -> back(player, session, Spot.SCROLL);
            case GEAR -> back(player, session, Spot.GEAR);
            case TICKET -> back(player, session, Spot.TICKET);
            case BOOSTER -> boosters(player, session, 0);
            case LESS -> boosters(player, session, Math.max(0, now - step));
            case MORE -> boosters(player, session, Math.min(max, now + step));
            case START -> start(player, session);
            default -> { }
        }
    }

    private void back(Player player, Session session, Spot spot) {
        if (tray.count(player, spot) > 0) {
            session.agreed &= spot == Spot.TICKET;
            tray.giveBack(player, spot);
            show(player, session, null);
        }
    }

    private void boosters(Player player, Session session, int count) {
        int before = tray.count(player, Spot.BOOSTER);
        session.boosters = count;
        fill(player, session);
        show(player, session, boosterNotice(player, before, count));
    }

    /** 촉진제를 바꾼 결과. 더 넣지 못했으면 그 이유, 뺄 것이 없으면 null. */
    private Component boosterNotice(Player player, int before, int wanted) {
        int now = tray.count(player, Spot.BOOSTER);
        int max = equipment.options().modding().boosterMax();
        if (now != before) {
            return messages.get(messages.showsChances() ? "mod-bench.boosters-rate" : "mod-bench.boosters",
                    "count", now, "rate", EquipmentTooltip.number(rate(player)));
        }
        if (now == max) {
            return messages.get("mod-bench.boosters-max", "max", max);
        }
        return wanted > now ? messages.get("mod-bench.boosters-none") : null;
    }

    /** 촉진제를 정한 개수에 맞춘다. 가방의 여러 묶음에서 모으고, 모자라면 있는 만큼 올린다. */
    private void fill(Player player, Session session) {
        var id = equipment.options().items().booster();
        int now = tray.count(player, Spot.BOOSTER);
        int want = Math.min(session.boosters, now + CustomItems.count(player, id));
        if (want < now) {
            var item = tray.get(player, Spot.BOOSTER);
            tray.set(player, Spot.BOOSTER, want == 0 ? null : item.asQuantity(want));
            equipment.give(player, item.asQuantity(now - want));
        } else if (want > now) {
            var item = now > 0 ? tray.get(player, Spot.BOOSTER) : CustomItems.create(id, 1);
            CustomItems.take(player, Map.of(id, want - now));
            tray.set(player, Spot.BOOSTER, item.asQuantity(want));
        }
    }

    @Override
    protected void pick(Player player, Session session, int inventorySlot, ItemStack item) {
        if (session.asking) {
            return;
        }
        var options = equipment.options();
        var id = CustomItems.id(item);
        if (id.equals(options.items().booster())) {
            boosters(player, session, options.modding().boosterMax());
            return;
        }
        if (id.equals(options.items().durabilityProtection())) {
            place(player, Spot.TICKET, inventorySlot);
            show(player, session, null);
            return;
        }
        var scroll = scroll(item);
        if (scroll != null) {
            var gear = gear(player);
            if (gear != null && !fits(gear, scroll)) {
                show(player, session, messages.get("mod-bench.wrong-target", "target", scroll.target().label()));
                return;
            }
            place(player, Spot.SCROLL, inventorySlot);
            session.failed = 0;
            session.tried = false;
            session.agreed = false;
            fill(player, session);
            show(player, session, null);
            return;
        }
        var gear = equipment.gear(item).orElse(null);
        if (gear == null) {
            show(player, session, messages.get("gear-bench.not-gear"));
            return;
        }
        var refusal = refusal(gear, scroll(player));
        if (refusal != null) {
            show(player, session, refusal);
            return;
        }
        placeGear(player, inventorySlot, gear);
        session.tried = false;
        session.agreed = false;
        show(player, session, null);
    }

    /** 개조서의 부위나 휴대 장비 종류가 맞는가 (ENCH-REQ-021). */
    private static boolean fits(Gear gear, Scroll scroll) {
        return gear.handheld() ? gear.type().handheld() == scroll.target().handheld()
                : scroll.target().slot() != null && gear.type().slots().contains(scroll.target().slot());
    }

    private Component refusal(Gear gear, Scroll scroll) {
        if (!equipment.customizable(gear) || gear.type().category() == EquipCategory.ACCESSORY
                || gear.type().handheld() == HandheldKind.SICKLE) {
            return messages.get("gear-bench.not-allowed");
        }
        if (gear.broken()) {
            return brokenNotice(gear);
        }
        return scroll != null && !fits(gear, scroll)
                ? messages.get("mod-bench.wrong-target", "target", scroll.target().label()) : null;
    }

    // ---------------------------------------------------------------- 개조

    private void start(Player player, Session session) {
        var gear = gear(player);
        var scroll = scroll(player);
        if (gear == null || scroll == null) {
            show(player, session, messages.get("mod-bench.empty"));
            return;
        }
        var refusal = refusal(gear, scroll);
        if (refusal != null) {
            show(player, session, refusal);
            return;
        }
        if (gear.state().mod() != null && !session.agreed) {
            session.asking = true;
            show(player, session, messages.get("mod-bench.confirm"));
            return;
        }
        if (accepting(player, session)) {
            work(player, session, START, equipment.options().modding().seconds(), messages.get("mod-bench.working"),
                    () -> attempt(player, session));
        }
    }

    /** 한 번 판정하고 장비, 개조서, 촉진제, 보호권을 같은 틱에 바꾼다. 진행 중에는 올린 물건을 바꿀 수 없다. */
    private void attempt(Player player, Session session) {
        var gear = gear(player);
        var scroll = scroll(player);
        if (gear == null || scroll == null || refusal(gear, scroll) != null) { // 진행 중에 설정을 다시 읽었다
            show(player, session, messages.get("gear-bench.changed"));
            return;
        }
        var rules = equipment.options().modding();
        var random = ThreadLocalRandom.current();
        int boosters = tray.count(player, Spot.BOOSTER);
        var result = rules.roll(boosters, random);
        boolean saved = result == Result.WORN && tray.count(player, Spot.TICKET) > 0;
        var state = switch (result) {
            case SUCCESS -> gear.state().modified(scroll.mod().roll(random));
            case KEPT -> gear.state();
            case WORN -> saved ? gear.state() : gear.state().lessened(equipment.loss(gear));
        };
        var after = scroll.used();
        boolean spent = result == Result.SUCCESS || state.broken() || after.left() < 1;

        tray.set(player, Spot.BOOSTER, null);
        if (saved) {
            var ticket = tray.get(player, Spot.TICKET);
            tray.set(player, Spot.TICKET, ticket.asQuantity(ticket.getAmount() - 1));
        }
        var item = tray.get(player, Spot.GEAR);
        EquipmentItems.write(item, gear.with(state), equipment.tooltip());
        tray.set(player, Spot.GEAR, item);
        if (spent) {
            tray.set(player, Spot.SCROLL, null);
            tray.giveBack(player, Spot.TICKET);
        } else {
            var paper = tray.get(player, Spot.SCROLL);
            ScrollItems.write(paper, after, equipment.options(), equipment.tooltip(), messages);
            tray.set(player, Spot.SCROLL, paper);
            fill(player, session);
        }
        if (state.broken()) {
            tray.giveBack(player, Spot.GEAR);
        }
        player.saveData();
        plugin.getLogger().info("[장비] MOD player=" + player.getUniqueId() + ", item=" + gear.type().itemId() + ", uid=" + gear.uid()
                + ", " + gear.state() + " → " + state + ", " + result + (saved ? "(보호권)" : "") + ", mod=" + scroll.mod().id()
                + ", 남은 횟수=" + (spent ? 0 : after.left()) + ", 촉진제=" + boosters);

        session.tried = true;
        session.agreed &= !spent;
        session.failed = spent && result != Result.SUCCESS ? TRIES.length : 0;
        show(player, session, title(player, result, saved, gear, state.broken(), spent, state.max()));
    }

    private Component title(Player player, Result result, boolean saved, Gear before, boolean broken, boolean spent, int max) {
        if (result == Result.SUCCESS) {
            return messages.get("mod-bench.success");
        }
        if (broken) {
            return messages.get("mod-bench.failed-broken");
        }
        if (spent && saved) {
            return messages.get("mod-bench.failed-spent-saved");
        }
        if (spent && result == Result.WORN) {
            return messages.get("mod-bench.failed-spent-worn", "lost", before.state().max() - max);
        }
        if (spent) {
            return messages.get("mod-bench.failed-spent", "tries", equipment.options().modding().tries());
        }
        if (saved) {
            return messages.get("mod-bench.failed-saved");
        }
        return result == Result.WORN ? messages.get("mod-bench.failed-worn", "lost", before.state().max() - max)
                : messages.get(messages.showsChances() ? "mod-bench.failed-chance" : "mod-bench.failed",
                        "rate", EquipmentTooltip.number(rate(player)));
    }
}
