package kr.shkworld.shktown.core.audit;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * 행위 그룹별 대표 사유 (config.yml {@code admin-audit.reasons}). 탭 완성과 GM 화면 선택지로 보여 준다.
 * 목록에 없는 사유도 직접 입력할 수 있다.
 */
public final class AdminReasons {
    /** 모든 그룹에 덧붙는 공통 사유의 키. */
    public static final String COMMON = "common";

    private volatile Map<String, List<String>> byGroup;

    public AdminReasons(Map<String, List<String>> byGroup) {
        replace(byGroup);
    }

    /** 목록을 통째로 바꾼다 (설정 다시 읽기). */
    public void replace(Map<String, List<String>> byGroup) {
        var copy = new java.util.HashMap<String, List<String>>();
        byGroup.forEach((group, reasons) -> copy.put(group, reasons.stream()
                .map(AdminReason::normalize)
                .filter(r -> AdminReason.problem(r) == AdminReason.Problem.NONE)
                .toList()));
        this.byGroup = Map.copyOf(copy);
    }

    /** 행위({@code credit.give})의 그룹 사유, 그다음 공통 사유. 중복은 한 번만. */
    public List<String> forAction(String action) {
        var byGroup = this.byGroup;
        var reasons = new LinkedHashSet<String>(byGroup.getOrDefault(AdminAction.group(action), List.of()));
        reasons.addAll(byGroup.getOrDefault(COMMON, List.of()));
        return List.copyOf(reasons);
    }

    /**
     * 사유 자리({@code args[from]}부터)의 탭 완성. 공백이 든 사유도 이미 친 앞부분과 맞으면 남은 부분을 제안한다.
     * 사유 자리가 아니면 빈 목록.
     */
    public List<String> complete(String action, String[] args, int from) {
        if (args.length <= from) {
            return List.of();
        }
        var typedBeforeLast = String.join(" ", java.util.Arrays.copyOfRange(args, from, args.length - 1));
        var typed = (typedBeforeLast.isEmpty() ? "" : typedBeforeLast + " ") + args[args.length - 1];
        int cut = typedBeforeLast.isEmpty() ? 0 : typedBeforeLast.length() + 1;
        var out = new ArrayList<String>();
        for (var reason : forAction(action)) {
            if (reason.startsWith(typed) && reason.length() >= cut) {
                out.add(reason.substring(cut));
            }
        }
        return out;
    }
}
