package kr.shkworld.shktown.service.civil;

import kr.shkworld.shktown.core.common.Won;
import kr.shkworld.shktown.core.civil.PoliceTeleport;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.transit.SafeTeleportMover;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;

import java.util.Locale;

/** 경찰 이동 결과를 플레이어 문구로 바꾼다 (messages.yml {@code police-tp.*}). */
public final class PoliceTeleportMessages {
    private PoliceTeleportMessages() {}

    public static Component of(Messages messages, PoliceTeleportOutcome outcome) {
        return switch (outcome) {
            case PoliceTeleportOutcome.Arrived arrived -> messages.get("police-tp.arrived", "place", arrived.to().name(),
                    "fee", money(arrived.fee()));
            case PoliceTeleportOutcome.Refused refused -> refused(messages, refused);
            case PoliceTeleportOutcome.InsufficientFunds insufficient ->
                    messages.get("police-tp.insufficient-funds", "fee", money(insufficient.fee()));
            case PoliceTeleportOutcome.Busy ignored -> messages.get("police-tp.busy");
            case PoliceTeleportOutcome.PendingEarlier ignored -> messages.get("police-tp.pending-earlier");
            case PoliceTeleportOutcome.Unavailable ignored -> messages.get("police-tp.unavailable");
            case PoliceTeleportOutcome.Refunded refunded -> refunded.reason().equals(SafeTeleportMover.NO_SAFE_SPOT)
                    ? messages.get("police-tp.no-safe-spot") : messages.get("police-tp.move-failed");
            case PoliceTeleportOutcome.Held ignored -> messages.get("police-tp.held");
            case PoliceTeleportOutcome.RecordFailed ignored -> messages.get("police-tp.record-failed");
        };
    }

    /** 결과를 알린다. 확인이 끝나지 않은 결제는 화면이 열려 있어도 채팅에 거래 번호와 함께 남긴다. */
    public static void show(Messages messages, Player player, PoliceTeleportOutcome outcome) {
        var message = of(messages, outcome);
        switch (outcome) {
            case PoliceTeleportOutcome.Held held -> messages.tellPayment(player, held.txId(), message);
            case PoliceTeleportOutcome.RecordFailed failed -> messages.tellPayment(player, failed.txId(), message);
            case PoliceTeleportOutcome.PendingEarlier pending -> messages.tellPayment(player, pending.existing().orElse(null), message);
            default -> messages.show(player, message);
        }
    }

    private static Component refused(Messages messages, PoliceTeleportOutcome.Refused refused) {
        var state = refused.state() == null ? Component.empty() : messages.get("police-tp.blocked." + refused.state().key());
        return messages.get("police-tp.refused." + key(refused.reason()), "state", state, "fee", money(refused.fee()));
    }

    /** {@link PoliceTeleport.Refusal} 이름 → messages.yml 키 조각 (소문자·하이픈). */
    static String key(PoliceTeleport.Refusal reason) {
        return reason.name().toLowerCase(Locale.ROOT).replace('_', '-');
    }

    private static String money(long amount) {
        return Won.format(amount);
    }
}
