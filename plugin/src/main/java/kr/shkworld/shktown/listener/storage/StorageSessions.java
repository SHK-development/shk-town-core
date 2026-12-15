package kr.shkworld.shktown.listener.storage;

import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.storage.StorageSite;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.storage.StorageBoxStorage;
import kr.shkworld.shktown.service.item.Untradable;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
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
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.logging.Level;

/**
 * 개인 창고 화면과 저장. 상태는 메인 스레드에서만 다룬다.
 *
 * <p>복제·유실 방지: 열려 있거나 아직 저장되지 않은 창고는 메모리의 인벤토리가 원본이다 (다시 열면 DB가 아니라 이것을
 * 연다). 내용이 바뀌면 곧 플레이어 데이터와 창고를 함께 저장하고, 저장에 실패하면 남겨 두고 다시 시도한다. 서버가
 * 비정상 종료되면 마지막 저장 이후(약 0.5초)의 이동은 플레이어 데이터와 어긋날 수 있다. 어긋남은 유실뿐 아니라
 * 복제일 수도 있다: 옮긴 뒤 창고 저장(10틱) 전에 Paper 플레이어 자동 저장이 끼고 바로 크래시가 나면 가방과 DB 창고에
 * 같은 물건이 함께 남는다 (QA 검토 2026-12-16, 크래시가 필요하고 창이 매우 좁아 결함으로 다루지 않음).
 */
public final class StorageSessions implements Listener {
    private static final long FLUSH_DELAY_TICKS = 10;
    private static final long RETRY_PERIOD_TICKS = 20L * 30;

    private record Key(UUID player, StorageSite site) {}

    private static final class Session implements InventoryHolder {
        private final Key key;
        private Inventory inventory;
        private long revision;
        private long savedRevision;
        private boolean flushScheduled;

        private Session(Key key, long revision) {
            this.key = key;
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

    private final JavaPlugin plugin;
    private final DataSource database;
    private final StorageBoxStorage boxes;
    private final PlayerTasks tasks;
    private final ServiceGate gate;
    private final Messages messages;
    private final Map<Key, Session> sessions = new HashMap<>();
    private final Set<Key> loading = new HashSet<>();
    private boolean closed;

    public StorageSessions(JavaPlugin plugin, DataSource database, StorageBoxStorage boxes, PlayerTasks tasks,
                           ServiceGate gate, Messages messages) {
        this.plugin = plugin;
        this.database = database;
        this.boxes = boxes;
        this.tasks = tasks;
        this.gate = gate;
        this.messages = messages;
    }

    public void enable() {
        // 본인 전용 보관 공간이므로 거래 불가 아이템도 둘 수 있다.
        Untradable.registerSafeStorage(inventory -> inventory.getHolder() instanceof Session);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getScheduler().runTaskTimer(plugin, () -> new ArrayList<>(sessions.values()).stream()
                .filter(session -> session.dirty() && !session.flushScheduled)
                .forEach(this::flush), RETRY_PERIOD_TICKS, RETRY_PERIOD_TICKS);
    }

    /** 아직 저장되지 않은 창고 수 (안전 종료 대기 조건). */
    public int unsaved() {
        return (int) sessions.values().stream().filter(Session::dirty).count();
    }

    /** @param locked 해금 전이면 창고 대신 불린다. */
    public void open(Player player, StorageSite site, BiConsumer<Player, StorageSite> locked) {
        if (closed || !gate.accepting()) {
            player.sendMessage(ServiceGate.REFUSAL);
            return;
        }
        var key = new Key(player.getUniqueId(), site);
        var existing = sessions.get(key);
        if (existing != null) {
            player.openInventory(existing.inventory);
            return;
        }
        if (!loading.add(key)) {
            player.sendMessage(messages.get("common.busy"));
            return;
        }
        tasks.run(player, connection -> boxes.find(connection, key.player(), site), box -> {
            loading.remove(key);
            if (!player.isOnline()) {
                return;
            }
            if (box.isEmpty()) {
                locked.accept(player, site);
                return;
            }
            var found = box.get();
            var session = new Session(key, found.revision());
            try {
                var contents = found.contents() == null ? new ItemStack[0]
                        : ItemStack.deserializeItemsFromBytes(found.contents());
                session.inventory = inventory(session, found.rows(), contents);
            } catch (RuntimeException e) {
                // 읽지 못한 내용은 덮어쓰지 않는다.
                plugin.getLogger().log(Level.SEVERE, "창고 내용을 읽지 못했습니다: " + key, e);
                player.sendMessage(messages.get("storage.unavailable"));
                return;
            }
            sessions.put(key, session);
            player.openInventory(session.inventory);
        }, () -> {
            loading.remove(key);
            player.sendMessage(messages.get("storage.unavailable"));
        });
    }

    /** 열 수가 늘었다: 메모리에 남은 창고가 있으면 화면을 닫고 새 크기로 바꾼다. */
    public void resize(UUID player, StorageSite site, int rows) {
        var session = sessions.get(new Key(player, site));
        if (session == null || session.inventory.getSize() >= rows * 9) {
            return;
        }
        new ArrayList<>(session.inventory.getViewers()).forEach(viewer -> viewer.closeInventory());
        session.inventory = inventory(session, rows, session.inventory.getContents());
    }

    private Inventory inventory(Session session, int rows, ItemStack[] contents) {
        var inventory = plugin.getServer().createInventory(session, rows * 9,
                messages.get("storage.title", "site", session.key.site().displayName()));
        if (contents.length > inventory.getSize()) {
            // 열 수는 줄지 않으므로 정상 흐름에서는 없다. 잘라내면 유실이므로 열지 않는다.
            throw new IllegalStateException("창고 내용이 열 수보다 큽니다: " + session.key);
        }
        inventory.setContents(contents);
        return inventory;
    }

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
        var player = plugin.getServer().getPlayer(session.key.player());
        if (player != null) {
            player.saveData();
        }
        tasks.run(session.key.player(),
                connection -> boxes.save(connection, session.key.player(), session.key.site(), contents, revision),
                saved -> {
                    session.savedRevision = Math.max(session.savedRevision, revision);
                    drop(session);
                },
                () -> plugin.getLogger().severe("창고 저장 실패, 메모리에 남기고 다시 시도합니다: " + session.key));
    }

    private void drop(Session session) {
        if (!session.dirty() && session.inventory.getViewers().isEmpty()) {
            sessions.remove(session.key, session);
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
            var player = plugin.getServer().getPlayer(session.key.player());
            if (player != null) {
                player.saveData();
            }
            try (var connection = database.getConnection()) {
                boxes.save(connection, session.key.player(), session.key.site(), contents, revision);
            } catch (SQLException | RuntimeException e) {
                plugin.getLogger().log(Level.SEVERE, "종료 중 창고 저장 실패: " + session.key + ", 내용(base64)="
                        + Base64.getEncoder().encodeToString(contents), e);
            }
        }
        sessions.clear();
    }
}
