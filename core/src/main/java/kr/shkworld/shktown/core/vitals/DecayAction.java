package kr.shkworld.shktown.core.vitals;

import java.util.Locale;
import java.util.Optional;

/**
 * 배고픔·목마름을 줄이는 행동 (VITAL-REQ-008·009). 행동마다 "수량이 per만큼 쌓이면 amount를 뺀다"로 센다.
 * 걷기·총 발사는 줄이지 않으므로 여기에 없다. 설정 파일 키는 소문자 이름이다.
 */
public enum DecayAction {
    /** 접속 중 시간. 수량 단위는 초. */
    TIME("초"),
    /** 달리기. 수량 단위는 블록 (수평 이동 거리). */
    SPRINT("블록"),
    /** 점프. 수량 단위는 번. */
    JUMP("번"),
    /** 수영. 수량 단위는 블록 (수평 이동 거리). */
    SWIM("블록"),
    /** 근접 공격 (도축 공격 포함, 이중 차감 없음). 수량 단위는 번. */
    MELEE("번"),
    /** 벌목 (성공·실패 모두 한 번으로 센다). 수량 단위는 번. 벌목·채광·낚시는 기획서 표대로 각각 센다 (PM 2026-12-18). */
    WOODCUTTING("번"),
    /** 채광 (성공·실패 모두 한 번으로 센다). 수량 단위는 번. */
    MINING("번"),
    /** 낚시 (성공·실패 모두 한 번으로 센다). 수량 단위는 번. */
    FISHING("번"),
    /** 농사 (심기·수확 합산). 수량 단위는 번. */
    FARMING("번");

    private final String unit;

    DecayAction(String unit) {
        this.unit = unit;
    }

    /** 설정에 적는 수량 단위 (안내·오류 문구용). */
    public String unit() {
        return unit;
    }

    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static Optional<DecayAction> of(String key) {
        for (var action : values()) {
            if (action.key().equals(key)) {
                return Optional.of(action);
            }
        }
        return Optional.empty();
    }

    /** 생활 작업 한 번이 어느 행동으로 세어지는지. 도축은 근접 공격으로 이미 세므로 없다 (이중 차감 방지). */
    public static Optional<DecayAction> of(Work work) {
        return switch (work) {
            case WOODCUTTING -> Optional.of(WOODCUTTING);
            case MINING -> Optional.of(MINING);
            case FISHING -> Optional.of(FISHING);
            case FARMING -> Optional.of(FARMING);
            case SLAUGHTER -> Optional.empty();
        };
    }
}
