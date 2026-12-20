package kr.shkworld.shktown.service.workbench;

import kr.shkworld.shktown.core.living.fishing.Stacks;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.storage.WorkbenchCustodyStorage;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;

/**
 * 요리 조리대 투입물의 보관 기록과 반환 (COOK-REQ-010~012의 "취소·종료 시 반환"). 투입물({@link SlotStock})은 플레이어
 * 인벤토리 밖에 있으므로 바뀔 때마다 DB에 남기고, 세션이 끝나면 플레이어에게 돌려준 뒤 기록을 비운다. 접속이 끊긴 채
 * 끝났거나 서버가 비정상 종료했으면 기록이 남아 다음 접속(또는 부활) 때 돌려준다.
 *
 * <p>한 기록을 두 번 돌려주지 않도록 접속 때는 기록을 먼저 비우고({@link WorkbenchCustodyStorage#claim}) 성공한 뒤에만 준다.
 * 접속 직후 반환 확인이 끝나기 전에는 새 투입을 받지 않는다 ({@link #ready}): 새 기록이 돌려줄 옛 기록을 덮지 않게 한다.
 * 메인 스레드에서만 부른다 (DB는 비동기).
 */
final class CustodyJournal {
    private final JavaPlugin plugin;
    private final DataSource database;
    private final WorkbenchTasks tasks;
    private final WorkbenchCustodyStorage storage;
    private final Messages messages;
    private final Set<UUID> ready = new HashSet<>();
    private final Map<UUID, Long> revisions = new HashMap<>();
    /** 아직 끝나지 않은 기록 쓰기 수. 반환 확인은 이것이 0일 때만 한다 (막 비운 기록을 옛 내용으로 읽어 두 번 주지 않게). */
    private final Map<UUID, Integer> writing = new HashMap<>();
    /** 쓰기가 끝나기를 기다리는 반환 확인. */
    private final Map<UUID, Player> waiting = new HashMap<>();
    /** 마지막으로 기록한 투입물 총 개수. 옮긴 방향(칸으로 넣었는지, 칸에서 꺼냈는지)을 가린다. */
    private final Map<UUID, Integer> totals = new HashMap<>();

    CustodyJournal(JavaPlugin plugin, DataSource database, WorkbenchTasks tasks, WorkbenchCustodyStorage storage,
                   Messages messages) {
        this.plugin = plugin;
        this.database = database;
        this.tasks = tasks;
        this.storage = storage;
        this.messages = messages;
    }

    /** 접속 직후 반환 확인이 끝나 새 투입을 받을 수 있는가. */
    boolean ready(UUID playerId) {
        return ready.contains(playerId);
    }

    /** 투입물이 바뀌었다 (조리 주기·반환처럼 칸만 바뀐 경우). */
    void record(UUID playerId, String stationId, List<ItemStack> contents) {
        record(playerId, stationId, contents, false);
    }

    /**
     * 투입물이 바뀌었다: 지금 내용을 기록한다. 직렬화는 여기(메인 스레드)서, 쓰기는 비동기로.
     *
     * <p>{@code moved}(플레이어 인벤토리와 칸 사이로 옮김)이면 플레이어 저장본(.dat)도 맞춘다. 그러지 않으면 다음 자동 저장(최대 5분)
     * 전에 서버가 비정상 종료할 때 넣은 재료가 .dat와 기록 양쪽에 남아 두 번 받는다 (QA 2026-12-20). 두 저장 사이 몇 ms에
     * 죽으면 {@link #release}와 같이 잃는 쪽이 아니라 두 번 받는 쪽으로 남도록 순서를 정한다: 칸으로 넣었으면 기록을 쓴 뒤,
     * 칸에서 꺼냈으면 기록을 쓰기 전에 저장한다.
     */
    void record(UUID playerId, String stationId, List<ItemStack> contents, boolean moved) {
        long revision = nextRevision(playerId);
        byte[] bytes = contents.isEmpty() ? null : ItemStack.serializeItemsAsBytes(contents);
        int total = contents.stream().mapToInt(ItemStack::getAmount).sum();
        Integer before = totals.put(playerId, total);
        boolean takenOut = moved && before != null && total < before;
        boolean putIn = moved && !takenOut;
        if (takenOut) {
            saveInventory(playerId);
        }
        if (!plugin.isEnabled()) { // 종료 중에는 비동기 예약이 거부되므로 바로 쓴다 (반환한 뒤 기록이 남아 두 번 주지 않게)
            try (var c = database.getConnection()) {
                storage.save(c, playerId, stationId, bytes, revision);
                if (putIn) {
                    saveInventory(playerId);
                }
            } catch (SQLException e) {
                plugin.getLogger().log(Level.SEVERE, "요리 투입물 기록 실패(종료 중): player=" + playerId, e);
            }
            return;
        }
        writing.merge(playerId, 1, Integer::sum);
        tasks.async(() -> {
            try (var c = database.getConnection()) {
                return storage.save(c, playerId, stationId, bytes, revision);
            }
        }, saved -> {
            written(playerId);
            if (putIn) {
                saveInventory(playerId);
            }
        }, () -> {
            plugin.getLogger().severe("요리 투입물 기록 실패: player=" + playerId + " (다음 변경 때 다시 기록)");
            written(playerId);
        });
    }

    private void written(UUID playerId) {
        if (writing.merge(playerId, -1, Integer::sum) <= 0) {
            writing.remove(playerId);
            var player = waiting.remove(playerId);
            if (player != null) {
                restore(player);
            }
        }
    }

    /**
     * 세션이 끝났다: 투입물을 비워 돌려준다. 플레이어가 없거나 죽어 있으면 기록을 남겨 다음 접속·부활 때 돌려준다.
     *
     * @param player 돌려받을 플레이어 (접속이 끊겼으면 null)
     */
    void release(Player player, UUID playerId, String stationId, SlotStock stock) {
        stock.onChange(moved -> {});
        if (player == null || !player.isOnline() || player.isDead()) {
            return; // 마지막으로 기록한 내용이 그대로 남는다
        }
        var items = stock.drain();
        if (items.isEmpty()) {
            record(playerId, stationId, List.of());
            return;
        }
        items.forEach(item -> giveOrDrop(player, item));
        player.saveData();
        record(playerId, stationId, List.of());
    }

    /** 접속·부활: 남은 투입물이 있으면 기록을 비운 뒤 돌려준다. 끝나면 새 투입을 받는다. */
    void restore(Player player) {
        var playerId = player.getUniqueId();
        ready.remove(playerId);
        if (writing.containsKey(playerId)) {
            waiting.put(playerId, player);
            return;
        }
        tasks.async(() -> {
            try (var c = database.getConnection()) {
                var saved = storage.find(c, playerId);
                if (saved.isEmpty() || !storage.claim(c, playerId, saved.get().revision())) {
                    return java.util.Optional.<WorkbenchCustodyStorage.Saved>empty();
                }
                return saved;
            }
        }, saved -> {
            if (saved.isEmpty()) {
                if (player.isOnline()) {
                    ready.add(playerId);
                }
                return;
            }
            var items = java.util.Arrays.stream(ItemStack.deserializeItemsFromBytes(saved.get().contents()))
                    .filter(item -> item != null && !item.isEmpty()).toList();
            if (!player.isOnline() || player.isDead()) {
                record(playerId, saved.get().stationId(), items); // 비운 기록을 되살려 다음 접속·부활 때 돌려준다
                return;
            }
            items.forEach(item -> giveOrDrop(player, item));
            player.saveData();
            player.sendMessage(messages.get("workbench.custody.returned"));
            plugin.getLogger().info("요리 투입물 반환: player=" + playerId + ", station=" + saved.get().stationId()
                    + ", " + items.size() + "묶음");
            ready.add(playerId);
        }, () -> plugin.getLogger().severe("요리 투입물 반환 확인 실패: player=" + playerId + " (재접속 때 다시 확인, 그동안 투입 불가)"));
    }

    void quit(UUID playerId) {
        ready.remove(playerId);
        waiting.remove(playerId);
        totals.remove(playerId);
    }

    /** 접속 중이고 살아 있으면 플레이어 저장본(.dat)을 지금 쓴다. 죽어 있으면 부활·퇴장 때 Paper가 저장한다. */
    private void saveInventory(UUID playerId) {
        var player = plugin.getServer().getPlayer(playerId);
        if (player != null && player.isOnline() && !player.isDead()) {
            player.saveData();
        }
    }

    /** 인벤토리에 넣고 남으면 발밑에 이 플레이어만 주울 수 있게 떨어뜨린다. */
    private static void giveOrDrop(Player player, ItemStack item) {
        var parts = Stacks.split(item.getAmount(), Math.max(1, item.getMaxStackSize())).stream()
                .map(amount -> {
                    var part = item.clone();
                    part.setAmount(amount);
                    return part;
                })
                .toArray(ItemStack[]::new);
        for (var left : player.getInventory().addItem(parts).values()) {
            player.getWorld().dropItem(player.getLocation(), left, drop -> drop.setOwner(player.getUniqueId()));
        }
    }

    /** 서버를 다시 켜도 줄지 않는 증가값 (밀리초 시각과 직전 값 + 1 중 큰 것). */
    private long nextRevision(UUID playerId) {
        long next = Math.max(System.currentTimeMillis(), revisions.getOrDefault(playerId, 0L) + 1);
        revisions.put(playerId, next);
        return next;
    }
}
