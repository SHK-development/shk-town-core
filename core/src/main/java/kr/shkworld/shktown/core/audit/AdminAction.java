package kr.shkworld.shktown.core.audit;

import java.util.Objects;
import java.util.UUID;

/**
 * 관리 권한으로 한 행위 한 건 (POL-101, operations.md 8.2). 누가·누구에게·언제·무엇을·왜·전후 값.
 *
 * @param actor     실행자
 * @param source    실행 경로 ({@code command}: 명령 직접 입력, {@code gui}: GM 화면)
 * @param action    행위 키 ({@code 그룹.동작}, 예: {@code credit.give}). 그룹은 대표 사유 목록의 키이기도 하다
 * @param targetId  대상 플레이어 UUID. 대상이 플레이어가 아니면 null
 * @param target    대상 표시 (플레이어 이름, 계정 ID, 농지 ID 등). 대상이 없으면 null
 * @param detail    행위 내용 (예: {@code +100 CD})
 * @param before    바뀌기 전 값. 알 수 없거나 해당 없으면 null
 * @param after     바뀐 뒤 값. 알 수 없거나 해당 없으면 null
 * @param reason    사유 ({@link AdminReason}을 통과한 값)
 * @param createdAt 기록 시각 (epoch ms)
 */
public record AdminAction(Actor actor, String source, String action, UUID targetId, String target, String detail,
                          String before, String after, String reason, long createdAt) {
    public static final String COMMAND = "command";
    public static final String GUI = "gui";

    public enum ActorType { PLAYER, CONSOLE, OTHER }

    /** 실행자. 콘솔·명령 블록 등은 {@code id}가 null이다. */
    public record Actor(ActorType type, UUID id, String name) {
        public Actor {
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(name, "name");
            if (type == ActorType.PLAYER) {
                Objects.requireNonNull(id, "플레이어 실행자에는 UUID가 필요합니다.");
            }
        }

        public static Actor console() {
            return new Actor(ActorType.CONSOLE, null, "CONSOLE");
        }
    }

    public AdminAction {
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(detail, "detail");
        if (AdminReason.problem(reason) != AdminReason.Problem.NONE) {
            throw new IllegalArgumentException("사유가 비었거나 너무 깁니다: " + reason);
        }
        if (action.indexOf('.') <= 0) {
            throw new IllegalArgumentException("행위 키는 그룹.동작 형식이어야 합니다: " + action);
        }
    }

    /** 대표 사유 목록의 그룹 ({@code credit.give} → {@code credit}). */
    public String group() {
        return group(action);
    }

    public static String group(String action) {
        int dot = action.indexOf('.');
        return dot < 0 ? action : action.substring(0, dot);
    }
}
