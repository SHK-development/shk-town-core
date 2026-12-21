package kr.shkworld.shktown.command.admin;

import kr.shkworld.shktown.core.license.LicenseCategory;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.integration.craftengine.CustomItems;
import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.service.audit.AdminAudit;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 개발 서버 전용 테스트 명령 (S13 확정 정책). config.yml의 dev-commands.enabled가 true일 때만 동작하고(기본 꺼짐, 운영 서버는 켜지 않는다)
 * shktown.dev 권한이 필요하다. 이후 콘텐츠를 개발할 때 필요한 테스트 명령을 이 클래스에 하위 명령으로 추가한다.
 *
 * <p>재화·아이템·등급을 바꾸는 give·money·grade는 끝에 사유를 받고 운영 행위 기록을 남긴다(POL-101, operations.md 8.2).
 * fill·empty·reset-daily는 개발 도구로 보고 사유를 받지 않는다(PM 2026-12-19).
 *
 * <p>인자 없이 {@code /shkdev}를 치면 개발 GUI({@link DevMenu})를 연다(POL-114 ⑥). GUI 버튼은 {@link DevActions}의 같은
 * 메서드를 부르며, 고정 사유(config dev-commands.gui.reason)로 같은 운영 행위 기록을 경로 gui로 남긴다.
 */
public final class DevCommands implements CommandExecutor, TabCompleter, DevActions {
    static final String PERMISSION = "shktown.dev";
    /** 실행기가 받는 하위 명령. 하위 명령을 추가하면 onCommand의 switch와 함께 여기에도 더한다. */
    static final List<String> SUBCOMMANDS = List.of("give", "fill", "empty", "money", "grade", "reset-daily", "preset");
    private static final List<String> MONEY_MODES = List.of("set", "add", "take");
    /** 등급 설정만 쓴다 (경험치 상한 등록 없음). */
    private static final kr.shkworld.shktown.persistence.license.LifeLicenseRepository LIFE =
            new kr.shkworld.shktown.persistence.license.LifeLicenseRepository();
    private static final List<String> GRADES = List.of("9", "8", "7", "6", "5", "4", "3", "2", "1");

    private final JavaPlugin plugin;
    private final boolean enabled;
    private final java.util.function.Supplier<javax.sql.DataSource> database;
    private final java.util.function.Supplier<List<String>> itemIds;
    private final AdminAudit audit;
    /** 인자 없는 /shkdev가 여는 화면. 없으면 사용법을 보여 준다. */
    private java.util.function.Consumer<Player> menu;
    /** GUI 버튼 동작의 사유 (config dev-commands.gui.reason). */
    private String guiReason = "개발 GUI";
    private DevPresetCommands presets;

    public DevCommands(JavaPlugin plugin, boolean enabled, java.util.function.Supplier<javax.sql.DataSource> database,
                       AdminAudit audit) {
        this(plugin, enabled, database, CustomItems::ids, audit);
    }

    /** itemIds: give 탭 완성 후보 (서버에서는 CraftEngine 등록 아이템, 테스트에서는 고정 목록). */
    DevCommands(JavaPlugin plugin, boolean enabled, java.util.function.Supplier<javax.sql.DataSource> database,
                java.util.function.Supplier<List<String>> itemIds, AdminAudit audit) {
        this.plugin = plugin;
        this.enabled = enabled;
        this.database = database;
        this.itemIds = itemIds;
        this.audit = audit;
    }

    /** /shkdev preset 하위 명령 (테스트 계정 프리셋). 없으면 preset은 사용법만 보여 준다. */
    public void presets(DevPresetCommands presets) {
        this.presets = presets;
    }

    /** 인자 없는 /shkdev가 열 개발 GUI와 GUI 동작의 사유를 정한다. */
    public void menu(java.util.function.Consumer<Player> opener, String reason) {
        this.menu = opener;
        this.guiReason = reason;
    }

    /** 개발 GUI를 쓸 수 있는 사람: 명령이 켜져 있고 shktown.dev 권한이 있다. */
    public boolean canUse(Player player) {
        return enabled && player.hasPermission(PERMISSION);
    }

    /** GUI 버튼 동작의 운영 행위 요청. 사유는 고정값이며, 명령과 같은 기록(admin_actions)에 경로 gui로 남는다. */
    AdminAudit.Request guiRequest(Player player, String action) {
        return audit.request(player, kr.shkworld.shktown.core.audit.AdminAction.GUI, action, guiReason);
    }

    /**
     * 사유가 시작하는 인자 위치. 수량·경험치처럼 생략할 수 있는 숫자 인자가 있으면 그 뒤부터다.
     * 사유를 받지 않는 하위 명령은 -1.
     */
    static int reasonFrom(String[] args) {
        return switch (args[0]) {
            case "give" -> {
                int at = 2;
                if (at < args.length && isNumber(args[at])) at++;
                if (at < args.length && args[at].equalsIgnoreCase("untradable")) at++;
                yield at;
            }
            case "money" -> 3;
            case "grade" -> args.length > 3 && isNumber(args[3]) ? 4 : 3;
            case "preset" -> args.length > 1 && args[1].equals("list") ? -1 : 3;
            default -> -1;
        };
    }

    private static boolean isNumber(String text) {
        return text.matches("-?\\d+");
    }

    /**
     * 탭 완성. 명령이 꺼져 있거나 권한이 없거나 플레이어가 아니면 아무 후보도 주지 않는다(null을 돌려주면 서버가 플레이어
     * 이름을 보여 주므로 빈 목록). 후보는 목록을 따로 두지 않고 실행기가 실제로 받는 값에서 만든다: 직업은 생활
     * {@link LicenseType}, 아이템은 CraftEngine 등록 ID, 등급은 1~9.
     */
    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!enabled || !(sender instanceof Player) || !sender.hasPermission(PERMISSION) || args.length == 0) {
            return List.of();
        }
        String typed = args[args.length - 1];
        if (args.length == 1) {
            return startingWith(SUBCOMMANDS, typed);
        }
        List<String> candidates = switch (args[0]) {
            case "give" -> switch (args.length) {
                case 2 -> itemIds.get();
                case 3 -> List.of("1", "10", "20", "untradable");
                case 4 -> isNumber(args[2]) ? List.of("untradable") : List.of();
                default -> List.of();
            };
            case "money" -> switch (args.length) {
                case 2 -> MONEY_MODES;
                case 3 -> List.of("1000", "100000");
                default -> List.of();
            };
            case "grade" -> switch (args.length) {
                case 2 -> JOBS;
                case 3 -> GRADES;
                case 4 -> List.of("0");
                default -> List.of();
            };
            case "preset" -> presets == null ? List.of() : presets.candidates(args);
            default -> List.of(); // fill·empty·reset-daily는 인자 없음
        };
        if (args[0].equals("give") && args.length == 2) {
            // shktown:slaughter_ticket을 "slaughter"로도 찾을 수 있게 namespace 뒤 이름도 비교한다
            String prefix = typed.toLowerCase(java.util.Locale.ROOT);
            return candidates.stream().filter(id -> id.toLowerCase(java.util.Locale.ROOT).startsWith(prefix)
                    || id.substring(id.indexOf(':') + 1).toLowerCase(java.util.Locale.ROOT).startsWith(prefix)).toList();
        }
        var out = new ArrayList<>(startingWith(candidates, typed));
        // 사유 자리는 입력을 마친 인자만 보고 정한다 (지금 치는 칸이 생략 가능한 숫자 칸이면 숫자와 사유를 함께 보여 줌)
        int from = reasonFrom(Arrays.copyOf(args, args.length - 1));
        if (from > 0 && args.length - 1 >= from) {
            out.addAll(audit.completeReason("dev." + args[0], args, from));
        }
        return out;
    }

    private static List<String> startingWith(List<String> candidates, String typed) {
        String prefix = typed.toLowerCase(java.util.Locale.ROOT);
        return candidates.stream().filter(candidate -> candidate.toLowerCase(java.util.Locale.ROOT).startsWith(prefix)).toList();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!enabled) {
            sender.sendMessage("개발용 테스트 명령이 꺼져 있습니다. (config.yml dev-commands.enabled)");
            return true;
        }
        if (!(sender instanceof Player player)) {
            sender.sendMessage("플레이어만 사용할 수 있습니다.");
            return true;
        }
        if (args.length == 0) {
            if (menu == null) {
                return usage(player);
            }
            menu.accept(player);
            return true;
        }
        switch (args[0]) {
            case "give" -> give(player, args);
            case "fill" -> fill(player);
            case "empty" -> empty(player);
            case "money" -> money(player, args);
            case "grade" -> grade(player, args);
            case "reset-daily" -> resetDaily(player);
            case "preset" -> {
                if (presets == null) {
                    usage(player);
                } else {
                    presets.run(player, args);
                }
            }
            default -> usage(player);
        }
        return true;
    }

    private boolean usage(Player player) {
        player.sendMessage("""
                /shkdev  개발 GUI 열기 (아래 명령을 몰라도 아이템·돈·등급을 다룰 수 있음)
                /shkdev give <아이템ID> [수량] [untradable] <사유...>  CraftEngine 아이템 지급, untradable을 붙이면 거래 불가 표식 (예: shktown:slaughter_ticket 1 untradable 기능 시험)
                /shkdev fill  인벤토리의 빈 칸을 흙으로 가득 채움 (공간 부족 테스트)
                /shkdev empty  인벤토리(핫바 포함)를 비움
                /shkdev money <set|add|take> <금액> <사유...>  잔액 조정
                /shkdev grade <직업> <등급 1~9> [경험치] <사유...>  생활 라이센스 등급·경험치 설정 (이미 취득한 직업만)
                /shkdev reset-daily  내 일일 납품·도축 입장/구매 제한 초기화
                /shkdev preset list  테스트 계정 프리셋 목록
                /shkdev preset <이름> <대상> <사유...>  접속 중인 대상에게 프리셋 적용 (config dev-commands.presets)
                /shkdev preset reset <대상> <사유...>  대상의 라이센스·직업·공무직·잔액 초기화 (가방·보관함은 그대로)""");
        return true;
    }

    private void give(Player player, String[] args) {
        if (args.length < 2) {
            usage(player);
            return;
        }
        boolean counted = args.length > 2 && isNumber(args[2]);
        int amount = counted ? parse(args[2], 1) : 1;
        int from = reasonFrom(args);
        boolean untradable = from > 2 && args[from - 1].equalsIgnoreCase("untradable");
        var request = audit.request(player, "dev.give", args, from);
        if (request != null) {
            grant(player, request, args[1], amount, untradable);
        }
    }

    @Override
    public void giveItem(Player player, String itemId, int amount, boolean untradable) {
        var request = guiRequest(player, "dev.give");
        if (request != null) {
            grant(player, request, itemId, amount, untradable);
        }
    }

    private void grant(Player player, AdminAudit.Request request, String itemId, int amount, boolean untradable) {
        try {
            var item = CustomItems.create(itemId, amount);
            if (untradable) {
                item = kr.shkworld.shktown.service.item.Untradable.mark(item); // 거래 불가 차단 테스트용
            }
            int dropped = CustomItems.give(player, item);
            player.sendMessage(itemId + " ×" + amount + " 지급" + (dropped > 0 ? " (초과 " + dropped + "개는 바닥에 드롭)" : ""));
            audit.recordAsync(request.done(player.getUniqueId(), player.getName(),
                    "아이템 지급 " + itemId + " ×" + amount + (untradable ? " (거래 불가)" : ""), null,
                    dropped > 0 ? "지급, 바닥 드롭 " + dropped : "지급"));
        } catch (IllegalStateException error) {
            player.sendMessage(error.getMessage());
        }
    }

    @Override
    public void fill(Player player) {
        var inventory = player.getInventory();
        var contents = inventory.getStorageContents();
        for (int slot = 0; slot < contents.length; slot++) {
            if (contents[slot] == null || contents[slot].isEmpty()) {
                inventory.setItem(slot, new ItemStack(Material.DIRT, 64));
            }
        }
        player.sendMessage("빈 칸을 흙으로 채웠습니다.");
    }

    @Override
    public void empty(Player player) {
        var inventory = player.getInventory();
        for (int slot = 0; slot < inventory.getStorageContents().length; slot++) {
            inventory.clear(slot);
        }
        player.sendMessage("인벤토리를 비웠습니다.");
    }

    private void money(Player player, String[] args) {
        var economy = economy(player);
        if (economy == null) {
            return;
        }
        if (args.length < 3) {
            player.sendMessage("/shkdev money <set|add|take> <금액>");
            return;
        }
        long amount = parse(args[2], -1);
        if (amount < 0) {
            player.sendMessage("금액은 0 이상의 정수여야 합니다.");
            return;
        }
        if (!MONEY_MODES.contains(args[1])) {
            player.sendMessage("/shkdev money <set|add|take> <금액> <사유...>");
            return;
        }
        var request = audit.request(player, "dev.money", args, reasonFrom(args));
        if (request != null) {
            applyMoney(player, economy, request, args[1], amount);
        }
    }

    @Override
    public void adjustMoney(Player player, String mode, long amount) {
        var economy = economy(player);
        if (economy == null) {
            return;
        }
        if (amount < 0 || !MONEY_MODES.contains(mode)) {
            player.sendMessage("금액은 0 이상의 정수, 방식은 set|add|take여야 합니다.");
            return;
        }
        var request = guiRequest(player, "dev.money");
        if (request != null) {
            applyMoney(player, economy, request, mode, amount);
        }
    }

    private Economy economy(Player player) {
        var registration = plugin.getServer().getServicesManager().getRegistration(Economy.class);
        if (registration == null) {
            player.sendMessage("Vault 경제 시스템에 연결되어 있지 않습니다.");
            return null;
        }
        return registration.getProvider();
    }

    /** @return 잔액을 바꿨는가 (바꾸면 운영 행위도 기록한다) */
    boolean applyMoney(Player player, Economy economy, AdminAudit.Request request, String mode, long amount) {
        double balance = economy.getBalance(player);
        var ledger = kr.shkworld.shktown.service.bank.LedgerHook.of(plugin);
        var id = player.getUniqueId();
        // 운영 조정도 장부에 남긴다 (bank.md ADMIN). 원 미만은 장부에서 버린다.
        boolean moved = switch (mode) {
            case "add" -> ledger.move(id, kr.shkworld.shktown.core.bank.LedgerKind.ADMIN, amount, null, "shkdev",
                    () -> economy.depositPlayer(player, amount).transactionSuccess());
            case "take" -> {
                double take = Math.min(amount, balance);
                yield ledger.move(id, kr.shkworld.shktown.core.bank.LedgerKind.ADMIN, -(long) take, null, "shkdev",
                        () -> economy.withdrawPlayer(player, take).transactionSuccess());
            }
            default -> amount >= balance // set
                    ? ledger.move(id, kr.shkworld.shktown.core.bank.LedgerKind.ADMIN, (long) (amount - balance), null, "shkdev",
                            () -> economy.depositPlayer(player, amount - balance).transactionSuccess())
                    : ledger.move(id, kr.shkworld.shktown.core.bank.LedgerKind.ADMIN, -(long) (balance - amount), null, "shkdev",
                            () -> economy.withdrawPlayer(player, balance - amount).transactionSuccess());
        };
        long after = (long) economy.getBalance(player);
        player.sendMessage((moved ? "" : "잔액을 바꾸지 못했습니다. ") + "잔액: " + after);
        if (moved) {
            audit.recordAsync(request.done(id, player.getName(), "잔액 " + mode + " " + amount,
                    String.valueOf((long) balance), String.valueOf(after)));
        }
        return moved;
    }

    /** grade가 받는 직업 = 생활 라이센스 전체 (life_license_progress에 기록되는 것). */
    static final List<String> JOBS = Arrays.stream(LicenseType.values())
            .filter(type -> type.getCategory() == LicenseCategory.LIFE).map(LicenseType::getId).toList();

    /** DB 작업은 메인 스레드를 막지 않도록 비동기로 실행하고 결과만 메인 스레드에서 알린다. */
    private void async(Player player, java.util.function.Supplier<String> work) {
        var source = database.get();
        if (source == null) {
            player.sendMessage("Core DB에 연결되어 있지 않습니다.");
            return;
        }
        kr.shkworld.shktown.task.PlayerTasks.background(plugin, () -> {
            String message;
            try {
                message = work.get();
            } catch (RuntimeException error) {
                message = "실패: " + error.getMessage();
            }
            String shown = message;
            plugin.getServer().getScheduler().runTask(plugin, () -> player.sendMessage(shown));
        });
    }

    private void grade(Player player, String[] args) {
        int grade = args.length > 2 ? parse(args[2], -1) : -1;
        if (args.length < 3 || !JOBS.contains(args[1]) || grade < 1 || grade > 9) {
            player.sendMessage("/shkdev grade <" + String.join("|", JOBS) + "> <등급 1~9> [경험치] <사유...>");
            return;
        }
        int from = reasonFrom(args);
        int xp = from == 4 ? parse(args[3], -1) : 0;
        if (xp < 0) {
            player.sendMessage("경험치는 0 이상의 정수여야 합니다.");
            return;
        }
        var request = audit.request(player, "dev.grade", args, from);
        if (request != null) {
            applyGrade(player, request, args[1], grade, xp);
        }
    }

    @Override
    public void setGrade(Player player, String job, int grade) {
        if (!JOBS.contains(job) || grade < 1 || grade > 9) {
            player.sendMessage("직업은 " + String.join("|", JOBS) + ", 등급은 1~9여야 합니다.");
            return;
        }
        var request = guiRequest(player, "dev.grade");
        if (request != null) {
            applyGrade(player, request, job, grade, 0);
        }
    }

    private void applyGrade(Player player, AdminAudit.Request request, String job, int grade, int xp) {
        var source = database.get();
        var name = player.getName();
        async(player, () -> {
            try {
                var type = LicenseType.byId(job).orElseThrow();
                var id = player.getUniqueId();
                var before = JdbcTransaction.run(source, connection -> {
                    var previous = LIFE.setGrade(connection, id, type, grade, xp);
                    if (previous.isPresent()) {
                        audit.record(connection, request.done(id, name, job + " 등급·경험치 설정",
                                previous.get().grade() + "등급 " + previous.get().experience(), grade + "등급 " + xp));
                    }
                    return previous;
                });
                if (before.isEmpty()) {
                    return job + " 라이센스가 없습니다. 먼저 /shklicense give로 지급하세요.";
                }
                // 실제 승급처럼 알려 낚시·농사 등급 캐시와 메뉴 상태를 다시 읽힌다 (QA 지적 2026-12-16: 재접속 전까지 옛 등급)
                plugin.getServer().getScheduler().runTask(plugin, () -> plugin.getServer().getPluginManager().callEvent(
                        new kr.shkworld.shktown.listener.living.LicenseGradeChangedEvent(id, type, false)));
                return job + " 등급 " + grade + ", 경험치 " + xp + "로 설정";
            } catch (java.sql.SQLException error) {
                throw new IllegalStateException(error.getMessage(), error);
            }
        });
    }

    @Override
    public void resetDaily(Player player) {
        var source = database.get();
        async(player, () -> {
            int rows = 0;
            try (var connection = source.getConnection()) {
                for (var sql : java.util.List.of("DELETE FROM life_deliveries WHERE player_uuid = ?",
                        "DELETE FROM slaughter_daily WHERE player_uuid = ?")) {
                    try (var statement = connection.prepareStatement(sql)) {
                        statement.setString(1, player.getUniqueId().toString());
                        rows += statement.executeUpdate();
                    }
                }
                return "일일 제한 기록 " + rows + "건 초기화 (납품·도축 입장/구매)";
            } catch (java.sql.SQLException error) {
                throw new IllegalStateException(error.getMessage(), error);
            }
        });
    }

    private static int parse(String text, int fallback) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException error) {
            return fallback;
        }
    }
}
