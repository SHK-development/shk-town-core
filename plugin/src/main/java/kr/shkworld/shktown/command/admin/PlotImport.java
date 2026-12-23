package kr.shkworld.shktown.command.admin;

import kr.shkworld.shktown.config.living.FarmingRulesLoader;
import kr.shkworld.shktown.config.location.LocationRefs;
import kr.shkworld.shktown.core.living.farming.FarmingRules;
import kr.shkworld.shktown.core.living.farming.FarmingRules.Plot;
import kr.shkworld.shktown.core.living.farming.PlotFileEdit;
import kr.shkworld.shktown.core.living.farming.PlotFinder;
import kr.shkworld.shktown.listener.living.PlotScan;
import kr.shkworld.shktown.service.audit.AdminAudit;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.logging.Level;

/**
 * {@code /shkmap plots}: 농사 구역에 지어진 밭을 찾아 보여 주고, {@code /shkmap plots 등록 <사유...>}으로 farming.yml에 더한 뒤 바로
 * 적용한다. 맵 블록과 이미 있는 밭은 바꾸지 않는다.
 */
final class PlotImport {
    static final String CONFIRM = "등록";
    private static final String FILE = "farming.yml";
    /** 채팅에 보일 빠진 밭 수. 전체는 콘솔에 남긴다. */
    private static final int SHOWN = 8;

    private final JavaPlugin plugin;
    private final Supplier<FarmingRules> rules;
    private final Supplier<LocationRefs> refs;
    private final AdminAudit audit;
    /** 찾은 뒤 아직 등록하지 않은 밭. */
    private final Map<UUID, List<Plot>> found = new HashMap<>();
    private boolean scanning;

    PlotImport(JavaPlugin plugin, Supplier<FarmingRules> rules, Supplier<LocationRefs> refs, AdminAudit audit) {
        this.plugin = plugin;
        this.rules = rules;
        this.refs = refs;
        this.audit = audit;
    }

    void forget(UUID playerId) {
        found.remove(playerId);
    }

    void preview(Player player) {
        var now = rules.get();
        if (now == null || now.zone() == null) {
            player.sendMessage("농사 구역이 없습니다. farming.yml zone에 구역을 적고 /shktown reload farming으로 다시 읽으세요.");
            return;
        }
        var world = plugin.getServer().getWorld(now.zone().world());
        if (world == null) {
            player.sendMessage("농사 구역의 월드를 찾을 수 없습니다: " + now.zone().world());
            return;
        }
        if (scanning) {
            player.sendMessage("이미 밭을 찾는 중입니다. 잠시 기다려 주세요.");
            return;
        }
        scanning = true;
        found.remove(player.getUniqueId());
        player.sendMessage("농사 구역에서 밭을 찾습니다. 맵은 바꾸지 않습니다.");
        PlotScan.run(plugin, world, now).whenComplete((result, error) -> {
            scanning = false;
            if (error != null) {
                plugin.getLogger().log(Level.WARNING, "[shkmap] 밭을 찾지 못했습니다.", error);
                player.sendMessage("밭을 찾지 못했습니다. 콘솔 기록을 확인하세요.");
                return;
            }
            report(player, now, result);
        });
    }

    private void report(Player player, FarmingRules now, PlotScan.Found scan) {
        var result = scan.result();
        var lines = new ArrayList<String>();
        lines.add("새로 찾은 밭 " + result.added().size() + "개, 이미 등록된 밭 " + now.plots().size() + "개"
                + (result.matched() < now.plots().size()
                ? " (그중 " + (now.plots().size() - result.matched()) + "개는 바닥이 밭이 아닙니다)" : ""));
        if (!result.near().isEmpty()) {
            lines.add("다른 블록이 섞여 빠진 밭 " + result.near().size() + "개:");
            result.near().forEach(at -> lines.add("- " + text(at) + "의 밭: " + scan.blocked().get(at)));
        }
        if (!result.ambiguous().isEmpty()) {
            lines.add("밭 블록이 이어져 나눌 수 없는 곳 " + result.ambiguous().size() + "곳 (밭마다 가운데에 물을 두면 찾습니다):");
            result.ambiguous().forEach(at -> lines.add("- " + text(at)));
        }
        var added = result.added().stream().map(plot -> plot.id() + " " + plot.x() + ", " + plot.y() + ", " + plot.z()).toList();
        plugin.getLogger().info("[shkmap] 밭 찾기 결과\n" + String.join("\n", lines) + "\n새 밭: " + String.join(" / ", added));
        lines.stream().limit(SHOWN).forEach(player::sendMessage);
        if (lines.size() > SHOWN) {
            player.sendMessage("그 밖의 내용은 콘솔에 있습니다.");
        }
        if (!result.added().isEmpty() && player.isOnline()) {
            found.put(player.getUniqueId(), result.added());
            player.sendMessage("새 밭을 등록하려면: /shkmap plots " + CONFIRM + " <사유>");
        }
    }

    private static String text(PlotFinder.At at) {
        return at.x() + ", " + at.y() + ", " + at.z();
    }

    /** 찾아 둔 밭을 저장한다. 저장했으면 true이고 부른 쪽이 farming을 다시 읽는다. */
    boolean confirm(Player player, AdminAudit.Request request) {
        var plots = found.get(player.getUniqueId());
        if (plots == null) {
            player.sendMessage("먼저 /shkmap plots로 밭을 찾으세요.");
            return false;
        }
        int before;
        try {
            before = save(plots);
        } catch (IOException | InvalidConfigurationException | IllegalArgumentException error) {
            plugin.getLogger().log(Level.WARNING, "[shkmap] 밭을 저장하지 못했습니다.", error);
            player.sendMessage("저장하지 않았습니다. " + error.getMessage());
            return false;
        }
        found.remove(player.getUniqueId());
        audit.recordAsync(request.done(null, FILE + " plots", "밭 등록", before + "개", before + plots.size() + "개 ("
                + plots.getFirst().id() + "~" + plots.getLast().id() + ")"));
        player.sendMessage("밭 " + plots.size() + "개를 " + FILE + "에 저장했습니다.");
        return true;
    }

    /** 다시 읽을 수 있는 내용인지, 다른 밭이 그대로인지 확인한 뒤에만 파일을 바꾼다. 저장 전 밭 수를 돌려준다. */
    private int save(List<Plot> plots) throws IOException, InvalidConfigurationException {
        var path = plugin.getDataFolder().toPath().resolve(FILE);
        var text = Files.readString(path);
        var changed = PlotFileEdit.append(text, plots);
        var before = parse(text).plots();
        var expected = new ArrayList<>(before);
        expected.addAll(plots);
        if (!parse(changed).plots().equals(expected)) {
            throw new IllegalArgumentException(FILE + "의 plots 형식을 알아볼 수 없습니다.");
        }
        var temp = path.resolveSibling(FILE + ".tmp");
        Files.writeString(temp, changed);
        Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        return before.size();
    }

    private FarmingRules parse(String text) throws InvalidConfigurationException {
        var yaml = new YamlConfiguration();
        yaml.loadFromString(text);
        return FarmingRulesLoader.load(yaml, refs.get());
    }
}
