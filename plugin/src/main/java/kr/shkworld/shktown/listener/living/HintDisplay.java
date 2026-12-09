package kr.shkworld.shktown.listener.living;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Display;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 시선 힌트·진행 이미지 표시 (채광·벌목·농사 공통). 플레이어마다 {@code ItemDisplay} 하나를 그 플레이어에게만 보여 주고,
 * 모델(리소스팩 {@code littleroom_resourcenodepack:node_tip_*}·{@code node_progress_*})이 바뀔 때만 다시 만든다.
 * 메인 스레드 전용. 엔티티는 저장하지 않으므로 서버 종료 때 남지 않는다.
 */
public final class HintDisplay {
    private record Shown(ItemDisplay display, String model) {}

    private final JavaPlugin plugin;
    private final Map<UUID, Shown> shown = new HashMap<>();

    public HintDisplay(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public void show(Player player, Location at, String model) {
        var current = shown.get(player.getUniqueId());
        if (current != null && current.display().isValid() && current.model().equals(model)
                && current.display().getWorld().equals(at.getWorld())) {
            if (current.display().getLocation().distanceSquared(at) > 1.0E-4) {
                current.display().teleport(at);
            }
            return;
        }
        clear(player);
        var display = at.getWorld().spawn(at, ItemDisplay.class, entity -> {
            entity.setBillboard(Display.Billboard.CENTER);
            entity.setPersistent(false);
            entity.setVisibleByDefault(false);
            entity.setItemStack(icon(model));
        });
        player.showEntity(plugin, display);
        shown.put(player.getUniqueId(), new Shown(display, model));
    }

    public void clear(Player player) {
        clear(player.getUniqueId());
    }

    public void clear(UUID id) {
        var current = shown.remove(id);
        if (current != null) {
            current.display().remove();
        }
    }

    public void clearAll() {
        shown.values().forEach(current -> current.display().remove());
        shown.clear();
    }

    static ItemStack icon(String model) {
        var icon = new ItemStack(Material.INK_SAC);
        icon.editMeta(meta -> meta.setItemModel(Objects.requireNonNull(NamespacedKey.fromString(model), model)));
        return icon;
    }
}
