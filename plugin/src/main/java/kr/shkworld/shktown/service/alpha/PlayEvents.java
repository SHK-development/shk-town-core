package kr.shkworld.shktown.service.alpha;

import org.bukkit.entity.Player;

/**
 * 알파 플레이 이벤트 기록 창구 (alpha-data.md ADATA-REQ-002). 기록하는 쪽은 이 인터페이스만 안다.
 * 메인 스레드에서 부르고, 실패해도 호출자에게 예외를 던지지 않는다. 플레이어는 UUID로만 남긴다.
 */
public interface PlayEvents {
    /** 기록하지 않는다 (alpha-data가 꺼졌거나 DB가 없을 때). */
    PlayEvents NONE = (player, kind, detail) -> { };

    /**
     * @param kind   짧은 영문 코드 (소문자·숫자·밑줄)
     * @param detail 짧은 세부. 없으면 null. 닉네임·IP·채팅·명령 인자 같은 개인정보를 넣지 않는다
     */
    void record(Player player, String kind, String detail);
}
