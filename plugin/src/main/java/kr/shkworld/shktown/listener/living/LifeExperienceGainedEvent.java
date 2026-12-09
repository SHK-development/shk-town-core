package kr.shkworld.shktown.listener.living;

import java.util.UUID;
import kr.shkworld.shktown.core.license.LicenseType;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/**
 * 생활 직업 경험치가 DB에 저장된 직후 발생한다 (메인 스레드). 경험치 HUD 같은 표시 계층이 듣는다.
 * 경험치 지급 로직은 이 이벤트에 의존하지 않는다.
 */
public final class LifeExperienceGainedEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final UUID player;
    private final LicenseType license;
    private final int experience;

    public LifeExperienceGainedEvent(UUID player, LicenseType license, int experience) {
        this.player = player;
        this.license = license;
        this.experience = experience;
    }

    public UUID player() {
        return player;
    }

    public LicenseType license() {
        return license;
    }

    /** 이번에 지급한 경험치 (상한에 걸려 실제로 늘지 않았을 수 있다). */
    public int experience() {
        return experience;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
