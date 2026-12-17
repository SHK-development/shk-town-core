package kr.shkworld.shktown.core.vitals;

import java.util.Objects;

/** 버프 표시 정보 (vitals.yml buffs). icon은 UI가 이미지로 바꾸는 키다 (글리프 문자가 아니다, UI/UX 2026-12-16). */
public record BuffKind(String id, String label, String icon) {
    public BuffKind {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(label, "label");
        Objects.requireNonNull(icon, "icon");
    }
}
