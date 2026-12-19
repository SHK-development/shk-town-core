package kr.shkworld.shktown.core.cityhall;

import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * 신규 시민 전입 상태 (cityhall.md CITYHALL-REQ-002·003, POLICIES-POL-023·081). 튜토리얼을 마치면 시청 "대기"가 되고, 시청
 * 공무원이 안내하면 풀린다("안내됨"). 튜토리얼 종료 때 공무원이 없거나, 대기 5분이 지나거나, 대기 중 어느 시점이든 시청
 * 공무원이 0명이면 "심화"로 간다. 시작 시각은 저장해 재접속·재기동 뒤에도 이어서 센다(접속하지 않은 시간 포함, D-013 A).
 *
 * @param startedAt 대기 시작 시각(밀리초)
 */
public record Arrival(UUID player, Stage stage, long startedAt) {
    public enum Stage {
        /** 시청에서 공무원 안내를 기다림. */
        WAITING,
        /** 공무원이 안내해 전입을 마침. */
        GUIDED,
        /** 공무원 없음·시간 초과로 심화 튜토리얼로 보냄. */
        ADVANCED;

        public boolean done() {
            return this != WAITING;
        }
    }

    /**
     * 심화로 보낸 이유 (시청 기획서 2.바.d 표, 주간 안내 기록). 메시지 키는 이름의 소문자·하이픈.
     * 직원별 안내 지연은 {@link #TIMEOUT}일 때만 센다.
     */
    public enum AdvanceReason {
        /** 기본 튜토리얼을 마쳤을 때 근무 중인 시청 공무원이 0명. */
        NO_STAFF_AT_START,
        /** 대기 중 근무 중인 시청 공무원이 0명. */
        NO_STAFF_WHILE_WAITING,
        /** 안내가 시작되지 않은 채 대기 시간이 지났다. */
        TIMEOUT,
        /** 안내 중 담당 직원이 퇴근했고 인계할 수 없다. 지금은 "안내 중" 상태가 없어(안내하면 바로 끝난다) 기록되지 않는다. */
        HANDOVER_FAILED;

        public String key() {
            return name().toLowerCase(Locale.ROOT).replace('_', '-');
        }
    }

    public Arrival {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(stage, "stage");
    }

    /** 튜토리얼 종료: 근무 중 시청 공무원이 있으면 대기, 없으면 바로 심화. */
    public static Arrival start(UUID player, int staffOnDuty, long now) {
        return new Arrival(player, staffOnDuty > 0 ? Stage.WAITING : Stage.ADVANCED, now);
    }

    /** 대기 중이면 지금 심화로 넘어가야 하는가. 대기가 아니면 false. */
    public boolean shouldAdvance(int staffOnDuty, long now, long waitMillis) {
        return stage == Stage.WAITING && (staffOnDuty <= 0 || now - startedAt >= waitMillis);
    }

    /** 대기 중 심화로 넘어가는 이유. 대기 시간이 지났으면 근무 공무원 수와 관계없이 {@link AdvanceReason#TIMEOUT}. */
    public AdvanceReason advanceReason(long now, long waitMillis) {
        return now - startedAt >= waitMillis ? AdvanceReason.TIMEOUT : AdvanceReason.NO_STAFF_WHILE_WAITING;
    }

    /** 남은 대기 시간(밀리초, 0 이상). 대기가 아니면 0. */
    public long remainingMillis(long now, long waitMillis) {
        return stage == Stage.WAITING ? Math.max(0, startedAt + waitMillis - now) : 0;
    }

    public Arrival to(Stage next) {
        return new Arrival(player, next, startedAt);
    }
}
