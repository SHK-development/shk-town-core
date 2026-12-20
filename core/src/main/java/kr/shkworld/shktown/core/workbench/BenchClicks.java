package kr.shkworld.shktown.core.workbench;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * 요리 조리대 화면에서 플레이어의 클릭·드래그를 어떻게 처리할지 정한다 (COOK-REQ-011·012). 투입물은 화면 칸에 실제로 놓이므로
 * 바닐라의 놓기·집기는 그대로 두되, 엉뚱한 칸에 들어가거나 칸을 건너뛰어 옮겨지는 동작은 모두 막는다. 이벤트를 읽어 {@link Action}
 * 으로 바꾸는 일은 화면(plugin)이 하고, 여기서는 순수하게 판정만 한다.
 */
public final class BenchClicks {
    private BenchClicks() {}

    /** 클릭 동작의 종류. 바닐라 InventoryAction을 이 몇 가지로 묶는다. */
    public enum Action {
        /** 커서가 빈 채로 칸의 아이템을 집는다 (전부·절반·일부·하나). */
        PICKUP,
        /** 커서의 아이템을 칸에 놓는다 (전부·일부·하나). */
        PLACE,
        /** 커서와 칸의 아이템을 바꾼다. */
        SWAP,
        /** Shift 클릭 (반대편 인벤토리로 옮긴다). */
        SHIFT,
        /** 더블 클릭으로 같은 아이템을 커서에 모은다. */
        COLLECT,
        /** 숫자 키·왼손 바꾸기·버리기·복제 같은 그 밖의 동작. */
        OTHER
    }

    public enum Verdict {
        /** 바닐라가 처리하게 둔다 (이벤트를 취소하지 않는다). */
        ALLOW,
        /** 이벤트를 취소한다. */
        DENY,
        /** 이벤트를 취소하고, 플레이어 인벤토리의 아이템을 재료 칸에 직접 옮긴다. */
        SHIFT_IN
    }

    /**
     * @param rules    칸 규칙
     * @param location 클릭한 곳: 화면 위쪽(조리대 칸), 아래쪽(내 인벤토리), 창 밖
     * @param slot     위쪽 칸의 번호 (위쪽일 때만 쓴다)
     * @param action   클릭 동작
     * @param cursorId 커서에 든 아이템 ID (없으면 빈 문자열)
     */
    public static Verdict click(BenchSlots.Rules rules, Location location, int slot, Action action, String cursorId) {
        return switch (location) {
            case OUTSIDE -> Verdict.ALLOW; // 커서의 아이템을 바닥에 버린다. 투입물이 아니다.
            case BOTTOM -> switch (action) {
                case SHIFT -> Verdict.SHIFT_IN;
                case COLLECT -> Verdict.DENY; // 조리대 칸의 아이템까지 커서로 모은다
                default -> Verdict.ALLOW; // 내 인벤토리 안에서만 일어나는 동작이다
            };
            case TOP -> switch (rules.slots().role(slot)) {
                case NONE -> Verdict.DENY;
                case RESULT -> action == Action.PICKUP || action == Action.SHIFT ? Verdict.ALLOW : Verdict.DENY;
                default -> switch (action) {
                    case PICKUP, SHIFT -> Verdict.ALLOW;
                    case PLACE, SWAP -> rules.accepts(slot, cursorId) ? Verdict.ALLOW : Verdict.DENY;
                    case COLLECT, OTHER -> Verdict.DENY;
                };
            };
        };
    }

    public enum Location { TOP, BOTTOM, OUTSIDE }

    /**
     * 드래그(커서 아이템을 여러 칸에 나눠 놓기): 조리대 칸에 걸친 칸이 모두 그 아이템을 받는 재료 칸이어야 한다. 내 인벤토리
     * 칸만 드래그하면 허용한다.
     *
     * @param topSlots 드래그가 걸친 조리대 칸 번호 (화면 위쪽만)
     */
    public static boolean drag(BenchSlots.Rules rules, Collection<Integer> topSlots, String cursorId) {
        return topSlots.stream().allMatch(slot -> rules.accepts(slot, cursorId));
    }

    /** Shift 클릭으로 아이템을 넣을 수 있는 칸의 현재 상태. */
    public record Cell(int slot, boolean empty, boolean similar, int amount) {}

    /** {@code slot}에 {@code add}개를 더한다. */
    public record Move(int slot, int add) {}

    /**
     * Shift 클릭으로 넣을 곳을 정한다: 같은 아이템이 든 칸을 먼저 채우고, 남으면 빈 칸에 넣는다 (바닐라와 같은 순서).
     *
     * @param cells  이 아이템을 받을 수 있는 칸 (화면 순서). 받을 수 없는 칸은 넣지 않는다
     * @param amount 옮길 수량
     * @param max    한 칸에 들어가는 최대 수량
     * @return 옮길 계획. 다 못 넣으면 넣은 만큼만 담긴다 (남은 것은 원래 자리에 둔다)
     */
    public static List<Move> shift(List<Cell> cells, int amount, int max) {
        var moves = new ArrayList<Move>();
        int left = amount;
        for (var cell : cells) {
            if (left > 0 && !cell.empty() && cell.similar() && cell.amount() < max) {
                int add = Math.min(left, max - cell.amount());
                moves.add(new Move(cell.slot(), add));
                left -= add;
            }
        }
        for (var cell : cells) {
            if (left > 0 && cell.empty()) {
                int add = Math.min(left, max);
                moves.add(new Move(cell.slot(), add));
                left -= add;
            }
        }
        return moves;
    }
}
