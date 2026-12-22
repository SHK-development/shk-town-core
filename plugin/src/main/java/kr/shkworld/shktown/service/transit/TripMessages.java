package kr.shkworld.shktown.service.transit;

import kr.shkworld.shktown.core.transit.Refusal;
import kr.shkworld.shktown.message.Messages;
import net.kyori.adventure.text.Component;

import java.util.Locale;

/** 이용 결과를 플레이어 문구로 바꾼다 (messages.yml {@code transit.*}). 명령·이후 NPC/GUI가 같은 문구를 쓴다. */
public final class TripMessages {
    private TripMessages() {}

    public static Component of(Messages messages, TripOutcome outcome) {
        return switch (outcome) {
            case TripOutcome.Arrived arrived -> messages.get("transit.arrived", "station", arrived.to().name(),
                    "fare", String.format("%,d", arrived.fare()));
            case TripOutcome.Refused refused -> refused(messages, refused);
            case TripOutcome.Busy ignored -> messages.get("transit.busy");
            case TripOutcome.PendingEarlier ignored -> messages.get("transit.pending-earlier");
            case TripOutcome.Unavailable ignored -> messages.get("transit.unavailable");
            case TripOutcome.Refunded refunded -> refunded.reason().equals(SafeTeleportMover.NO_SAFE_SPOT)
                    ? messages.get("transit.no-safe-spot") : messages.get("transit.move-failed");
            case TripOutcome.Held ignored -> messages.get("transit.held");
            case TripOutcome.RecordFailed ignored -> messages.get("transit.record-failed");
        };
    }

    /** 요금을 확보하지 못한 까닭. */
    static Component notReserved(Messages messages, TripEscrowService.Reserved reserved, long fare) {
        return switch (reserved) {
            case TripEscrowService.Reserved.Insufficient ignored ->
                    refused(messages, new TripOutcome.Refused(Refusal.INSUFFICIENT_FUNDS, null, fare));
            case TripEscrowService.Reserved.Busy ignored -> messages.get("transit.busy");
            case TripEscrowService.Reserved.Unknown ignored -> messages.get("transit.held");
            case TripEscrowService.Reserved.Paid ignored -> Component.empty();
        };
    }

    private static Component refused(Messages messages, TripOutcome.Refused refused) {
        var state = refused.state() == null ? Component.empty() : messages.get("transit.blocked." + refused.state().key());
        return messages.get("transit.refused." + key(refused.reason()), "state", state, "fare",
                String.format("%,d", refused.fare()));
    }

    /** {@link Refusal} 이름 → messages.yml 키 조각 (소문자·하이픈). */
    static String key(Refusal reason) {
        return reason.name().toLowerCase(Locale.ROOT).replace('_', '-');
    }
}
