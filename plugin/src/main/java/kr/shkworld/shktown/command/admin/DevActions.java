package kr.shkworld.shktown.command.admin;

import org.bukkit.entity.Player;

/**
 * /shkdev의 실제 동작. 명령({@link DevCommands})과 개발 GUI({@link DevMenu})가 같은 메서드를 쓴다.
 * 재화·아이템·등급을 바꾸는 동작은 호출한 쪽이 사유를 입력하지 않으며, GUI는 고정 사유로 같은 운영 행위 기록을 남긴다.
 */
public interface DevActions {
    /** CraftEngine 아이템 지급. untradable이면 거래 불가 표식을 붙인다. */
    void giveItem(Player player, String itemId, int amount, boolean untradable);

    /** 잔액 조정. mode는 set, add, take. */
    void adjustMoney(Player player, String mode, long amount);

    /** 생활 라이센스 등급 설정 (경험치 0). 이미 취득한 직업만 바뀐다. */
    void setGrade(Player player, String job, int grade);

    /** 인벤토리의 빈 칸을 흙으로 채운다. */
    void fill(Player player);

    /** 인벤토리를 비운다. */
    void empty(Player player);

    /** 일일 납품·도축 제한 기록을 초기화한다. */
    void resetDaily(Player player);
}
