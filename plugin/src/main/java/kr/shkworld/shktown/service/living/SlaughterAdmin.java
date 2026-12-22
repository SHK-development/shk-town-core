package kr.shkworld.shktown.service.living;

import kr.shkworld.shktown.config.time.TimeSettings;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.living.slaughter.SlaughterRules;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.living.SlaughterStorage;
import kr.shkworld.shktown.service.audit.AdminAudit;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;


/** 도축장 운영 명령 ({@code /도축장관리}). 세션 상태와 무관하므로 {@link SlaughterModule}과 따로 둔다. */
public final class SlaughterAdmin {
    /** 운영진 도전권 지급 한 번의 최대 수량 (오타 방지). */
    static final int MAX_GRANT = 100;

    private final JavaPlugin plugin;
    private volatile SlaughterRules rules;
    private final SlaughterStorage storage;
    private final PlayerTasks tasks;
    private final ServiceGate gate;
    private final Messages messages;
    private final AdminAudit audit;

    /** 다시 읽은 규칙으로 바꾼다. */
    public void rules(SlaughterRules rules) {
        this.rules = rules;
    }

    public SlaughterAdmin(JavaPlugin plugin, SlaughterRules rules, SlaughterStorage storage, PlayerTasks tasks,
                          ServiceGate gate, Messages messages, AdminAudit audit) {
        this.audit = audit;
        this.plugin = plugin;
        this.rules = rules;
        this.storage = storage;
        this.tasks = tasks;
        this.gate = gate;
        this.messages = messages;
    }

    /**
     * 끝에 사유를 받는다 (POL-101, operations.md 8.2).
     * /도축장관리 도전권지급 <플레이어> <수량> <사유...> (추가 도전권 아이템을 가방에 직접 지급한다, SLTITEM-REQ-007·009.
     * 접속 중인 플레이어만 받고, 가방 공간이 모자라면 지급하지 않고 알린다. 지급·거절 모두 로그를 남긴다),
     * /도축장관리 입장초기화 <플레이어> <사유...> (오늘 입장 사용 횟수만 0으로. 검수·운영 보정용, 개발자 2026-12-09).
     */
    public void command(CommandSender sender, String[] args) {
        if (!sender.hasPermission("shktown.slaughter.admin")) {
            messages.send(sender, "common.no-permission");
            return;
        }
        if (!gate.accepting()) {
            sender.sendMessage(gate.refusal());
            return;
        }
        boolean reset = args.length >= 2 && args[0].equals("입장초기화");
        if (!reset && (args.length < 3 || !args[0].equals("도전권지급"))) {
            messages.send(sender, "living.slaughter.admin-usage");
            return;
        }
        var target = plugin.getServer().getOfflinePlayerIfCached(args[1]);
        if (target == null) {
            messages.send(sender, "living.slaughter.admin-unknown-player", "player", args[1]);
            return;
        }
        var request = audit.request(sender, reset ? "slaughter.reset" : "slaughter.grant", args, reset ? 2 : 3);
        if (request == null) {
            return;
        }
        if (reset) {
            resetEntries(sender, target, request);
            return;
        }
        int amount;
        try {
            amount = Integer.parseInt(args[2]);
        } catch (NumberFormatException error) {
            amount = 0;
        }
        if (amount < 1 || amount > MAX_GRANT) {
            messages.send(sender, "living.slaughter.ticket-amount", "max", MAX_GRANT);
            return;
        }
        var id = target.getUniqueId();
        var online = target.getPlayer();
        if (online == null) {
            messages.send(sender, "living.slaughter.admin-offline", "player", args[1]);
            return;
        }
        if (!SlaughterExtraTickets.hasRoom(online, amount)) {
            plugin.getLogger().warning("도축 추가 도전권 지급 거절(공간 부족): by=" + sender.getName() + ", player=" + id
                    + ", amount=" + amount);
            messages.send(sender, "living.slaughter.admin-no-space", "player", args[1], "amount", amount);
            return;
        }
        int before = SlaughterExtraTickets.owned(online);
        int dropped = SlaughterExtraTickets.give(online, amount);
        online.saveData();
        audit.recordAsync(request.done(id, online.getName(), "추가 도전권 " + amount + "장 지급"
                + (dropped > 0 ? " (바닥에 " + dropped + "장)" : ""), before + "장",
                SlaughterExtraTickets.owned(online) + "장"));
        messages.send(sender, "living.slaughter.admin-granted", "player", args[1], "amount", amount,
                "have", SlaughterExtraTickets.owned(online));
        messages.send(online, "living.slaughter.passes-received", "amount", amount);
    }

    private void resetEntries(CommandSender sender, OfflinePlayer target, AdminAudit.Request request) {
        var id = target.getUniqueId();
        String name = target.getName() != null ? target.getName() : id.toString();
        long day = TimeSettings.slaughterPeriod(java.time.Instant.now(), rules.zone());
        tasks.run(id, connection -> JdbcTransaction.run(connection, c -> {
            int before = storage.resetEntries(c, id, day);
            audit.record(c, request.done(id, name, java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochSecond(day), rules.zone())
                    + " 기간 입장 횟수 초기화", before + "회", "0회"));
            return before;
        }), before -> {
            messages.send(sender, "living.slaughter.admin-entries-reset", "player", name, "before", before);
        }, () -> messages.send(sender, "living.slaughter.unavailable"));
    }
}
