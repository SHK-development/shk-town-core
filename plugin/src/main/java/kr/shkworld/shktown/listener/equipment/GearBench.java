package kr.shkworld.shktown.listener.equipment;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.equipment.EquipmentItems.Gear;
import kr.shkworld.shktown.service.equipment.EquipmentService;
import kr.shkworld.shktown.service.equipment.GearTray;
import kr.shkworld.shktown.service.equipment.GearTray.Spot;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * 가방의 물건을 눌러 올리고 몇 초 뒤 결과가 나오는 창의 공통 동작 (마법부여, 개조). 올린 물건은 {@link GearTray}에 맡기고, 창이 닫히면
 * (직접 닫기, 접속 종료, 순간이동, 사망) 진행 중이던 일을 취소하고 모두 돌려준다.
 *
 * <p>창이 열려 있으면 채팅을 읽을 수 없어 안내는 창 제목으로 한다. 제목을 바꾸려면 창을 다시 열어야 해서, 그때 닫히는 옛 창은 무시한다.
 */
public abstract class GearBench implements Listener {
    /** 열려 있는 창 하나. */
    static final class Session implements InventoryHolder {
        private final GearBench bench;
        private Inventory inventory;
        private Component title;
        private BukkitTask timer;
        /** 결제 중이면 유저가 닫아도 다시 연다. 결과는 곧 나온다 */
        private boolean settling;
        /** 다시 채울 촉진제 개수 (개조) */
        int boosters;
        /** 마지막 시도 뒤에 보일 실패 횟수 (개조) */
        int failed;
        /** 한 번이라도 시도했다 (개조) */
        boolean tried;
        /** 기존 개조가 사라진다고 묻는 중이다 (개조) */
        boolean asking;
        /** 지금 올린 장비와 개조서로 기존 개조가 사라져도 된다고 했다 (개조) */
        boolean agreed;

        private Session(GearBench bench) {
            this.bench = bench;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }

        void put(int slot, ItemStack item) {
            inventory.setItem(slot, item);
        }

        boolean working() {
            return timer != null || settling;
        }

        void settling(boolean settling) {
            this.settling = settling;
        }
    }

    protected final JavaPlugin plugin;
    protected final Messages messages;
    protected final EquipmentService equipment;
    protected final GearTray tray;
    private final ServiceGate gate;
    private final int size;
    private final Map<UUID, Session> sessions = new HashMap<>();

    GearBench(JavaPlugin plugin, Messages messages, EquipmentService equipment, ServiceGate gate, int size) {
        this.plugin = plugin;
        this.messages = messages;
        this.equipment = equipment;
        this.tray = equipment.tray();
        this.gate = gate;
        this.size = size;
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    /** 이 창은 안내를 자기 제목으로 보여 준다 ({@code MenuNotice}가 건너뛴다). */
    public static boolean owns(InventoryHolder holder) {
        return holder instanceof Session;
    }

    // ---------------------------------------------------------------- 창마다 다른 것

    /** 배경 그림에 제목 글을 얹는다. */
    protected abstract Component frame(Component title);

    /** 안내가 없을 때의 제목. */
    protected abstract Component idleTitle(Player player);

    /** 비어 있는 창에 올려 둔 물건과 단추를 그린다. */
    protected abstract void draw(Player player, Session session);

    /** 창의 칸을 눌렀다. */
    protected abstract void press(Player player, Session session, int slot, boolean shift);

    /** 가방의 물건을 눌렀다. */
    protected abstract void pick(Player player, Session session, int inventorySlot, ItemStack item);

    // ---------------------------------------------------------------- 열기와 닫기

    protected Session begin(Player player) {
        player.closeInventory(); // 다른 창에 올려 둔 물건을 먼저 돌려받는다
        var session = new Session(this);
        sessions.put(player.getUniqueId(), session);
        return session;
    }

    /** 물건과 제목을 다시 그린다. @param title null이면 기본 제목 */
    protected void show(Player player, Session session, Component title) {
        var next = title == null ? idleTitle(player) : title;
        if (session.inventory == null || !next.equals(session.title)) {
            session.title = next;
            session.inventory = plugin.getServer().createInventory(session, size, frame(next));
            draw(player, session);
            if (player.openInventory(session.inventory) == null) {
                end(player, session);
            }
            return;
        }
        session.inventory.clear();
        draw(player, session);
    }

    private void end(Player player, Session session) {
        if (sessions.remove(player.getUniqueId(), session)) {
            if (session.timer != null) {
                session.timer.cancel();
                session.timer = null;
            }
            tray.giveBack(player);
        }
    }

    protected boolean open(Player player, Session session) {
        return player.isOnline() && sessions.get(player.getUniqueId()) == session;
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getInventory().getHolder(false) instanceof Session session) || session.bench != this
                || event.getInventory() != session.inventory || !(event.getPlayer() instanceof Player player)) {
            return; // 제목을 바꾸느라 닫힌 옛 창
        }
        if (session.settling && event.getReason() == InventoryCloseEvent.Reason.PLAYER) {
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (!open(player, session)) {
                    return;
                }
                var top = player.getOpenInventory().getTopInventory();
                if (top == session.inventory) {
                    return; // 결과가 먼저 나와 이미 다시 열렸다
                }
                if (player.openInventory(session.inventory) == null) {
                    end(player, session);
                }
            });
            return;
        }
        end(player, session);
    }

    // ---------------------------------------------------------------- 누르기

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder(false) instanceof Session session && session.bench == this) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder(false) instanceof Session session) || session.bench != this) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player) || event.getClickedInventory() == null || session.working()
                || event.getClick() == ClickType.DOUBLE_CLICK || !(event.getClick().isLeftClick() || event.getClick().isRightClick())) {
            return;
        }
        boolean own = event.getClickedInventory() != session.inventory;
        int slot = event.getSlot();
        boolean shift = event.isShiftClick();
        // 이벤트 안에서는 인벤토리를 바꾸지 않는다
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (!open(player, session) || session.working()) {
                return;
            }
            if (!own) {
                press(player, session, slot, shift);
                return;
            }
            var item = slot < 36 ? player.getInventory().getItem(slot) : null; // 갑옷 칸은 이 창에 보이지 않는다
            if (item != null && !item.isEmpty()) {
                pick(player, session, slot, item);
            }
        });
    }

    // ---------------------------------------------------------------- 올리기

    /** 가방의 장비 하나를 올린다. 이미 올린 장비는 돌려받는다. */
    protected void placeGear(Player player, int inventorySlot, Gear gear) {
        var piece = equipment.takeOne(player, inventorySlot, gear);
        swap(player, Spot.GEAR, piece);
    }

    /** 가방의 한 칸을 통째로 올린다. */
    protected void place(Player player, Spot spot, int inventorySlot) {
        var item = player.getInventory().getItem(inventorySlot);
        player.getInventory().setItem(inventorySlot, null);
        swap(player, spot, item);
    }

    private void swap(Player player, Spot spot, ItemStack item) {
        var before = tray.get(player, spot);
        tray.set(player, spot, item);
        if (before != null) {
            equipment.give(player, before);
        }
    }

    /** 내구도가 0인 장비를 올릴 수 없다는 안내. 휴대 장비는 수리하면 된다. */
    protected Component brokenNotice(Gear gear) {
        return messages.get(gear.handheld() && gear.state().max() > 0 ? "gear-bench.need-repair" : "gear-bench.broken");
    }

    /** 올려 둔 장비, 없거나 장비 목록에서 빠졌으면 null. */
    protected Gear gear(Player player) {
        return equipment.gear(tray.get(player, Spot.GEAR)).orElse(null);
    }

    // ---------------------------------------------------------------- 진행

    /** 영업 중이 아니면 제목으로 알리고 false. */
    protected boolean accepting(Player player, Session session) {
        if (gate.accepting()) {
            return true;
        }
        show(player, session, messages.get("gear-bench.closed"));
        return false;
    }

    /** {@code seconds}초 동안 시작 단추에 진행 그림을 보이고 {@code done}을 부른다. 그 전에 창이 닫히면 부르지 않는다. */
    protected void work(Player player, Session session, int button, int seconds, Component title, Runnable done) {
        session.timer = plugin.getServer().getScheduler().runTaskTimer(plugin, new Runnable() {
            private int elapsed;

            @Override
            public void run() {
                if (elapsed >= seconds) {
                    session.timer.cancel();
                    session.timer = null;
                    done.run();
                    return;
                }
                int step = Math.min(3, 1 + elapsed * 3 / seconds);
                session.put(button, EquipmentMenu.icon("shktown:progress_" + step, Material.CLOCK, title, List.of()));
                elapsed++;
            }
        }, 1, 20);
        show(player, session, title);
    }

    protected ItemStack button(String icon, Material fallback, Component name, List<Component> lore) {
        return EquipmentMenu.icon(icon, fallback, name, lore);
    }

    /** 설명 끝에 줄을 붙인 사본. */
    protected static ItemStack described(ItemStack item, List<Component> more) {
        var icon = item.clone();
        icon.editMeta(meta -> {
            var lore = meta.lore() == null ? new java.util.ArrayList<Component>() : new java.util.ArrayList<>(meta.lore());
            more.forEach(line -> lore.add(EquipmentMenu.plain(line)));
            meta.lore(lore);
        });
        return icon;
    }
}
