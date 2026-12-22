package kr.shkworld.shktown.service.civil;

import kr.shkworld.shktown.core.civil.CivilRules;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.civil.CivilStorage;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 기관 위험 단계 (civil-service.md 3-3, 2단계 ③ [초안 기획서 기준] 경찰 3장 사: 평시·경계·비상).
 *
 * <ul>
 *   <li>단계는 DB({@code civil_alert_levels})에 남아 재시작해도 유지된다. 기록이 없으면 설정의 첫 단계다.</li>
 *   <li>바꿀 수 있는 사람: 기관장과 설정의 {@code changers} 직급(경찰 치안정감), 운영진({@code /shkcivil 위험단계}, 대통령 역할 대신 [임시]).</li>
 *   <li>바뀌면 그 기관 무전으로 알린다(경계 경보는 기획서, 다른 단계 알림은 [임시]).</li>
 *   <li>비상 무기고는 무기고 실체·장비 기획서가 없어 아직 두지 않는다.</li>
 * </ul>
 * 메인 스레드 전용.
 */
public final class CivilAlert {
    private static final UUID SYSTEM = new UUID(0, 0);

    public record Level(String code, String name) {}

    public record Settings(String agency, List<Level> levels, Set<String> changers) {
        public Level first() {
            return levels.get(0);
        }

        /** 코드나 이름으로 찾는다. */
        public Optional<Level> level(String text) {
            return levels.stream().filter(l -> l.code().equalsIgnoreCase(text) || l.name().equals(text)).findFirst();
        }
    }

    private final JavaPlugin plugin;
    private final CivilStorage storage;
    private final PlayerTasks tasks;
    private final CivilRadio radio;
    private final Messages messages;
    private volatile Map<String, Settings> settings;
    private final Map<String, Level> current = new HashMap<>();
    /** 기관별로 메모리에 반영한 단계의 저장 시각. 늦게 도착한 옛 변경이 새 단계를 덮지 않게 한다. */
    private final Map<String, Long> appliedAt = new HashMap<>();
    /** 마지막으로 발급한 변경 시각 (같은 밀리초 변경도 순서가 서게 1씩 올린다). */
    private long lastIssued;

    public CivilAlert(JavaPlugin plugin, CivilStorage storage, PlayerTasks tasks, CivilRadio radio, Messages messages,
                      Map<String, Settings> settings) {
        this.plugin = plugin;
        this.storage = storage;
        this.tasks = tasks;
        this.radio = radio;
        this.messages = messages;
        this.settings = Map.copyOf(settings);
    }

    /**
     * civil-service.yml의 {@code alert-levels} 구역. 없으면 위험 단계 없음.
     *
     * @throws IllegalArgumentException 근무 기관이 아니거나, 단계가 없거나, 코드·이름이 겹치거나, 없는 직급일 때
     */
    public static Map<String, Settings> parse(ConfigurationSection section, CivilRules rules) {
        var result = new LinkedHashMap<String, Settings>();
        if (section == null) {
            return result;
        }
        for (var agencyId : section.getKeys(false)) {
            var where = "alert-levels." + agencyId;
            var agency = rules.agency(agencyId).filter(a -> a.duty().isPresent())
                    .orElseThrow(() -> new IllegalArgumentException(where + ": 근무하는 기관이 아닙니다"));
            var levels = new ArrayList<Level>();
            for (var entry : section.getMapList(agencyId + ".levels")) {
                var code = String.valueOf(entry.get("code")).trim();
                var name = String.valueOf(entry.get("name")).trim();
                if (code.isEmpty() || name.isEmpty() || "null".equals(code) || "null".equals(name)) {
                    throw new IllegalArgumentException(where + ".levels: code와 name이 모두 있어야 합니다");
                }
                if (levels.stream().anyMatch(l -> l.code().equalsIgnoreCase(code) || l.name().equals(name))) {
                    throw new IllegalArgumentException(where + ".levels: 겹치는 단계 " + code + "/" + name);
                }
                levels.add(new Level(code, name));
            }
            if (levels.isEmpty()) {
                throw new IllegalArgumentException(where + ".levels가 비었습니다");
            }
            var changers = Set.copyOf(section.getStringList(agencyId + ".changers"));
            for (var rank : changers) {
                if (agency.rank(rank).isEmpty()) {
                    throw new IllegalArgumentException(where + ".changers: 없는 직급 " + rank);
                }
            }
            result.put(agencyId, new Settings(agencyId, List.copyOf(levels), changers));
        }
        return result;
    }

    /** DB에서 현재 단계를 읽는다. 읽기 전·실패 시에는 첫 단계로 본다. */
    public void enable() {
        for (var s : settings.values()) {
            tasks.run(SYSTEM, c -> JdbcTransaction.run(c, tx -> storage.lockAlertLevel(tx, s.agency())), saved -> {
                var code = saved.map(CivilStorage.AlertLevel::level);
                var level = code.flatMap(s::level).orElse(s.first());
                if (code.isPresent() && !code.get().equalsIgnoreCase(level.code())) {
                    plugin.getLogger().warning("[공무직] 저장된 위험 단계 " + code.get() + "가 설정에 없어 "
                            + level.code() + "로 봅니다: " + s.agency());
                }
                long at = saved.map(CivilStorage.AlertLevel::updatedAt).orElse(0L);
                lastIssued = Math.max(lastIssued, at); // 시계가 뒤로 가도 다음 변경이 저장 기록보다 늦게 서도록
                apply(s.agency(), level, at);
            }, () -> plugin.getLogger().warning("[공무직] 위험 단계를 읽지 못해 " + s.first().code() + "로 봅니다: " + s.agency()));
        }
    }

    /** 단계 목록과 변경 권한을 바꾸고 저장된 현재 단계를 다시 읽는다. 메인 스레드. */
    public void reload(Map<String, Settings> next) {
        settings = Map.copyOf(next);
        for (var s : settings.values()) {
            var level = current.get(s.agency());
            if (level != null) {
                current.put(s.agency(), s.level(level.code()).orElse(s.first()));
            }
        }
        enable();
    }

    public Optional<Settings> settings(String agency) {
        return Optional.ofNullable(settings.get(agency));
    }

    public Map<String, Settings> all() {
        return settings;
    }

    /** 현재 단계. 위험 단계가 없는 기관이면 비어 있다. */
    public Optional<Level> current(String agency) {
        return settings(agency).map(s -> current.getOrDefault(agency, s.first()));
    }

    /** 공무직 근무자가 바꿀 수 있는가: 기관장 또는 changers 직급. */
    public boolean canChange(CivilService.Session session) {
        return settings(session.agency().id())
                .map(s -> session.head() || s.changers().contains(session.rank().code())).orElse(false);
    }

    /**
     * 단계를 바꾸고 무전으로 알린다.
     *
     * @param by     기록용 (예: {@code member:<UUID>}, {@code admin:<이름>})
     * @param byName 무전 알림에 보일 이름
     */
    public void change(String agency, Level level, String by, String byName, Runnable done, Runnable failed) {
        long at = Math.max(System.currentTimeMillis(), lastIssued + 1);
        lastIssued = at;
        // 행을 잠그고 시각을 비교해, 거의 동시에 두 번 바꿔도 DB와 메모리 모두 나중에 낸 변경이 남는다.
        tasks.run(SYSTEM, connection -> JdbcTransaction.run(connection, c -> {
            var stored = storage.lockAlertLevel(c, agency);
            if (stored.isPresent() && stored.get().updatedAt() > at) {
                return false;
            }
            storage.setAlertLevel(c, agency, level.code(), by, at);
            return true;
        }), written -> {
            if (written && apply(agency, level, at)) {
                plugin.getLogger().info("[공무직] 위험 단계: " + agency + " -> " + level.code() + " by " + by);
                radio.broadcast(agency, messages.get("civil.alert.changed", "level", level.name(), "player", byName));
            }
            done.run();
        }, failed);
    }

    /** 저장 시각이 이미 반영한 것보다 늦을 때만 메모리 단계를 바꾼다. */
    private boolean apply(String agency, Level level, long at) {
        if (appliedAt.containsKey(agency) && appliedAt.get(agency) > at) {
            return false;
        }
        appliedAt.put(agency, at);
        current.put(agency, level);
        return true;
    }
}
