package kr.shkworld.shktown.service.living;

import kr.shkworld.shktown.config.living.FishingRulesLoader;
import kr.shkworld.shktown.integration.customfishing.FishingGuard;
import kr.shkworld.shktown.listener.living.FishingListener;

import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;
import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 낚시 모듈 입구. {@link #prepare}가 설정·필수 아이템을 검증하고(실패 시 예외 → 낚시만 꺼짐), 명령 연결이 끝난 뒤
 * {@link #start}가 리스너를 등록하고 {@link FishingGuard}를 활성화한다. 시작 전·실패 시에는 가드가 낚시를 막는다.
 */
public final class FishingModule {
    private final JavaPlugin plugin;
    private final FishingListener listener;

    private FishingModule(JavaPlugin plugin, FishingListener listener) {
        this.plugin = plugin;
        this.listener = listener;
    }

    public void preferences(kr.shkworld.shktown.core.common.Preferences preferences) {
        listener.preferences(preferences);
    }

    public void buffs(kr.shkworld.shktown.core.vitals.BuffLookup buffs) {
        listener.buffs(buffs);
    }

    public static FishingModule prepare(JavaPlugin plugin, ConfigurationSection config, LifeLicenseRepository licenses,
                                        PlayerTasks tasks, ServiceGate gate, Messages messages,
                                        kr.shkworld.shktown.persistence.living.LifeRecords records) {
        return new FishingModule(plugin, new FishingListener(plugin, load(plugin, config), licenses, tasks, gate, messages,
                sound(config), records));
    }

    /** 다시 읽은 설정을 확인하고 적용할 일을 돌려준다. 쓸 수 없으면 예외 (이전 규칙 유지). */
    public Runnable reload(ConfigurationSection config) {
        var rules = load(plugin, config);
        var sound = sound(config);
        return () -> listener.rules(rules, sound);
    }

    private static String sound(ConfigurationSection config) {
        return config.getString("catch.sound", "");
    }

    /** 규칙을 읽고 필요한 아이템이 CraftEngine에 있는지 확인한다. */
    private static kr.shkworld.shktown.core.living.fishing.FishingRules load(JavaPlugin plugin, ConfigurationSection config) {
        var rules = FishingRulesLoader.load(config);
        // 물고기·낚시찌, 그리고 쓸 수 있는 낚싯대가 하나도 없으면 낚시가 성립하지 않으므로 시작하지 않는다.
        // 낚싯대 일부만 CE에 없으면 경고만 남긴다(배포 순서가 어긋나도 기본 낚싯대 낚시는 유지, QA C-4).
        // 없는 낚싯대는 아무도 들 수 없으므로 목록에 남아 있어도 영향이 없다. 추가·희귀 아이템은 지급 때 건너뛴다.
        int usableRods = 0;
        for (String rod : rules.rods()) {
            try {
                CustomItems.create(rod, 1);
                usableRods++;
            } catch (IllegalStateException error) {
                plugin.getLogger().warning("낚싯대가 CraftEngine에 등록되어 있지 않아 쓸 수 없습니다: " + rod);
            }
        }
        if (usableRods == 0) {
            throw new IllegalStateException("fishing.yml rods 중 CraftEngine에 등록된 낚싯대가 없습니다: " + rules.rods());
        }
        rules.fish().forEach(id -> CustomItems.create(id, 1));
        CustomItems.create(rules.floatItem(), 1);
        for (String extra : rules.extras().keySet()) {
            try {
                CustomItems.create(extra, 1);
            } catch (IllegalStateException error) {
                plugin.getLogger().warning("낚시 추가 아이템이 등록되어 있지 않아 지급 때 건너뜁니다: " + extra);
            }
        }
        return rules;
    }

    public void start(FishingGuard guard) {
        listener.register();
        guard.activate();
    }

    public void close() {
        listener.close();
    }
}
