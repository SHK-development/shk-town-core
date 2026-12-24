package kr.shkworld.shktown.service.bank;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import kr.shkworld.shktown.core.economy.ReceiptPayments;
import kr.shkworld.shktown.message.Messages;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

/** 송금 거절 안내는 채팅과 함께 폰 결과 칸(Messages.onSent)에도 간다. 폰의 송금 화면이 채팅을 가린다 (Core 2026-12-22). */
class BankTransfersNoticeTest {
    private final Messages messages = Messages.defaults();
    private final List<Component> chat = new ArrayList<>();
    private final List<Component> screen = new ArrayList<>();
    private final UUID id = UUID.randomUUID();
    private final Player player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
            (p, method, args) -> switch (method.getName()) {
                case "getUniqueId" -> id;
                case "sendMessage" -> {
                    chat.add((Component) args[0]);
                    yield null;
                }
                default -> throw new UnsupportedOperationException(method.getName());
            });

    @Test
    void refusalsReachChatAndScreen() {
        transfers(true).request(player, "받는이", "0");
        assertShown("bank.transfer.bad-amount");
    }

    @Test
    void unavailableReachesChatAndScreen() {
        transfers(false).request(player, "받는이", "10000");
        assertShown("bank.unavailable");
    }

    @Test
    void confirmWithoutPendingReachesChatAndScreen() {
        transfers(true).confirm(player);
        assertShown("bank.transfer.no-pending");
    }

    private void assertShown(String key) {
        assertEquals(List.of(messages.get(key)), chat);
        assertEquals(chat, screen);
    }

    /** 거절 경로는 DB·스케줄러·서버를 쓰지 않으므로 없이 만든다(쓰면 NullPointerException으로 드러난다). */
    private BankTransfers transfers(boolean available) {
        messages.onSent((who, message) -> {
            assertEquals(id, who);
            screen.add(message);
        });
        var payments = (ReceiptPayments) Proxy.newProxyInstance(ReceiptPayments.class.getClassLoader(),
                new Class<?>[]{ReceiptPayments.class}, (p, method, args) -> {
                    if (method.getName().equals("available")) {
                        return available;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
        var service = new BankTransferService(null, payments, null, null, null, null, null, ZoneOffset.UTC,
                Clock.systemUTC(), UUID::randomUUID);
        return new BankTransfers(null, null, null, null, service, null, messages, "money", ZoneOffset.UTC,
                kr.shkworld.shktown.integration.glyphwork.OpenScreen.NONE);
    }
}
