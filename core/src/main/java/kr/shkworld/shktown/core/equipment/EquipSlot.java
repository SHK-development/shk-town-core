package kr.shkworld.shktown.core.equipment;

import java.util.Locale;
import java.util.Optional;

/** 장비 부위 18칸 (equipment.md EQUIP-REQ-002). 순서가 장비창의 기본 순서다. */
public enum EquipSlot {
    /** 기본 4칸은 바닐라 갑옷 칸을 그대로 쓴다. */
    HEAD("머리", true, 39), OUTER("겉옷", true, 38), LEGS("하의", true, 37), FEET("신발", true, 36),
    TOP("상의", true), HANDS("장갑", true), WAIST("허리", true), BACK("등", true),
    /** 경찰 방탄복 전용. 겉옷 위에 입는다 (EQUIP-REQ-071). */
    VEST("방탄복", false),
    NECK("목걸이", false), EARRING("귀걸이", false), EAR("귀 피어싱", false), WRIST("손목", false),
    INDEX("검지", false), RING("약지", false), BADGE("뱃지", false),
    EYES("눈", true), NOSE("코", true), MOUTH("입", true);

    private final String label;
    private final boolean appearance;
    private final int armorSlot;

    EquipSlot(String label, boolean appearance) {
        this(label, appearance, -1);
    }

    EquipSlot(String label, boolean appearance, int armorSlot) {
        this.label = label;
        this.appearance = appearance;
        this.armorSlot = armorSlot;
    }

    /** 설정·값 이름에 쓰는 소문자 ID. */
    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    public String label() {
        return label;
    }

    /** 외형 장비창에 칸이 있는가 (EQUIP-REQ-011). */
    public boolean appearance() {
        return appearance;
    }

    /** 착용하면 몸에 보이는 부위인가. 방탄복은 외형 칸이 없지만 보인다. */
    public boolean visible() {
        return appearance || this == VEST;
    }

    /** 바닐라 갑옷 칸을 쓰는 부위인가. */
    public boolean armor() {
        return armorSlot >= 0;
    }

    /** 플레이어 인벤토리의 갑옷 칸 번호(36~39). 갑옷 칸이 아니면 -1. */
    public int armorSlot() {
        return armorSlot;
    }

    public static Optional<EquipSlot> byId(String id) {
        for (var slot : values()) {
            if (slot.id().equals(id)) {
                return Optional.of(slot);
            }
        }
        return Optional.empty();
    }

    public static Optional<EquipSlot> byArmorSlot(int armorSlot) {
        for (var slot : values()) {
            if (slot.armor() && slot.armorSlot == armorSlot) {
                return Optional.of(slot);
            }
        }
        return Optional.empty();
    }
}
