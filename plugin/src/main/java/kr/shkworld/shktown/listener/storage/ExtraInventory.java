package kr.shkworld.shktown.listener.storage;

import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.gift.GiftStorage;
import kr.shkworld.shktown.persistence.storage.ExtraInventoryStorage;
import kr.shkworld.shktown.task.PlayerTasks;
import net.kyori.adventure.text.Component;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 추가 인벤토리 (크레딧 기획서 §3.다, 확정). 기본 인벤토리와 별개의 본인 전용 공간으로, 확장권을 쓸 때마다 줄이 영구로 늘어
 * 최대 6줄(54칸)이다. 저장 규칙은 {@link PersonalVault}.
 *
 * <ul>
 *   <li>확장권({@code extra-inventory.tickets}: 아이템 ID → 줄 수)을 손에 들고 우클릭하면 1개를 쓰고 줄을 늘린다
 *       (§3.다.c 나 "1개 소모", b 나 "영구적으로 확장"). 합계가 6줄을 넘으면 쓰지 않는다(c 라). 확장권 자체는 거래할 수 있다.</li>
 *   <li>여는 곳: {@code /가방} (폰 버튼이 부른다). 기획서에 정해진 곳이 없어 임시다 (EXTRA-INV-OPEN-001).</li>
 *   <li>[의료]·경찰 장비 등은 넣을 수 없다 (설정 ID 목록, 의료대원 타.③·경찰 장비 보관 제한). 여기 둔 의료보험은 사망 때 쓰이지
 *       않는다(§3.마.e 나): 보험은 기본 인벤토리만 본다({@code LifeInsurance}).</li>
 * </ul>
 * 값: {@code %shktown_extrainv_rows%}(열린 줄 수), {@code extrainv_max}(6), {@code extrainv_slots}(칸 수).
 */
public final class ExtraInventory extends PersonalVault {
    private final ExtraInventoryStorage storage;
    /** 확장권을 돌려줄 때 플레이어가 나가 있으면 선물함으로 보낸다. */
    private final GiftStorage gifts;
    /** 확장권 아이템 ID → 늘리는 줄 수. */
    private Map<String, Integer> tickets;
    private final PlayerTasks tasks;
    /** 확장권 처리 중인 플레이어 (연타 방지, 메인 스레드). */
    private final Set<UUID> using = new HashSet<>();
    /** 열린 줄 수 캐시 (자리표시자용, 메인 스레드에서 쓰고 아무 스레드에서 읽는다). */
    private final Map<UUID, Integer> rows = new java.util.concurrent.ConcurrentHashMap<>();

    public ExtraInventory(JavaPlugin plugin, DataSource database, ExtraInventoryStorage storage, GiftStorage gifts,
                          PlayerTasks tasks, ServiceGate gate, Messages messages, Set<String> blocked,
                          Map<String, Integer> tickets) {
        super(plugin, database, tasks, gate, messages, blocked);
        this.storage = storage;
        this.gifts = gifts;
        this.tasks = tasks;
        this.tickets = checkedTickets(tickets);
    }

    /** 줄 수가 범위를 벗어난 확장권이 있으면 예외. */
    public static Map<String, Integer> checkedTickets(Map<String, Integer> tickets) {
        tickets.values().forEach(value -> {
            if (value < 1 || value > ExtraInventoryStorage.MAX_ROWS) {
                throw new IllegalArgumentException("확장권 줄 수는 1~" + ExtraInventoryStorage.MAX_ROWS + "입니다: " + value);
            }
        });
        return Map.copyOf(tickets);
    }

    /** 확장권 목록을 바꾼다 (설정 다시 읽기). 이미 늘린 줄은 그대로다. */
    public void tickets(Map<String, Integer> tickets) {
        this.tickets = checkedTickets(tickets);
    }

    @Override
    public void enable() {
        super.enable();
        Objects.requireNonNull(plugin.getCommand("가방"), "plugin.yml에 없는 명령: 가방").setExecutor((sender, command, label, args) -> {
            if (sender instanceof Player player) {
                open(player);
            } else {
                messages.send(sender, "common.player-only");
            }
            return true;
        });
    }

    // ---------------------------------------------------------------- 확장권

    /** 버스·택시 안이나 기절한 동안처럼 다른 기능이 아이템 사용을 막았으면 쓰지 않는다. */
    @EventHandler(priority = EventPriority.HIGH)
    public void onUseTicket(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND || event.useItemInHand() == Event.Result.DENY
                || event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        var player = event.getPlayer();
        var hand = player.getInventory().getItemInMainHand();
        var add = hand.isEmpty() ? null : tickets.get(CustomItems.id(hand));
        if (add == null) {
            return;
        }
        event.setCancelled(true);
        var id = player.getUniqueId();
        if (!using.add(id)) {
            return;
        }
        // 같은 틱에 1개를 빼고 저장한 뒤 DB에서 줄을 늘린다. 늘리지 못하면 돌려준다 (크레딧 카드와 같은 순서).
        var ticketId = CustomItems.id(hand);
        hand.setAmount(hand.getAmount() - 1);
        player.getInventory().setItemInMainHand(hand.getAmount() <= 0 ? null : hand);
        player.saveData();
        tasks.run(id, c -> JdbcTransaction.run(c, tx -> storage.expand(tx, id, add)), result -> {
            using.remove(id);
            if (result.isPresent()) {
                rows.put(id, result.getAsInt());
                plugin.getLogger().info("추가 인벤토리 확장: " + id + " +" + add + "줄 → " + result.getAsInt() + "줄 (" + ticketId + ")");
                message(id, messages.get("extra-inventory.expanded", "add", add, "rows", result.getAsInt(),
                        "max", ExtraInventoryStorage.MAX_ROWS));
            } else {
                giveBack(id, ticketId);
                message(id, messages.get("extra-inventory.too-many", "add", add, "max", ExtraInventoryStorage.MAX_ROWS));
            }
        }, () -> {
            using.remove(id);
            giveBack(id, ticketId);
            message(id, messages.get("extra-inventory.use-failed"));
        });
    }

    private void giveBack(UUID id, String ticketId) {
        var player = plugin.getServer().getPlayer(id);
        if (player == null) {
            // 나가 있으면 선물함으로 (QA 2026-12-17). 그것도 실패하면 운영진이 지급하도록 로그를 남긴다.
            tasks.run(id, c -> gifts.create(c, id, ticketId, 1, "추가 인벤토리 확장권 반환", "extra-inventory",
                    System.currentTimeMillis(), null),
                    giftId -> plugin.getLogger().info("추가 인벤토리 확장권을 선물함으로 돌려줌: " + id + " " + ticketId),
                    () -> plugin.getLogger().severe("추가 인벤토리 확장권을 돌려주지 못했습니다 (접속 종료, 선물함 실패, 수동 지급 필요): "
                            + id + " " + ticketId));
            return;
        }
        int dropped = CustomItems.give(player, CustomItems.create(ticketId, 1));
        if (dropped > 0) {
            plugin.getLogger().warning("추가 인벤토리 확장권 반환 중 공간 부족 (발밑에 드롭): " + id);
        }
        player.saveData();
    }

    private void message(UUID id, Component text) {
        var player = plugin.getServer().getPlayer(id);
        if (player != null) {
            messages.show(player, text);
        }
    }

    // ---------------------------------------------------------------- PersonalVault

    @Override
    protected Access read(Connection c, UUID player, boolean needBox) throws SQLException {
        int open = storage.rows(c, player);
        var box = needBox ? storage.contents(c, player).map(saved -> new Box(saved.contents(), saved.revision()))
                : Optional.<Box>empty();
        plugin.getServer().getScheduler().runTask(plugin, () -> rows.put(player, open));
        return new Access(open > 0, open * 9, box);
    }

    @Override
    protected boolean save(Connection c, UUID player, byte[] contents, long revision) throws SQLException {
        return storage.save(c, player, contents, revision);
    }

    @Override
    protected Component title() {
        return messages.get("extra-inventory.title");
    }

    @Override
    protected void denied(Player player) {
        messages.send(player, "extra-inventory.none");
    }

    @Override
    protected void unavailable(Player player) {
        messages.send(player, "extra-inventory.unavailable");
    }

    @Override
    protected void blockedNotice(Player player) {
        player.sendActionBar(messages.get("extra-inventory.blocked-item"));
    }

    @Override
    protected String label() {
        return "추가 인벤토리";
    }

    /**
     * 폰 값. params 전체 ({@code extrainv_...}). 줄 수는 접속 뒤 한 번 열거나 확장해야 알 수 있어, 모르면 접속 때 읽어 둔다.
     * 모르는 키는 null.
     */
    public String placeholder(OfflinePlayer player, String params) {
        var key = params.substring("extrainv_".length());
        if (key.equals("max")) {
            return String.valueOf(ExtraInventoryStorage.MAX_ROWS);
        }
        var known = rows.get(player.getUniqueId());
        return switch (key) {
            case "rows" -> known == null ? "" : String.valueOf(known);
            case "slots" -> known == null ? "" : String.valueOf(known * 9);
            default -> null;
        };
    }

    /** 접속 때 줄 수를 읽어 둔다 (자리표시자용). */
    @EventHandler
    public void onJoin(org.bukkit.event.player.PlayerJoinEvent event) {
        var id = event.getPlayer().getUniqueId();
        tasks.run(id, c -> storage.rows(c, id), open -> rows.put(id, open), () -> { });
    }

    @EventHandler
    public void onQuit(org.bukkit.event.player.PlayerQuitEvent event) {
        rows.remove(event.getPlayer().getUniqueId());
    }
}
