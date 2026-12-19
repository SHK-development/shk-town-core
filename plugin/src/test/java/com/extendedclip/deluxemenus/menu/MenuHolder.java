package com.extendedclip.deluxemenus.menu;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

/** 테스트 전용 대역: 실제 DeluxeMenus 홀더와 같은 이름·{@code getMenuName()}만 흉내 낸다 (GuiOpenListener의 리플렉션 확인용). */
public final class MenuHolder implements InventoryHolder {
    private final String menuName;

    public MenuHolder(String menuName) {
        this.menuName = menuName;
    }

    public String getMenuName() {
        return menuName;
    }

    @Override
    public Inventory getInventory() {
        return null;
    }
}
