package kr.shkworld.shktown.command.medical;

import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.medical.MedicalTreatments;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.Objects;

/**
 * {@code /구급 치료수락|치료거절}: 환자가 받은 일반 치료 제안에 답한다 (의료대원 기획서 자, medical.md MEDICAL-REQ-010·020).
 * 채팅 버튼과 치료 제안 화면({@code shk-ems-offer})이 부른다. 명령 이름은 UI 제안({@code /119 <이름>} 신고와 겹치지 않게)이다.
 */
public final class TreatmentCommands implements TabExecutor {
    private static final String ACCEPT = "치료수락";
    private static final String REJECT = "치료거절";

    private final JavaPlugin plugin;
    private final MedicalTreatments treatments;
    private final Messages messages;

    public TreatmentCommands(JavaPlugin plugin, MedicalTreatments treatments, Messages messages) {
        this.plugin = plugin;
        this.treatments = treatments;
        this.messages = messages;
    }

    public void enable() {
        var command = Objects.requireNonNull(plugin.getCommand("구급"), "plugin.yml에 없는 명령: 구급");
        command.setExecutor(this);
        command.setTabCompleter(this);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(messages.get("common.player-only"));
            return true;
        }
        if (args.length == 1 && args[0].equals(ACCEPT)) {
            treatments.accept(player);
        } else if (args.length == 1 && args[0].equals(REJECT)) {
            treatments.reject(player);
        } else {
            player.sendMessage(messages.get("medical.treatment-usage"));
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        return args.length == 1 ? List.of(ACCEPT, REJECT).stream().filter(s -> s.startsWith(args[0])).toList() : List.of();
    }
}
