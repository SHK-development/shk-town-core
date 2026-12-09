package kr.shkworld.shktown.listener.living;

import java.util.UUID;
import kr.shkworld.shktown.core.license.LicenseType;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/** 라이센스 구매·승급이 DB에 기록된 직후 발생한다. 등급을 캐시하는 생활 직업이 캐시를 바로 갱신하는 데 쓴다. */
public final class LicenseGradeChangedEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final UUID player;
    private final LicenseType license;
    private final boolean promoted;

    /** @param promoted 승급이면 true (라이센스 구매는 false). 승급 표시 같은 연출이 구분하는 데 쓴다 */
    public LicenseGradeChangedEvent(UUID player, LicenseType license, boolean promoted) {
        this.player = player;
        this.license = license;
        this.promoted = promoted;
    }

    public boolean promoted() {
        return promoted;
    }

    public UUID player() {
        return player;
    }

    public LicenseType license() {
        return license;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
