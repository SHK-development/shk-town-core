package kr.shkworld.shktown.listener.gm;

import kr.shkworld.shktown.core.storage.StorageSite;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.premium.PremiumStorage;
import kr.shkworld.shktown.persistence.storage.ExtraInventoryStorage;
import kr.shkworld.shktown.persistence.storage.StorageBoxStorage;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;

/**
 * GM이 대상의 추가 인벤토리·개인 보관함·프리미엄 엔더창고를 읽기 전용으로 본다 (T-CORE-037).
 * DB의 저장본을 복사해 새 상자 화면으로 열고, 그 화면의 모든 클릭·드래그를 취소한다. 아무것도 되쓰지 않으므로
 * 아이템은 꺼낼 수도 넣을 수도 없다. 접속 중인 대상의 저장 전 변경은 보이지 않을 수 있다.
 */
public final class GmReadOnlyView implements Listener {
    public enum Kind { BAG, STORAGE, ENDER }

    /** 창고 화면의 표식. 이 홀더의 화면은 읽기 전용이다. */
    public static final class Holder implements InventoryHolder {
        private Inventory inventory;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    /** 읽은 보관 공간: 칸 수와 직렬화된 내용 (내용이 없으면 빈 칸). */
    private record Stored(int size, byte[] contents) {}

    static final int ENDER_SIZE = 27;
    static final int MAX_SIZE = 54;

    private final JavaPlugin plugin;
    private final DataSource database;
    private final ExtraInventoryStorage bags;
    private final StorageBoxStorage boxes;
    private final PremiumStorage premium;
    private final Messages messages;

    public GmReadOnlyView(JavaPlugin plugin, DataSource database, ExtraInventoryStorage bags, StorageBoxStorage boxes,
                          PremiumStorage premium, Messages messages) {
        this.plugin = plugin;
        this.database = database;
        this.bags = bags;
        this.boxes = boxes;
        this.premium = premium;
        this.messages = messages;
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    /** 이 화면이 읽기 전용 GM 화면인가. */
    static boolean readOnly(Inventory top) {
        return top != null && top.getHolder() instanceof Holder;
    }

    /** 화면의 칸 수: 저장된 칸 수 이상, 내용이 있는 마지막 칸을 담을 만큼의 9의 배수 (최대 54). */
    static int sizeFor(int declared, ItemStack[] contents) {
        int used = 0;
        for (int i = 0; i < contents.length; i++) {
            if (contents[i] != null && !contents[i].isEmpty()) {
                used = i + 1;
            }
        }
        int needed = (used + 8) / 9 * 9;
        return Math.min(MAX_SIZE, Math.max(Math.max(9, declared), needed));
    }

    /**
     * 대상의 보관 공간을 읽어 GM에게 연다. DB는 비동기로, 화면 생성과 열기는 메인 스레드에서 한다.
     *
     * @param site {@link Kind#STORAGE}일 때만 쓴다
     */
    public void open(Player gm, UUID target, String targetName, Kind kind, StorageSite site) {
        var gmId = gm.getUniqueId();
        var scheduler = plugin.getServer().getScheduler();
        PlayerTasks.background(plugin, () -> {
            Optional<Stored> stored = Optional.empty();
            boolean failed = false;
            try (var connection = database.getConnection()) {
                stored = switch (kind) {
                    case BAG -> bag(connection, target);
                    case STORAGE -> boxes.find(connection, target, site)
                            .map(box -> new Stored(box.rows() * 9, box.contents()));
                    case ENDER -> premium.ender(connection, target).map(ender -> new Stored(ENDER_SIZE, ender.contents()));
                };
            } catch (SQLException | RuntimeException error) {
                plugin.getLogger().log(Level.WARNING, "GM 보관함 조회 실패: " + target + " " + kind, error);
                failed = true;
            }
            var result = stored;
            boolean unavailable = failed;
            scheduler.runTask(plugin, () -> {
                var viewer = plugin.getServer().getPlayer(gmId);
                if (viewer != null) {
                    show(viewer, targetName, kind, site, unavailable, result);
                }
            });
        });
    }

    private Optional<Stored> bag(java.sql.Connection connection, UUID target) throws SQLException {
        int rows = bags.rows(connection, target);
        if (rows <= 0) {
            return Optional.empty();
        }
        var contents = bags.contents(connection, target).map(ExtraInventoryStorage.Saved::contents).orElse(null);
        return Optional.of(new Stored(rows * 9, contents));
    }

    private void show(Player gm, String targetName, Kind kind, StorageSite site, boolean failed,
                      Optional<Stored> stored) {
        var label = switch (kind) {
            case BAG -> messages.get("gm.view.kind-bag");
            case STORAGE -> messages.get("gm.view.kind-storage", "site", site.displayName());
            case ENDER -> messages.get("gm.view.kind-ender");
        };
        if (failed) {
            gm.sendMessage(messages.get("gm.view.unavailable"));
            return;
        }
        if (stored.isEmpty()) {
            gm.sendMessage(messages.get("gm.view.none", "target", targetName, "kind", label));
            return;
        }
        ItemStack[] contents;
        try {
            var bytes = stored.get().contents();
            contents = bytes == null || bytes.length == 0 ? new ItemStack[0] : ItemStack.deserializeItemsFromBytes(bytes);
        } catch (RuntimeException error) {
            plugin.getLogger().log(Level.WARNING, "GM 보관함 내용을 읽지 못했습니다: " + targetName + " " + kind, error);
            gm.sendMessage(messages.get("gm.view.unavailable"));
            return;
        }
        int size = sizeFor(stored.get().size(), contents);
        var holder = new Holder();
        holder.inventory = plugin.getServer().createInventory(holder, size,
                messages.get("gm.view.title", "target", targetName, "kind", label));
        holder.inventory.setContents(Arrays.copyOf(contents, size));
        gm.openInventory(holder.inventory);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onClick(InventoryClickEvent event) {
        // 아래쪽(GM 자신의 인벤토리) 클릭도 막는다: Shift 클릭으로 위 화면에 넣거나 커서로 옮기는 경로를 모두 닫는다.
        if (readOnly(event.getView().getTopInventory())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDrag(InventoryDragEvent event) {
        if (readOnly(event.getView().getTopInventory())) {
            event.setCancelled(true);
        }
    }
}
