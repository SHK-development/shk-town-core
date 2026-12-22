package kr.shkworld.shktown.listener.cooking;

import kr.shkworld.shktown.config.cooking.CookingConfig;
import kr.shkworld.shktown.core.cooking.ReturnRoll;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.alpha.PlayEvents;
import kr.shkworld.shktown.service.vitals.VitalsService;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Map;
import java.util.UUID;
import java.util.random.RandomGenerator;

/**
 * 요리 음식을 먹고 마셨을 때의 효과 (COOK-REQ-030~033, 040~045).
 * <ol>
 *   <li>허기·갈증 변화 (갈증은 음수일 수 있다. 0~100으로 자른다)</li>
 *   <li>버프 부여 (버프 종류와 효과는 vitals.yml, 음식별 지속·횟수는 cooking.yml)</li>
 *   <li>그릇·통조림캔 반환: 다음 틱에 판정한다. 바닐라가 먹은 음식 한 개를 줄인 뒤라야 그 칸이 비는 경우를 센다</li>
 * </ol>
 * 요리 음식이 아니라도 {@code eating.returns}에 있는 아이템(편의점 통조림)은 먹은 뒤 반환 아이템만 돌려준다.
 * 먹는 도중 취소하면 이벤트가 오지 않으므로 아무 효과도 없다. vitals.yml restore가 정한 아이템은 {@link VitalsService}가 맡는다
 * ({@code cooking.yml}에 있는 음식 아이템은 vitals.yml restore에 두지 않는다. 구운 고기도 여기서 처리한다, D-032).
 */
public final class CookingEatListener implements Listener {
    private final JavaPlugin plugin;
    private CookingConfig.Eating eating;
    private Map<String, CookingConfig.Meal> meals;
    private final VitalsService vitals;
    private final Messages messages;
    private final RandomGenerator random;
    private final PlayEvents events;

    public CookingEatListener(JavaPlugin plugin, CookingConfig.Eating eating, Map<String, CookingConfig.Meal> meals,
                              VitalsService vitals, Messages messages, RandomGenerator random, PlayEvents events) {
        this.plugin = plugin;
        this.eating = eating;
        this.meals = meals;
        this.vitals = vitals;
        this.messages = messages;
        this.random = random;
        this.events = events;
    }

    /** cooking.yml이나 vitals.yml을 다시 읽었다. */
    public void reload(CookingConfig.Eating eating, Map<String, CookingConfig.Meal> meals) {
        this.eating = eating;
        this.meals = meals;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onConsume(PlayerItemConsumeEvent event) {
        String itemId = CustomItems.id(event.getItem());
        var meal = meals.get(itemId);
        if (meal == null) {
            giveBackOnly(event.getPlayer(), eating.returns().get(itemId));
            return;
        }
        var player = event.getPlayer();
        var deltas = new java.util.HashMap<String, Integer>();
        deltas.put("hunger", meal.hunger());
        deltas.put("thirst", meal.thirst());
        vitals.change(player, deltas);
        events.record(player, "eat", meal.recipeId());
        UUID id = player.getUniqueId();
        for (var buff : meal.buffs()) {
            if (!vitals.addBuff(id, buff.id(), buff.millis(), buff.uses())) {
                plugin.getLogger().warning("요리 " + meal.recipeId() + "의 버프 " + buff.id() + "이(가) vitals.yml에 없어 건너뜁니다.");
            }
        }
        if (!meal.buffs().isEmpty()) {
            vitals.refreshBuffs(player);
        }
        if (player.getGameMode() == GameMode.CREATIVE) {
            return; // 크리에이티브는 음식이 줄지 않으므로 반환도 없다
        }
        if (meal.bowl()) {
            plugin.getServer().getScheduler().runTask(plugin,
                    () -> giveBack(player, eating.bowlItem(), 1, eating.bowlReturnPercent()));
        }
        if (meal.extra() != null) {
            var extra = meal.extra();
            plugin.getServer().getScheduler().runTask(plugin, () -> giveBack(player, extra.item(), extra.amount(), extra.percent()));
        }
    }

    /**
     * 요리 음식이 아닌 아이템(편의점 황도·꽁치 통조림처럼 허기를 vitals.yml restore가 정하는 아이템)을 먹었을 때의 반환.
     * 허기·갈증은 {@link VitalsService}가 정했으므로 여기서는 {@code cooking.yml eating.returns}에 있는 반환 아이템만 돌려준다 (POL-103).
     */
    private void giveBackOnly(Player player, CookingConfig.Return extra) {
        if (extra == null || player.getGameMode() == GameMode.CREATIVE) {
            return;
        }
        plugin.getServer().getScheduler().runTask(plugin, () -> giveBack(player, extra.item(), extra.amount(), extra.percent()));
    }

    /** 칸 여유가 있으면 확률로 돌려주고, 없으면 사라진다. 바닥에는 떨어뜨리지 않는다 (COOK-REQ-031). */
    private void giveBack(Player player, String itemId, int amount, int percent) {
        if (!player.isOnline()) {
            return;
        }
        ItemStack item;
        try {
            item = CustomItems.create(itemId, amount);
        } catch (IllegalStateException e) {
            plugin.getLogger().warning("반환 아이템 " + itemId + "을(를) 만들 수 없어 건너뜁니다: " + e.getMessage());
            return;
        }
        var outcome = ReturnRoll.roll(CustomItems.canReceive(player, item), percent, random);
        switch (outcome) {
            case RETURNED -> player.getInventory().addItem(item);
            case BROKEN -> player.sendActionBar(messages.get("cooking.return-broken", "item", CustomItems.displayName(itemId)));
            case NO_SPACE -> player.sendActionBar(messages.get("cooking.return-no-space", "item", CustomItems.displayName(itemId)));
        }
    }
}
