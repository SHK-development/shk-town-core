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
    private final FishingListener listener;

    private FishingModule(FishingListener listener) {
        this.listener = listener;
    }

    public void preferences(kr.shkworld.shktown.core.common.Preferences preferences) {
        listener.preferences(preferences);
    }

    public static FishingModule prepare(JavaPlugin plugin, ConfigurationSection config, LifeLicenseRepository licenses,
                                        PlayerTasks tasks, ServiceGate gate, Messages messages,
                                        kr.shkworld.shktown.persistence.living.FishingRecords records) {
        var rules = FishingRulesLoader.load(config);
        // 낚싯대·물고기·낚시찌가 없으면 낚시가 성립하지 않으므로 시작하지 않는다. 추가·희귀 아이템은 지급 때 건너뛴다.
        rules.rods().forEach(id -> CustomItems.create(id, 1));
        rules.fish().forEach(id -> CustomItems.create(id, 1));
        CustomItems.create(rules.floatItem(), 1);
        for (String extra : rules.extras().keySet()) {
            try {
                CustomItems.create(extra, 1);
            } catch (IllegalStateException error) {
                plugin.getLogger().warning("낚시 추가 아이템이 등록되어 있지 않아 지급 때 건너뜁니다: " + extra);
            }
        }
        return new FishingModule(new FishingListener(plugin, rules, licenses, tasks, gate, messages,
                config.getString("catch.sound", ""), records));
    }

    public void start(FishingGuard guard) {
        listener.register();
        guard.activate();
    }

    public void close() {
        listener.close();
    }
}
