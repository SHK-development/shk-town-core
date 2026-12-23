package kr.shkworld.shktown.command.equipment;

import kr.shkworld.shktown.config.equipment.EquipmentConfig;
import kr.shkworld.shktown.core.equipment.EquipSlot;
import kr.shkworld.shktown.core.equipment.EquipmentState;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.listener.equipment.CombatGear;
import kr.shkworld.shktown.listener.equipment.EquipmentMenu;
import kr.shkworld.shktown.listener.equipment.LookMenu;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.audit.AdminAudit;
import kr.shkworld.shktown.service.equipment.EquipmentService;
import kr.shkworld.shktown.service.equipment.LookService;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Collectors;

/** 플레이어 {@code /장비}와 운영진 {@code /shkequip}. 운영진 명령은 접속 중인 플레이어만 대상으로 한다 (장비가 플레이어 파일에 있다). */
public final class EquipmentCommands {
    public static final String ADMIN = "shktown.equipment.admin";

    private final JavaPlugin plugin;
    private final Messages messages;
    private final EquipmentService equipment;
    private final EquipmentMenu menu;
    private final LookService looks;
    private final LookMenu lookMenu;
    private final CombatGear combat;
    private final AdminAudit audit;

    public EquipmentCommands(JavaPlugin plugin, Messages messages, EquipmentService equipment, EquipmentMenu menu,
                             LookService looks, LookMenu lookMenu, CombatGear combat, AdminAudit audit) {
        this.plugin = plugin;
        this.messages = messages;
        this.equipment = equipment;
        this.menu = menu;
        this.looks = looks;
        this.lookMenu = lookMenu;
        this.combat = combat;
        this.audit = audit;
    }

    public void enable() {
        Objects.requireNonNull(plugin.getCommand("장비"), "plugin.yml에 없는 명령: 장비").setExecutor(this::player);
        Objects.requireNonNull(plugin.getCommand("shkequip"), "plugin.yml에 없는 명령: shkequip").setExecutor(this::admin);
    }

    private boolean player(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "common.player-only");
            return true;
        }
        if (combat.refuses(player)) {
            return true;
        }
        if (args.length == 0) {
            menu.open(player);
        } else if (args.length == 1 && args[0].equals("외형")) {
            lookMenu.open(player);
        } else if (args.length == 1 && args[0].equals("착용")) {
            menu.equip(player, player.getInventory().getHeldItemSlot());
        } else if (args.length >= 2 && args[0].equals("해제")) {
            var name = String.join(" ", Arrays.copyOfRange(args, 1, args.length));
            var slot = Arrays.stream(EquipSlot.values()).filter(value -> value.label().equals(name)).findFirst();
            if (slot.isEmpty()) {
                messages.send(player, "equipment.usage");
            } else {
                menu.unequip(player, slot.get());
            }
        } else {
            messages.send(player, "equipment.usage");
        }
        return true;
    }

    private boolean admin(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission(ADMIN)) {
            messages.send(sender, "common.no-permission");
            return true;
        }
        if (args.length < 2) {
            return false;
        }
        var target = plugin.getServer().getPlayerExact(args[1]);
        if (target == null) {
            sender.sendMessage("접속 중인 플레이어가 아닙니다: " + args[1]);
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "show" -> show(sender, target);
            case "give" -> {
                return give(sender, target, args);
            }
            case "durability" -> {
                return durability(sender, target, args);
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    private void show(CommandSender sender, Player target) {
        sender.sendMessage(target.getName() + "의 착용 장비 (우편 " + equipment.mailCount(target) + "개)");
        for (var worn : equipment.worn(target)) {
            sender.sendMessage("- " + EquipmentService.labels(worn.slots()) + ": " + CustomItems.id(worn.item())
                    + (worn.gear() == null ? " (장비 목록에 없음)" : " " + describe(worn.gear().state())));
        }
        for (int number = 1; number <= EquipmentConfig.PRESETS; number++) {
            var kept = equipment.preset(target, number);
            if (number != equipment.preset(target) && !kept.isEmpty()) {
                sender.sendMessage("프리셋 " + number + "번: " + kept.stream().map(CustomItems::id).collect(Collectors.joining(", ")));
            }
        }
        for (var look : looks.looks(target)) {
            sender.sendMessage("- 외형 " + EquipmentService.labels(look.slots()) + ": " + CustomItems.id(look.item()));
        }
        looks.describe(target).forEach(line -> sender.sendMessage("- 보이는 모습 " + line));
        for (var slot : equipment.unreadable(target)) {
            sender.sendMessage("- " + slot.label() + ": 읽지 못함 (서버 로그 확인, 원본은 남아 있음)");
        }
    }

    private static String describe(EquipmentState state) {
        return state.durability() + "/" + state.max()
                + (state.enchant() == null ? "" : " 인첸트 " + state.enchant().id())
                + (state.mod() == null ? "" : " 개조 " + state.mod().id());
    }

    private boolean give(CommandSender sender, Player target, String[] args) {
        if (args.length < 4) {
            return false;
        }
        if (!equipment.config().items().containsKey(args[2])) {
            sender.sendMessage("equipment.yml의 장비 품목이 아닙니다: " + args[2]);
            return true;
        }
        var request = audit.request(sender, "equipment.give", args, 3);
        if (request == null) {
            return true;
        }
        equipment.give(target, CustomItems.create(args[2], 1));
        audit.recordAsync(request.done(target.getUniqueId(), target.getName(), "장비 지급 " + args[2], null, null));
        sender.sendMessage(target.getName() + "에게 장비를 지급했습니다: " + args[2]);
        return true;
    }

    /** 손에 든 장비의 내구도를 정한다 (복구·문의 처리용). */
    private boolean durability(CommandSender sender, Player target, String[] args) {
        if (args.length < 5 || !args[2].matches("\\d{1,3}") || !args[3].matches("\\d{1,3}")) {
            return false;
        }
        int now = Integer.parseInt(args[2]);
        int max = Integer.parseInt(args[3]);
        int slot = target.getInventory().getHeldItemSlot();
        var item = target.getInventory().getItem(slot);
        var gear = equipment.read(item).orElse(null);
        if (gear == null || !gear.type().durable() || item.getAmount() != 1) {
            sender.sendMessage("손에 내구도가 있는 장비를 한 개만 들고 있어야 합니다: " + target.getName());
            return true;
        }
        if (max < 1 || max > EquipmentState.NEW_DURABILITY || now > max) {
            sender.sendMessage("최대 내구도는 1~" + EquipmentState.NEW_DURABILITY + ", 내구도는 0~최대여야 합니다.");
            return true;
        }
        var request = audit.request(sender, "equipment.durability", args, 4);
        if (request == null) {
            return true;
        }
        var before = gear.state();
        equipment.update(target, slot, gear.with(new EquipmentState(now, max, before.enchant(), before.mod())));
        audit.recordAsync(request.done(target.getUniqueId(), target.getName(), "장비 내구도 " + gear.type().itemId(),
                before.durability() + "/" + before.max(), now + "/" + max));
        sender.sendMessage("장비 내구도를 바꿨습니다: " + now + "/" + max);
        return true;
    }
}
