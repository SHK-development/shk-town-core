package kr.shkworld.shktown.fishing;

import kr.shkworld.shktown.gathering.GatheringItems;
import kr.shkworld.shktown.license.life.LifeLicenseRepository;
import kr.shkworld.shktown.platform.lifecycle.ServiceGate;
import kr.shkworld.shktown.platform.task.PlayerTasks;
import net.momirealms.craftengine.bukkit.api.CraftEngineItems;
import net.momirealms.craftengine.bukkit.api.event.CraftEngineReloadEvent;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 낚시 모듈 입구. {@link #prepare}가 설정·필수 아이템을 검증하고(실패 시 예외 → 낚시만 꺼짐), 명령 연결이 끝난 뒤
 * {@link #start}가 리스너를 등록하고 {@link FishingGuard}를 활성화한다. 시작 전·실패 시에는 가드가 낚시를 막는다.
 */
public final class FishingModule {
    private final FishingListener listener;

    private FishingModule(FishingListener listener) {
        this.listener = listener;
    }

    public static FishingModule prepare(JavaPlugin plugin, ConfigurationSection config, LifeLicenseRepository licenses,
                                        PlayerTasks tasks, ServiceGate gate) {
        var rules = FishingRules.load(config);
        // 낚싯대·물고기·낚시찌가 없으면 낚시가 성립하지 않으므로 시작하지 않는다. 추가·희귀 아이템은 지급 때 건너뛴다.
        rules.rods().forEach(id -> GatheringItems.create(id, 1));
        rules.fish().forEach(id -> GatheringItems.create(id, 1));
        GatheringItems.create(rules.floatItem(), 1);
        for (String extra : rules.extras().keySet()) {
            try {
                GatheringItems.create(extra, 1);
            } catch (IllegalStateException error) {
                plugin.getLogger().warning("낚시 추가 아이템이 등록되어 있지 않아 지급 때 건너뜁니다: " + extra);
            }
        }
        return new FishingModule(new FishingListener(plugin, rules, licenses, tasks, gate));
    }

    /**
     * CraftEngine은 아이템을 Core {@code onEnable} 뒤에 비동기로 로드한다 (S8 낚시 단계에서 발견: 시작 시점 검증이 항상 실패).
     * 아이템이 준비된 뒤 메인 스레드에서 {@code action}을 한 번만 실행한다: 첫 틱에 이미 준비됐으면 바로, 아니면 CraftEngine
     * 로드 완료 이벤트 때. 둘 다 없으면 60초 뒤 실행해 (아이템이 없으면) 실패를 기록하게 한다. 그동안 가드는 비활성이다.
     */
    public static void afterItemsLoaded(JavaPlugin plugin, String sampleItem, Runnable action) {
        var ran = new AtomicBoolean();
        Runnable once = () -> {
            if (ran.compareAndSet(false, true)) {
                action.run();
            }
        };
        var scheduler = plugin.getServer().getScheduler();
        plugin.getServer().getPluginManager().registerEvents(new Listener() {
            @EventHandler
            public void onLoaded(CraftEngineReloadEvent event) {
                scheduler.runTask(plugin, once);
            }
        }, plugin);
        scheduler.runTask(plugin, () -> {
            if (CraftEngineItems.byId(sampleItem) != null) {
                once.run();
            }
        });
        scheduler.runTaskLater(plugin, once, 20L * 60);
    }

    public void start(FishingGuard guard) {
        listener.register();
        guard.activate();
    }

    public void close() {
        listener.close();
    }
}
