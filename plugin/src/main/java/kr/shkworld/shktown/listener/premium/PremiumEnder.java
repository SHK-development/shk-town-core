package kr.shkworld.shktown.listener.premium;

import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.premium.PremiumStorage;
import kr.shkworld.shktown.service.item.Untradable;
import kr.shkworld.shktown.service.premium.PremiumStatus;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;

/**
 * 프리미엄 전용 엔더창고 27칸 (premium.md PREMIUM-REQ-002~005·007). 상태는 메인 스레드에서만 다룬다.
 *
 * <p>저장 규칙은 개인 창고({@code StorageSessions})와 같다: 열려 있거나 아직 저장되지 않은 창고는 메모리의 인벤토리가
 * 원본이고(다시 열면 DB가 아니라 이것을 연다), 바뀌면 곧 플레이어 데이터와 함께 저장하며, 실패하면 남겨 두고 다시 시도한다.
 *
 * <p>열 때마다 DB에서 만료 시각을 다시 읽고, 1분마다 열린 창고의 주인이 만료됐으면 닫는다. 만료돼도 내용은 지우지 않는다
 * (PREMIUM-OPEN-001 결정 전).
 */
public final class PremiumEnder implements Listener {
    public static final int SIZE = 27;
    private static final long FLUSH_DELAY_TICKS = 10;
    private static final long RETRY_PERIOD_TICKS = 20L * 30;
    private static final long EXPIRY_CHECK_TICKS = 20L * 60;

    private static final class Session implements InventoryHolder {
        private final UUID player;
        private Inventory inventory;
        private long revision;
        private long savedRevision;
        private boolean flushScheduled;

        private Session(UUID player, long revision) {
            this.player = player;
            this.revision = revision;
            this.savedRevision = revision;
        }

        private boolean dirty() {
            return savedRevision < revision;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private record Load(OptionalLong expiresAt, Optional<PremiumStorage.Ender> box) {}

    private final JavaPlugin plugin;
    private final DataSource database;
    private final PremiumStorage storage;
    private final PremiumStatus status;
    private final PlayerTasks tasks;
    private final ServiceGate gate;
    private final Messages messages;
    /** 넣을 수 없는 아이템 ID ([의료] 아이템, PREMIUM-REQ-005). 표식이 정해지기 전 임시 설정 (PREMIUM-OPEN-003). */
    private final Set<String> blocked;
    private final Map<UUID, Session> sessions = new HashMap<>();
    private final Set<UUID> loading = new HashSet<>();
    private boolean closed;

    public PremiumEnder(JavaPlugin plugin, DataSource database, PremiumStorage storage, PremiumStatus status,
                        PlayerTasks tasks, ServiceGate gate, Messages messages, Set<String> blocked) {
        this.plugin = plugin;
        this.database = database;
        this.storage = storage;
        this.status = status;
        this.tasks = tasks;
        this.gate = gate;
        this.messages = messages;
        this.blocked = Set.copyOf(blocked);
    }

    public void enable() {
        // 본인 전용 보관 공간이므로 거래 불가 아이템도 둘 수 있다 (PREMIUM-REQ-007). 스마트폰은 폰 쪽에서 따로 막는다.
        Untradable.registerSafeStorage(inventory -> inventory.getHolder() instanceof Session);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        var scheduler = plugin.getServer().getScheduler();
        scheduler.runTaskTimer(plugin, () -> new ArrayList<>(sessions.values()).stream()
                .filter(session -> session.dirty() && !session.flushScheduled)
                .forEach(this::flush), RETRY_PERIOD_TICKS, RETRY_PERIOD_TICKS);
        scheduler.runTaskTimer(plugin, this::closeExpired, EXPIRY_CHECK_TICKS, EXPIRY_CHECK_TICKS);
    }

    /** 아직 저장되지 않은 창고 수 (안전 종료 대기 조건). */
    public int unsaved() {
        return (int) sessions.values().stream().filter(Session::dirty).count();
    }

    /** {@code /엔더창고}. 만료 시각을 DB에서 다시 읽고, 메모리에 창고가 없을 때만 내용도 읽는다. */
    public void open(Player player) {
        if (closed || !gate.accepting()) {
            player.sendMessage(gate.refusal());
            return;
        }
        var id = player.getUniqueId();
        if (!loading.add(id)) {
            player.sendMessage(messages.get("common.busy"));
            return;
        }
        boolean needBox = !sessions.containsKey(id);
        tasks.run(player, c -> new Load(storage.expiresAt(c, id),
                needBox ? storage.ender(c, id) : Optional.empty()), load -> {
            loading.remove(id);
            if (!player.isOnline()) {
                return;
            }
            long expires = load.expiresAt().orElse(0);
            status.remember(id, expires);
            if (expires <= status.now()) {
                player.sendMessage(messages.get("premium.ender.not-premium"));
                return;
            }
            var session = sessions.get(id);
            if (session == null && !needBox) {
                // 읽는 동안 저장을 마치고 메모리에서 내려갔다. 내용을 새로 읽는다.
                open(player);
                return;
            }
            if (session == null) {
                session = load(player, load.box());
                if (session == null) {
                    return;
                }
                sessions.put(id, session);
            }
            player.openInventory(session.inventory);
        }, () -> {
            loading.remove(id);
            player.sendMessage(messages.get("premium.ender.unavailable"));
        });
    }

    private Session load(Player player, Optional<PremiumStorage.Ender> box) {
        var session = new Session(player.getUniqueId(), box.map(PremiumStorage.Ender::revision).orElse(0L));
        try {
            var contents = box.map(PremiumStorage.Ender::contents).map(ItemStack::deserializeItemsFromBytes)
                    .orElse(new ItemStack[0]);
            if (contents.length > SIZE) {
                throw new IllegalStateException("엔더창고 내용이 " + SIZE + "칸보다 큽니다");
            }
            session.inventory = plugin.getServer().createInventory(session, SIZE, messages.get("premium.ender.title"));
            session.inventory.setContents(contents);
            return session;
        } catch (RuntimeException e) {
            // 읽지 못한 내용은 덮어쓰지 않는다.
            plugin.getLogger().log(Level.SEVERE, "엔더창고 내용을 읽지 못했습니다: " + player.getUniqueId(), e);
            player.sendMessage(messages.get("premium.ender.unavailable"));
            return null;
        }
    }

    private void closeExpired() {
        for (var session : new ArrayList<>(sessions.values())) {
            if (session.inventory.getViewers().isEmpty() || status.isPremium(session.player)) {
                continue;
            }
            for (var viewer : new ArrayList<>(session.inventory.getViewers())) {
                viewer.closeInventory();
                viewer.sendMessage(messages.get("premium.ender.expired"));
            }
        }
    }

    // ---------------------------------------------------------------- [의료] 아이템 막기

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockedClick(InventoryClickEvent event) {
        var top = event.getView().getTopInventory();
        if (blocked.isEmpty() || !(top.getHolder() instanceof Session) || !(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        boolean clickedTop = event.getRawSlot() >= 0 && event.getRawSlot() < top.getSize();
        boolean moves;
        if (clickedTop) {
            moves = blocked(event.getCursor())
                    || event.getClick() == ClickType.NUMBER_KEY && event.getHotbarButton() >= 0
                    && blocked(player.getInventory().getItem(event.getHotbarButton()))
                    || event.getClick() == ClickType.SWAP_OFFHAND && blocked(player.getInventory().getItemInOffHand());
        } else {
            moves = event.isShiftClick() && blocked(event.getCurrentItem());
        }
        if (moves) {
            event.setCancelled(true);
            player.sendActionBar(messages.get("premium.ender.blocked-item"));
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockedDrag(InventoryDragEvent event) {
        var top = event.getView().getTopInventory();
        if (top.getHolder() instanceof Session && blocked(event.getOldCursor())
                && event.getRawSlots().stream().anyMatch(slot -> slot < top.getSize())) {
            event.setCancelled(true);
        }
    }

    private boolean blocked(ItemStack item) {
        return !blocked.isEmpty() && item != null && !item.isEmpty() && blocked.contains(CustomItems.id(item));
    }

    // ---------------------------------------------------------------- 저장

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        changed(event.getView().getTopInventory());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDrag(InventoryDragEvent event) {
        changed(event.getView().getTopInventory());
    }

    private void changed(Inventory top) {
        if (closed || !(top.getHolder() instanceof Session session)) {
            return;
        }
        session.revision++;
        if (!session.flushScheduled) {
            session.flushScheduled = true;
            plugin.getServer().getScheduler().runTaskLater(plugin, () -> flush(session), FLUSH_DELAY_TICKS);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onClose(InventoryCloseEvent event) {
        if (closed || !(event.getInventory().getHolder() instanceof Session session)) {
            return;
        }
        session.revision++;
        session.flushScheduled = true;
        // 커서의 아이템은 닫기 이벤트 뒤에 돌려받으므로 다음 틱에 저장한다.
        plugin.getServer().getScheduler().runTask(plugin, () -> flush(session));
    }

    private void flush(Session session) {
        session.flushScheduled = false;
        if (closed || !session.dirty()) {
            drop(session);
            return;
        }
        long revision = session.revision;
        byte[] contents = ItemStack.serializeItemsAsBytes(session.inventory.getContents());
        var player = plugin.getServer().getPlayer(session.player);
        if (player != null) {
            player.saveData();
        }
        tasks.run(session.player, connection -> storage.saveEnder(connection, session.player, contents, revision),
                saved -> {
                    session.savedRevision = Math.max(session.savedRevision, revision);
                    drop(session);
                },
                () -> plugin.getLogger().severe("엔더창고 저장 실패, 메모리에 남기고 다시 시도합니다: " + session.player));
    }

    private void drop(Session session) {
        if (!session.dirty() && session.inventory.getViewers().isEmpty()) {
            sessions.remove(session.player, session);
        }
    }

    /** [비활성화 중, 메인] 열린 창고를 닫고 저장되지 않은 것을 동기로 저장한다. DB를 닫기 전에 부른다. */
    public void close() {
        closed = true;
        for (var session : sessions.values()) {
            boolean viewed = !session.inventory.getViewers().isEmpty();
            new ArrayList<>(session.inventory.getViewers()).forEach(viewer -> viewer.closeInventory());
            if (!viewed && !session.dirty()) {
                continue;
            }
            // 진행 중인 비동기 저장보다 항상 새것이 되도록 revision을 올린다.
            long revision = ++session.revision;
            byte[] contents = ItemStack.serializeItemsAsBytes(session.inventory.getContents());
            var player = plugin.getServer().getPlayer(session.player);
            if (player != null) {
                player.saveData();
            }
            try (var connection = database.getConnection()) {
                storage.saveEnder(connection, session.player, contents, revision);
            } catch (SQLException | RuntimeException e) {
                plugin.getLogger().log(Level.SEVERE, "종료 중 엔더창고 저장 실패: " + session.player + ", 내용(base64)="
                        + Base64.getEncoder().encodeToString(contents), e);
            }
        }
        sessions.clear();
    }
}
