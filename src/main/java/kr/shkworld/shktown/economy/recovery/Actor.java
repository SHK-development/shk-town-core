package kr.shkworld.shktown.economy.recovery;

import kr.shkworld.shktown.economy.journal.EconomyTypes.ActorType;
import kr.shkworld.shktown.economy.journal.EconomyTypes.Event;
import kr.shkworld.shktown.economy.journal.EconomyTypes.Outcome;
import kr.shkworld.shktown.economy.journal.EconomyTypes.ReceiptState;

import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 조회·복구를 요청한 주체와 그가 가진 권한 (economy.md 7.6). 명령·GUI 같은 입구가 만들고, 권한 검사는
 * 서비스가 한다. 입구의 검사에 의존하지 않으므로 서비스를 직접 불러도 권한 없이는 거부된다 (AC-017).
 */
public record Actor(ActorType type, UUID id, Set<Capability> granted) {
    public enum Capability {
        /** pending, inspect (읽기 전용) */
        INSPECT,
        /** resolve cancel: 거래 상태만 닫는다 */
        RESOLVE,
        /** resolve promote: 라이선스를 실제로 바꾼다 (더 높은 별도 권한) */
        RESOLVE_PROMOTE,
        /** 상점 차단기 상태 조회 (market.md 8) */
        MARKET_INSPECT,
        /** 상점 차단기 해제·수동 차단 */
        MARKET_RESET
    }

    public Actor {
        Objects.requireNonNull(type, "type");
        if (type != ActorType.ADMIN && type != ActorType.CONSOLE) {
            throw new IllegalArgumentException("관리 행위자는 ADMIN 또는 CONSOLE입니다: " + type);
        }
        if ((type == ActorType.ADMIN) == (id == null)) {
            throw new IllegalArgumentException("ADMIN은 UUID가 필요하고 CONSOLE은 UUID가 없습니다.");
        }
        granted = granted.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(granted));
    }

    public static Actor console() {
        return new Actor(ActorType.CONSOLE, null, EnumSet.allOf(Capability.class));
    }

    public static Actor admin(UUID id, Set<Capability> granted) {
        return new Actor(ActorType.ADMIN, id, granted);
    }

    public boolean can(Capability capability) {
        return granted.contains(capability);
    }

    /** 이 행위자가 남기는 감사 이벤트 (7.5 규칙 6: 수행자·근거·결과). */
    public Event event(String eventType, Outcome outcome, ReceiptState receipt, String note) {
        return new Event(eventType, type, id, outcome, receipt, null, null, note);
    }

    @Override
    public String toString() {
        return type == ActorType.CONSOLE ? "CONSOLE" : "ADMIN " + id;
    }
}
