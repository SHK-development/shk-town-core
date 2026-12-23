package kr.shkworld.shktown.service.equipment;

import kr.shkworld.shktown.config.equipment.EnchantModConfig;
import kr.shkworld.shktown.config.equipment.EquipmentConfig;
import kr.shkworld.shktown.core.equipment.EquipSlot;
import kr.shkworld.shktown.core.equipment.EquipmentRules;
import kr.shkworld.shktown.core.equipment.EquipmentState;
import kr.shkworld.shktown.core.living.fishing.Stacks;
import kr.shkworld.shktown.core.vitals.BuffEffect;
import kr.shkworld.shktown.core.vitals.BuffLookup;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.equipment.EquipmentItems.Gear;
import kr.shkworld.shktown.service.equipment.EquipmentStore.Mail;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * 착용한 장비와 그 효과 (equipment.md 1.1·1.3·1.4). 화면·명령은 이 클래스만 부른다. 모두 메인 스레드에서 쓴다.
 *
 * <p>아이템 원본은 한 곳에만 있다: 머리·겉옷·하의·신발은 바닐라 갑옷 칸, 나머지는 {@link EquipmentStore}. 장비창은 이 둘을 읽어
 * 보여 줄 뿐 따로 들고 있지 않다. 갑옷 칸은 우클릭·숫자키·발사기처럼 우리를 거치지 않고도 바뀌므로, 바뀐 뒤 {@link #check}가
 * 규칙에 맞지 않는 장비를 돌려보낸다.
 */
public final class EquipmentService implements BuffLookup {
    private static final int STORAGE = 36;
    private static final int OFF_HAND = 40;

    /** 착용·해제 결과. */
    public enum Result { DONE, NOT_EQUIPMENT, BROKEN, BLOCKED, DUPLICATE, EMPTY, UNREADABLE, NO_SPACE,
        /** 외형 칸이 없는 장비 (목걸이, 반지 등) */
        NOT_LOOK,
        /** 외형 장비창이나 프리셋 번호를 해금하지 않았다 */
        LOCKED,
        /** 잠긴 프리셋에 남아 있던 장비를 소지품으로 꺼냈다 */
        TAKEN_OUT }


    /** @param slots 먼저 비워야 하는 부위 (BLOCKED일 때만) */
    public record Outcome(Result result, Set<EquipSlot> slots) {
        static Outcome of(Result result) {
            return new Outcome(result, Set.of());
        }

        public boolean done() {
            return result == Result.DONE;
        }
    }

    /**
     * 착용 중인 아이템 하나.
     *
     * @param home 아이템을 둔 부위
     * @param item 원본. 바꾸려면 {@link #replace}로 다시 넣어야 한다
     * @param gear 장비 목록에 없는 아이템(일반 갑옷, 근무복)이면 null
     */
    public record Worn(EquipSlot home, ItemStack item, Gear gear) {
        /** 차지한 부위. 목록에 없는 아이템은 놓인 칸 하나다. */
        public Set<EquipSlot> slots() {
            return gear == null ? EnumSet.of(home) : withHome(gear.type().slots());
        }

        /** 품목의 부위 설정을 바꾸기 전에 착용한 장비는 놓인 칸도 차지한다. */
        private Set<EquipSlot> withHome(Set<EquipSlot> slots) {
            var all = EnumSet.copyOf(slots);
            all.add(home);
            return all;
        }
    }

    /**
     * 플레이어가 가진 장비 하나.
     *
     * @param slot 소지품 칸. 착용 중이면 -1
     * @param worn 착용 중이 아니면 null
     */
    public record Held(int slot, Worn worn, ItemStack item, Gear gear) {}

    /** 갑옷 칸이 아닌 부위의 장비와, 계산해 둔 효과 합계. */
    private static final class Wardrobe {
        private final Map<EquipSlot, ItemStack> stored;
        private final Set<EquipSlot> unreadable;
        private Map<BuffEffect, Double> buffs = Map.of();
        /** 주손에 든 휴대 장비의 효과와 그것을 읽은 틱 */
        private Map<BuffEffect, Double> hand = Map.of();
        private int handTick = -1;

        private Wardrobe(EquipmentStore.Worn worn) {
            stored = new EnumMap<>(worn.items().isEmpty() ? new EnumMap<>(EquipSlot.class) : worn.items());
            unreadable = worn.unreadable();
        }
    }

    private final JavaPlugin plugin;
    private final Messages messages;
    private final EquipmentStore store;
    private final EquipmentTooltip tooltip;
    private final Map<UUID, Wardrobe> wardrobes = new HashMap<>();
    private Consumer<Player> onChange = player -> {};
    private EquipmentConfig config;
    private EnchantModConfig options;
    private final GearTray tray;
    /** 공무직 전용 장비인가. 인첸트와 개조를 할 수 없다 (ENCH-REQ-002). */
    private Predicate<String> issued = item -> false;

    public EquipmentService(JavaPlugin plugin, Messages messages, EquipmentConfig config, EnchantModConfig options) {
        this.plugin = plugin;
        this.messages = messages;
        this.config = config;
        this.store = new EquipmentStore(plugin.getLogger());
        this.options = options;
        this.tooltip = new EquipmentTooltip(messages, () -> this.options);
        this.tray = new GearTray(plugin.getLogger(), this::give);
    }

    /** 착용한 것이 바뀔 때마다 부를 것 (보이는 모습 갱신). */
    void onChange(Consumer<Player> listener) {
        onChange = listener;
    }

    EquipmentStore store() {
        return store;
    }

    public EquipmentConfig config() {
        return config;
    }

    /** 인첸트와 개조의 목록과 규칙. 설정을 읽지 못했으면 {@link EnchantModConfig#NONE}. */
    public EnchantModConfig options() {
        return options;
    }

    public void reload(EnchantModConfig next) {
        options = next;
    }

    /** 창에 올려 둔 물건. */
    public GearTray tray() {
        return tray;
    }

    public void issued(Predicate<String> issued) {
        this.issued = issued;
    }

    /** 인첸트나 개조를 할 수 있는 장비인가: 결혼반지와 공무직 전용 장비는 안 된다 (ENCH-REQ-002). */
    public boolean customizable(Gear gear) {
        return gear.type().durable() && !issued.test(gear.type().itemId());
    }

    /** 효과와 분류의 표시 이름. */
    public EquipmentTooltip tooltip() {
        return tooltip;
    }

    /** 품목·효과 설정을 바꾸고 접속 중인 플레이어의 착용 상태와 효과를 다시 맞춘다. */
    public void reload(EquipmentConfig next) {
        config = next;
        plugin.getServer().getOnlinePlayers().forEach(player -> check(player, Set.of()));
    }

    // ---------------------------------------------------------------- 접속

    public void join(Player player) {
        wardrobes.put(player.getUniqueId(), new Wardrobe(store.load(player)));
        tray.giveBack(player); // 창에 올려 둔 채 서버가 꺼졌던 물건
        check(player, Set.of());
    }

    public void quit(Player player) {
        wardrobes.remove(player.getUniqueId());
    }

    private Wardrobe wardrobe(Player player) {
        return wardrobes.computeIfAbsent(player.getUniqueId(), id -> new Wardrobe(store.load(player)));
    }

    // ---------------------------------------------------------------- 조회

    public Optional<Gear> read(ItemStack item) {
        return EquipmentItems.read(item, config);
    }

    /** 입는 장비나 휴대 장비. */
    public Optional<Gear> gear(ItemStack item) {
        return read(item).or(() -> EquipmentItems.readHandheld(item, config));
    }

    /** 수리, 인첸트 제거, 개조가 실패해 내구도가 줄 때의 양 (ENCH-REQ-031·032). */
    public int loss(Gear gear) {
        return gear.handheld() ? EquipmentRules.loss(gear.original(), config.handheldWear()) : 1;
    }

    /** 이 휴대 장비가 닳지 않을 확률(%). */
    public double keepDurability(ItemStack item) {
        return EquipmentItems.readHandheld(item, config)
                .map(gear -> gear.state().buffs(gear.type()).getOrDefault(BuffEffect.KEEP_DURABILITY, 0.0)).orElse(0.0);
    }

    /** 착용 중인 것 전부. 부위 순서다. */
    public List<Worn> worn(Player player) {
        var stored = wardrobe(player).stored;
        var worn = new ArrayList<Worn>();
        for (var slot : EquipSlot.values()) {
            // 아이템 목록에서 갑옷 부위가 아니게 된 장비도 저장한 자리에서 보여야 하므로 저장소를 먼저 본다
            var item = stored.get(slot);
            if (item == null && slot.armor()) {
                item = player.getInventory().getItem(slot.armorSlot());
            }
            if (item != null && !item.isEmpty()) {
                worn.add(new Worn(slot, item, read(item).orElse(null)));
            }
        }
        return worn;
    }

    /** 이 부위를 차지한 장비. */
    public Optional<Worn> at(Player player, EquipSlot slot) {
        return worn(player).stream().filter(worn -> worn.slots().contains(slot)).findFirst();
    }

    /** 착용 중인 장비, 소지품의 장비, 인첸트가 붙은 휴대 장비. 겹쳐 있는 것은 한 개를 고를 수 없어 뺀다. */
    public List<Held> held(Player player) {
        var held = new ArrayList<Held>();
        for (var worn : worn(player)) {
            if (worn.gear() != null && worn.gear().uid() != null) {
                held.add(new Held(-1, worn, worn.item(), worn.gear()));
            }
        }
        var inventory = player.getInventory();
        for (int slot = 0; slot <= OFF_HAND; slot++) {
            if (slot >= STORAGE && slot < OFF_HAND) {
                continue; // 갑옷 칸은 위에서 보았다
            }
            stamp(player, slot);
            var item = inventory.getItem(slot);
            var gear = gear(item).orElse(null);
            if (gear != null && gear.uid() != null && item.getAmount() == 1 && (!gear.handheld() || gear.state().enchant() != null)) {
                held.add(new Held(slot, null, item, gear));
            }
        }
        return held;
    }

    public Optional<Held> held(Player player, UUID uid) {
        return held(player).stream().filter(held -> held.gear().uid().equals(uid)).findFirst();
    }

    /** 방금 {@link #held}로 읽은 장비의 상태를 바꾼다. 착용 중인 장비가 파괴되면 벗겨서 돌려준다. */
    public void apply(Player player, Held held, EquipmentState next) {
        var gear = held.gear().with(next);
        if (held.worn() == null) {
            update(player, held.slot(), gear);
        } else {
            replace(player, held.worn(), gear);
            refresh(player);
        }
    }

    /** 저장된 값을 읽지 못한 부위. 사용 중으로 본다. */
    public Set<EquipSlot> unreadable(Player player) {
        return Set.copyOf(wardrobe(player).unreadable);
    }

    @Override
    public double total(UUID player, BuffEffect effect) {
        var wardrobe = wardrobes.get(player);
        return wardrobe == null ? 0 : wardrobe.buffs.getOrDefault(effect, 0.0) + hand(player, wardrobe).getOrDefault(effect, 0.0);
    }

    /** 휴대 장비의 효과는 주손에 있을 때만 켜진다 (ENCH-REQ-003). 손에 든 것은 어디서든 바뀔 수 있어 틱마다 한 번 새로 읽는다. */
    private Map<BuffEffect, Double> hand(UUID id, Wardrobe wardrobe) {
        int tick = plugin.getServer().getCurrentTick();
        if (wardrobe.handTick != tick) {
            var player = plugin.getServer().getPlayer(id);
            wardrobe.hand = player == null ? Map.of() : EquipmentItems.readHandheld(player.getInventory().getItemInMainHand(), config)
                    .map(gear -> gear.state().buffs(gear.type())).orElse(Map.of());
            wardrobe.handTick = tick;
        }
        return wardrobe.hand;
    }

    /** 착용한 장비 효과의 합계 (화면용). */
    public Map<BuffEffect, Double> buffs(Player player) {
        return wardrobe(player).buffs;
    }

    // ---------------------------------------------------------------- 착용·해제

    /** 소지품 칸의 장비를 착용한다. */
    public Outcome equip(Player player, int inventorySlot) {
        var item = player.getInventory().getItem(inventorySlot);
        var gear = read(item).orElse(null);
        if (gear == null) {
            return Outcome.of(Result.NOT_EQUIPMENT);
        }
        if (gear.broken()) {
            return Outcome.of(Result.BROKEN);
        }
        var worn = worn(player);
        if (item.getAmount() == 1 && wearing(worn, gear)) {
            return Outcome.of(Result.DUPLICATE);
        }
        var blocking = EquipmentRules.blocking(gear.type(), occupied(player, worn));
        if (!blocking.isEmpty()) {
            return new Outcome(Result.BLOCKED, blocking);
        }
        put(player, gear.type().home(), takeOne(player, inventorySlot, gear));
        refresh(player);
        return Outcome.of(Result.DONE);
    }

    /** 소지품 칸에서 장비 하나를 떼어 낸다. 겹쳐 있던 장비는 떼어 낸 하나에 새 번호를 준다. */
    public ItemStack takeOne(Player player, int inventorySlot, Gear gear) {
        var item = player.getInventory().getItem(inventorySlot);
        int left = item.getAmount() - 1;
        var piece = item.asOne();
        EquipmentItems.write(piece, left > 0 ? gear.unnumbered() : gear, tooltip);
        player.getInventory().setItem(inventorySlot, left > 0 ? item.asQuantity(left) : null);
        return piece;
    }

    /** 이 부위를 차지한 장비를 벗어 소지품에 넣는다. 자리가 없으면 벗지 않는다. */
    public Outcome unequip(Player player, EquipSlot slot) {
        var worn = at(player, slot).orElse(null);
        if (worn == null) {
            return Outcome.of(wardrobe(player).unreadable.contains(slot) ? Result.UNREADABLE : Result.EMPTY);
        }
        if (!CustomItems.canReceive(player, worn.item())) {
            return Outcome.of(Result.NO_SPACE);
        }
        put(player, worn.home(), null);
        CustomItems.give(player, worn.item());
        refresh(player);
        return Outcome.of(Result.DONE);
    }

    // ---------------------------------------------------------------- 프리셋

    /** 지금 입고 있는 프리셋 번호. */
    public int preset(Player player) {
        return store.preset(player);
    }

    public boolean presetOpen(int number) {
        return number <= config.openPresets();
    }

    /** 이 번호의 장비. 지금 번호면 입고 있는 것이다. */
    public List<ItemStack> preset(Player player, int number) {
        return number == store.preset(player) ? worn(player).stream().map(Worn::item).toList()
                : List.copyOf(store.loadPreset(player, number).items().values());
    }

    /**
     * 이 번호의 장비로 갈아입는다 (EQUIP-REQ-080~084). 입고 있던 것은 지금 번호에 보관한다. 소지품, 갑옷 칸, 보관함이 모두 한
     * 플레이어 파일에 있고 한 번에 바뀌므로 도중에 서버가 꺼져도 잃거나 늘지 않는다. 효과는 다 갈아입은 뒤에 한 번만 다시 더한다:
     * 벗은 순간의 최대 체력이 적용되지 않는다.
     */
    public Outcome choose(Player player, int number) {
        int now = store.preset(player);
        if (number == now) {
            return Outcome.of(Result.DONE);
        }
        var next = store.loadPreset(player, number);
        if (!next.unreadable().isEmpty() || !wardrobe(player).unreadable.isEmpty()) {
            return Outcome.of(Result.UNREADABLE);
        }
        if (!presetOpen(number)) {
            return next.items().isEmpty() ? Outcome.of(Result.LOCKED) : takeOut(player, number, next.items());
        }
        var worn = worn(player);
        worn.forEach(piece -> store.savePreset(player, now, piece.home(), piece.item()));
        worn.forEach(piece -> put(player, piece.home(), null));
        next.items().forEach((slot, item) -> {
            var left = slot.armor() ? player.getInventory().getItem(slot.armorSlot()) : null;
            put(player, slot, item);
            if (left != null && !left.isEmpty()) {
                give(player, left); // 부위 설정이 바뀌어 가려져 있던 갑옷 칸의 물건
            }
            store.savePreset(player, number, slot, null);
        });
        store.preset(player, number);
        check(player, Set.of());
        return Outcome.of(Result.DONE);
    }

    /** 다시 잠긴 번호에 남은 장비를 소지품으로 꺼낸다. 자리가 모자라면 들어가는 만큼만 꺼낸다. */
    private Outcome takeOut(Player player, int number, Map<EquipSlot, ItemStack> items) {
        for (var entry : items.entrySet()) {
            if (!CustomItems.canReceive(player, entry.getValue())) {
                return Outcome.of(Result.NO_SPACE);
            }
            store.savePreset(player, number, entry.getKey(), null);
            CustomItems.give(player, entry.getValue());
        }
        return Outcome.of(Result.TAKEN_OUT);
    }

    /** 착용 중인 장비의 상태를 바꾼다. 파괴되면 벗겨서 돌려준다. */
    private void replace(Player player, Worn worn, Gear next) {
        var item = worn.item().clone();
        EquipmentItems.write(item, next, tooltip);
        if (next.broken()) {
            put(player, worn.home(), null);
            give(player, item);
        } else {
            put(player, worn.home(), item);
        }
    }

    private void put(Player player, EquipSlot home, ItemStack item) {
        var stored = wardrobe(player).stored;
        if (home.armor() && !stored.containsKey(home)) {
            player.getInventory().setItem(home.armorSlot(), item);
            return;
        }
        if (item == null) {
            stored.remove(home);
        } else {
            stored.put(home, item);
        }
        store.save(player, home, item);
    }

    private static boolean wearing(Collection<Worn> worn, Gear gear) {
        return gear.uid() != null && worn.stream().anyMatch(other -> other.gear() != null && gear.uid().equals(other.gear().uid()));
    }

    private Set<EquipSlot> occupied(Player player, Collection<Worn> worn) {
        var slots = EnumSet.noneOf(EquipSlot.class);
        worn.forEach(piece -> slots.addAll(piece.slots()));
        slots.addAll(wardrobe(player).unreadable);
        return slots;
    }

    // ---------------------------------------------------------------- 갑옷 칸 확인

    /**
     * 갑옷 칸이 규칙에 맞는지 보고, 맞지 않는 것은 돌려준 뒤 효과를 다시 계산한다.
     *
     * @param changed 방금 바뀐 갑옷 부위. 겹치면 이쪽을 돌려보낸다
     */
    public void check(Player player, Set<EquipSlot> changed) {
        var wardrobe = wardrobe(player);
        var kept = new ArrayList<Worn>();
        wardrobe.stored.forEach((slot, item) -> kept.add(new Worn(slot, item, read(item).orElse(null))));
        var order = new ArrayList<EquipSlot>();
        for (var slot : EquipSlot.values()) {
            if (slot.armor() && !wardrobe.stored.containsKey(slot)) {
                order.add(slot);
            }
        }
        order.sort(java.util.Comparator.comparing(changed::contains));
        for (var slot : order) {
            var item = player.getInventory().getItem(slot.armorSlot());
            if (item == null || item.isEmpty()) {
                continue;
            }
            var gear = read(item).orElse(null);
            var piece = new Worn(slot, item, gear);
            var overlap = piece.slots();
            overlap.retainAll(occupied(player, kept));
            String refusal = null;
            if (gear != null && gear.type().home() != slot) {
                refusal = "equipment.wrong-slot";
            } else if (gear != null && gear.broken()) {
                refusal = "equipment.broken";
            } else if (gear != null && wearing(kept, gear)) {
                refusal = "equipment.duplicate";
            } else if (!overlap.isEmpty()) {
                refusal = "equipment.blocked";
            }
            if (refusal == null) {
                kept.add(piece);
                continue;
            }
            var returned = item.clone();
            player.getInventory().setItem(slot.armorSlot(), null);
            give(player, returned);
            messages.send(player, refusal, "slots", labels(overlap));
        }
        refresh(player);
    }

    /** 착용한 장비의 효과를 다시 더한다. */
    private void refresh(Player player) {
        var total = new EnumMap<BuffEffect, Double>(BuffEffect.class);
        for (var worn : worn(player)) {
            if (worn.gear() != null) {
                worn.gear().state().buffs(worn.gear().type()).forEach((effect, value) -> total.merge(effect, value, Double::sum));
            }
        }
        wardrobe(player).buffs = total;
        onChange.accept(player);
    }

    /** 아직 번호와 설명이 없는 장비 하나. */
    public boolean unstamped(ItemStack item) {
        return item != null && item.getAmount() == 1 && read(item).filter(gear -> gear.uid() == null).isPresent();
    }

    /** 새로 얻은 장비에 번호와 설명을 붙인다. 이미 있으면 그대로 둔다. */
    public void stamp(Player player, int inventorySlot) {
        var item = player.getInventory().getItem(inventorySlot);
        if (unstamped(item)) {
            EquipmentItems.write(item, read(item).orElseThrow(), tooltip);
            player.getInventory().setItem(inventorySlot, item);
        }
    }

    /** 소지품에 있는 장비의 상태를 바꾼다 (수리·인첸트·운영진 보정). 부른 쪽이 같은 장비인지 먼저 확인한다. */
    public void update(Player player, int inventorySlot, Gear next) {
        var item = player.getInventory().getItem(inventorySlot);
        if (item == null || item.getAmount() != 1) {
            throw new IllegalStateException("장비가 한 개 있어야 합니다: 칸 " + inventorySlot);
        }
        EquipmentItems.write(item, next, tooltip);
        player.getInventory().setItem(inventorySlot, item);
    }

    // ---------------------------------------------------------------- 사망과 우편

    /** 사망: 착용한 내구도 장비가 각각 1 닳는다. 0이 되면 벗겨져 소지품이나 우편으로 간다 (EQUIP-REQ-030~032). */
    public void died(Player player) {
        var broken = new ArrayList<String>();
        for (var worn : worn(player)) {
            var gear = worn.gear();
            if (gear == null || !gear.type().durable() || gear.broken()) {
                continue;
            }
            var next = gear.with(gear.state().worn());
            replace(player, worn, next);
            if (next.broken()) {
                broken.add(CustomItems.displayName(gear.type().itemId()));
            }
        }
        refresh(player);
        if (!broken.isEmpty()) {
            messages.send(player, "equipment.destroyed", "items", String.join(", ", broken));
            plugin.getLogger().info("[장비] 사망으로 파괴: " + player.getUniqueId() + " " + broken);
        }
    }

    /**
     * 착용 중이거나 프리셋이나 우편에 있는 이 아이템들을 없앤다 (공무직 퇴근). 소지품은 건드리지 않는다.
     *
     * @return 없앤 개수
     */
    public int remove(Player player, Collection<String> itemIds) {
        int removed = 0;
        for (var worn : worn(player)) {
            if (itemIds.contains(CustomItems.id(worn.item()))) {
                put(player, worn.home(), null);
                removed += worn.item().getAmount();
            }
        }
        if (removed > 0) {
            refresh(player);
        }
        for (int number = 1; number <= EquipmentConfig.PRESETS; number++) {
            for (var entry : store.loadPreset(player, number).items().entrySet()) {
                if (itemIds.contains(CustomItems.id(entry.getValue()))) {
                    store.savePreset(player, number, entry.getKey(), null);
                    removed += entry.getValue().getAmount();
                }
            }
        }
        return removed + store.removeMail(player, itemIds);
    }

    /** 소지품에 넣고, 자리가 없으면 우편으로 보낸다. 바닥에 떨어뜨리지 않는다. 최대 스택보다 많으면 나눠 준다. */
    public void give(Player player, ItemStack item) {
        int limit = Math.max(1, item.getMaxStackSize());
        if (item.getAmount() > limit) {
            for (int amount : Stacks.split(item.getAmount(), limit)) {
                give(player, item.asQuantity(amount));
            }
            return;
        }
        if (CustomItems.canReceive(player, item)) {
            CustomItems.give(player, item);
            return;
        }
        // 기한은 파괴된 장비에만 있다 (EQUIP-REQ-032). 갑옷 칸에서 돌려받은 멀쩡한 장비는 계속 보관한다.
        var gear = read(item).orElse(null);
        long now = System.currentTimeMillis();
        long until = gear != null && gear.broken() ? now + config.mailKeep().toMillis() : Mail.FOREVER;
        var note = CustomItems.id(item) + (gear == null ? "" : " uid=" + gear.uid() + " " + gear.state());
        store.addMail(player, item, now, until, note);
        messages.send(player, until == Mail.FOREVER ? "equipment.mailed" : "equipment.mailed-broken", "days", config.mailKeep().toDays());
        plugin.getLogger().info("[장비] 소지품이 가득 차 우편으로 보냄: " + player.getUniqueId() + " " + note);
    }

    public List<Mail> mail(Player player) {
        expireMail(player);
        return store.mail(player);
    }

    public int mailCount(Player player) {
        expireMail(player);
        return store.mailCount(player);
    }

    /**
     * 기한이 지난 파괴 장비를 지운다. 우편은 플레이어 데이터라 접속 중인 메인 스레드에서만 바뀌므로, 보거나 받기 직전에 지우면
     * 받기와 겹치지 않는다.
     */
    private void expireMail(Player player) {
        var expired = store.removeExpired(player, System.currentTimeMillis());
        if (!expired.isEmpty()) {
            messages.send(player, "equipment.mail-expired", "count", expired.size());
            plugin.getLogger().info("[장비] 보관 기한이 지나 삭제: " + player.getUniqueId() + " " + expired);
        }
    }

    /**
     * 우편 장비를 하나 받는다. 자리가 없거나 읽지 못한 아이템이면 그대로 둔다.
     *
     * @param at 화면에 보여 준 우편의 넣은 시각. 그사이 목록이 바뀌었으면 받지 않는다
     */
    public Result claimMail(Player player, int index, long at) {
        var mail = mail(player);
        if (index < 0 || index >= mail.size() || mail.get(index).at() != at) {
            return Result.EMPTY;
        }
        var item = mail.get(index).item();
        if (item == null) {
            return Result.UNREADABLE;
        }
        if (!CustomItems.canReceive(player, item)) {
            return Result.NO_SPACE;
        }
        store.removeMail(player, index);
        CustomItems.give(player, item);
        return Result.DONE;
    }

    public static String labels(Collection<EquipSlot> slots) {
        return slots.stream().map(EquipSlot::label).collect(Collectors.joining(", "));
    }
}
