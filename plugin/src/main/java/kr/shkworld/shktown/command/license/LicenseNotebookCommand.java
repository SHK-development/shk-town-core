package kr.shkworld.shktown.command.license;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import kr.shkworld.shktown.message.Messages;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * {@code /라이센스}: 스마트폰 라이센스 수첩 바로가기 (POLICIES-POL-093 ②, LICENSE-REQ-030·031).
 *
 * <ul>
 *   <li>{@code /라이센스}: 수첩 메뉴를 연다. 메뉴 이름은 {@code ui.license-menu}이고 {@code /shkui open}으로 글꼴에 맞게 연다.
 *       메뉴가 정해지지 않았으면 직업 명령을 안내한다.</li>
 *   <li>{@code /라이센스 승급 <직업>}: 수첩 버튼이 부른다. 기존 승급 명령을 플레이어로 실행하므로 결제·재료 규칙이 같다.
 *       위치 조건은 없다.</li>
 * </ul>
 */
public final class LicenseNotebookCommand implements CommandExecutor {
    /**
     * 직업 이름·라이센스 ID → 승급 명령 (생활은 {@code /<직업>승급}, 전문은 {@code /<직업> 승급}). 전 직업(생활 5·전문 7)이다
     * (license.md 4.6, PM 2026-12-21). 승급 판정은 각 직업 명령의 것을 그대로 쓴다.
     */
    static final Map<String, String> PROMOTE_COMMANDS = Map.ofEntries(
            Map.entry("벌목", "벌목승급"), Map.entry("woodcutting", "벌목승급"),
            Map.entry("채광", "채광승급"), Map.entry("mining", "채광승급"),
            Map.entry("낚시", "낚시승급"), Map.entry("fishing", "낚시승급"),
            Map.entry("농사", "농사승급"), Map.entry("farming", "농사승급"),
            Map.entry("도축", "도축승급"), Map.entry("skinning", "도축승급"),
            Map.entry("목공", "목공 승급"), Map.entry("woodworking", "목공 승급"),
            Map.entry("제련", "제련 승급"), Map.entry("smelting", "제련 승급"),
            Map.entry("제작", "제작 승급"), Map.entry("crafting", "제작 승급"),
            Map.entry("재활용", "재활용 승급"), Map.entry("recycling", "재활용 승급"),
            Map.entry("요리", "요리 승급"), Map.entry("cooking", "요리 승급"),
            Map.entry("절도", "절도 승급"), Map.entry("theft", "절도 승급"),
            Map.entry("감정", "감정 승급"), Map.entry("appraisal", "감정 승급"));

    /** 탭 완성 후보 (수첩 행 순서). */
    public static final List<String> JOBS = List.of("벌목", "채광", "낚시", "농사", "도축", "목공", "제련", "제작", "재활용",
            "요리", "절도", "감정");

    private final JavaPlugin plugin;
    private final Messages messages;
    private volatile String menu;

    /** @param menu 수첩 메뉴 기본 이름. 비우면 메뉴 대신 안내 문구 */
    public LicenseNotebookCommand(JavaPlugin plugin, Messages messages, String menu) {
        this.plugin = plugin;
        this.messages = messages;
        menu(menu);
    }

    /** 수첩 메뉴 이름을 바꾼다 (다시 읽기). */
    public void menu(String menu) {
        this.menu = menu == null ? "" : menu.trim();
    }

    public void enable() {
        Objects.requireNonNull(plugin.getCommand("라이센스"), "plugin.yml에 없는 명령: 라이센스").setExecutor(this);
    }

    /** 직업 인자 → 실행할 승급 명령줄. 모르는 직업이면 비어 있다. */
    static Optional<String> promoteCommand(String job) {
        return Optional.ofNullable(PROMOTE_COMMANDS.get(job.toLowerCase(Locale.ROOT)));
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "common.player-only");
            return true;
        }
        if (args.length == 0) {
            open(player);
            return true;
        }
        if (args.length == 2 && args[0].equals("승급")) {
            var line = promoteCommand(args[1]);
            // 직업이 꺼져 있으면 그 명령에 실행기가 연결되지 않는다 (모르는 명령 오류 대신 안내)
            if (line.isEmpty() || !connected(line.get().split(" ")[0])) {
                messages.send(player, "license-notebook.unknown-job", "jobs", String.join(", ", JOBS));
                return true;
            }
            player.performCommand(line.get());
            return true;
        }
        messages.send(player, "license-notebook.usage", "command", label);
        return true;
    }

    /** plugin.yml 명령에 실행기가 연결됐는가. 연결 전에는 Bukkit이 플러그인 자신을 실행기로 돌려준다. */
    private boolean connected(String name) {
        var command = plugin.getServer().getPluginCommand(name);
        return command != null && command.getExecutor() != plugin;
    }

    private void open(Player player) {
        if (menu.isEmpty() || !connected("shkui")) {
            messages.send(player, "license-notebook.menu-not-ready");
            return;
        }
        plugin.getServer().dispatchCommand(plugin.getServer().getConsoleSender(),
                "shkui open " + menu + " " + player.getName());
    }
}
