package kr.shkworld.shktown.service.living;

import org.bukkit.configuration.ConfigurationSection;

import java.util.HashMap;
import java.util.Map;

/**
 * 도축 동물의 머리 위 표시와 완료 대기 설정 (skinning.yml). Core 규칙(보상·체력)과 무관한 연출 값이라 Core 밖에서 읽는다.
 * 위에서 아래로 이름 → 힌트 이미지 → 몸 순서다. 오프셋은 실제 몹 키(bounding box 높이) 위쪽 끝에서 이미지·글자 <b>중심</b>까지의
 * 거리(블록)이고, 동물마다 키가 달라 {@code animals.<종류>}에서 따로 둘 수 있다.
 *
 * <pre>
 * name-scale: 0.6                  # 이름 글자 크기 (1.0 = 바닐라 이름표와 같은 크기)
 * hint-offset: 0.34                # 힌트 이미지 중심 기본값 (이미지 높이 0.375, 몸과 겹치지 않게)
 * session: {complete-delay-seconds: 3}
 * animals:
 *   cow: {label: 소, hint-offset: 0.4, name-offset: 0.75}
 * </pre>
 */
public final class SlaughterPresentation {
    /** 힌트 이미지 높이의 절반(블록). 이름이 이미지 위로 오도록 기본 이름 위치를 계산할 때 쓴다. */
    static final double HINT_HALF_HEIGHT = 0.1875;
    /** 이름 글자(한 줄)와 이미지 사이를 벌리는 기본 간격을 포함한 이름 중심 추가 거리. */
    private static final double NAME_ABOVE_HINT = 0.33;
    private static final int MAX_DELAY_SECONDS = 30;

    record Look(String label, double hintOffset, double nameOffset) {}

    private final Map<String, Look> looks;
    private final double nameScale;
    private final int completeDelaySeconds;

    private SlaughterPresentation(Map<String, Look> looks, double nameScale, int completeDelaySeconds) {
        this.looks = looks;
        this.nameScale = nameScale;
        this.completeDelaySeconds = completeDelaySeconds;
    }

    public static SlaughterPresentation load(ConfigurationSection root) {
        double defaultHint = Math.clamp(root.getDouble("hint-offset", 0.34), 0.0, 4.0);
        var looks = new HashMap<String, Look>();
        var animals = root.getConfigurationSection("animals");
        if (animals != null) {
            for (String key : animals.getKeys(false)) {
                var section = animals.getConfigurationSection(key);
                if (section == null) {
                    continue;
                }
                double hint = Math.clamp(section.getDouble("hint-offset", defaultHint), 0.0, 4.0);
                double name = Math.clamp(section.getDouble("name-offset", hint + NAME_ABOVE_HINT), 0.0, 4.0);
                var label = section.getString("label", "");
                looks.put(key, new Look(label.isBlank() ? key : label, hint, name));
            }
        }
        int delay = Math.clamp(root.getInt("session.complete-delay-seconds", 3), 1, MAX_DELAY_SECONDS);
        return new SlaughterPresentation(Map.copyOf(looks), Math.clamp(root.getDouble("name-scale", 0.6), 0.2, 2.0), delay);
    }

    Look look(String animalKey) {
        var look = looks.get(animalKey);
        return look != null ? look : new Look(animalKey, 0.34, 0.34 + NAME_ABOVE_HINT);
    }

    double nameScale() {
        return nameScale;
    }

    int completeDelaySeconds() {
        return completeDelaySeconds;
    }
}
