package kr.shkworld.shktown.service.workbench;

import kr.shkworld.shktown.core.workbench.Blueprints;
import kr.shkworld.shktown.core.workbench.Recipe;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.repair.RepairItems;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.Damageable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 작업대 한 주기에서 플레이어 인벤토리의 도구·도면·결과물을 다룬다 ({@link WorkbenchEngine}에서 분리, T-CORE-020).
 * 모두 메인 스레드에서 부른다.
 */
final class WorkbenchItems {
    private final Messages messages;
    private final BlueprintItems blueprints;

    WorkbenchItems(Messages messages, BlueprintItems blueprints) {
        this.messages = messages;
        this.blueprints = blueprints;
    }

    /**
     * 제작 결과에 따라 도면을 처리한다 (CRAFT-REQ-014·017, {@link Blueprints#apply}). 쓸 도면은 인벤토리에서 자동으로 고른다
     * ([임시, CRAFT-OPEN-001 개발자 확인 대기]). 한 칸에 여러 장이면 한 장만 처리하고 기회가 줄어든 도면은 따로 돌려준다.
     *
     * @return 도면이 파괴됐다
     */
    boolean useBlueprint(Player player, WorkbenchSession session, Recipe recipe, boolean success) {
        var rules = session.profession().blueprint().orElseThrow();
        var itemId = recipe.blueprint().orElseThrow();
        var found = Blueprints.select(blueprints.candidates(player, itemId, rules.chances()), rules.pick());
        if (found.isEmpty()) {
            return false; // 시작 전에 확인했으므로 거의 없다. 도면 없이 성공/실패가 이미 났으니 더 처리할 것이 없다.
        }
        var picked = found.get();
        boolean protect = session.protect() && CustomItems.has(player, Map.of(rules.protectionItem(), 1));
        var use = Blueprints.apply(picked.chances(), success, protect);
        var inventory = player.getInventory();
        var stack = inventory.getItem(picked.slot());
        switch (use) {
            case Blueprints.Use.Consumed ignored -> removeOne(inventory, picked.slot(), stack);
            case Blueprints.Use.Destroyed ignored -> {
                removeOne(inventory, picked.slot(), stack);
                messages.send(player, "workbench.blueprint.destroyed", "recipe", recipe.name());
            }
            case Blueprints.Use.Protected ignored -> {
                CustomItems.take(player, new HashMap<>(Map.of(rules.protectionItem(), 1)));
                messages.send(player, "workbench.blueprint.protected", "recipe", recipe.name(),
                        "chances", picked.chances());
            }
            case Blueprints.Use.Lowered lowered -> {
                var worn = blueprints.withChances(stack, rules.chances(), lowered.remaining());
                if (stack.getAmount() > 1) {
                    removeOne(inventory, picked.slot(), stack);
                    worn.setAmount(1);
                    CustomItems.give(player, worn);
                } else {
                    inventory.setItem(picked.slot(), worn);
                }
                messages.send(player, "workbench.blueprint.lowered", "recipe", recipe.name(),
                        "chances", lowered.remaining());
            }
        }
        return use instanceof Blueprints.Use.Destroyed;
    }

    private static void removeOne(PlayerInventory inventory, int slot, ItemStack stack) {
        if (stack.getAmount() > 1) {
            stack.setAmount(stack.getAmount() - 1);
            inventory.setItem(slot, stack);
        } else {
            inventory.clear(slot);
        }
    }

    /**
     * 여러 장 쌓인 도면이 실패로 기회가 줄면 묶음에서 떼어 따로 돌려줄 1장 (QA C-5). 기회 수가 달라 기존 묶음에 들어가지 않을 수
     * 있어 별도 칸을 확인한다. 공간이 없으면 바닥에 떨어뜨리지 않고 멈춘다. 떼어 줄 일이 없으면 비어 있다.
     */
    Optional<ItemStack> wornBlueprint(Player player, WorkbenchSession session, Recipe recipe) {
        if (recipe.blueprint().isEmpty()) {
            return Optional.empty();
        }
        var rules = session.profession().blueprint().orElseThrow();
        return Blueprints.select(blueprints.candidates(player, recipe.blueprint().get(), rules.chances()), rules.pick())
                .filter(picked -> picked.chances() > 1)
                .flatMap(picked -> {
                    var stack = player.getInventory().getItem(picked.slot());
                    if (stack == null || stack.getAmount() <= 1) {
                        return Optional.empty();
                    }
                    var worn = blueprints.withChances(stack, rules.chances(), picked.chances() - 1);
                    worn.setAmount(1);
                    return Optional.of(worn);
                });
    }

    /** 쓸 수 있는 도구 (고장 난 도구는 제외). 없으면 null. */
    ItemStack findTool(Player player, String item) {
        for (var stack : player.getInventory().getStorageContents()) {
            // 고장 난(내구도 0) 도구는 쓸 수 없다: 수리를 받아야 다시 쓴다 (REPAIR-REQ-050).
            if (item.equals(CustomItems.id(stack)) && !RepairItems.broken(stack)) {
                return stack;
            }
        }
        return null;
    }

    void wearTool(Player player, Recipe.ToolUse tool) {
        if (tool.durability() == 0) {
            return;
        }
        var stack = findTool(player, tool.item());
        if (stack == null || !(stack.getItemMeta() instanceof Damageable meta)) {
            return;
        }
        int max = meta.hasMaxDamage() ? meta.getMaxDamage() : stack.getType().getMaxDurability();
        if (max <= 0) {
            return;
        }
        int damage = meta.getDamage() + tool.durability();
        // 내구도가 0이 되면 도구는 사라지지 않고 고장 상태로 남는다 (수리 기획서 REPAIR-REQ-050/051).
        meta.setDamage(Math.min(damage, max));
        stack.setItemMeta(meta);
        RepairItems.refreshLore(stack);
        if (damage >= max) {
            messages.send(player, "workbench.tool-broken");
        }
    }

    /**
     * 한 주기에 받을 수 있는 최대 결과물 (보상표면 모든 판정이 성공한 경우)과 성공 시 돌려받는 아이템({@link Recipe#returns()},
     * 스토브 그릇). 공간 확인과 고정 결과물 지급에 쓴다.
     */
    static List<ItemStack> outputs(Recipe recipe) {
        return stacks(recipe.successItems());
    }

    static List<ItemStack> stacks(Map<String, Integer> items) {
        var stacks = new ArrayList<ItemStack>();
        items.forEach((id, amount) -> {
            var sample = CustomItems.create(id, 1);
            int left = amount;
            while (left > 0) {
                int n = Math.min(left, sample.getMaxStackSize());
                stacks.add(CustomItems.create(id, n));
                left -= n;
            }
        });
        return stacks;
    }

    /** 인벤토리(보관 칸)의 커스텀 아이템 ID별 수량. */
    static Map<String, Integer> ownedCounts(Player player) {
        var owned = new HashMap<String, Integer>();
        for (var stack : player.getInventory().getStorageContents()) {
            var id = CustomItems.id(stack);
            if (!id.isEmpty()) {
                owned.merge(id, stack.getAmount(), Integer::sum);
            }
        }
        return owned;
    }
}
