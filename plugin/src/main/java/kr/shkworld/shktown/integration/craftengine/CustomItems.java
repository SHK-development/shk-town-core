package kr.shkworld.shktown.integration.craftengine;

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

    public static void take(Player player, Map<String, Integer> materials) {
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

    public static void give(Player player, ItemStack item) {
        player.getInventory().addItem(item).values()
                .forEach(stack -> player.getWorld().dropItemNaturally(player.getLocation(), stack));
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
