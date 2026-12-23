package kr.shkworld.shktown.core.equipment;

/** 수리·인첸트 분류. 부위가 아니라 아이템마다 정한다 (EQUIP-REQ-044). */
public enum EquipCategory {
    CLOTHING("의류"), ACCESSORY("악세사리");

    private final String label;

    EquipCategory(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
