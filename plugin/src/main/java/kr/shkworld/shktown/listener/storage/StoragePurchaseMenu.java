package kr.shkworld.shktown.listener.storage;

import kr.shkworld.shktown.core.common.ServiceGate;
import kr.shkworld.shktown.core.storage.StoragePrices;
import kr.shkworld.shktown.core.storage.StorageSite;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.credit.CreditStorage;
import kr.shkworld.shktown.persistence.storage.StorageBoxStorage;
import kr.shkworld.shktown.service.economy.ItemPurchaseService;
import kr.shkworld.shktown.service.economy.ItemPurchases;
import kr.shkworld.shktown.service.storage.StorageExpansion;
import kr.shkworld.shktown.task.PlayerTasks;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.sql.SQLException;
import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** 창고 해금(게임머니)·확장(크레딧) 확인 화면. */
public final class StoragePurchaseMenu implements Listener {
    private static final int CONFIRM_SLOT = 4;

    private static final class Menu implements InventoryHolder {
        private final StorageSite site;
        private final int rows;
        /** 화면에 보인 가격. 결제하기 전에 설정이 바뀌었으면 결제하지 않는다. */
        private final StoragePrices prices;
        private Inventory inventory;

        private Menu(StorageSite site, int rows, StoragePrices prices) {
            this.site = site;
            this.rows = rows;
            this.prices = prices;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private record State(int rows, long credits) {}

    private final JavaPlugin plugin;
    private final StorageBoxStorage boxes;
    private final CreditStorage credits;
    private StoragePrices prices;
    private final StorageExpansion expansion;
    /** 검증된 MeowEco가 없으면 null: 해금(게임머니)을 막는다. */
    private final ItemPurchases purchases;
    private final String currency;
    private final StorageSessions sessions;
    private final PlayerTasks tasks;
    private final ServiceGate gate;
    private final Messages messages;
    private final Set<UUID> buying = new HashSet<>();

    public StoragePurchaseMenu(JavaPlugin plugin, StorageBoxStorage boxes, CreditStorage credits, StoragePrices prices,
                               StorageExpansion expansion, ItemPurchases purchases, String currency,
                               StorageSessions sessions, PlayerTasks tasks, ServiceGate gate, Messages messages) {
        this.plugin = plugin;
        this.boxes = boxes;
        this.credits = credits;
        this.prices = prices;
        this.expansion = expansion;
        this.purchases = purchases;
        this.currency = currency;
        this.sessions = sessions;
        this.tasks = tasks;
        this.gate = gate;
        this.messages = messages;
    }

    /** 다시 읽은 가격으로 바꾼다. 열려 있는 확인 화면은 다시 열어야 결제할 수 있다. 메인 스레드. */
    public void reload(StoragePrices prices) {
        this.prices = prices;
    }

    public void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    public void show(Player player, StorageSite site) {
        var id = player.getUniqueId();
        tasks.run(player, connection -> new State(
                boxes.find(connection, id, site).map(StorageBoxStorage.Box::rows).orElse(0),
                credits.balance(connection, id)), state -> {
            if (!player.isOnline()) {
                return;
            }
            if (state.rows() >= StoragePrices.MAX_ROWS) {
                messages.send(player, "storage.max", "site", site.displayName());
                return;
            }
            var menu = new Menu(site, state.rows(), prices);
            menu.inventory = plugin.getServer().createInventory(menu, 9,
                    messages.get("storage.buy-title", "site", site.displayName()));
            menu.inventory.setItem(CONFIRM_SLOT, button(site, state));
            player.openInventory(menu.inventory);
        }, () -> messages.send(player, "storage.unavailable"));
    }

    private ItemStack button(StorageSite site, State state) {
        var item = new ItemStack(Material.CHEST);
        var price = state.rows() == 0
                ? messages.get("storage.price-money", "price", prices.firstRow())
                : messages.get("storage.price-credit", "price", prices.creditsForNext(state.rows()),
                        "balance", state.credits());
        item.editMeta(meta -> {
            meta.displayName(messages.get("storage.buy-button", "site", site.displayName(), "row", state.rows() + 1)
                    .decoration(TextDecoration.ITALIC, false));
            meta.lore(List.of(price.decoration(TextDecoration.ITALIC, false)));
        });
        return item;
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Menu) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Menu menu)) {
            return;
        }
        event.setCancelled(true);
        if (event.getRawSlot() != CONFIRM_SLOT || !(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        // 이벤트 안에서는 화면을 닫지 않는다 (Bukkit 규칙). 화면이 그대로일 때만 결제해 연타를 한 번으로 만든다.
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (player.isOnline() && player.getOpenInventory().getTopInventory().getHolder() == menu) {
                player.closeInventory();
                buy(player, menu);
            }
        });
    }

    private void buy(Player player, Menu menu) {
        var id = player.getUniqueId();
        if (!gate.accepting()) {
            messages.show(player, gate.refusal());
            return;
        }
        if (!menu.prices.equals(prices)) {
            messages.send(player, "storage.changed");
            return;
        }
        if (menu.rows == 0 && !ItemPurchases.usable(purchases)) {
            messages.send(player, "common.purchase-unavailable");
            return;
        }
        if (!buying.add(id)) {
            messages.send(player, "common.busy");
            return;
        }
        if (menu.rows == 0) {
            unlock(player, menu.site, menu.prices.firstRow());
        } else {
            expand(player, menu.site, menu.rows, menu.prices.creditsForNext(menu.rows));
        }
    }

    /** 1열: 게임머니 영수증 결제. 거래 확정과 해금이 같은 DB 트랜잭션이다. */
    private void unlock(Player player, StorageSite site, BigDecimal price) {
        var id = player.getUniqueId();
        // 화면을 띄운 뒤 이미 해금됐다면 출금하지 않는다 (출금 후 지급 실패 방지).
        tasks.run(id, connection -> boxes.find(connection, id, site).isPresent(), unlocked -> {
            if (unlocked) {
                buying.remove(id);
                messages.send(player, "storage.changed");
            } else if (player.isOnline()) {
                charge(player, site, price);
            } else {
                buying.remove(id);
            }
        }, () -> {
            buying.remove(id);
            messages.send(player, "storage.unavailable");
        });
    }

    private void charge(Player player, StorageSite site, BigDecimal price) {
        var id = player.getUniqueId();
        var key = "storage:" + site.id();
        var request = new ItemPurchaseService.Request(id, key, key, 1, price, currency);
        purchases.buy(player, request, () -> {}, connection -> {
            if (!boxes.addRow(connection, id, site, 0)) {
                throw new SQLException("이미 해금된 창고라 해금하지 못했습니다: " + id + " " + site.id());
            }
        }, (outcome, txId) -> {
            buying.remove(id);
            switch (outcome) {
                case CONFIRMED -> bought(player, site, 1);
                case CANCELLED -> messages.send(player, "storage.money-short");
                case DUPLICATE -> messages.send(player, "common.busy");
                case HELD, RECORD_FAILED -> messages.tellPayment(player, txId, "common.purchase-held");
                case UNAVAILABLE -> messages.send(player, "storage.unavailable");
            }
        });
    }

    private void expand(Player player, StorageSite site, int rows, long price) {
        var id = player.getUniqueId();
        tasks.runSelfConnecting(id, () -> expansion.buy(id, site, rows, price), result -> {
            buying.remove(id);
            switch (result) {
                case EXPANDED -> bought(player, site, rows + 1);
                case INSUFFICIENT -> messages.send(player, "storage.credit-short");
                case CHANGED -> messages.send(player, "storage.changed");
            }
        }, () -> {
            buying.remove(id);
            messages.send(player, "storage.unavailable");
        });
    }

    private void bought(Player player, StorageSite site, int rows) {
        sessions.resize(player.getUniqueId(), site, rows);
        messages.send(player, "storage.bought", "site", site.displayName(), "slots", rows * 9);
    }
}
