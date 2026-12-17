package kr.shkworld.shktown.service.alpha;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.lang.reflect.Proxy;
import java.util.UUID;

/** 알파 데이터 테스트용 가짜 플레이어: UUID와 위치만 답한다. */
final class FakePlayers {
    private FakePlayers() {}

    static Player at(UUID id, String world, double x, double y, double z) {
        var worldStub = (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[]{World.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getName")) {
                        return world;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
        var location = new Location(worldStub, x, y, z);
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getLocation" -> location;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }
}
