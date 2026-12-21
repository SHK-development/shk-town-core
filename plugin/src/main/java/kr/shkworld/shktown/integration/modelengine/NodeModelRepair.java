package kr.shkworld.shktown.integration.modelengine;

import com.ticxo.modelengine.api.ModelEngineAPI;
import com.ticxo.modelengine.api.events.ModelRegistrationEvent;
import com.ticxo.modelengine.api.generator.ModelGenerator;
import io.lumine.mythic.bukkit.MythicBukkit;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.plugin.Plugin;

/**
 * 자원 노드(채광·벌목 MythicMobs 몹)의 ModelEngine 모델 복구.
 * <p>
 * 원인: 노드 몹은 PIG 위에 ModelEngine 모델을 씌운다(MythicMobs {@code ~onLoad}에서 {@code model{}}).
 * 서버 시작 때 스폰 근처 청크의 노드는 ModelEngine이 모델을 가져오기(Importing models) 전에 로드되므로
 * 이 시점의 {@code model{}}은 실패하고, 그 청크가 내려가기 전까지 돼지가 보인다.
 * 그래서 ModelEngine 모델 등록이 끝나면(및 {@code /meg reload} 뒤) 로드된 노드 중 모델이 없는 것에
 * MythicMobs 스킬 {@code <몹 이름>_model}을 다시 건다. 청크가 로드될 때도 잠시 뒤 같은 점검을 해서
 * {@code ~onLoad}가 어떤 이유로든 모델을 씌우지 못한 노드를 고친다. 모델이 있는 노드는 건드리지 않는다(깜박임 없음).
 * 고칠 때마다 로그를 남겨, 어느 경로에서 모델이 빠지는지 운영 중에 알 수 있게 한다.
 */
public final class NodeModelRepair implements Listener {
    /** 노드 태그 → MythicMobs 몹 이름. */
    private final Map<String, String> nodes = new LinkedHashMap<>();
    private final Plugin plugin;
    private final Logger logger;

    public NodeModelRepair(Plugin plugin) {
        this.plugin = plugin;
        this.logger = plugin.getLogger();
    }

    /** 노드 종류 등록 (mining.yml·woodcutting.yml의 node.tag·node.mob). */
    public void add(String tag, String mob) {
        nodes.put(tag, mob);
    }

    @EventHandler
    public void onRegistered(ModelRegistrationEvent event) {
        if (event.getPhase() == ModelGenerator.Phase.FINISHED) {
            // 등록 이벤트는 비동기 스레드에서 올 수 있다. 엔티티는 메인 스레드에서만 다룬다.
            Bukkit.getScheduler().runTask(plugin, () -> repair());
        }
    }

    /** 청크 로드: MythicMobs {@code ~onLoad}가 먼저 돌도록 잠시 뒤 점검한다. 노드가 없는 청크는 바로 끝난다. */
    @EventHandler
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        var loaded = event.getEntities().stream().filter(entity -> mobOf(entity) != null).toList();
        if (!loaded.isEmpty()) {
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                int repaired = repair(loaded);
                if (repaired > 0) {
                    logger.info("자원 노드 모델 복구: " + repaired + "개 (청크 로드 뒤 모델 없음, "
                            + event.getChunk().getWorld().getName() + " " + event.getChunk().getX() + "," + event.getChunk().getZ() + ")");
                }
            }, 2L);
        }
    }

    /** [메인] 로드된 노드 중 모델이 없는 것에 모델 스킬을 다시 건다. */
    public void repair() {
        int repaired = 0;
        for (var world : Bukkit.getWorlds()) {
            repaired += repair(world.getEntities());
        }
        if (repaired > 0) {
            logger.info("자원 노드 모델 복구: " + repaired + "개 (ModelEngine 모델 등록 전에 로드된 노드)");
        }
    }

    private int repair(java.util.Collection<? extends Entity> entities) {
        int repaired = 0;
        for (Entity entity : entities) {
            var mob = mobOf(entity);
            if (mob != null && entity.isValid() && ModelEngineAPI.getModeledEntity(entity) == null
                    && MythicBukkit.inst().getAPIHelper().castSkill(entity, mob + "_model")) {
                repaired++;
            }
        }
        return repaired;
    }

    private String mobOf(Entity entity) {
        for (var tag : entity.getScoreboardTags()) {
            var mob = nodes.get(tag);
            if (mob != null) {
                return mob;
            }
        }
        return null;
    }
}
