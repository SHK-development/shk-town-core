package kr.shkworld.shktown.listener.storage;

import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.item.Untradable;
import kr.shkworld.shktown.task.PlayerTasks;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;

/**
 * 본인 전용 보관 공간의 공통 동작 (프리미엄 엔더창고, 추가 인벤토리). 상태는 메인 스레드에서만 다룬다.
 *
 * <p>저장 규칙은 개인 창고({@code StorageSessions})와 같다: 열려 있거나 아직 저장되지 않은 공간은 메모리의 인벤토리가
 * 원본이고(다시 열면 DB가 아니라 이것을 연다), 바뀌면 곧 플레이어 데이터와 함께 저장하며, 실패하면 남겨 두고 다시 시도한다.
 * 저장은 {@code revision}이 더 큰 것만 반영해 늦게 끝난 비동기 저장이 새 내용을 덮지 않는다.
 *
 * <p>여는 자격과 칸 수는 열 때마다 DB에서 다시 읽는다({@link #read}). 칸 수가 늘었으면 메모리의 인벤토리를 큰 것으로 옮긴다
 * (줄어드는 경우는 없다). 넣을 수 없는 아이템([의료]·경찰 장비 등)은 설정 ID 목록으로 막는다.
 */
public abstract class PersonalVault implements Listener {
    private static final long FLUSH_DELAY_TICKS = 10;
    private static final long RETRY_PERIOD_TICKS = 20L * 30;

    /** @param contents 직렬화한 아이템 (저장한 적 없으면 null) */
    public record Box(byte[] contents, long revision) {}

    /**
     * 열 때 읽는 값.
     *
     * @param size 칸 수 (9의 배수, 1~54). 열 수 없으면 0
     * @param box  메모리에 공간이 없을 때만 읽은 내용
     */
    public record Access(boolean allowed, int size, Optional<Box> box) {}

    private final class Session implements VirtualStorage {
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

        /** 엔더창고와 추가 인벤토리가 서로의 화면을 자기 것으로 보지 않게 한다. */
        private PersonalVault owner() {
            return PersonalVault.this;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    protected final JavaPlugin plugin;
    private final DataSource database;
    private final PlayerTasks tasks;
    private final ServiceGate gate;
    protected final Messages messages;
    private Set<String> blocked;
    private final Map<UUID, Session> sessions = new HashMap<>();
    private final Set<UUID> loading = new HashSet<>();
    private boolean closed;

    protected PersonalVault(JavaPlugin plugin, DataSource database, PlayerTasks tasks, ServiceGate gate, Messages messages,
                            Set<String> blocked) {
        this.plugin = plugin;
        this.database = database;
        this.tasks = tasks;
        this.gate = gate;
        this.messages = messages;
        this.blocked = Set.copyOf(blocked);
    }

    // ---------------------------------------------------------------- 하위 클래스

    /** [비동기] 여는 자격·칸 수, 그리고 {@code needBox}면 저장된 내용. */
    protected abstract Access read(Connection c, UUID player, boolean needBox) throws SQLException;

    /** [비동기] 더 새 내용이 이미 저장돼 있으면 false. */
    protected abstract boolean save(Connection c, UUID player, byte[] contents, long revision) throws SQLException;

    protected abstract Component title();

    /** 열 자격이 없을 때 안내. */
    protected abstract void denied(Player player);

    /** DB를 읽지 못했을 때 안내. */
    protected abstract void unavailable(Player player);

    /** 넣을 수 없는 아이템을 넣으려 할 때 안내 (액션바). */
    protected abstract void blockedNotice(Player player);

    /** 넣을 수 없는 아이템을 바꾼다 (설정 다시 읽기). 이미 넣은 물건은 그대로 꺼낼 수 있다. */
    public void blocked(Set<String> items) {
        blocked = Set.copyOf(items);
    }

    /** 로그에 쓰는 이름 (예: "엔더창고"). */
    protected abstract String label();

    // ---------------------------------------------------------------- 공통

    public void enable() {
        // 본인 전용 보관 공간이므로 거래 불가 아이템도 둘 수 있다. 스마트폰은 폰 쪽에서 따로 막는다.
        Untradable.registerSafeStorage(inventory -> inventory.getHolder() instanceof PersonalVault.Session session
                && session.owner() == this);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getScheduler().runTaskTimer(plugin, () -> new ArrayList<>(sessions.values()).stream()
                .filter(session -> session.dirty() && !session.flushScheduled)
                .forEach(this::flush), RETRY_PERIOD_TICKS, RETRY_PERIOD_TICKS);
    }

    /** 아직 저장되지 않은 공간 수 (안전 종료 대기 조건). */
    public int unsaved() {
        return (int) sessions.values().stream().filter(Session::dirty).count();
    }

    /** 자격과 칸 수를 DB에서 다시 읽고, 메모리에 공간이 없을 때만 내용도 읽어 연다. */
    public void open(Player player) {
        if (closed || !gate.accepting()) {
            messages.show(player, gate.refusal());
            return;
        }
        var id = player.getUniqueId();
        if (!loading.add(id)) {
            messages.send(player, "common.busy");
            return;
        }
        boolean needBox = !sessions.containsKey(id);
        tasks.run(player, c -> read(c, id, needBox), access -> {
            loading.remove(id);
            if (!player.isOnline()) {
                return;
            }
            if (!access.allowed() || access.size() <= 0) {
                denied(player);
                return;
            }
            var session = sessions.get(id);
            if (session == null && !needBox) {
                // 읽는 동안 저장을 마치고 메모리에서 내려갔다. 내용을 새로 읽는다.
                open(player);
                return;
            }
            if (session == null) {
                session = load(player, access.size(), access.box());
                if (session == null) {
                    return;
                }
                sessions.put(id, session);
            } else if (session.inventory.getSize() < access.size()) {
                grow(session, access.size());
            }
            player.openInventory(session.inventory);
        }, () -> {
            loading.remove(id);
            unavailable(player);
        });
    }

    /** 칸 수가 늘었다: 보는 사람이 없을 때 내용을 큰 인벤토리로 옮긴다 (본인만 열 수 있으므로 열기 직전에는 비어 있다). */
    private void grow(Session session, int size) {
        new ArrayList<>(session.inventory.getViewers()).forEach(viewer -> viewer.closeInventory());
        var bigger = plugin.getServer().createInventory(session, size, title());
        bigger.setContents(java.util.Arrays.copyOf(session.inventory.getContents(), size));
        session.inventory = bigger;
        session.revision++;
    }

    private Session load(Player player, int size, Optional<Box> box) {
        var session = new Session(player.getUniqueId(), box.map(Box::revision).orElse(0L));
        try {
            var contents = box.map(Box::contents).map(ItemStack::deserializeItemsFromBytes).orElse(new ItemStack[0]);
            int used = 0;
            for (int i = 0; i < contents.length; i++) {
                if (contents[i] != null && !contents[i].isEmpty()) {
                    used = i + 1;
                }
            }
            if (used > size) {
                throw new IllegalStateException(label() + " 내용이 " + size + "칸보다 큽니다");
            }
            session.inventory = plugin.getServer().createInventory(session, size, title());
            session.inventory.setContents(java.util.Arrays.copyOf(contents, size));
            return session;
        } catch (RuntimeException e) {
            // 읽지 못한 내용은 덮어쓰지 않는다.
            plugin.getLogger().log(Level.SEVERE, label() + " 내용을 읽지 못했습니다: " + player.getUniqueId(), e);
            unavailable(player);
            return null;
        }
    }

    /** 자격을 잃은 주인의 열린 공간을 닫는다 (프리미엄 만료 등). 내용은 지우지 않는다. */
    protected void closeIf(java.util.function.Predicate<UUID> lost, java.util.function.Consumer<Player> notice) {
        for (var session : new ArrayList<>(sessions.values())) {
            if (session.inventory.getViewers().isEmpty() || !lost.test(session.player)) {
                continue;
            }
            for (var viewer : new ArrayList<>(session.inventory.getViewers())) {
                viewer.closeInventory();
                if (viewer instanceof Player player) {
                    notice.accept(player);
                }
            }
        }
    }

    // ---------------------------------------------------------------- 넣을 수 없는 아이템

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockedClick(InventoryClickEvent event) {
        var top = event.getView().getTopInventory();
        if (blocked.isEmpty() || !mine(top) || !(event.getWhoClicked() instanceof Player player)) {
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
            blockedNotice(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockedDrag(InventoryDragEvent event) {
        var top = event.getView().getTopInventory();
        if (mine(top) && blocked(event.getOldCursor())
                && event.getRawSlots().stream().anyMatch(slot -> slot < top.getSize())) {
            event.setCancelled(true);
        }
    }

    private boolean blocked(ItemStack item) {
        return !blocked.isEmpty() && item != null && !item.isEmpty() && blocked.contains(CustomItems.id(item));
    }

    private boolean mine(Inventory inventory) {
        return inventory.getHolder() instanceof PersonalVault.Session session && session.owner() == this;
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
        if (closed || !mine(top)) {
            return;
        }
        var session = (Session) top.getHolder();
        session.revision++;
        if (!session.flushScheduled) {
            session.flushScheduled = true;
            plugin.getServer().getScheduler().runTaskLater(plugin, () -> flush(session), FLUSH_DELAY_TICKS);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onClose(InventoryCloseEvent event) {
        if (closed || !mine(event.getInventory())) {
            return;
        }
        var session = (Session) event.getInventory().getHolder();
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
        tasks.run(session.player, connection -> save(connection, session.player, contents, revision),
                saved -> {
                    session.savedRevision = Math.max(session.savedRevision, revision);
                    drop(session);
                },
                () -> plugin.getLogger().severe(label() + " 저장 실패, 메모리에 남기고 다시 시도합니다: " + session.player));
    }

    private void drop(Session session) {
        if (!session.dirty() && session.inventory.getViewers().isEmpty()) {
            sessions.remove(session.player, session);
        }
    }

    /** [비활성화 중, 메인] 열린 공간을 닫고 저장되지 않은 것을 동기로 저장한다. DB를 닫기 전에 부른다. */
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
                save(connection, session.player, contents, revision);
            } catch (SQLException | RuntimeException e) {
                plugin.getLogger().log(Level.SEVERE, "종료 중 " + label() + " 저장 실패: " + session.player + ", 내용(base64)="
                        + Base64.getEncoder().encodeToString(contents), e);
            }
        }
        sessions.clear();
    }
}
