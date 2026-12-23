package kr.shkworld.shktown.listener.profession;

import kr.shkworld.shktown.config.profession.ProfessionConfig;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.license.ProfessionalLicenseService;
import kr.shkworld.shktown.service.profession.Certificates;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 자격증 우클릭 장착 (공통 라이센스 §3.다). 장착 판정은 DB(슬롯 행 잠금)에서 하고, <b>장착에 성공했을 때만</b> 자격증을
 * 하나 회수한다. 슬롯이 부족하면 자격증을 그대로 두고 부족한 칸수를 알린다.
 */
public final class CertificateListener implements Listener {
    private final JavaPlugin plugin;
    private final Certificates certificates;
    private final ProfessionalLicenseService licenses;
    private final PlayerTasks tasks;
    private final ServiceGate gate;
    private final Messages messages;

    public CertificateListener(JavaPlugin plugin, Certificates certificates, ProfessionalLicenseService licenses,
                               PlayerTasks tasks, ServiceGate gate, Messages messages) {
        this.plugin = plugin;
        this.certificates = certificates;
        this.licenses = licenses;
        this.tasks = tasks;
        this.gate = gate;
        this.messages = messages;
    }

    /** 버스·택시 안이나 기절한 동안처럼 다른 기능이 아이템 사용을 막았으면 쓰지 않는다. */
    @EventHandler(priority = EventPriority.HIGH)
    public void onUse(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND || event.useItemInHand() == Event.Result.DENY
                || (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK)) {
            return;
        }
        var player = event.getPlayer();
        var item = player.getInventory().getItemInMainHand();
        var profession = certificates.profession(item).orElse(null);
        if (profession == null) {
            return;
        }
        event.setUseItemInHand(Event.Result.DENY);
        event.setUseInteractedBlock(Event.Result.DENY);
        if (!Certificates.ownedBy(item, player.getUniqueId())) {
            messages.send(player, "professional.not-your-certificate");
            return;
        }
        if (!gate.accepting()) {
            messages.show(player, gate.refusal());
            return;
        }
        if (tasks.busy(player.getUniqueId())) {
            messages.send(player, "common.busy");
            return;
        }
        var id = player.getUniqueId();
        tasks.runSelfConnecting(id, () -> licenses.equip(id, profession.license()), result -> {
            if (!player.isOnline()) {
                return;
            }
            switch (result.result()) {
                case ACTIVATED -> {
                    consume(player, profession);
                    plugin.getLogger().info("전문 라이센스 장착: player=" + id + ", license=" + profession.license().getId());
                    messages.send(player, "professional.equipped", "job", profession.name());
                }
                case SLOTS_FULL -> messages.send(player, "professional.slots-short", "count", result.shortage());
                case HEAD_RESERVED -> messages.send(player, "professional.head-reserved");
                case ALREADY_ACTIVE -> {
                    // 이미 장착된 라이선스의 남은 자격증 (재지급 등): 효력이 없으므로 회수한다.
                    consume(player, profession);
                    messages.send(player, "professional.already-equipped", "job", profession.name());
                }
                case NOT_OWNED -> messages.send(player, "professional.not-owned", "job", profession.name());
                default -> messages.send(player, "professional.unavailable");
            }
        }, () -> messages.send(player, "professional.unavailable"));
    }

    /** 같은 직업의 내 자격증 하나를 회수한다 (손에서 옮겼어도 인벤토리에서 찾는다). */
    private void consume(Player player, ProfessionConfig profession) {
        var contents = player.getInventory().getStorageContents();
        for (int slot = 0; slot < contents.length; slot++) {
            var stack = contents[slot];
            if (stack != null && profession.certificateItem().equals(CustomItems.id(stack))
                    && Certificates.ownedBy(stack, player.getUniqueId())) {
                stack.setAmount(stack.getAmount() - 1);
                player.getInventory().setItem(slot, stack.getAmount() <= 0 ? null : stack);
                player.saveData();
                return;
            }
        }
        plugin.getLogger().warning("장착 후 회수할 자격증을 찾지 못함: player=" + player.getUniqueId() + ", license="
                + profession.license().getId());
    }
}
