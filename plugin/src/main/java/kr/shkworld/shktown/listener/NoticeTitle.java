package kr.shkworld.shktown.listener;

import org.bukkit.entity.Player;

/**
 * 제목의 그림이나 글을 스스로 계속 바꾸는 상자 창의 주인. {@link MenuNotice}는 제목을 직접 바꾸지 않고 안내 글만 넘긴다.
 * 창은 배경 그림과 진행 막대를 그대로 두고 글 자리만 안내로 바꾼다.
 */
public interface NoticeTitle {
    /**
     * @param text 글 자리에 보일 안내 한 줄. null이면 원래 글로 돌아간다
     * @return 안내가 지금 보이는가. 방금 끝난 결과를 먼저 보여 주고 있으면 false이고, 그때는 잠시 뒤 다시 부른다
     */
    boolean notice(Player player, String text);
}
