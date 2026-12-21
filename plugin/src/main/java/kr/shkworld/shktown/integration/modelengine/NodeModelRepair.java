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
import org.bukkit.plugin.Plugin;

/**
 * 자원 노드(채광·벌목 MythicMobs 몹)의 ModelEngine 모델 복구.
 * <p>
 * 원인: 노드 몹은 PIG 위에 ModelEngine 모델을 씌운다(MythicMobs {@code ~onLoad}에서 {@code model{}}).
 * 서버 시작 때 스폰 근처 청크의 노드는 ModelEngine이 모델을 가져오기(Importing models) 전에 로드되므로
 * 이 시점의 {@code model{}}은 실패하고, 그 청크가 내려가기 전까지 돼지가 보인다.
 * 그래서 ModelEngine 모델 등록이 끝나면(및 {@code /meg reload} 뒤) 로드된 노드 중 모델이 없는 것에
 * MythicMobs 스킬 {@code <몹 이름>_model}을 다시 건다. 모델이 있는 노드는 건드리지 않는다(깜박임 없음).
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
            Bukkit.getScheduler().runTask(plugin, this::repair);
        }
    }

    /** [메인] 로드된 노드 중 모델이 없는 것에 모델 스킬을 다시 건다. */
    public void repair() {
        int repaired = 0;
        for (var world : Bukkit.getWorlds()) {
            for (Entity entity : world.getEntities()) {
                var mob = mobOf(entity);
                if (mob != null && ModelEngineAPI.getModeledEntity(entity) == null
                        && MythicBukkit.inst().getAPIHelper().castSkill(entity, mob + "_model")) {
                    repaired++;
                }
            }
        }
        if (repaired > 0) {
            logger.info("자원 노드 모델 복구: " + repaired + "개 (ModelEngine 모델 등록 전에 로드된 노드)");
        }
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
