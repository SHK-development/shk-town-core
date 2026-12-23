package kr.shkworld.shktown.service.equipment;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.CustomModelData;
import io.papermc.paper.datacomponent.item.Equippable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import kr.shkworld.shktown.core.equipment.AppearanceRules;
import kr.shkworld.shktown.core.equipment.AppearanceRules.Piece;
import kr.shkworld.shktown.core.equipment.EquipSlot;
import kr.shkworld.shktown.core.equipment.LookDrawing;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.service.equipment.EquipmentService.Outcome;
import kr.shkworld.shktown.service.equipment.EquipmentService.Result;
import kr.shkworld.shktown.service.equipment.EquipmentService.Worn;
import kr.shkworld.shktown.message.Messages;
import net.kyori.adventure.key.Key;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 외형 칸, 부위별 숨기기, 그리고 다른 플레이어와 본인에게 보이는 모습 (EQUIP-REQ-010~015).
 *
 * <p>실제 갑옷 칸은 건드리지 않고, 서버가 보낸 장비 표시 뒤에 보일 모습을 한 번 더 보낸다. 외형과 숨기기는 플레이어 데이터에 그대로 있고
 * 출근 중에만 무시하므로, 퇴근·재접속·재시작 뒤에 따로 되돌릴 것이 없다.
 */
public final class LookService {
    /** 얼굴 부위를 합친 모델. 서버 tools/ui/gen_equip_looks.py가 만든다. */
    private static final Key FACE_MODEL = Key.key("shktown", "equip_look_face");
    private static final Map<EquipSlot, EquipmentSlot> ARMOR = Map.of(EquipSlot.HEAD, EquipmentSlot.HEAD,
            EquipSlot.OUTER, EquipmentSlot.CHEST, EquipSlot.LEGS, EquipmentSlot.LEGS, EquipSlot.FEET, EquipmentSlot.FEET);

    private static final class Closet {
        private final Map<EquipSlot, ItemStack> looks;
        private final Set<EquipSlot> unreadable;
        private final Set<EquipSlot> hidden;
        private boolean unlocked;
        /** 지금 실제와 다르게 보이게 한 갑옷 칸 */
        private Map<EquipmentSlot, ItemStack> shown = Map.of();

        private Closet(EquipmentStore.Worn looks, Set<EquipSlot> hidden) {
            this.looks = new EnumMap<>(EquipSlot.class);
            this.looks.putAll(looks.items());
            this.unreadable = looks.unreadable();
            this.hidden = hidden;
        }
    }

    private final JavaPlugin plugin;
    private final Messages messages;
    private final EquipmentService equipment;
    private final EquipmentStore store;
    private final Map<UUID, Closet> closets = new HashMap<>();
    private final Set<UUID> waiting = new HashSet<>();
    private Predicate<UUID> onDuty = id -> false;

    public LookService(JavaPlugin plugin, Messages messages, EquipmentService equipment) {
        this.plugin = plugin;
        this.messages = messages;
        this.equipment = equipment;
        this.store = equipment.store();
        equipment.onChange(this::update);
    }

    /** 공무직 출근 여부. 공무직 기능이 켜진 뒤에 연결한다. */
    public void onDuty(Predicate<UUID> onDuty) {
        this.onDuty = onDuty;
    }

    public boolean onDuty(Player player) {
        return onDuty.test(player.getUniqueId());
    }

    private Closet closet(Player player) {
        return closets.computeIfAbsent(player.getUniqueId(), id -> new Closet(store.loadLooks(player), store.loadHidden(player)));
    }

    public void quit(Player player) {
        closets.remove(player.getUniqueId());
        waiting.remove(player.getUniqueId());
    }

    // ---------------------------------------------------------------- 외형 칸

    public boolean unlocked(Player player) {
        return closet(player).unlocked;
    }

    public void unlock(Player player) {
        closet(player).unlocked = true;
    }

    /** 외형 칸에 넣은 것 전부. */
    public List<Worn> looks(Player player) {
        var looks = new ArrayList<Worn>();
        closet(player).looks.forEach((slot, item) -> looks.add(new Worn(slot, item, equipment.read(item).orElse(null))));
        return looks;
    }

    public Set<EquipSlot> unreadable(Player player) {
        return Set.copyOf(closet(player).unreadable);
    }

    /** 소지품 칸의 장비 하나를 외형 칸에 넣는다. 효과와 내구도에는 영향이 없다 (EQUIP-REQ-012). */
    public Outcome put(Player player, int inventorySlot) {
        var closet = closet(player);
        var item = player.getInventory().getItem(inventorySlot);
        var gear = equipment.read(item).orElse(null);
        if (!closet.unlocked) {
            return Outcome.of(Result.LOCKED);
        }
        if (gear == null) {
            return Outcome.of(Result.NOT_EQUIPMENT);
        }
        if (gear.type().slots().stream().noneMatch(EquipSlot::appearance)) {
            return Outcome.of(Result.NOT_LOOK);
        }
        if (gear.broken()) {
            return Outcome.of(Result.BROKEN);
        }
        var blocking = EnumSet.copyOf(gear.type().slots());
        var occupied = EnumSet.noneOf(EquipSlot.class);
        looks(player).forEach(look -> occupied.addAll(look.slots()));
        occupied.addAll(closet.unreadable);
        blocking.retainAll(occupied);
        if (!blocking.isEmpty()) {
            return new Outcome(Result.BLOCKED, blocking);
        }
        var piece = equipment.takeOne(player, inventorySlot, gear);
        closet.looks.put(gear.type().home(), piece);
        store.saveLook(player, gear.type().home(), piece);
        update(player);
        return Outcome.of(Result.DONE);
    }

    /** 이 부위를 차지한 외형 장비를 소지품으로 돌려준다. 자리가 없으면 그대로 둔다. */
    public Outcome take(Player player, EquipSlot slot) {
        var closet = closet(player);
        var look = looks(player).stream().filter(other -> other.slots().contains(slot)).findFirst().orElse(null);
        if (look == null) {
            return Outcome.of(closet.unreadable.contains(slot) ? Result.UNREADABLE : Result.EMPTY);
        }
        if (!CustomItems.canReceive(player, look.item())) {
            return Outcome.of(Result.NO_SPACE);
        }
        closet.looks.remove(look.home());
        store.saveLook(player, look.home(), null);
        CustomItems.give(player, look.item());
        update(player);
        return Outcome.of(Result.DONE);
    }

    /** 외형 칸에 있는 이 아이템들을 없앤다 (공무직 퇴근). @return 없앤 개수 */
    public int remove(Player player, Collection<String> itemIds) {
        int removed = 0;
        for (var look : looks(player)) {
            if (itemIds.contains(CustomItems.id(look.item()))) {
                closet(player).looks.remove(look.home());
                store.saveLook(player, look.home(), null);
                removed += look.item().getAmount();
            }
        }
        if (removed > 0) {
            update(player);
        }
        return removed;
    }

    // ---------------------------------------------------------------- 숨기기

    public boolean hidden(Player player, EquipSlot slot) {
        return closet(player).hidden.contains(slot);
    }

    /** 숨기기를 켜거나 끈다. 해금하지 않아도 쓴다 (EQUIP-REQ-013). */
    public void toggleHidden(Player player, EquipSlot slot) {
        if (!slot.appearance()) {
            throw new IllegalArgumentException("숨길 수 없는 부위입니다: " + slot);
        }
        var hidden = closet(player).hidden;
        if (!hidden.remove(slot)) {
            hidden.add(slot);
        }
        store.saveHidden(player, hidden);
        update(player);
    }

    // ---------------------------------------------------------------- 보이는 모습

    /** 보이는 모습을 다시 계산해 보낸다. 서버가 실제 장비를 알린 다음에 가도록 다음 틱에 한다. */
    public void update(Player player) {
        if (!waiting.add(player.getUniqueId())) {
            return;
        }
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            waiting.remove(player.getUniqueId());
            if (player.isOnline()) {
                send(player);
            }
        });
    }

    private void send(Player player) {
        var closet = closet(player);
        var shown = shown(player);
        var changes = new EnumMap<EquipmentSlot, ItemStack>(EquipmentSlot.class);
        // 이제 덮어쓰지 않는 칸은 실제 장비로 돌려놓는다
        closet.shown.keySet().forEach(slot -> changes.put(slot, player.getInventory().getItem(slot)));
        changes.putAll(shown);
        closet.shown = shown;
        if (changes.isEmpty()) {
            return;
        }
        player.getTrackedBy().forEach(viewer -> viewer.sendEquipmentChange(player, changes));
        sendSelf(player, changes);
    }

    /** 다른 플레이어가 이 플레이어를 보기 시작했다. */
    public void seen(Player player, Player viewer) {
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (player.isOnline() && viewer.isOnline() && !shownNow(player).isEmpty()) {
                viewer.sendEquipmentChange(player, shownNow(player));
            }
        });
    }

    /** 서버가 본인에게 인벤토리를 다시 보내면 실제 장비로 돌아가므로 보이는 모습을 다시 보낸다. */
    public void resendSelf(Player player) {
        sendSelf(player, shownNow(player));
    }

    /** 크리에이티브에서는 화면의 갑옷 칸을 그대로 서버에 되돌려 보내 아이템이 생기므로 본인에게는 보내지 않는다. */
    private static void sendSelf(Player player, Map<EquipmentSlot, ItemStack> changes) {
        if (!changes.isEmpty() && player.getGameMode() != GameMode.CREATIVE) {
            player.sendEquipmentChange(player, changes);
        }
    }

    /** 지금 실제와 다르게 보이는 갑옷 칸. */
    public Map<EquipmentSlot, ItemStack> shownNow(Player player) {
        var closet = closets.get(player.getUniqueId());
        return closet == null ? Map.of() : closet.shown;
    }

    /** 실제와 다르게 보이는 갑옷 칸의 설명 (운영진 확인용). */
    public List<String> describe(Player player) {
        var lines = new ArrayList<String>();
        shownNow(player).forEach((slot, item) -> {
            var part = ARMOR.entrySet().stream().filter(entry -> entry.getValue() == slot).findFirst().orElseThrow().getKey();
            var drawn = item.getData(DataComponentTypes.CUSTOM_MODEL_DATA) != null
                    ? String.join(" ", item.getData(DataComponentTypes.CUSTOM_MODEL_DATA).strings())
                    : item.getData(DataComponentTypes.EQUIPPABLE) != null && item.getData(DataComponentTypes.EQUIPPABLE).assetId() != null
                    ? item.getData(DataComponentTypes.EQUIPPABLE).assetId().asString() : CustomItems.id(item);
            lines.add(part.label() + ": " + (item.isEmpty() ? "보이지 않음" : drawn));
        });
        return lines;
    }

    private Map<EquipmentSlot, ItemStack> shown(Player player) {
        var pieces = AppearanceRules.visible(pieces(equipment.worn(player)), pieces(looks(player)), closet(player).hidden,
                onDuty(player));
        var byHome = new EnumMap<EquipSlot, Worn>(EquipSlot.class);
        pieces.forEach(piece -> byHome.put(piece.item().home(), piece.item()));
        var shown = new EnumMap<EquipmentSlot, ItemStack>(EquipmentSlot.class);
        ARMOR.forEach((slot, armor) -> {
            var item = item(slot, byHome);
            var real = player.getInventory().getItem(armor);
            if (!same(item, real)) {
                shown.put(armor, item);
            }
        });
        return shown;
    }

    private static boolean same(ItemStack shown, ItemStack real) {
        return shown.isEmpty() ? real == null || real.isEmpty() : shown.equals(real);
    }

    private List<Piece<Worn>> pieces(Collection<Worn> worn) {
        return worn.stream().map(piece -> new Piece<>(piece, piece.slots(),
                equipment.config().look(CustomItems.id(piece.item())).coversTop())).toList();
    }

    /** 갑옷 칸 하나에 보일 아이템. */
    private ItemStack item(EquipSlot armor, Map<EquipSlot, Worn> pieces) {
        var own = pieces.get(armor);
        var drawing = drawing(armor);
        if (drawing.isEmpty() || (own != null && lookId(own).isEmpty())) {
            return own == null ? ItemStack.empty() : own.item().clone(); // 겹쳐 그릴 수 없는 아이템은 그대로 보인다
        }
        var looks = new EnumMap<EquipSlot, String>(EquipSlot.class);
        pieces.forEach((home, piece) -> {
            if (drawing.get().includes(home)) {
                looks.put(home, lookId(piece));
            }
        });
        return drawing.get().layers(looks).map(layers -> draw(drawing.get(), layers)).orElse(ItemStack.empty());
    }

    private static Optional<LookDrawing> drawing(EquipSlot armor) {
        for (var drawing : LookDrawing.values()) {
            if (drawing.armor() == armor) {
                return Optional.of(drawing);
            }
        }
        return Optional.empty();
    }

    private String lookId(Worn piece) {
        return equipment.config().look(CustomItems.id(piece.item())).id();
    }

    /** 본인 인벤토리의 갑옷 칸에도 보이므로 이름을 붙인다. */
    private ItemStack draw(LookDrawing drawing, List<String> layers) {
        var item = ItemStack.of(Material.PAPER);
        item.setData(DataComponentTypes.ITEM_NAME, messages.get("equipment.shown-look"));
        switch (drawing) {
            case FACE -> {
                item.setData(DataComponentTypes.ITEM_MODEL, FACE_MODEL);
                item.setData(DataComponentTypes.CUSTOM_MODEL_DATA, CustomModelData.customModelData().addStrings(layers).build());
            }
            case BODY -> {
                item.setData(DataComponentTypes.ITEM_MODEL, Material.LEATHER_CHESTPLATE.getKey());
                item.setData(DataComponentTypes.EQUIPPABLE, Equippable.equippable(EquipmentSlot.CHEST)
                        .assetId(Key.key("shktown", "look/" + LookDrawing.fileName(layers))).build());
            }
        }
        return item;
    }
}
