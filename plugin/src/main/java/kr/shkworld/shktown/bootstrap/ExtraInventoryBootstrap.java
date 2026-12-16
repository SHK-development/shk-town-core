package kr.shkworld.shktown.bootstrap;

import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.listener.storage.ExtraInventory;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.storage.ExtraInventoryStorage;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.plugin.java.JavaPlugin;

import javax.sql.DataSource;
import java.io.IOException;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** 추가 인벤토리 (크레딧 기획서 §3.다). 설정 {@code extra-inventory}. 테이블을 만들지 못하면 예외 (추가 인벤토리만 끈다). */
public final class ExtraInventoryBootstrap {
    /** 기획서 표: 1·2·4줄 확장권 (items.md 190~192). */
    static final Map<String, Integer> DEFAULT_TICKETS = Map.of(
            "shktown:service_inventory_expand_1", 1,
            "shktown:service_inventory_expand_2", 2,
            "shktown:service_inventory_expand_4", 4);

    private ExtraInventoryBootstrap() {}

    public static ExtraInventory start(JavaPlugin plugin, DataSource database, Messages messages, ServiceGate gate)
            throws IOException, SQLException {
        var storage = new ExtraInventoryStorage();
        storage.initialize(database);
        var gifts = new kr.shkworld.shktown.persistence.gift.GiftStorage();
        gifts.initialize(database);
        var inventory = new ExtraInventory(plugin, database, storage, gifts, new PlayerTasks(plugin, database), gate,
                messages, blockedItems(plugin), tickets(plugin));
        inventory.enable();
        return inventory;
    }

    /** 확장권 ID → 줄 수. 설정이 없으면 기본값. */
    static Map<String, Integer> tickets(JavaPlugin plugin) {
        var section = plugin.getConfig().getConfigurationSection("extra-inventory.tickets");
        if (section == null) {
            return DEFAULT_TICKETS;
        }
        var result = new HashMap<String, Integer>();
        for (var key : section.getKeys(false)) {
            result.put(key, section.getInt(key));
        }
        return result;
    }

    /**
     * 본인 전용 보관 공간(추가 인벤토리·프리미엄 엔더창고)에 넣을 수 없는 아이템 ID. [의료] 아이템(의료대원 타.③)과
     * 경찰 장비(경찰 기획서) 표식이 정해지기 전 임시 설정이다 (PREMIUM-OPEN-003). 예전 키 {@code premium.ender.blocked-items}도 읽는다.
     */
    public static Set<String> blockedItems(JavaPlugin plugin) {
        var config = plugin.getConfig();
        var result = new HashSet<>(config.getStringList("personal-storage.blocked-items"));
        result.addAll(config.getStringList("premium.ender.blocked-items"));
        return result;
    }
}
