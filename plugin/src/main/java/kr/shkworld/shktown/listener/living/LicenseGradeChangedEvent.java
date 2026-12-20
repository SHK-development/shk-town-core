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
    private final boolean changed;

    /** @param promoted 승급이면 true (라이센스 구매는 false). 승급 표시 같은 연출이 구분하는 데 쓴다 */
    public LicenseGradeChangedEvent(UUID player, LicenseType license, boolean promoted) {
        this(player, license, promoted, true);
    }

    /**
     * @param changed 등급이 실제로 바뀌었는가. 튜토리얼을 다시 마쳐 이미 가진 라이센스의 캐시만 새로 고칠 때 false:
     *                알파 기록(LicenseUseListener)은 이때 취득으로 남기지 않는다 (T-CORE-048 QA 메모 a)
     */
    public LicenseGradeChangedEvent(UUID player, LicenseType license, boolean promoted, boolean changed) {
        this.player = player;
        this.license = license;
        this.promoted = promoted;
        this.changed = changed;
    }

    public boolean changed() {
        return changed;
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
