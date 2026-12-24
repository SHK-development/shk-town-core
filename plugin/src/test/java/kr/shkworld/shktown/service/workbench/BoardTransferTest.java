package kr.shkworld.shktown.service.workbench;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.HashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 손 → 조리대 칸 이동의 개수 계산 (COOK-REQ-010): 칸이 받은 만큼만 손에서 빠지고, 합계는 늘지도 줄지도 않는다.
 * 서버 없이 {@code Inventory.addItem}의 계약(같은 종류에 먼저 합치고, 못 넣은 것을 돌려줌)만 흉내 낸 칸으로 확인한다.
 */
class BoardTransferTest {
    private static final int STACK = 64;

    /** Registry가 필요한 Material 없이 종류(문자열)와 개수만 가진 묶음. */
    private static final class Fake extends ItemStack {
        private final String kind;
        private int amount;

        Fake(String kind, int amount) {
            this.kind = kind;
            this.amount = amount;
        }

        @Override
        public int getAmount() {
            return amount;
        }

        @Override
        public void setAmount(int amount) {
            this.amount = amount;
        }

        @Override
        public boolean isEmpty() {
            return amount <= 0;
        }

        @Override
        public boolean isSimilar(ItemStack other) {
            return kind.equals(kind(other));
        }

        @Override
        public int getMaxStackSize() {
            return STACK;
        }

        @Override
        public ItemStack clone() {
            return new Fake(kind, amount);
        }
    }

    private static String kind(ItemStack stack) {
        return ((Fake) stack).kind;
    }

    /** type과 개수만 보는 칸 {@code size}개짜리 인벤토리. */
    private static Inventory slots(int size, int... preset) {
        var items = new ItemStack[size];
        for (int i = 0; i < preset.length; i++) {
            items[i] = new Fake("carrot", preset[i]);
        }
        return (Inventory) Proxy.newProxyInstance(Inventory.class.getClassLoader(), new Class<?>[] {Inventory.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("addItem")) {
                        var left = new HashMap<Integer, ItemStack>();
                        var given = (ItemStack[]) args[0];
                        for (int n = 0; n < given.length; n++) {
                            int remaining = given[n].getAmount();
                            for (int i = 0; i < items.length && remaining > 0; i++) {
                                if (items[i] != null && kind(items[i]).equals(kind(given[n]))) {
                                    int add = Math.min(remaining, STACK - items[i].getAmount());
                                    items[i].setAmount(items[i].getAmount() + add);
                                    remaining -= add;
                                }
                            }
                            for (int i = 0; i < items.length && remaining > 0; i++) {
                                if (items[i] == null) {
                                    int add = Math.min(remaining, STACK);
                                    items[i] = new Fake(kind(given[n]), add);
                                    remaining -= add;
                                }
                            }
                            if (remaining > 0) {
                                left.put(n, new Fake(kind(given[n]), remaining));
                            }
                        }
                        return left;
                    }
                    if (method.getName().equals("getItem")) {
                        return items[(int) args[0]];
                    }
                    if (method.getName().equals("setItem")) {
                        items[(int) args[0]] = (ItemStack) args[1];
                        return null;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private static int stored(Inventory inventory, int size) {
        int total = 0;
        for (int i = 0; i < size; i++) {
            var stack = inventory.getItem(i);
            total += stack == null ? 0 : stack.getAmount();
        }
        return total;
    }

    private static ItemStack hand(int amount) {
        return new Fake("carrot", amount);
    }

    @Test
    void movesWholeStackAndLeavesHandEmpty() {
        var inventory = slots(9);
        var result = BoardTransfer.move(inventory, hand(10), 0);
        assertEquals(10, result.moved());
        assertNull(result.rest());
        assertEquals(10, stored(inventory, 9));
    }

    @Test
    void doesNotChangeTheGivenHandStack() {
        var held = hand(10);
        BoardTransfer.move(slots(9), held, 0);
        assertEquals(10, held.getAmount(), "손 묶음은 호출자가 결과대로 직접 바꾼다");
    }

    @Test
    void limitMovesOnlyThatManyAndKeepsTheRestInHand() {
        var inventory = slots(9);
        var result = BoardTransfer.move(inventory, hand(10), 3);
        assertEquals(3, result.moved());
        assertEquals(7, result.rest().getAmount());
        assertEquals(3, stored(inventory, 9));
    }

    @Test
    void limitLargerThanHandMovesEverything() {
        var result = BoardTransfer.move(slots(9), hand(2), 5);
        assertEquals(2, result.moved());
        assertNull(result.rest());
    }

    @Test
    void overflowStaysInHandSoNothingIsLost() {
        // 한 칸뿐이고 이미 60개: 4개만 들어가고 6개는 손에 남는다
        var inventory = slots(1, 60);
        var result = BoardTransfer.move(inventory, hand(10), 0);
        assertEquals(4, result.moved());
        assertEquals(6, result.rest().getAmount());
        assertEquals(64, stored(inventory, 1));
        assertEquals(10, result.moved() + result.rest().getAmount(), "칸이 받은 개수 + 손에 남은 개수 = 원래 손의 개수");
    }

    @Test
    void fullBoardMovesNothing() {
        var inventory = slots(1, 64);
        var result = BoardTransfer.move(inventory, hand(5), 0);
        assertEquals(0, result.moved());
        assertEquals(5, result.rest().getAmount());
        assertEquals(64, stored(inventory, 1));
    }

    @Test
    void stackLargerThanOneSlotSpillsAcrossSlots() {
        var inventory = slots(2);
        var result = BoardTransfer.move(inventory, hand(64), 0);
        assertEquals(64, result.moved());
        assertNull(result.rest());
        assertEquals(64, stored(inventory, 2));
    }

    @Test
    void moveToUsesOnlyTheGivenSlotsAndMergesFirst() {
        var inventory = slots(4, 5, 60);
        var result = BoardTransfer.moveTo(inventory, java.util.List.of(1, 2), hand(20), 10);
        assertEquals(10, result.moved());
        assertEquals(10, result.rest().getAmount());
        assertEquals(5, inventory.getItem(0).getAmount());
        assertEquals(64, inventory.getItem(1).getAmount());
        assertEquals(6, inventory.getItem(2).getAmount());
        assertNull(inventory.getItem(3));
    }

    @Test
    void moveToKeepsWhatDoesNotFit() {
        var inventory = slots(3, 5, 60);
        var result = BoardTransfer.moveTo(inventory, java.util.List.of(1), hand(20), 20);
        assertEquals(4, result.moved());
        assertEquals(16, result.rest().getAmount());
        assertEquals(5 + 64, stored(inventory, 3));
    }
}
