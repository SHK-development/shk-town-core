package kr.shkworld.shktown.command.gift;

import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.gift.GiftStorage;
import kr.shkworld.shktown.persistence.gift.GiftStorage.Gift;
import kr.shkworld.shktown.task.PlayerTasks;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 선물함: 플레이어 {@code /선물함 [받기 <번호>|모두받기]}, 관리자 {@code /shkgift <give|list>}.
 * 수령 순서: 공간 확인(메인) → 수령 기록(비동기, 중복 방지) → 지급(메인). 공간이 부족한 선물은 기록하지 않고 남겨 둔다.
 * 기록 뒤 접속이 끊겼으면 기록을 되돌린다. 기록 뒤 지급 중 예외가 나면 로그에 남기며 (중복 지급보다 유실을 택함) 운영진이 다시 지급한다.
 */
public final class GiftCommands {
    private final JavaPlugin plugin;
    private final GiftStorage storage;
    private final PlayerTasks tasks;
    private final Messages messages;

    public GiftCommands(JavaPlugin plugin, GiftStorage storage, PlayerTasks tasks, Messages messages) {
        this.plugin = plugin;
        this.storage = storage;
        this.tasks = tasks;
        this.messages = messages;
    }

    public void enable() {
        Objects.requireNonNull(plugin.getCommand("선물함"), "plugin.yml에 없는 명령: 선물함").setExecutor(new PlayerSide());
        Objects.requireNonNull(plugin.getCommand("shkgift"), "plugin.yml에 없는 명령: shkgift").setExecutor(new AdminSide());
    }

    // ---- 플레이어 ----

    private final class PlayerSide implements CommandExecutor {
        @Override
        public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage(messages.get("common.player-only"));
                return true;
            }
            if (tasks.busy(player.getUniqueId())) {
                player.sendMessage(messages.get("common.busy"));
                return true;
            }
            if (args.length == 0) {
                list(player);
            } else if (args[0].equals("모두받기")) {
                claim(player, null);
            } else if (args[0].equals("받기") && args.length == 2 && args[1].matches("\\d{1,18}")) {
                claim(player, Long.parseLong(args[1]));
            } else {
                player.sendMessage(messages.get("gift.usage"));
            }
            return true;
        }
    }

    private void list(Player player) {
        long firstSeen = player.getFirstPlayed();
        tasks.run(player, c -> storage.claimable(c, player.getUniqueId(), System.currentTimeMillis(), firstSeen), gifts -> {
            if (gifts.isEmpty()) {
                player.sendMessage(messages.get("gift.empty"));
                return;
            }
            player.sendMessage(messages.get("gift.list-header", "count", gifts.size()));
            for (var gift : gifts) {
                player.sendMessage(messages.get("gift.list-entry", "id", gift.id(), "item", gift.itemId(),
                        "amount", gift.amount(), "memo", gift.memo() == null ? "" : gift.memo()));
            }
        }, () -> player.sendMessage(messages.get("gift.unavailable")));
    }

    /** @param onlyId null이면 받을 수 있는 선물 전부 (공간이 되는 만큼) */
    private void claim(Player player, Long onlyId) {
        var uid = player.getUniqueId();
        long firstSeen = player.getFirstPlayed();
        tasks.run(player, c -> storage.claimable(c, uid, System.currentTimeMillis(), firstSeen), gifts -> {
            var candidates = onlyId == null ? gifts : gifts.stream().filter(g -> g.id() == onlyId).toList();
            if (candidates.isEmpty()) {
                player.sendMessage(messages.get(onlyId == null ? "gift.empty" : "gift.not-found"));
                return;
            }
            // 공간 확인: 누적해서 들어가는 선물만 고른다. 못 고른 선물은 기록하지 않고 남긴다.
            var selected = new ArrayList<Gift>();
            var stacks = new ArrayList<ItemStack>();
            for (var gift : candidates) {
                ItemStack item;
                try {
                    item = CustomItems.create(gift.itemId(), gift.amount());
                } catch (RuntimeException e) {
                    plugin.getLogger().warning("선물 아이템을 만들 수 없어 건너뜀: gift=" + gift.id() + ", item=" + gift.itemId());
                    continue;
                }
                stacks.add(item);
                if (CustomItems.canReceive(player, stacks.toArray(ItemStack[]::new))) {
                    selected.add(gift);
                } else {
                    stacks.removeLast();
                }
            }
            if (selected.isEmpty()) {
                player.sendMessage(messages.get("gift.no-space"));
                return;
            }
            var skipped = candidates.size() - selected.size();
            tasks.run(uid, c -> {
                var claimed = new ArrayList<Gift>();
                var now = System.currentTimeMillis();
                for (var gift : selected) {
                    if (storage.claim(c, gift.id(), uid, now, firstSeen)) {
                        claimed.add(gift);
                    }
                }
                return claimed;
            }, claimed -> deliver(player, claimed, skipped), () -> player.sendMessage(messages.get("gift.unavailable")));
        }, () -> player.sendMessage(messages.get("gift.unavailable")));
    }

    private void deliver(Player player, List<Gift> claimed, int skipped) {
        if (claimed.isEmpty()) {
            player.sendMessage(messages.get("gift.already-claimed"));
            return;
        }
        var uid = player.getUniqueId();
        if (!player.isOnline()) {
            // 접속이 끊겨 줄 수 없다: 기록을 되돌려 다음 접속에 받을 수 있게 한다.
            tasks.run(uid, c -> {
                for (var gift : claimed) {
                    storage.unclaim(c, gift.id(), uid);
                }
                return null;
            }, ignored -> {
            }, () -> plugin.getLogger().severe("선물 수령 기록 되돌리기 실패(받은 것으로 남음): player=" + uid
                    + ", gifts=" + claimed.stream().map(Gift::id).toList()));
            return;
        }
        int given = 0;
        for (var gift : claimed) {
            try {
                int overflow = CustomItems.give(player, CustomItems.create(gift.itemId(), gift.amount()));
                if (overflow > 0) {
                    plugin.getLogger().warning("선물 지급 중 공간 부족 (초과분 드롭): player=" + uid + ", gift=" + gift.id());
                }
                given++;
            } catch (RuntimeException e) {
                plugin.getLogger().log(java.util.logging.Level.SEVERE,
                        "선물 지급 실패 (수령 기록은 남음, 운영진 재지급 필요): player=" + uid + ", gift=" + gift.id(), e);
            }
        }
        player.saveData();
        player.sendMessage(messages.get("gift.claimed", "count", given));
        if (skipped > 0) {
            player.sendMessage(messages.get("gift.left-over", "count", skipped));
        }
    }

    // ---- 관리자 ----

    private final class AdminSide implements CommandExecutor {
        @Override
        public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
            if (!sender.hasPermission("shktown.gift.admin")) {
                sender.sendMessage(messages.get("common.no-permission"));
                return true;
            }
            if (args.length >= 1 && args[0].equalsIgnoreCase("list")) {
                adminList(sender);
                return true;
            }
            if (args.length >= 4 && args[0].equalsIgnoreCase("give")) {
                adminGive(sender, args);
                return true;
            }
            sender.sendMessage("/shkgift give <all|플레이어> <CraftEngine 아이템ID> <수량 1~64> [만료 일수, 0=없음] [메모]");
            sender.sendMessage("/shkgift list");
            return true;
        }
    }

    private void adminGive(CommandSender sender, String[] args) {
        UUID target = null;
        if (!args[1].equalsIgnoreCase("all")) {
            var online = plugin.getServer().getPlayerExact(args[1]);
            var offline = online != null ? online : plugin.getServer().getOfflinePlayerIfCached(args[1]);
            if (offline == null) {
                sender.sendMessage("서버에 접속한 적이 없는 플레이어입니다: " + args[1]);
                return;
            }
            target = offline.getUniqueId();
        }
        var itemId = args[2];
        int amount;
        long days = 0;
        try {
            amount = Integer.parseInt(args[3]);
            if (args.length >= 5) {
                days = Long.parseLong(args[4]);
            }
        } catch (NumberFormatException e) {
            sender.sendMessage("수량과 일수는 숫자여야 합니다.");
            return;
        }
        if (amount < 1 || amount > 64 || days < 0 || days > 3650) {
            sender.sendMessage("수량은 1~64, 만료 일수는 0~3650이어야 합니다.");
            return;
        }
        try {
            CustomItems.create(itemId, amount);
        } catch (RuntimeException e) {
            sender.sendMessage("등록되지 않은 아이템입니다: " + itemId);
            return;
        }
        var memo = args.length >= 6 ? String.join(" ", java.util.Arrays.copyOfRange(args, 5, args.length)) : null;
        if (memo != null && memo.length() > 100) {
            memo = memo.substring(0, 100);
        }
        var now = System.currentTimeMillis();
        Long expires = days == 0 ? null : now + days * 86_400_000L;
        var finalTarget = target;
        var finalMemo = memo;
        var by = sender.getName();
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            try (var c = source().getConnection()) {
                long id = storage.create(c, finalTarget, itemId, amount, finalMemo, by, now, expires);
                plugin.getLogger().info("선물 등록: id=" + id + ", target=" + (finalTarget == null ? "ALL" : finalTarget)
                        + ", item=" + itemId + " x" + amount + ", by=" + by);
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    sender.sendMessage("선물 #" + id + " 등록 완료 (" + (finalTarget == null ? "전체" : args[1]) + ", "
                            + itemId + " x" + amount + ").");
                    var notice = messages.get("gift.arrived");
                    for (var p : plugin.getServer().getOnlinePlayers()) {
                        if (finalTarget == null || p.getUniqueId().equals(finalTarget)) {
                            p.sendMessage(notice);
                        }
                    }
                });
            } catch (Exception e) {
                plugin.getLogger().log(java.util.logging.Level.WARNING, "선물 등록 실패", e);
                plugin.getServer().getScheduler().runTask(plugin, () -> sender.sendMessage("선물을 등록하지 못했습니다."));
            }
        });
    }

    private void adminList(CommandSender sender) {
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            var lines = new ArrayList<String>();
            try (var c = source().getConnection()) {
                for (var gift : storage.recent(c, 10)) {
                    lines.add("#" + gift.id() + " " + gift.kind() + (gift.targetUuid() == null ? "" : " " + gift.targetUuid())
                            + " " + gift.itemId() + " x" + gift.amount() + " 수령 " + storage.claimCount(c, gift.id())
                            + "명, 만료 " + (gift.expiresAt() == null ? "없음" : new java.util.Date(gift.expiresAt()))
                            + ", by " + gift.createdBy());
                }
            } catch (Exception e) {
                plugin.getLogger().log(java.util.logging.Level.WARNING, "선물 조회 실패", e);
                lines.add("조회하지 못했습니다.");
            }
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                sender.sendMessage(lines.isEmpty() ? "등록된 선물이 없습니다." : "최근 선물:");
                lines.forEach(sender::sendMessage);
            });
        });
    }

    private javax.sql.DataSource source;

    public GiftCommands source(javax.sql.DataSource source) {
        this.source = source;
        return this;
    }

    private javax.sql.DataSource source() {
        return source;
    }
}
