package kr.shkworld.shktown.command.credit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import kr.shkworld.shktown.core.credit.CreditProduct;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.credit.CreditShop;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

/** {@code /크레딧상점 <상품> 조용히} (UI/UX·QA 2026-12-22): 폰 메뉴가 자체 확인 화면을 띄우므로 채팅 없이 확인 대기만 만든다. */
class CreditShopQuietTest {
    private final CreditProduct onSale = CreditProduct.defaults().stream().filter(CreditProduct::onSale).findFirst().orElseThrow();
    /** 조용히 경로는 DB·스케줄러를 쓰지 않으므로 둘 다 없이 만든다(쓰면 NullPointerException으로 드러난다). */
    private final CreditShopCommands commands = new CreditShopCommands(null, null,
            new CreditShop(null, null, null, CreditProduct.defaults()), Messages.defaults());

    @Test
    void quietStoresPendingQuoteWithoutChat() {
        var player = new FakePlayer();
        commands.onCommand(player.proxy, null, "크레딧상점", new String[]{onSale.key(), "조용히"});
        assertEquals(onSale.key(), commands.pendingKey(player.id), "이어지는 '<상품> 확인'이 살 수 있게 대기를 만든다");
        assertTrue(player.messages.isEmpty(), "채팅으로 견적을 보내지 않는다");
    }

    @Test
    void quietWithUnknownProductStillExplains() {
        var player = new FakePlayer();
        commands.onCommand(player.proxy, null, "크레딧상점", new String[]{"없는상품", "조용히"});
        assertNull(commands.pendingKey(player.id));
        assertEquals(1, player.messages.size(), "잘못된 상품은 알린다");
    }

    private static final class FakePlayer {
        final UUID id = UUID.randomUUID();
        final List<Object> messages = new ArrayList<>();
        final Player proxy = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (p, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "sendMessage" -> {
                        messages.add(args[0]);
                        yield null;
                    }
                    case "hashCode" -> System.identityHashCode(p);
                    case "equals" -> p == args[0];
                    case "toString" -> "Player";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }
}
