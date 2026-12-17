package kr.shkworld.shktown.listener.alpha;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** GUI ID와 명령 이름 추출 (ADATA-REQ-003·005): 인자는 남기지 않는다. */
class AlphaListenersTest {
    static final class Inner {
        static final class Holder {}
    }

    @Test
    void guiIdIsTheOutermostClassName() {
        assertEquals("AlphaListenersTest", GuiOpenListener.guiId(Inner.Holder.class), "중첩 홀더는 최상위 클래스 이름");
        assertEquals("AlphaListenersTest", GuiOpenListener.guiId(Inner.class));
        assertEquals("String", GuiOpenListener.guiId(String.class));
    }

    @Test
    void commandLabelDropsSlashArgumentsAndCase() {
        assertEquals("알바", CommandUseListener.label("/알바 퇴근"));
        assertEquals("shkjob", CommandUseListener.label("/SHKJob start seat-1 someone"));
        assertEquals("pay", CommandUseListener.label("/pay"));
        assertEquals("", CommandUseListener.label("/"));
        assertEquals("", CommandUseListener.label("/ x"));
    }
}
