package kr.shkworld.shktown.core.common;

import java.util.ArrayList;
import java.util.List;

/**
 * 인벤토리 공간 시뮬레이션 (Bukkit 없음). 슬롯 상태에 요청을 순서대로 넣어 보고 못 넣는 수량을 계산한다.
 * 같은 종류의 판별(ItemStack.isSimilar)은 Bukkit 쪽이 하고, 여기서는 종류 번호(kind)만 비교한다.
 */
public final class StackFit {
    /** kind가 {@link #EMPTY}이면 빈 슬롯. */
    public static final int EMPTY = -1;

    public record Slot(int kind, int amount, int max) {}

    public record Request(int kind, int amount, int max) {}

    private StackFit() {}

    /** 요청을 모두 넣은 뒤에도 남는(넣지 못하는) 총 수량. 0이면 전부 들어간다. 입력은 바꾸지 않는다. */
    public static int overflow(List<Slot> slots, List<Request> requests) {
        var kinds = new ArrayList<Integer>();
        var amounts = new ArrayList<Integer>();
        var maxes = new ArrayList<Integer>();
        for (var slot : slots) {
            boolean empty = slot.kind() == EMPTY || slot.amount() <= 0;
            kinds.add(empty ? EMPTY : slot.kind());
            amounts.add(empty ? 0 : slot.amount());
            maxes.add(slot.max());
        }
        int overflow = 0;
        for (var request : requests) {
            int left = request.amount();
            int max = Math.max(1, request.max());
            for (int i = 0; i < kinds.size() && left > 0; i++) {
                if (kinds.get(i) == request.kind() && amounts.get(i) < max) {
                    int put = Math.min(left, max - amounts.get(i));
                    amounts.set(i, amounts.get(i) + put);
                    left -= put;
                }
            }
            for (int i = 0; i < kinds.size() && left > 0; i++) {
                if (kinds.get(i) == EMPTY) {
                    int put = Math.min(left, max);
                    kinds.set(i, request.kind());
                    amounts.set(i, put);
                    maxes.set(i, max);
                    left -= put;
                }
            }
            overflow += left;
        }
        return overflow;
    }

    public static boolean fits(List<Slot> slots, List<Request> requests) {
        return overflow(slots, requests) == 0;
    }
}
