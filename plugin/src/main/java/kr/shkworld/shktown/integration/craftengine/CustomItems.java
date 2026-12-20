package kr.shkworld.shktown.integration.craftengine;

import kr.shkworld.shktown.core.common.StackFit;
import kr.shkworld.shktown.core.living.fishing.Stacks;
import net.momirealms.craftengine.bukkit.api.CraftEngineItems;
import net.momirealms.craftengine.bukkit.api.event.CraftEngineReloadEvent;
import net.momirealms.craftengine.core.item.ItemBuildContext;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/** CraftEngine 아이템 생성·확인·차감·지급. 생활 직업(채광·벌목·낚시·농사)이 함께 쓴다. */
public final class CustomItems {
    private CustomItems() {}

    public static String id(ItemStack item) {
        if (item == null || item.isEmpty()) {
            return "";
        }
        var key = CraftEngineItems.getCustomItemId(item);
        return key == null ? "" : key.toString();
    }

    public static ItemStack create(String id, int count) {
        var definition = CraftEngineItems.byId(id);
        if (definition == null) {
            throw new IllegalStateException("미등록 CraftEngine 아이템: " + id);
        }
        var item = definition.buildBukkitItem(ItemBuildContext.empty());
        item.setAmount(count);
        return item;
    }

    /**
     * CraftEngine에 지금 등록된 모든 아이템 ID(namespace:value). 프로젝트 아이템(shktown:)이 앞에 온다. 개발 명령 탭 완성용으로,
     * 목록을 따로 관리하지 않고 CraftEngine 등록 결과를 그대로 쓴다. CraftEngine이 아직 로드되지 않았으면 빈 목록.
     */
    public static java.util.List<String> ids() {
        try {
            return CraftEngineItems.loadedItems().keySet().stream()
                    .map(key -> key.toString())
                    .sorted(java.util.Comparator.comparing((String id) -> !id.startsWith("shktown:"))
                            .thenComparing(java.util.Comparator.naturalOrder()))
                    .toList();
        } catch (RuntimeException | LinkageError unavailable) {
            return java.util.List.of();
        }
    }

    /** 가방(저장 칸)에 있는 해당 아이템 수. */
    public static int count(Player player, String id) {
        int count = 0;
        for (var stack : player.getInventory().getStorageContents()) {
            if (id.equals(id(stack))) {
                count += stack.getAmount();
            }
        }
        return count;
    }

    /** 아이템 표시 이름(색 없는 글자). 미등록이면 ID를 그대로 돌려준다. */
    public static String displayName(String id) {
        try {
            return net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                    .serialize(create(id, 1).effectiveName());
        } catch (RuntimeException e) {
            return id;
        }
    }

    /** 부족한 재료만 "이름 보유/필요" 형식으로 쉼표로 잇는다. 모두 있으면 빈 문자열. */
    public static String shortages(Player player, Map<String, Integer> materials) {
        var parts = new java.util.ArrayList<String>();
        for (var entry : new java.util.TreeMap<>(materials).entrySet()) {
            int held = count(player, entry.getKey());
            if (held < entry.getValue()) {
                parts.add(displayName(entry.getKey()) + " " + held + "/" + entry.getValue());
            }
        }
        return String.join(", ", parts);
    }

    public static boolean has(Player player, Map<String, Integer> materials) {
        var contents = player.getInventory().getStorageContents();
        for (var entry : materials.entrySet()) {
            int count = 0;
            for (var stack : contents) {
                if (entry.getKey().equals(id(stack))) {
                    count += stack.getAmount();
                }
            }
            if (count < entry.getValue()) {
                return false;
            }
        }
        return true;
    }

    /**
     * 재료를 인벤토리에서 뺀다. 받은 맵은 바꾸지 않는다: 예전에는 남은 수를 받은 맵에 직접 적어 {@code Map.of}를 넘기면
     * {@code UnsupportedOperationException}이 났다 (수리 보호권·시청 이동권, 2026-12-18).
     */
    public static void take(Player player, Map<String, Integer> required) {
        var materials = new java.util.HashMap<>(required);
        var inventory = player.getInventory();
        var contents = inventory.getStorageContents();
        for (int slot = 0; slot < contents.length; slot++) {
            var stack = contents[slot];
            String id = id(stack);
            int needed = materials.getOrDefault(id, 0);
            if (needed == 0) {
                continue;
            }
            int taken = Math.min(needed, stack.getAmount());
            materials.put(id, needed - taken);
            int left = stack.getAmount() - taken;
            if (left == 0) {
                inventory.clear(slot);
            } else {
                stack.setAmount(left);
                inventory.setItem(slot, stack);
            }
        }
    }

    /**
     * 기본 인벤토리(핫바 포함 36칸, 갑옷·보조 손 제외)가 items를 전부 받을 수 있는가 (S13 확정 정책: 공간 부족이면 행동·비용 소모를 막는다).
     * 같은 칸 공유를 반영해 한꺼번에 시뮬레이션한다. 아무것도 바꾸지 않는다.
     */
    public static boolean canReceive(Player player, ItemStack... items) {
        return canReceive(player.getInventory().getStorageContents(), items);
    }

    /**
     * 주어진 칸들(요리 조리대 결과 칸 등)이 items를 전부 받을 수 있는가. {@link #canReceive(Player, ItemStack...)}와 같은
     * 시뮬레이션이며 칸은 바꾸지 않는다.
     */
    public static boolean canReceive(ItemStack[] contents, ItemStack... items) {
        var representatives = new java.util.ArrayList<ItemStack>();
        java.util.function.Function<ItemStack, Integer> kindOf = stack -> {
            for (int i = 0; i < representatives.size(); i++) {
                if (representatives.get(i).isSimilar(stack)) {
                    return i;
                }
            }
            representatives.add(stack);
            return representatives.size() - 1;
        };
        var slots = new java.util.ArrayList<StackFit.Slot>();
        for (var stack : contents) {
            if (stack == null || stack.isEmpty()) {
                slots.add(new StackFit.Slot(StackFit.EMPTY, 0, 64));
            } else {
                slots.add(new StackFit.Slot(kindOf.apply(stack), stack.getAmount(), stack.getMaxStackSize()));
            }
        }
        var requests = new java.util.ArrayList<StackFit.Request>();
        for (var item : items) {
            if (item != null && !item.isEmpty()) {
                requests.add(new StackFit.Request(kindOf.apply(item), item.getAmount(), item.getMaxStackSize()));
            }
        }
        return StackFit.fits(slots, requests);
    }

    /**
     * 지급한다. 공간 검증({@link #canReceive})을 통과한 뒤에도 부족해졌다면 초과분만 발밑에 드롭한다 (시스템 드롭은 허용).
     *
     * @return 드롭된 수량 (정상이면 0)
     */
    public static int give(Player player, ItemStack item) {
        // Paper addItem은 최대 스택을 넘는 묶음을 나누지 않는다 (2026-12-11 런타임 ST-give: 최대 20 아이템 45개가 한 칸).
        // 최대 스택(POLICIES-POL-057) 단위로 나눠 넣는다.
        var parts = Stacks.split(item.getAmount(), Math.max(1, item.getMaxStackSize())).stream()
                .map(amount -> {
                    var part = item.clone();
                    part.setAmount(amount);
                    return part;
                })
                .toArray(ItemStack[]::new);
        int overflow = 0;
        for (var left : player.getInventory().addItem(parts).values()) {
            overflow += left.getAmount();
            player.getWorld().dropItemNaturally(player.getLocation(), left);
        }
        return overflow;
    }

    /**
     * CraftEngine은 아이템을 Core {@code onEnable} 뒤에 비동기로 로드한다 (S8 낚시 단계에서 발견: 시작 시점 검증이 항상 실패). 낚시·농사가 함께 쓴다.
     * 아이템이 준비된 뒤 메인 스레드에서 {@code action}을 한 번만 실행한다: 첫 틱에 이미 준비됐으면 바로, 아니면 CraftEngine
     * 로드 완료 이벤트 때. 둘 다 없으면 60초 뒤 실행해 (아이템이 없으면) 실패를 기록하게 한다. 그동안 가드는 비활성이다.
     */
    public static void afterItemsLoaded(JavaPlugin plugin, String sampleItem, Runnable action) {
        var ran = new AtomicBoolean();
        Runnable once = () -> {
            if (ran.compareAndSet(false, true)) {
                action.run();
            }
        };
        var scheduler = plugin.getServer().getScheduler();
        plugin.getServer().getPluginManager().registerEvents(new Listener() {
            @EventHandler
            public void onLoaded(CraftEngineReloadEvent event) {
                scheduler.runTask(plugin, once);
            }
        }, plugin);
        scheduler.runTask(plugin, () -> {
            if (CraftEngineItems.byId(sampleItem) != null) {
                once.run();
            }
        });
        scheduler.runTaskLater(plugin, once, 20L * 60);
    }
}
