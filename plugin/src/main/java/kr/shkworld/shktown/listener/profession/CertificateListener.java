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

    @EventHandler(priority = EventPriority.LOWEST)
    public void onUse(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND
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
            player.sendMessage(messages.get("professional.not-your-certificate"));
            return;
        }
        if (!gate.accepting()) {
            player.sendMessage(gate.refusal());
            return;
        }
        if (tasks.busy(player.getUniqueId())) {
            player.sendMessage(messages.get("common.busy"));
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
                    player.sendMessage(messages.get("professional.equipped", "job", profession.name()));
                }
                case SLOTS_FULL -> player.sendMessage(messages.get("professional.slots-short", "count", result.shortage()));
                case HEAD_RESERVED -> player.sendMessage(messages.get("professional.head-reserved"));
                case ALREADY_ACTIVE -> {
                    // 이미 장착된 라이선스의 남은 자격증 (재지급 등): 효력이 없으므로 회수한다.
                    consume(player, profession);
                    player.sendMessage(messages.get("professional.already-equipped", "job", profession.name()));
                }
                case NOT_OWNED -> player.sendMessage(messages.get("professional.not-owned", "job", profession.name()));
                default -> player.sendMessage(messages.get("professional.unavailable"));
            }
        }, () -> player.sendMessage(messages.get("professional.unavailable")));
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
