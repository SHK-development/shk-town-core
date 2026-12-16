package kr.shkworld.shktown.core.vitals;

import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 능력치 하나의 규칙 (POLICIES-POL-089: 배고픔·목마름이 같은 코드 경로를 쓴다). 값은 vitals.yml에서 오며 능력치를 설정으로 더할 수 있다.
 * 체력은 저장·감소 규칙이 미결이라 여기에 넣지 않고 {@code VirtualHealth}가 맡는다.
 *
 * @param id              설정·저장·PlaceholderAPI 키 (소문자·숫자·밑줄)
 * @param name            안내 문구에 들어가는 이름 (예: 배고픔)
 * @param max             최대치 (기획 100)
 * @param perMinute       접속 중 1분마다 줄어드는 양
 * @param sprintPerSecond 달리는 1초마다 더 줄어드는 양
 * @param workCost        생활 작업을 한 번 마칠 때마다 줄어드는 양. 없는 작업은 0
 * @param low             이 값 이하이면 HUD "낮음" 구간
 * @param empty           0일 때 효과
 * @param restore         아이템 ID(CraftEngine 또는 minecraft:) → 회복량. 없는 아이템은 회복 0
 * @param popup           BetterHud 팝업 이름. 비어 있으면 Core가 띄우지 않는다
 */
public record VitalRules(String id, String name, int max, double perMinute, double sprintPerSecond, Map<Work, Double> workCost,
                         int low, Empty empty, Map<String, Integer> restore, String popup) {
    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9_]{0,31}");

    /**
     * 0일 때 효과.
     *
     * @param speed       이동 속도 배율 변화 (예: -0.3 = 30% 느림, 0이면 그대로). 여러 능력치가 0이면 가장 큰 감속 하나만 적용한다
     * @param blockSprint 달리기 불가
     * @param blockWork   생활 작업 시작 불가
     */
    public record Empty(double speed, boolean blockSprint, boolean blockWork) {
        public Empty {
            if (speed <= -1 || speed > 0) {
                throw new IllegalArgumentException("0일 때 이동 속도 변화는 -1 초과 0 이하여야 합니다: " + speed);
            }
        }
    }

    public VitalRules {
        Objects.requireNonNull(id, "id");
        if (!ID.matcher(id).matches()) {
            throw new IllegalArgumentException("능력치 ID는 소문자로 시작하는 소문자·숫자·밑줄 32자 이하여야 합니다: " + id);
        }
        if (id.equals("health")) {
            throw new IllegalArgumentException("health는 VirtualHealth가 맡는다 (저장·감소 규칙 미결)");
        }
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(empty, "empty");
        popup = popup == null ? "" : popup;
        if (max < 1) {
            throw new IllegalArgumentException(id + " 최대치는 1 이상이어야 합니다: " + max);
        }
        if (perMinute < 0 || sprintPerSecond < 0) {
            throw new IllegalArgumentException(id + " 감소량은 0 이상이어야 합니다");
        }
        if (low < 0 || low > max) {
            throw new IllegalArgumentException(id + " 낮음 기준은 0~" + max + "이어야 합니다: " + low);
        }
        var costs = new EnumMap<Work, Double>(Work.class);
        workCost.forEach((work, cost) -> {
            if (cost < 0) {
                throw new IllegalArgumentException(id + " 작업 소모는 0 이상이어야 합니다: " + work + " = " + cost);
            }
            costs.put(work, cost);
        });
        workCost = Collections.unmodifiableMap(costs);
        var items = new LinkedHashMap<String, Integer>();
        int limit = max;
        restore.forEach((item, amount) -> {
            if (amount < 0 || amount > limit) {
                throw new IllegalArgumentException(id + " 회복량은 0~" + limit + "이어야 합니다: " + item + " = " + amount);
            }
            items.put(Objects.requireNonNull(item), amount);
        });
        restore = Collections.unmodifiableMap(items);
    }

    public double cost(Work work) {
        return workCost.getOrDefault(work, 0.0);
    }

    /** 아이템을 먹거나 마셨을 때 회복량. 목록에 없으면 0. */
    public int restore(String item) {
        return restore.getOrDefault(item, 0);
    }
}
