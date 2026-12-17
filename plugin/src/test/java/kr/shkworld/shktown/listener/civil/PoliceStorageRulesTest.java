package kr.shkworld.shktown.listener.civil;

import kr.shkworld.shktown.core.civil.PoliceRules.Verdict;
import kr.shkworld.shktown.listener.storage.VirtualStorage;
import org.bukkit.Location;
import org.bukkit.block.Chest;
import org.bukkit.entity.Player;
import org.bukkit.entity.minecart.StorageMinecart;
import org.bukkit.inventory.BlockInventoryHolder;
import org.bukkit.inventory.InventoryHolder;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** QA D-P1(메뉴 GUI 오판정 추방)·D-P2(큰 상자 위치) 회귀. 실제 클릭 흐름은 런타임 L3. */
class PoliceStorageRulesTest {

    @SuppressWarnings("unchecked")
    private static <T> T stub(Class<T> type, Location location) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) ->
                switch (method.getName()) {
                    case "getLocation" -> location;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> type.getSimpleName();
                    default -> null;
                });
    }

    @Test
    void menuGuisAreNotStorage() {
        assertFalse(PoliceStorageRules.isStorageHolder(stub(InventoryHolder.class, null)), "plugin menu holder");
        assertFalse(PoliceStorageRules.isStorageHolder(null), "holderless inventory");
        assertFalse(PoliceStorageRules.isStorageHolder(stub(Player.class, null)), "menu created with a player holder");
    }

    @Test
    void blocksEntitiesAndVirtualVaultsAreStorage() {
        assertTrue(PoliceStorageRules.isStorageHolder(stub(BlockInventoryHolder.class, null)));
        assertTrue(PoliceStorageRules.isStorageHolder(stub(StorageMinecart.class, null)));
        assertTrue(PoliceStorageRules.isStorageHolder(stub(VirtualStorage.class, null)));
    }

    @Test
    void doubleChestSidesAreChestBlockStates() {
        var left = new Location(null, 1, 64, 1);
        var right = new Location(null, 2, 64, 1);
        assertEquals(java.util.List.of(left, right), PoliceStorageRules.doubleChestLocations(
                stub(Chest.class, left), stub(Chest.class, right)));
        assertTrue(PoliceStorageRules.doubleChestLocations(null, null).isEmpty());
    }

    @Test
    void uncertainMovesCancelWithoutKick() {
        assertEquals(Verdict.CANCEL, PoliceStorageRules.noKick(Verdict.CANCEL_AND_KICK));
        assertEquals(Verdict.CANCEL, PoliceStorageRules.noKick(Verdict.CANCEL));
        assertEquals(Verdict.ALLOW, PoliceStorageRules.noKick(Verdict.ALLOW));
    }
}
