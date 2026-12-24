package kr.shkworld.shktown.listener;

/** 결과를 자기 제목에 스스로 보여 주는 상자 창의 주인. 제목에 그림 글꼴을 써서 {@link MenuNotice}가 제목을 바꿀 수 없는 창들이다. */
public interface OwnNotice {
    /** 제목에 안내를 담아 창을 만든 틱. 안내 없이 만든 창이면 -1 */
    int noticedAt();
}
