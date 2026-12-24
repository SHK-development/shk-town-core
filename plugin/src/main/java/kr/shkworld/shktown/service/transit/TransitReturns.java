package kr.shkworld.shktown.service.transit;

import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Supplier;
import kr.shkworld.shktown.core.transit.Station;
import kr.shkworld.shktown.core.transit.TransitConfig;
import kr.shkworld.shktown.message.Messages;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 버스·택시 내부에 있는 사람이 돌아갈 자리. 플레이어 데이터(PDC)에 적어 두므로 접속이 끊기거나 서버가 꺼져도 다음 접속 때 내부
 * 공간에 갇히지 않는다 (TRANSIT-REQ-085·090).
 */
public final class TransitReturns implements Listener {
    private static final String REJOINED = "transit-use.rejoined";

    private final JavaPlugin plugin;
    private final Messages messages;
    private final Supplier<TransitConfig> config;
    private final SafeTeleportMover mover;
    /** 버스만 있던 때의 이름. 서버에 남은 값을 읽어야 하므로 바꾸지 않는다. */
    private final NamespacedKey key;
    private final Set<UUID> returning = new HashSet<>();

    public TransitReturns(JavaPlugin plugin, Messages messages, Supplier<TransitConfig> config, SafeTeleportMover mover) {
        this.plugin = plugin;
        this.messages = messages;
        this.config = config;
        this.mover = mover;
        this.key = new NamespacedKey(plugin, "transit_bus_return");
    }

    /** 접속해 있는 사람부터 돌려놓는다 (플러그인만 다시 켰을 때). */
    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getOnlinePlayers().forEach(player -> bringBack(player, REJOINED));
    }

    void remember(Player player, Station place) {
        player.getPersistentDataContainer().set(key, PersistentDataType.STRING, format(place));
    }

    void forget(Player player) {
        player.getPersistentDataContainer().remove(key);
    }

    /** 내부 공간에서 정류장으로 꺼낸다. 기절한 사람도 옮긴다. */
    void takeOut(Player player, Station to, Consumer<TripFareService.Move> done) {
        returning.add(player.getUniqueId());
        mover.move(player, to, config.get().searchRange(), moved -> {
            returning.remove(player.getUniqueId());
            done.accept(moved);
        });
    }

    /** 안전한 자리를 찾지 않고 그 자리로 꺼낸다. {@code done}은 메인 스레드에서 불린다. */
    void takeOut(Player player, Location to, Consumer<Boolean> done) {
        returning.add(player.getUniqueId());
        CompletableFuture<Boolean> move;
        try {
            move = player.teleportAsync(to);
        } catch (RuntimeException e) { // 그 월드가 내려갔다
            move = CompletableFuture.failedFuture(e);
        }
        move.whenComplete((moved, error) -> plugin.getServer().getScheduler().runTask(plugin, () -> {
            returning.remove(player.getUniqueId());
            done.accept(error == null && moved);
        }));
    }

    /** 지금 꺼내는 중인가. 기절해서 다른 이동이 막힌 사람도 내부 공간에서는 꺼내야 한다. */
    public boolean returning(Player player) {
        return returning.contains(player.getUniqueId());
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        bringBack(event.getPlayer(), REJOINED);
    }

    /** 지금 돌려놓는다. 도중에 접속이 끊기면 다음 접속 때 다시 한다. */
    void bringBack(Player player, Station place, String message) {
        bringBack(player, format(place), message);
    }

    /** @param place {@link #format}으로 만든 자리. 알아볼 수 없으면 월드 시작 지점으로 보낸다 */
    void bringBack(Player player, String place, String message) {
        player.getPersistentDataContainer().set(key, PersistentDataType.STRING, place);
        bringBack(player, message);
    }

    private void bringBack(Player player, String message) {
        var saved = player.getPersistentDataContainer().get(key, PersistentDataType.STRING);
        if (saved == null) {
            return;
        }
        var target = parse(saved);
        returning.add(player.getUniqueId());
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (target.isEmpty()) {
                returnToSpawn(player, message);
                return;
            }
            mover.moveTo(player, target.get(), config.get().searchRange(), moved -> {
                if (moved instanceof TripFareService.Move.Moved) {
                    returned(player, message);
                } else if (player.isOnline()) {
                    returnToSpawn(player, message);
                } else {
                    returning.remove(player.getUniqueId());
                }
            });
        });
    }

    private void returnToSpawn(Player player, String message) {
        takeOut(player, player.getWorld().getSpawnLocation(), moved -> {
            if (moved && player.isOnline()) {
                returned(player, message);
            }
        });
    }

    private void returned(Player player, String message) {
        returning.remove(player.getUniqueId());
        forget(player);
        messages.tell(player, message);
    }

    static String format(Station place) {
        return String.join(";", place.id(), place.world(), Double.toString(place.x()), Double.toString(place.y()),
                Double.toString(place.z()), Float.toString(place.yaw()), Float.toString(place.pitch()));
    }

    static Optional<SafeTeleportMover.Target> parse(String saved) {
        var parts = saved.split(";");
        if (parts.length != 7) {
            return Optional.empty();
        }
        try {
            return Optional.of(new SafeTeleportMover.Target(parts[0], parts[1], Double.parseDouble(parts[2]),
                    Double.parseDouble(parts[3]), Double.parseDouble(parts[4]), Float.parseFloat(parts[5]),
                    Float.parseFloat(parts[6])));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }
}
