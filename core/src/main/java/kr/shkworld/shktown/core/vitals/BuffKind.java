package kr.shkworld.shktown.core.vitals;

import java.util.Objects;

/**
 * 버프 종류 (vitals.yml buffs). icon은 UI가 이미지로 바꾸는 키다 (글리프 문자가 아니다, UI/UX 2026-12-16).
 *
 * @param effect 판정에 주는 효과. null이면 표시만 하는 버프다 (수리·재활용은 요리 범위 밖, COOK-REQ-046)
 * @param value  효과 값 (단위는 {@link BuffEffect})
 */
public record BuffKind(String id, String label, String icon, BuffEffect effect, double value) {
    public BuffKind {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(label, "label");
        Objects.requireNonNull(icon, "icon");
        if (effect != null && !(value > 0)) {
            throw new IllegalArgumentException("버프 " + id + "의 value는 0보다 커야 합니다: " + value);
        }
    }

    public BuffKind(String id, String label, String icon) {
        this(id, label, icon, null, 0);
    }
}
