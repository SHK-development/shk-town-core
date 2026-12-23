package kr.shkworld.shktown.core.equipment;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/** 다른 플레이어에게 보일 장비를 고른다 (equipment.md 1.2). 효과 계산과는 관계없다. */
public final class AppearanceRules {
    private AppearanceRules() {}

    /**
     * 보일 후보 하나.
     *
     * @param slots     차지한 부위
     * @param coversTop 겉옷이 상의를 가리는가 (EQUIP-REQ-015, 품목별 설정)
     */
    public record Piece<T>(T item, Set<EquipSlot> slots, boolean coversTop) {}

    /**
     * 외형 칸의 장비가 같은 부위의 착용 장비를 대신하고, 숨긴 부위를 차지한 장비는 보이지 않는다. 여러 부위를 차지하는 장비는 그중
     * 하나라도 숨기면 통째로 사라진다: 나눠 그릴 수 없다.
     *
     * @param onDuty 공무직 출근 중이면 외형과 숨기기를 쓰지 않는다 (EQUIP-REQ-014)
     */
    public static <T> List<Piece<T>> visible(Collection<Piece<T>> worn, Collection<Piece<T>> looks, Set<EquipSlot> hidden,
                                             boolean onDuty) {
        var shown = new ArrayList<Piece<T>>();
        if (!onDuty) {
            shown.addAll(looks);
        }
        for (var piece : worn) {
            if (onDuty || looks.stream().allMatch(look -> Collections.disjoint(look.slots(), piece.slots()))) {
                shown.add(piece);
            }
        }
        shown.removeIf(piece -> piece.slots().stream().noneMatch(EquipSlot::appearance)
                || (!onDuty && !Collections.disjoint(piece.slots(), hidden)));
        if (shown.stream().anyMatch(Piece::coversTop)) {
            shown.removeIf(piece -> piece.slots().equals(Set.of(EquipSlot.TOP)));
        }
        return shown;
    }
}
