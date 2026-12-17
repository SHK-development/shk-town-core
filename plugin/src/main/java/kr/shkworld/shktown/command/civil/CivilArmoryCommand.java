package kr.shkworld.shktown.command.civil;

import kr.shkworld.shktown.config.civil.CivilConfig;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.civil.CivilArmory;
import kr.shkworld.shktown.service.civil.CivilService;
import org.bukkit.entity.Player;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * {@code /공무 비상무기고 [개방|폐쇄|기록]} (CIVIL-REQ-028, 이름은 [임시값]). 인자 없이 쓰면 지금 상태. 개방·폐쇄는 치안정감 이상,
 * 기록 열람은 경찰청장. 공무직 소속 확인은 {@link CivilCommands}가 한다.
 */
public final class CivilArmoryCommand implements CivilCommands.Extension {
    private static final List<String> ACTIONS = List.of("개방", "폐쇄", "기록");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(CivilConfig.ZONE);
    /** 기록 열람에 보이는 가장 나중 기록 수. */
    private static final int LOG_LINES = 10;

    private final CivilService service;
    private final CivilArmory armory;
    private final Messages messages;

    public CivilArmoryCommand(CivilService service, CivilArmory armory, Messages messages) {
        this.service = service;
        this.armory = armory;
        this.messages = messages;
    }

    @Override
    public void run(Player player, String[] args) {
        var me = service.session(player.getUniqueId()).orElse(null);
        if (me == null || !me.agency().id().equals(armory.agency())) {
            player.sendMessage(messages.get("civil.armory.not-police"));
            return;
        }
        var action = args.length < 2 ? "" : args[1];
        switch (action) {
            case "개방", "폐쇄" -> change(player, me, action.equals("개방"));
            case "기록" -> log(player, me);
            default -> player.sendMessage(messages.get("civil.armory.state", "state", armory.open() ? "개방" : "폐쇄",
                    "level", armory.currentLevel().isEmpty() ? "-" : armory.currentLevel()));
        }
    }

    private void change(Player player, CivilService.Session me, boolean open) {
        switch (armory.check(me, open)) {
            case NONE -> armory.change(player, me, open, () -> player.sendMessage(messages.get("civil.unavailable")));
            case NOT_POLICE -> player.sendMessage(messages.get("civil.armory.not-police"));
            case RANK -> player.sendMessage(messages.get("civil.armory.rank"));
            case NOT_EMERGENCY -> player.sendMessage(messages.get("civil.armory.not-emergency",
                    "required", armory.requiredLevelName()));
            case ALREADY -> player.sendMessage(messages.get(open ? "civil.armory.already-open" : "civil.armory.already-closed"));
            case BUSY -> player.sendMessage(messages.get("civil.armory.busy"));
        }
    }

    private void log(Player player, CivilService.Session me) {
        if (!armory.mayViewLog(me)) {
            player.sendMessage(messages.get("civil.head-only"));
            return;
        }
        armory.log(player.getUniqueId(), LOG_LINES, entries -> {
            if (entries.isEmpty()) {
                player.sendMessage(messages.get("civil.armory.log-empty"));
                return;
            }
            player.sendMessage(messages.get("civil.armory.log-header", "count", entries.size()));
            for (var entry : entries) {
                player.sendMessage(messages.get("civil.armory.log-line", "time", TIME.format(Instant.ofEpochMilli(entry.at())),
                        "player", entry.actorName(), "action", entry.open() ? "개방" : "폐쇄", "level", entry.alertLevel()));
            }
        }, () -> player.sendMessage(messages.get("civil.unavailable")));
    }

    @Override
    public List<String> complete(Player player, String prefix) {
        return ACTIONS.stream().filter(a -> a.startsWith(prefix)).toList();
    }
}
