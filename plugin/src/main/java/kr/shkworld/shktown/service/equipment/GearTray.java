package kr.shkworld.shktown.service.equipment;

import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.HashMap;
import java.util.function.BiConsumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * 마법부여, 개조, 수리 창에 올려 둔 물건. 소지품에서 실제로 빼서 플레이어 데이터(PDC)에 둔다. 소지품과 같은 파일에 한 번에 저장되고
 * 둘을 같은 틱에 바꾸므로, 서버가 갑자기 꺼져도 물건이 두 벌이 되거나 사라지지 않는다. 남아 있던 물건은 다음 접속 때 돌려준다.
 *
 * <p>모두 메인 스레드에서 쓴다.
 */
public final class GearTray {
    /** 올려 두는 자리. */
    public enum Spot { GEAR, BOOK, SCROLL, BOOSTER, TICKET, RESULT }

    private static final NamespacedKey TRAY = new NamespacedKey("shktown", "equipment_tray");
    private static final NamespacedKey ITEM = new NamespacedKey("shktown", "item");
    private static final NamespacedKey COUNT = new NamespacedKey("shktown", "count");

    private final Logger logger;
    private final BiConsumer<Player, ItemStack> giver;
    private final Map<UUID, Map<Spot, ItemStack>> trays = new HashMap<>();

    /** @param giver 소지품에 넣고 자리가 없으면 우편으로 보낸다 */
    GearTray(Logger logger, BiConsumer<Player, ItemStack> giver) {
        this.logger = logger;
        this.giver = giver;
    }

    /** 올려 둔 물건의 사본, 없으면 null. */
    public ItemStack get(Player player, Spot spot) {
        var item = trays.getOrDefault(player.getUniqueId(), Map.of()).get(spot);
        return item == null ? null : item.clone();
    }

    public int count(Player player, Spot spot) {
        var item = trays.getOrDefault(player.getUniqueId(), Map.of()).get(spot);
        return item == null ? 0 : item.getAmount();
    }

    /** 이 자리의 물건을 바꾼다. 소지품에서 빼는 일은 부른 쪽이 같은 틱에 한다. {@code item}이 null이거나 비었으면 비운다. */
    public void set(Player player, Spot spot, ItemStack item) {
        var tray = trays.computeIfAbsent(player.getUniqueId(), id -> new EnumMap<>(Spot.class));
        var data = player.getPersistentDataContainer();
        var saved = data.get(TRAY, PersistentDataType.TAG_CONTAINER);
        if (saved == null) {
            saved = data.getAdapterContext().newPersistentDataContainer();
        }
        if (item == null || item.isEmpty()) {
            tray.remove(spot);
            saved.remove(key(spot));
        } else {
            tray.put(spot, item.clone());
            var entry = data.getAdapterContext().newPersistentDataContainer();
            // 촉진제는 최대 스택보다 많이 올릴 수 있어 개수를 따로 적는다
            entry.set(ITEM, PersistentDataType.BYTE_ARRAY, item.asOne().serializeAsBytes());
            entry.set(COUNT, PersistentDataType.INTEGER, item.getAmount());
            saved.set(key(spot), PersistentDataType.TAG_CONTAINER, entry);
        }
        if (saved.isEmpty()) {
            data.remove(TRAY);
        } else {
            data.set(TRAY, PersistentDataType.TAG_CONTAINER, saved);
        }
        if (tray.isEmpty()) {
            trays.remove(player.getUniqueId());
        }
    }

    /** 이 자리의 물건을 소지품으로 돌려준다. */
    public void giveBack(Player player, Spot spot) {
        var item = get(player, spot);
        if (item != null) {
            set(player, spot, null);
            giver.accept(player, item);
        }
    }

    /** 올려 둔 물건을 모두 돌려준다. 저장된 것을 기준으로 하므로 접속할 때도 쓴다. 읽지 못한 물건은 지우지 않고 남겨 둔다. */
    public void giveBack(Player player) {
        trays.remove(player.getUniqueId());
        var data = player.getPersistentDataContainer();
        var saved = data.get(TRAY, PersistentDataType.TAG_CONTAINER);
        if (saved == null) {
            return;
        }
        for (var spot : Spot.values()) {
            var item = read(player, spot, saved.get(key(spot), PersistentDataType.TAG_CONTAINER));
            if (item != null) {
                saved.remove(key(spot));
                if (saved.isEmpty()) {
                    data.remove(TRAY);
                } else {
                    data.set(TRAY, PersistentDataType.TAG_CONTAINER, saved);
                }
                giver.accept(player, item);
            }
        }
    }

    private ItemStack read(Player player, Spot spot, PersistentDataContainer entry) {
        if (entry == null) {
            return null;
        }
        try {
            return ItemStack.deserializeBytes(entry.getOrDefault(ITEM, PersistentDataType.BYTE_ARRAY, new byte[0]))
                    .asQuantity(entry.getOrDefault(COUNT, PersistentDataType.INTEGER, 1));
        } catch (RuntimeException error) {
            logger.log(Level.SEVERE, "창에 올려 둔 물건을 읽지 못했습니다. 원본은 남겨 두었습니다: " + player.getUniqueId() + " " + spot, error);
            return null;
        }
    }

    private static NamespacedKey key(Spot spot) {
        return new NamespacedKey("shktown", spot.name().toLowerCase(Locale.ROOT));
    }
}
