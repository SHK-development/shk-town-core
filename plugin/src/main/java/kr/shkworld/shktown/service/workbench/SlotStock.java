package kr.shkworld.shktown.service.workbench;

import kr.shkworld.shktown.integration.craftengine.CustomItems;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 플레이어가 조리대에 올려놓은 투입물 (요리 COOK-REQ-010~012). 재료는 {@code inputs} 칸에서만 꺼내고, 결과물은 {@code results}
 * 칸에 넣는다. 결과 칸이 없으면(도마·믹싱볼처럼 화면이 없는 조리대) 결과물은 {@code resultsTo}(보통 플레이어 인벤토리)로 간다.
 *
 * <p>칸 내용이 바뀌면 {@link #changed()}로 알린다: 엔진이 투입물 기록({@link CustodyJournal})을 갱신해, 서버가 비정상 종료해도
 * 다음 접속 때 돌려줄 수 있게 한다. 화면·도마에서 플레이어가 인벤토리와 칸 사이로 옮긴 뒤에는 화면 쪽이 {@link #changed()}를
 * 불러 플레이어 저장본도 함께 맞춘다(옮긴 것인지 여부를 리스너에 넘긴다).
 * 메인 스레드에서만 쓴다.
 */
public final class SlotStock implements WorkbenchStock {
    private final Inventory inventory;
    private final int[] inputs;
    private final int[] results;
    private final WorkbenchStock resultsTo;
    /** 인자: 플레이어 인벤토리와 칸 사이로 옮긴 변경이면 true, 조리 주기·반환처럼 칸만 바뀐 변경이면 false. */
    private java.util.function.Consumer<Boolean> listener = moved -> {};

    /**
     * @param inventory 투입물을 담는 인벤토리 (화면이 있으면 그 화면, 없으면 보이지 않는 보관용 인벤토리)
     * @param inputs    재료를 꺼낼 칸
     * @param results   결과물을 넣을 칸 (비어 있으면 {@code resultsTo}로 지급)
     * @param resultsTo 결과 칸이 없을 때 결과물을 받을 곳
     */
    public SlotStock(Inventory inventory, int[] inputs, int[] results, WorkbenchStock resultsTo) {
        this.inventory = inventory;
        this.inputs = inputs.clone();
        this.results = results.clone();
        this.resultsTo = resultsTo;
    }

    /** 칸 내용이 바뀔 때 부를 동작 (엔진이 연결한다). */
    void onChange(java.util.function.Consumer<Boolean> listener) {
        this.listener = listener;
    }

    public Inventory inventory() {
        return inventory;
    }

    /** 플레이어가 인벤토리와 칸 사이로 아이템을 옮겼다 (화면 조작·도마 투입 뒤 부른다). */
    public void changed() {
        listener.accept(true);
    }

    @Override
    public boolean has(Map<String, Integer> items) {
        var owned = owned();
        return items.entrySet().stream().allMatch(e -> owned.getOrDefault(e.getKey(), 0) >= e.getValue());
    }

    @Override
    public void take(Map<String, Integer> items) {
        var left = new HashMap<>(items);
        for (int slot : inputs) {
            var stack = inventory.getItem(slot);
            String id = CustomItems.id(stack);
            int needed = left.getOrDefault(id, 0);
            if (needed == 0) {
                continue;
            }
            int taken = Math.min(needed, stack.getAmount());
            left.put(id, needed - taken);
            if (taken == stack.getAmount()) {
                inventory.clear(slot);
            } else {
                stack.setAmount(stack.getAmount() - taken);
                inventory.setItem(slot, stack);
            }
        }
        listener.accept(false);
    }

    @Override
    public boolean canReceive(ItemStack... items) {
        if (results.length == 0) {
            return resultsTo.canReceive(items);
        }
        return CustomItems.canReceive(resultContents(), items);
    }

    @Override
    public void give(ItemStack item) {
        if (results.length == 0) {
            resultsTo.give(item);
            return;
        }
        var left = item.clone();
        for (int slot : results) { // 같은 아이템 묶음에 먼저 합치고, 남으면 빈 칸에
            var stack = inventory.getItem(slot);
            if (stack != null && !stack.isEmpty() && stack.isSimilar(left)) {
                int moved = Math.min(left.getAmount(), stack.getMaxStackSize() - stack.getAmount());
                if (moved > 0) {
                    stack.setAmount(stack.getAmount() + moved);
                    inventory.setItem(slot, stack);
                    left.setAmount(left.getAmount() - moved);
                }
            }
            if (left.getAmount() == 0) {
                break;
            }
        }
        for (int slot = 0; slot < results.length && left.getAmount() > 0; slot++) {
            var stack = inventory.getItem(results[slot]);
            if (stack == null || stack.isEmpty()) {
                var part = left.clone();
                part.setAmount(Math.min(left.getAmount(), left.getMaxStackSize()));
                inventory.setItem(results[slot], part);
                left.setAmount(left.getAmount() - part.getAmount());
            }
        }
        if (left.getAmount() > 0) { // canReceive 확인 뒤라 오지 않는다. 와도 잃지 않게 받을 곳으로 보낸다
            resultsTo.give(left);
        }
        listener.accept(false);
    }

    /** {@code ids}에 없는 재료 묶음 (사본). */
    List<ItemStack> inputsExcept(Set<String> ids) {
        var found = new ArrayList<ItemStack>();
        for (int slot : inputs) {
            var stack = inventory.getItem(slot);
            if (stack != null && !stack.isEmpty() && !ids.contains(CustomItems.id(stack))) {
                found.add(stack.clone());
            }
        }
        return found;
    }

    /** {@link #inputsExcept}가 돌려준 묶음의 칸을 비운다. 호출자가 그 사본을 돌려준 뒤 {@link #changed()}를 부른다. */
    void clearInputsExcept(Set<String> ids) {
        for (int slot : inputs) {
            var stack = inventory.getItem(slot);
            if (stack != null && !stack.isEmpty() && !ids.contains(CustomItems.id(stack))) {
                inventory.clear(slot);
            }
        }
    }

    @Override
    public Map<String, Integer> owned() {
        var owned = new HashMap<String, Integer>();
        for (int slot : inputs) {
            var stack = inventory.getItem(slot);
            var id = CustomItems.id(stack);
            if (!id.isEmpty()) {
                owned.merge(id, stack.getAmount(), Integer::sum);
            }
        }
        return owned;
    }

    /** 투입·결과 칸의 모든 아이템 (사본, 투입물 기록용). */
    public List<ItemStack> contents() {
        var all = new ArrayList<ItemStack>();
        for (int[] slots : new int[][] {inputs, results}) {
            for (int slot : slots) {
                Optional.ofNullable(inventory.getItem(slot)).filter(s -> !s.isEmpty()).map(ItemStack::clone).ifPresent(all::add);
            }
        }
        return all;
    }

    /** 투입·결과 칸을 모두 비우고 들어 있던 것을 돌려준다 (반환할 때). */
    public List<ItemStack> drain() {
        var all = contents();
        for (int[] slots : new int[][] {inputs, results}) {
            for (int slot : slots) {
                inventory.clear(slot);
            }
        }
        listener.accept(false);
        return all;
    }

    private ItemStack[] resultContents() {
        var contents = new ItemStack[results.length];
        for (int i = 0; i < results.length; i++) {
            contents[i] = inventory.getItem(results[i]);
        }
        return contents;
    }
}
