package kr.shkworld.shktown.core.equipment;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * 갑옷 칸 하나에 여러 부위를 겹쳐 그리는 규칙. 마인크래프트가 다른 플레이어에게 보여 주는 갑옷 칸은 4개뿐이라, 얼굴 부위는 머리 칸의
 * 모델 하나로, 몸통 부위는 겉옷 칸의 옷 그림 하나로 합쳐 보인다.
 */
public enum LookDrawing {
    /** 머리 칸 모델. 순서는 custom_model_data의 문자열 순서다. */
    FACE(EquipSlot.HEAD, EquipSlot.HEAD, EquipSlot.EYES, EquipSlot.NOSE, EquipSlot.MOUTH),
    /** 겉옷 칸 옷 그림. 순서는 아래에서 위로 겹치는 순서이자 파일 이름의 순서다. */
    BODY(EquipSlot.OUTER, EquipSlot.TOP, EquipSlot.OUTER, EquipSlot.VEST, EquipSlot.HANDS, EquipSlot.WAIST,
            EquipSlot.BACK);

    /** 그림 ID가 없는 부위의 파일 이름 자리. */
    private static final String EMPTY = "-";

    private final EquipSlot armor;
    private final List<EquipSlot> order;

    LookDrawing(EquipSlot armor, EquipSlot... order) {
        this.armor = armor;
        this.order = List.of(order);
    }

    /** 그림을 올리는 갑옷 부위. */
    public EquipSlot armor() {
        return armor;
    }

    public boolean includes(EquipSlot slot) {
        return order.contains(slot);
    }

    /**
     * 부위 순서대로 늘어놓은 그림 ID. 없는 부위는 빈 문자열이다.
     *
     * @param looks 장비를 둔 부위마다 그림 ID
     * @return 그릴 것이 하나도 없으면 비어 있다
     */
    public Optional<List<String>> layers(Map<EquipSlot, String> looks) {
        var layers = order.stream().map(slot -> looks.getOrDefault(slot, "")).toList();
        return layers.stream().allMatch(String::isEmpty) ? Optional.empty() : Optional.of(layers);
    }

    /** 옷 그림 파일 이름. 리소스팩 생성기(서버 tools/ui/gen_equip_looks.py)가 같은 이름으로 만든다. */
    public static String fileName(List<String> layers) {
        return layers.stream().map(layer -> layer.isEmpty() ? EMPTY : layer).collect(Collectors.joining("."));
    }
}
