package kr.shkworld.shktown.core.alpha;

import java.util.Locale;

/** 접속 세션이 끝난 이유 (alpha-data.md ADATA-REQ-001). DB에는 {@link #code()}를 적는다. */
public enum EndReason {
    /** 플레이어가 스스로 나갔다. 연결이 끊긴 경우도 포함한다. */
    QUIT,
    /** 추방되었다. */
    KICK,
    /** 서버·플러그인이 정상적으로 꺼지면서 닫혔다. */
    SHUTDOWN,
    /** 서버가 비정상 종료되어 다음 기동 때 닫혔다. */
    CRASH;

    public String code() {
        return name().toLowerCase(Locale.ROOT);
    }
}
