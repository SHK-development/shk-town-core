package kr.shkworld.shktown.core.equipment;

/** 수리·인첸트 분류. 부위가 아니라 아이템마다 정한다 (EQUIP-REQ-044). */
public enum EquipCategory {
    CLOTHING("의류"), ACCESSORY("악세사리"),
    /** 손에 드는 근접무기와 생활 도구. 장비창에 입지 않아 equipment.yml 품목의 분류로는 쓰지 않는다 (ENCH-REQ-002) */
    HANDHELD("휴대 장비");

    private final String label;

    EquipCategory(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
