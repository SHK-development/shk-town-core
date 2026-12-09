package kr.shkworld.shktown.service.living;

import org.bukkit.configuration.ConfigurationSection;

import java.util.HashMap;
import java.util.Map;

/**
 * 도축 동물의 머리 위 표시와 완료 대기 설정 (skinning.yml). Core 규칙(보상·체력)과 무관한 연출 값이라 Core 밖에서 읽는다.
 * 도축 동물에는 힌트 이미지를 띄우지 않고 이름만 보여 준다. 이름은 예전에 힌트 이미지 중심이 있던 높이({@code hint-offset})에 놓인다.
 * 오프셋은 실제 몹 키(bounding box 높이) 위쪽 끝에서 글자 <b>중심</b>까지의 거리(블록)이고, 동물마다 키가 달라
 * {@code animals.<종류>}에서 따로 둘 수 있다.
 *
 * <pre>
 * name-scale: 0.6                  # 이름 글자 크기 (1.0 = 바닐라 이름표와 같은 크기)
 * hint-offset: 0.34                # 이름 중심 기본 높이 (몹 키 위, 블록)
 * session: {complete-delay-seconds: 3}
 * complete-sound: 'minecraft:entity.player.levelup'   # 마지막 동물 처치 직후 한 번. 빈 문자열이면 끈다
 * animals:
 *   cow: {label: 소, hint-offset: 0.4, name-offset: 0.75}
 * </pre>
 */
public final class SlaughterPresentation {
    private static final int MAX_DELAY_SECONDS = 30;
    /** skinning.yml에 complete-sound가 없을 때(예전 서버 파일)의 기본 사운드 */
    static final String DEFAULT_COMPLETE_SOUND = "minecraft:entity.player.levelup";

    record Look(String label, double hintOffset, double nameOffset) {}

    private final Map<String, Look> looks;
    private final double nameScale;
    private final int completeDelaySeconds;
    private final String completeSound;

    private SlaughterPresentation(Map<String, Look> looks, double nameScale, int completeDelaySeconds, String completeSound) {
        this.completeSound = completeSound;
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
                double name = Math.clamp(section.getDouble("name-offset", hint), 0.0, 4.0);
                var label = section.getString("label", "");
                looks.put(key, new Look(label.isBlank() ? key : label, hint, name));
            }
        }
        int delay = Math.clamp(root.getInt("session.complete-delay-seconds", 3), 1, MAX_DELAY_SECONDS);
        var sound = root.getString("complete-sound", DEFAULT_COMPLETE_SOUND).trim();
        return new SlaughterPresentation(Map.copyOf(looks), Math.clamp(root.getDouble("name-scale", 0.6), 0.2, 2.0), delay, sound);
    }

    Look look(String animalKey) {
        var look = looks.get(animalKey);
        return look != null ? look : new Look(animalKey, 0.34, 0.34);
    }

    double nameScale() {
        return nameScale;
    }

    /** 완료 사운드 키. 빈 문자열이면 소리를 내지 않는다. */
    String completeSound() {
        return completeSound;
    }

    int completeDelaySeconds() {
        return completeDelaySeconds;
    }
}
