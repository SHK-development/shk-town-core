package kr.shkworld.shktown.listener.living;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Particle;
import org.bukkit.block.data.BlockData;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.HashMap;
import java.util.Map;
import java.util.logging.Logger;

/**
 * 생활 직업 시각 연출 설정: 힌트·진행 이미지 모델과 파티클. 모두 직업 YAML에서 읽으며 값이 없거나 틀리면 그 연출만 끈다
 * (작업 자체는 막지 않는다). 파티클은 작업 중인 플레이어에게만 보낸다 (전송량 제한).
 *
 * <pre>
 * hint-model: 'littleroom_resourcenodepack:node_tip_hoe'
 * progress-model-prefix: 'littleroom_resourcenodepack:node_progress_'
 * particles:
 *   hit: {type: block, data: STONE, count: 6, spread: 0.3, height: 0.4, speed: 0}
 * </pre>
 */
public final class Visuals {
    private static final int MAX_COUNT = 30;
    private static final double DEFAULT_HINT_OFFSET = 0.1;
    private static final double MAX_SPREAD = 2.0;

    private record Spec(Particle particle, Object data, int count, double spread, double height, double speed) {}

    private final String hintModel;
    private final String progressPrefix;
    private final Map<String, Spec> particles;
    private final double hintOffset;
    private final HintDisplay.Style captionStyle;

    private Visuals(String hintModel, String progressPrefix, double hintOffset, Map<String, Spec> particles,
                    HintDisplay.Style captionStyle) {
        this.hintOffset = hintOffset;
        this.captionStyle = captionStyle;
        this.hintModel = hintModel;
        this.progressPrefix = progressPrefix;
        this.particles = particles;
    }

    public static Visuals none() {
        return new Visuals(null, null, DEFAULT_HINT_OFFSET, Map.of(), HintDisplay.Style.DEFAULT);
    }

    /** @param root 직업 YAML 전체 (자원 노드는 harvest.* 에 이미지 키가 있어 파티클만 읽는다) */
    public static Visuals load(ConfigurationSection root, Logger logger) {
        var specs = new HashMap<String, Spec>();
        var section = root.getConfigurationSection("particles");
        if (section != null) {
            for (String name : section.getKeys(false)) {
                var spec = parse(name, section.getConfigurationSection(name), logger);
                if (spec != null) {
                    specs.put(name, spec);
                }
            }
        }
        var caption = root.getConfigurationSection("caption");
        var style = caption == null ? HintDisplay.Style.DEFAULT
                : new HintDisplay.Style(Math.clamp(caption.getDouble("scale", 1.0), 0.2, 2.0),
                        Math.clamp(caption.getDouble("drop", HintDisplay.CAPTION_DROP), 0.05, 1.0), true);
        return new Visuals(blankToNull(root.getString("hint-model")), blankToNull(root.getString("progress-model-prefix")),
                Math.clamp(root.getDouble("hint-offset", DEFAULT_HINT_OFFSET), 0.0, 4.0), Map.copyOf(specs), style);
    }

    public String hintModel() {
        return hintModel;
    }

    /** 힌트 이미지를 대상 위쪽 끝에서 얼마나 띄울지(블록). 이름표가 있는 몹은 이름표 위로 올라가도록 크게 둔다. */
    public double hintOffset() {
        return hintOffset;
    }

    /** 이미지 아래 문구 모양. YAML {@code caption: {scale, drop}} 이 있으면 작고 배경 없는 모양, 없으면 기본이다. */
    public HintDisplay.Style captionStyle() {
        return captionStyle;
    }

    public String progressPrefix() {
        return progressPrefix;
    }

    /** {@code name} 연출이 없으면 {@code fallback}을 쓴다 (작물별 수확 파티클처럼 항목마다 다른 연출). 메인 스레드 전용. */
    public void play(Player viewer, Location base, String name, String fallback) {
        play(viewer, base, particles.containsKey(name) ? name : fallback);
    }

    /** 이름이 없거나 설정이 틀린 연출은 조용히 건너뛴다. 메인 스레드 전용. */
    public void play(Player viewer, Location base, String name) {
        var spec = particles.get(name);
        if (spec == null || !viewer.isOnline()) {
            return;
        }
        var at = base.clone().add(0, spec.height(), 0);
        viewer.spawnParticle(spec.particle(), at, spec.count(), spec.spread(), spec.spread() / 2, spec.spread(),
                spec.speed(), spec.data());
    }

    private static Spec parse(String name, ConfigurationSection section, Logger logger) {
        if (section == null) {
            logger.warning("파티클 설정 형식이 올바르지 않아 건너뜁니다: " + name);
            return null;
        }
        var key = NamespacedKey.fromString(section.getString("type", "").toLowerCase());
        var particle = key == null ? null : Registry.PARTICLE_TYPE.get(key);
        if (particle == null) {
            logger.warning("알 수 없는 파티클 종류라 건너뜁니다: " + name + " = " + section.getString("type"));
            return null;
        }
        Object data = null;
        var type = particle.getDataType();
        if (type == BlockData.class || type == ItemStack.class) {
            var material = Material.matchMaterial(section.getString("data", ""));
            if (material == null || (type == BlockData.class && !material.isBlock())) {
                logger.warning("파티클 data(재질)가 없거나 올바르지 않아 건너뜁니다: " + name);
                return null;
            }
            data = type == BlockData.class ? material.createBlockData() : new ItemStack(material);
        } else if (type != Void.class) {
            logger.warning("data가 필요한 파티클은 지원하지 않아 건너뜁니다: " + name);
            return null;
        }
        int count = Math.clamp(section.getInt("count", 5), 0, MAX_COUNT);
        double spread = Math.clamp(section.getDouble("spread", 0.25), 0.0, MAX_SPREAD);
        return new Spec(particle, data, count, spread, Math.clamp(section.getDouble("height", 0.4), -1.0, 3.0),
                Math.clamp(section.getDouble("speed", 0.0), 0.0, 1.0));
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
