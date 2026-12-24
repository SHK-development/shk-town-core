package kr.shkworld.shktown.listener.credit;

import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.credit.CreditCards;
import kr.shkworld.shktown.core.credit.CreditTypes.Kind;
import kr.shkworld.shktown.core.credit.CreditTypes.Result;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.credit.CreditStorage;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * 크레딧 카드 사용 (T-CORE-031, 「경제/크레딧」 기획서): 카드를 들고 우클릭하면 1개를 소모하고 CD를 지급한다.
 *
 * <p>한 번만 지급 (PM 2026-12-16):
 * <ol>
 *   <li>메인 스레드 한 틱 안에서 손의 카드를 확인하고 1개를 빼고 저장한다({@code saveData}). 인벤토리를 옮기거나 접속을
 *       끊어도 이미 뺀 뒤다. 같은 플레이어의 사용은 하나씩만 진행한다.</li>
 *   <li>비동기로 장부에 지급한다. 참조 {@code card:<UUID>}는 지갑마다 한 번만 반영된다(UNIQUE). 결과가 실패로 돌아오면
 *       같은 참조로 한 번 더 시도한다: 앞 시도가 실제로는 반영됐으면 DUPLICATE로 확인되고 두 번 주지 않는다.</li>
 *   <li>두 번 모두 실패하면 반영 여부를 알 수 없으므로 카드를 돌려주지 않고 SEVERE로 참조를 남긴다(보류, 운영진이
 *       {@code /shkcredit log}로 확인해 없으면 지급). 카드를 돌려주면 이중 지급이 될 수 있기 때문이다.</li>
 * </ol>
 * 1과 2 사이에 서버가 강제 종료되면 카드는 빠지고 CD는 없다(밀리초 구간). 시작 로그의 참조로 확인해 보정한다.
 */
public final class CreditCardListener implements Listener {
    public static final String ACTOR = "card";

    private final JavaPlugin plugin;
    private final CreditStorage credits;
    private final PlayerTasks tasks;
    private CreditCards cards;
    private final ServiceGate gate;
    private final Messages messages;
    /** 사용 처리 중인 플레이어 (메인 스레드 전용). */
    private final Set<UUID> using = new HashSet<>();

    public CreditCardListener(JavaPlugin plugin, CreditStorage credits, PlayerTasks tasks, CreditCards cards, ServiceGate gate,
                              Messages messages) {
        this.plugin = plugin;
        this.credits = credits;
        this.tasks = tasks;
        this.cards = cards;
        this.gate = gate;
        this.messages = messages;
    }

    /** 다시 읽은 {@code credit.cards}로 바꾼다. 비어 있으면 카드를 쓸 수 없다. 메인 스레드. */
    public void reload(CreditCards cards) {
        this.cards = cards;
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onUse(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        // 다른 기능(기절 중 아이템 사용 차단, 보호 구역 등)이 아이템 사용을 막았으면 쓰지 않는다 (QA L1).
        // 허공 우클릭은 기본으로 cancelled=true로 오므로 isCancelled가 아니라 useItemInHand를 본다.
        if (event.useItemInHand() == org.bukkit.event.Event.Result.DENY) {
            return;
        }
        var hand = event.getHand();
        if (hand != EquipmentSlot.HAND && hand != EquipmentSlot.OFF_HAND) {
            return;
        }
        var player = event.getPlayer();
        var inventory = player.getInventory();
        var item = inventory.getItem(hand);
        var cardId = CustomItems.id(item);
        var amount = cards.amount(cardId);
        if (amount.isEmpty()) {
            return;
        }
        // 카드는 블록·아이템 사용으로 이어지지 않는다 (설치·다른 상호작용 방지)
        event.setCancelled(true);
        var id = player.getUniqueId();
        if (!gate.accepting()) {
            messages.show(player, gate.refusal());
            return;
        }
        if (!using.add(id)) {
            messages.send(player, "credit.card-busy");
            return;
        }
        // 1. 같은 틱 안에서 확인한 그 칸에서 1개를 빼고 저장한다
        item.setAmount(item.getAmount() - 1);
        inventory.setItem(hand, item.getAmount() > 0 ? item : null);
        player.saveData();
        var ref = "card:" + UUID.randomUUID();
        long cd = amount.getAsLong();
        plugin.getLogger().info("[크레딧 카드] 사용 시작: player=" + id + ", card=" + cardId + ", cd=" + cd + ", ref=" + ref);
        grant(id, cardId, cd, ref, true);
    }

    /** 2. 장부 지급. 실패하면 같은 참조로 한 번 더 (앞 시도가 반영됐으면 DUPLICATE). */
    private void grant(UUID id, String cardId, long cd, String ref, boolean retry) {
        tasks.run(id, connection -> JdbcTransaction.run(connection, c -> credits.grant(c, id, cd, Kind.GRANT, ref, ACTOR,
                cardId, System.currentTimeMillis())), result -> done(id, cardId, cd, ref, result), () -> {
            if (retry) {
                plugin.getLogger().warning("[크레딧 카드] 지급 실패, 같은 참조로 다시 시도: player=" + id + ", ref=" + ref);
                grant(id, cardId, cd, ref, false);
                return;
            }
            using.remove(id);
            // 3. 반영 여부 불명: 카드를 돌려주지 않는다 (이중 지급 방지)
            plugin.getLogger().severe("[크레딧 카드] 지급 확인 실패(보류, 수동 확인 필요): player=" + id + ", card=" + cardId
                    + ", cd=" + cd + ", ref=" + ref + " — /shkcredit log로 ref가 없으면 지급하세요");
            var player = plugin.getServer().getPlayer(id);
            if (player != null) {
                messages.tellPayment(player, ref, "credit.card-pending");
            }
        });
    }

    private void done(UUID id, String cardId, long cd, String ref, Result result) {
        using.remove(id);
        // APPLIED·DUPLICATE 모두 이 참조로 한 번 반영된 상태다 (DUPLICATE는 재시도 전 시도가 이미 반영된 경우)
        plugin.getLogger().info("[크레딧 카드] 지급: player=" + id + ", card=" + cardId + ", cd=" + cd + ", ref=" + ref
                + ", " + result.outcome() + ", 잔액=" + result.balance());
        notify(id, messages.get("credit.card-used", "card", CustomItems.displayName(cardId),
                "amount", String.format("%,d", cd), "balance", String.format("%,d", result.balance())));
    }

    private void notify(UUID id, net.kyori.adventure.text.Component message) {
        Player player = plugin.getServer().getPlayer(id);
        if (player != null) {
            messages.show(player, message);
        }
    }
}
