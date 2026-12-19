package kr.shkworld.shktown.core.cityhall;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 시청 공무원이 언제부터 쉬지 않고 근무 중인지 (시청 기획서 2.바, 직원별 안내 지연). {@link #observe}를 주기적으로 불러
 * 지금 근무 중인 공무원을 알려 주면 처음 본 시각을 기억하고, 근무에서 빠지면(퇴근·접속 종료) 잊는다. 그래서 대기 중간에
 * 출근하거나 퇴근한 직원은 {@link #continuousSince}에 들지 않는다(기획서 2.바.e).
 *
 * <p>메모리에만 둔다: 서버를 다시 켜면 기동 뒤 처음 본 시각부터 센다(기동 전에 시작한 대기의 지연에는 들어가지 않는다).
 * 관찰 주기 사이에 퇴근했다가 다시 출근하면 알 수 없다. 스레드 안전하지 않다(메인 스레드에서만).
 */
public final class DutyWatch {
    /** @param name 기록할 때의 이름 */
    public record Staff(UUID id, String name) {}

    private final Map<UUID, Long> since = new HashMap<>();
    private final Map<UUID, String> names = new HashMap<>();

    /** @param onDuty 지금 근무 중인 공무원과 이름 */
    public void observe(Map<UUID, String> onDuty, long now) {
        since.keySet().retainAll(onDuty.keySet());
        names.keySet().retainAll(onDuty.keySet());
        onDuty.forEach((id, name) -> {
            since.putIfAbsent(id, now);
            names.put(id, name);
        });
    }

    /** {@code start}(같은 시각 포함) 전부터 마지막 관찰까지 쉬지 않고 근무 중인 공무원. 이름순. */
    public List<Staff> continuousSince(long start) {
        var out = new ArrayList<Staff>();
        since.forEach((id, from) -> {
            if (from <= start) {
                out.add(new Staff(id, names.getOrDefault(id, "")));
            }
        });
        out.sort(Comparator.comparing(Staff::name).thenComparing(Staff::id));
        return out;
    }
}
