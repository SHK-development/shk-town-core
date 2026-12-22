package kr.shkworld.shktown.service.civil;

import kr.shkworld.shktown.core.civil.PoliceRules;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.civil.CivilStorage;
import kr.shkworld.shktown.persistence.civil.CivilStorage.ArmoryEntry;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * 비상 무기고 (civil-service.md CIVIL-REQ-028). 치안정감 이상이 비상 단계에서 열고 닫으며, 열고 닫을 때마다 DB
 * ({@code civil_armory_log})에 누가·언제·개방/폐쇄·그때의 위험 단계를 남기고 경찰 무전으로 알린다. 개방 상태는 가장 나중
 * 기록이고, 서버를 켤 때 읽는다.
 *
 * <p>무기고 블록의 접근 제어는 하지 않는다: 장비 기획서·건축이 정해진 뒤 이 상태({@link #open()})를 읽어 붙인다.
 * 메인 스레드 전용.
 */
public final class CivilArmory {
    private static final UUID SYSTEM = new UUID(0, 0);

    /** 개방·폐쇄를 거절하는 이유. */
    public enum Refusal { NONE, NOT_POLICE, RANK, NOT_EMERGENCY, ALREADY, BUSY }

    private final JavaPlugin plugin;
    private final CivilStorage storage;
    private final PlayerTasks tasks;
    private final CivilRadio radio;
    private final CivilAlert alert;
    private final Messages messages;
    private volatile PoliceRules rules;
    private boolean open;
    /** DB 기록이 끝나기 전 같은 요청이 겹치지 않게 한다. */
    private boolean writing;

    public CivilArmory(JavaPlugin plugin, CivilStorage storage, PlayerTasks tasks, CivilRadio radio, CivilAlert alert,
                       Messages messages, PoliceRules rules) {
        this.plugin = plugin;
        this.storage = storage;
        this.tasks = tasks;
        this.radio = radio;
        this.alert = alert;
        this.messages = messages;
        this.rules = rules;
    }

    /** 가장 나중 기록으로 개방 상태를 읽는다. 읽기 전·실패 시에는 닫힘으로 본다. */
    public void enable() {
        tasks.run(SYSTEM, c -> storage.armoryLog(c, rules.agency(), 1), latest -> open = !latest.isEmpty() && latest.get(0).open(),
                () -> plugin.getLogger().warning("[공무직] 비상 무기고 상태를 읽지 못해 닫힘으로 봅니다."));
    }

    public void reload(PoliceRules next) {
        rules = next;
    }

    public String agency() {
        return rules.agency();
    }

    public boolean open() {
        return open;
    }

    /** 이 근무자가 기록을 열람할 수 있는가: 경찰청장. */
    public boolean mayViewLog(CivilService.Session session) {
        return session.agency().id().equals(rules.agency()) && session.head();
    }

    /** 개방({@code open}=true)·폐쇄 요청을 받아 줄 수 있는가. 폐쇄는 단계와 관계없이 할 수 있다 (단계가 내려간 뒤에도 닫아야 한다). */
    public Refusal check(CivilService.Session session, boolean wantOpen) {
        if (!session.agency().id().equals(rules.agency())) {
            return Refusal.NOT_POLICE;
        }
        if (!session.working() || !(session.head() || rules.emergencyArmory().mayOperate(session.rank().grade()))) {
            return Refusal.RANK;
        }
        if (wantOpen && !currentLevel().equalsIgnoreCase(rules.emergencyArmory().requiredLevel())) {
            return Refusal.NOT_EMERGENCY;
        }
        if (open == wantOpen) {
            return Refusal.ALREADY;
        }
        return writing ? Refusal.BUSY : Refusal.NONE;
    }

    /** 위험 단계 코드. 위험 단계가 없는 기관이면 빈 문자열. */
    public String currentLevel() {
        return alert.current(rules.agency()).map(CivilAlert.Level::code).orElse("");
    }

    /** 사용자에게 보일 단계 이름. */
    public String requiredLevelName() {
        var code = rules.emergencyArmory().requiredLevel();
        return alert.settings(rules.agency()).flatMap(s -> s.level(code)).map(CivilAlert.Level::name).orElse(code);
    }

    /**
     * 개방·폐쇄하고 기록한 뒤 무전으로 알린다. {@link #check}를 통과한 요청만 부른다.
     *
     * @param failed DB에 남기지 못해 상태를 바꾸지 않았을 때
     */
    public void change(Player player, CivilService.Session session, boolean wantOpen, Runnable failed) {
        var level = currentLevel();
        var levelName = alert.current(rules.agency()).map(CivilAlert.Level::name).orElse(level);
        var id = player.getUniqueId();
        var name = player.getName();
        writing = true;
        // 기록이 먼저다: 기록 없이 열려 있는 상태를 만들지 않는다.
        tasks.run(id, c -> JdbcTransaction.run(c, tx -> {
            storage.recordArmory(tx, rules.agency(), id, name, wantOpen, level, System.currentTimeMillis());
            return null;
        }), ignored -> {
            writing = false;
            open = wantOpen;
            plugin.getLogger().info("[공무직] 비상 무기고 " + (wantOpen ? "개방" : "폐쇄") + ": " + name + " 단계 " + level);
            radio.broadcast(rules.agency(), messages.get(wantOpen ? "civil.armory.opened" : "civil.armory.closed",
                    "rank", session.rank().name(), "player", name, "level", levelName));
        }, () -> {
            writing = false;
            failed.run();
        });
    }

    /** 기록을 가장 나중 것부터 읽어 메인 스레드로 돌려준다. */
    public void log(UUID viewer, int limit, Consumer<List<ArmoryEntry>> result, Runnable failed) {
        tasks.run(viewer, c -> storage.armoryLog(c, rules.agency(), limit), result, failed);
    }
}
