package kr.shkworld.shktown.listener.item;

import kr.shkworld.shktown.integration.craftengine.CustomItems;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.BlockInventoryHolder;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 폐기된 아이템 ID를 새 ID로 같은 수량만큼 바꾼다 (config.yml {@code legacy-items}). 첫 사용: 요리 빈 그릇
 * {@code cooking_bowl} → 도자기그릇 {@code crafting_ceramic_bowl} (POL-096, PM 14회차 이행 지시).
 *
 * <p>접속할 때 인벤토리·엔더 상자, 블록 보관함(상자·통 등)을 열 때 그 보관함, 어떤 창이든 닫을 때 자기 인벤토리를 바꾼다.
 * 플러그인 메뉴(창고 GUI 등)의 칸은 건드리지 않는다: 그 안의 옛 아이템은 꺼내서 창을 닫을 때 바뀐다. 새 아이템이 정의되지
 * 않았으면 그 줄은 쓰지 않는다 (아이템을 없애지 않는다).
 */
public final class LegacyItems implements Listener {
    private final JavaPlugin plugin;
    private Map<String, String> renames = Map.of();

    private LegacyItems(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    /** 바꿀 것이 없어도 등록해 둔다: 나중에 줄을 넣고 다시 읽으면 바로 바꾼다. */
    public static LegacyItems register(JavaPlugin plugin) {
        var listener = new LegacyItems(plugin);
        plugin.getServer().getPluginManager().registerEvents(listener, plugin);
        return listener;
    }

    /** config.yml {@code legacy-items}. */
    public static Map<String, String> read(ConfigurationSection config) {
        var result = new LinkedHashMap<String, String>();
        var section = config.getConfigurationSection("legacy-items");
        if (section != null) {
            for (var key : section.getKeys(false)) {
                result.put(key, section.getString(key));
            }
        }
        return result;
    }

    /** CraftEngine 아이템이 준비된 뒤 켠다. */
    public void start(Map<String, String> configured) {
        var renames = validate(configured);
        if (renames.isEmpty()) {
            return;
        }
        var sample = renames.values().iterator().next();
        CustomItems.afterItemsLoaded(plugin, sample, () -> {
            replace(usable(renames, warning -> plugin.getLogger().warning("[옛 아이템] " + warning)));
        });
    }

    /** 다시 읽기(/shktown reload config). 접속 중인 플레이어의 아이템을 바로 바꾼다. */
    public void reload(Map<String, String> usable) {
        replace(usable);
    }

    /** 새 아이템이 실제로 있는 줄만 남긴다. */
    public static Map<String, String> usable(Map<String, String> renames, Consumer<String> warn) {
        var usable = new LinkedHashMap<String, String>();
        renames.forEach((from, to) -> {
            try {
                CustomItems.create(to, 1);
                usable.put(from, to);
            } catch (RuntimeException e) {
                warn.accept("새 아이템이 없어 바꾸지 않음: " + from + " → " + to);
            }
        });
        return usable;
    }

    private void replace(Map<String, String> usable) {
        renames = Collections.unmodifiableMap(usable);
        if (!renames.isEmpty()) {
            plugin.getServer().getOnlinePlayers().forEach(this::convertPlayer);
        }
    }

    /**
     * 설정 검증: 빈 ID·자기 자신·연쇄(새 ID가 다시 옛 ID)는 설정 오류다.
     *
     * @throws IllegalArgumentException 잘못된 줄이 있으면
     */
    public static Map<String, String> validate(Map<String, String> configured) {
        var result = new LinkedHashMap<String, String>();
        configured.forEach((from, to) -> {
            if (from == null || from.isBlank() || to == null || to.isBlank() || from.equals(to)) {
                throw new IllegalArgumentException("legacy-items 줄이 잘못됨: " + from + " → " + to);
            }
            result.put(from, to);
        });
        for (var to : result.values()) {
            if (result.containsKey(to)) {
                throw new IllegalArgumentException("legacy-items 새 ID가 다시 옛 ID임: " + to);
            }
        }
        return result;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        convertPlayer(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent event) {
        if (event.getInventory().getHolder() instanceof BlockInventoryHolder) {
            convert(event.getInventory(), event.getPlayer().getName() + " 보관함");
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (event.getPlayer() instanceof Player player) {
            convert(player.getInventory(), player.getName());
        }
    }

    private void convertPlayer(Player player) {
        convert(player.getInventory(), player.getName());
        convert(player.getEnderChest(), player.getName() + " 엔더 상자");
    }

    private void convert(Inventory inventory, String where) {
        var contents = inventory.getContents();
        int changed = 0;
        for (int slot = 0; slot < contents.length; slot++) {
            ItemStack stack = contents[slot];
            if (stack == null || stack.isEmpty()) {
                continue;
            }
            var to = renames.get(CustomItems.id(stack));
            if (to == null) {
                continue;
            }
            inventory.setItem(slot, CustomItems.create(to, stack.getAmount()));
            changed += stack.getAmount();
        }
        if (changed > 0) {
            plugin.getLogger().info("[옛 아이템] " + where + ": " + changed + "개를 새 아이템으로 바꿈 " + renames);
        }
    }
}
