package kr.shkworld.shktown.core.equipment;

/** 인첸트와 개조를 붙일 수 있는 휴대 장비의 종류 (ENCH-REQ-002). */
public enum HandheldKind {
    PICKAXE("곡괭이"), AXE("도끼"), ROD("낚싯대"), MELEE("근접무기");

    private final String label;

    HandheldKind(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
