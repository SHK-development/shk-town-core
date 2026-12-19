package kr.shkworld.shktown.command.admin;

import kr.shkworld.shktown.core.gm.GmLookups;
import kr.shkworld.shktown.core.gm.GmSnapshot;
import kr.shkworld.shktown.core.storage.StorageSite;
import kr.shkworld.shktown.listener.gm.GmReadOnlyView;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.gm.GmActions;
import kr.shkworld.shktown.service.gm.GmMenus;
import kr.shkworld.shktown.service.gm.GmSnapshotLoader;
import kr.shkworld.shktown.task.PlayerTasks;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.OptionalLong;

/**
 * GM 화면 명령 (T-CORE-037): {@code /shkgm <플레이어>}로 대상의 스냅샷을 읽어 조회 메뉴를 열고, 메뉴 버튼의 실행 동작을 받는다.
 *
 * <ul>
 *   <li>{@code /shkgm <플레이어>}: 조회 시작. 접속한 적 없는 이름은 거절</li>
 *   <li>{@code /shkgm refresh}: 같은 대상을 다시 읽는다</li>
 *   <li>{@code /shkgm bag}, {@code /shkgm storage <장소>}, {@code /shkgm ender}: 조회 중인 대상의 보관 공간을 읽기 전용으로 연다</li>
 *   <li>{@code /shkgm act <동작> [값...]}, {@code /shkgm reason <번호>|type}, {@code /shkgm confirm}, {@code /shkgm cancel}:
 *       조회 중인 대상에게 관리 동작을 확인 화면을 거쳐 실행한다 ({@link GmActions})</li>
 * </ul>
 * 플레이어 이름이 하위 명령과 같으면 {@code /shkgm lookup <플레이어>}로 조회한다.
 */
public final class GmCommand implements CommandExecutor {
    public static final String NAME = "shkgm";
    public static final String PERMISSION = "shktown.gm";

    private final JavaPlugin plugin;
    private final GmLookups lookups;
    private final GmSnapshotLoader loader;
    private final GmReadOnlyView views;
    private final GmActions actions;
    private final GmMenus menus;
    private final Messages messages;

    public GmCommand(JavaPlugin plugin, GmLookups lookups, GmSnapshotLoader loader, GmReadOnlyView views,
                     GmActions actions, GmMenus menus, Messages messages) {
        this.plugin = plugin;
        this.lookups = lookups;
        this.loader = loader;
        this.views = views;
        this.actions = actions;
        this.menus = menus;
        this.messages = messages;
    }

    public void enable() {
        var command = Objects.requireNonNull(plugin.getCommand(NAME), "plugin.yml에 없는 명령: " + NAME);
        command.setExecutor(this);
        // 탭 완성은 CommandTabs가 등록한다.
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player gm)) {
            sender.sendMessage(messages.get("common.player-only"));
            return true;
        }
        if (!gm.hasPermission(PERMISSION)) {
            return true; // plugin.yml 권한이 먼저 막는다. 여기까지 왔다면 도중에 잃은 경우다.
        }
        if (args.length == 0) {
            gm.sendMessage(messages.get("gm.usage"));
            return true;
        }
        var action = args[0].toLowerCase(Locale.ROOT);
        switch (action) {
            case "refresh" -> refresh(gm);
            case "bag" -> openView(gm, GmReadOnlyView.Kind.BAG, null);
            case "ender" -> openView(gm, GmReadOnlyView.Kind.ENDER, null);
            case "storage" -> storage(gm, args);
            case "act" -> {
                if (args.length >= 2) {
                    actions.act(gm, args[1], List.of(args).subList(2, args.length));
                } else {
                    gm.sendMessage(messages.get("gm.usage"));
                }
            }
            case "reason" -> {
                if (args.length == 2) {
                    actions.reason(gm, args[1]);
                } else {
                    gm.sendMessage(messages.get("gm.usage"));
                }
            }
            case "confirm" -> {
                if (actions.confirm(gm)) {
                    refreshLater(gm);
                }
            }
            case "cancel" -> actions.cancel(gm);
            case "lookup" -> {
                if (args.length == 2) {
                    lookup(gm, args[1]);
                } else {
                    gm.sendMessage(messages.get("gm.usage"));
                }
            }
            default -> {
                if (args.length == 1) {
                    lookup(gm, args[0]);
                } else {
                    gm.sendMessage(messages.get("gm.usage"));
                }
            }
        }
        return true;
    }

    private void lookup(Player gm, String name) {
        var online = plugin.getServer().getPlayerExact(name);
        OfflinePlayer target = online != null ? online : plugin.getServer().getOfflinePlayerIfCached(name);
        if (target == null) {
            gm.sendMessage(messages.get("gm.not-found", "name", name));
            return;
        }
        load(gm, target);
    }

    private void refresh(Player gm) {
        var current = lookups.latest(gm.getUniqueId());
        if (current.isEmpty()) {
            gm.sendMessage(messages.get("gm.no-lookup"));
            return;
        }
        load(gm, plugin.getServer().getOfflinePlayer(current.get().target()));
    }

    /** 메인 스레드: 접속 상태와 Vault 잔액을 읽고, DB 읽기는 비동기로 넘긴다. 결과는 메인 스레드에서 캐시에 넣고 메뉴를 연다. */
    private void load(Player gm, OfflinePlayer target) {
        var gmId = gm.getUniqueId();
        var targetId = target.getUniqueId();
        var name = target.getName() == null ? targetId.toString() : target.getName();
        var live = new GmSnapshotLoader.Live(target.isOnline(),
                target.isOnline() || target.getLastPlayed() <= 0 ? OptionalLong.empty() : OptionalLong.of(target.getLastPlayed()),
                balance(target));
        long ticket = lookups.begin(gmId);
        gm.sendMessage(messages.get("gm.loading", "name", name));
        var scheduler = plugin.getServer().getScheduler();
        PlayerTasks.background(plugin, () -> {
            var snapshot = loader.load(targetId, live);
            scheduler.runTask(plugin, () -> finish(gmId, ticket, targetId, name, snapshot));
        });
    }

    private void finish(java.util.UUID gmId, long ticket, java.util.UUID targetId, String name, GmSnapshot snapshot) {
        var gm = plugin.getServer().getPlayer(gmId);
        if (gm == null) {
            lookups.clear(gmId);
            return;
        }
        if (!lookups.complete(gmId, ticket, new GmLookups.Lookup(targetId, name, snapshot, System.currentTimeMillis()))) {
            return; // 그 사이 새 조회가 시작됐다.
        }
        if (!snapshot.failed().isEmpty()) {
            gm.sendMessage(messages.get("gm.partial", "sections", String.join(", ", snapshot.failed())));
        }
        openMenu(gm);
    }

    private void openMenu(Player gm) {
        menus.main(gm);
    }

    /**
     * SHK 관리 명령은 DB를 비동기로 바꾸기도 해서 바로 다시 읽으면 옛 값이 보인다. config {@code gm.refresh-after-ticks} 뒤
     * 같은 대상을 다시 불러온다 (0 이하이면 하지 않는다). 그 사이 다른 대상을 조회했으면 그 조회를 다시 읽는다.
     */
    private void refreshLater(Player gm) {
        long delay = plugin.getConfig().getLong("gm.refresh-after-ticks", 20);
        if (delay <= 0) {
            return;
        }
        var id = gm.getUniqueId();
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            var online = plugin.getServer().getPlayer(id);
            if (online != null && online.hasPermission(PERMISSION) && lookups.latest(id).isPresent()) {
                refresh(online);
            }
        }, delay);
    }

    private void storage(Player gm, String[] args) {
        var site = args.length == 2 ? StorageSite.parse(args[1]) : java.util.Optional.<StorageSite>empty();
        if (site.isEmpty()) {
            gm.sendMessage(messages.get("gm.storage-usage",
                    "sites", Arrays.stream(StorageSite.values()).map(StorageSite::id).collect(java.util.stream.Collectors.joining(", "))));
            return;
        }
        openView(gm, GmReadOnlyView.Kind.STORAGE, site.get());
    }

    private void openView(Player gm, GmReadOnlyView.Kind kind, StorageSite site) {
        var current = lookups.viewable(gm.getUniqueId(), gm.hasPermission(PERMISSION));
        if (current.isEmpty()) {
            gm.sendMessage(messages.get("gm.no-lookup"));
            return;
        }
        views.open(gm, current.get().target(), current.get().targetName(), kind, site);
    }

    private OptionalLong balance(OfflinePlayer target) {
        var registration = plugin.getServer().getServicesManager().getRegistration(Economy.class);
        if (registration == null) {
            return OptionalLong.empty();
        }
        var balance = registration.getProvider().getBalance(target);
        return Double.isNaN(balance) || Double.isInfinite(balance) ? OptionalLong.empty()
                : OptionalLong.of((long) Math.floor(balance));
    }
}
