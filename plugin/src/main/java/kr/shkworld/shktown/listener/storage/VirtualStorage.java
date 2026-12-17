package kr.shkworld.shktown.listener.storage;

import org.bukkit.inventory.InventoryHolder;

/**
 * 블록이 아닌 보관 공간(개인 금고, 창고지기 보관함)의 인벤토리 홀더 표식. 메뉴 GUI와 구분해야 하는 규칙(경찰 장비 보관 제한)이
 * 이 표식으로 "넣은 아이템이 남는 공간"을 알아본다.
 */
public interface VirtualStorage extends InventoryHolder {
}
