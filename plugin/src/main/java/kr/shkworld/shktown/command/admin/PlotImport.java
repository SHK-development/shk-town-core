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
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.stream.Collectors;

/**
 * {@code /shkmap plots}: 농사 구역에 지어진 밭을 찾아 보여 주고, {@code /shkmap plots 등록 <사유...>}으로 farming.yml에 더한 뒤 바로
 * 적용한다. 맵 블록과 구역 안의 밭은 바꾸지 않는다. 구역을 옮겨 밖에 남은 밭은 주인이 없을 때만 목록에서 뺀다.
 * 그런 밭이 있으면 농사가 farming.yml을 읽지 못하므로, 적용 중인 규칙이 아니라 파일을 직접 읽는다.
 */
final class PlotImport {
    static final String CONFIRM = "등록";
    private static final String FILE = "farming.yml";
    /** 채팅에 보일 빠진 밭 수. 전체는 콘솔에 남긴다. */
    private static final int SHOWN = 8;

    private final JavaPlugin plugin;
    /** 적용 중인 농사 규칙. 농사가 꺼져 있으면 null. */
    private final Supplier<FarmingRules> running;
    private final Supplier<LocationRefs> refs;
    /** 농지 ID마다 주인 (DB). */
    private final Supplier<CompletableFuture<Map<String, UUID>>> owners;
    private final AdminAudit audit;
    /** 찾은 뒤 아직 등록하지 않은 변경. */
    private final Map<UUID, Pending> found = new HashMap<>();
    private boolean scanning;

    /** @param dropped 구역 밖에 있어 목록에서 뺄 밭 */
    private record Pending(List<Plot> added, List<Plot> dropped) {}

    /** @param rules 구역 안의 밭만 담은 규칙 */
    private record Current(String text, FarmingRules rules, List<Plot> outside) {}

    PlotImport(JavaPlugin plugin, Supplier<FarmingRules> running, Supplier<LocationRefs> refs,
               Supplier<CompletableFuture<Map<String, UUID>>> owners, AdminAudit audit) {
        this.plugin = plugin;
        this.running = running;
        this.refs = refs;
        this.owners = owners;
        this.audit = audit;
    }

    void forget(UUID playerId) {
        found.remove(playerId);
    }

    void preview(Player player) {
        Current now;
        try {
            now = read();
        } catch (IOException | InvalidConfigurationException | IllegalArgumentException error) {
            plugin.getLogger().log(Level.WARNING, "[shkmap] " + FILE + "을 읽지 못했습니다.", error);
            player.sendMessage(FILE + "을 읽지 못했습니다. " + error.getMessage());
            return;
        }
        var zone = now.rules().zone();
        if (zone == null) {
            player.sendMessage("농사 구역이 없습니다. farming.yml zone에 구역을 적고 /shktown reload farming으로 다시 읽으세요.");
            return;
        }
        var world = plugin.getServer().getWorld(zone.world());
        if (world == null) {
            player.sendMessage("농사 구역의 월드를 찾을 수 없습니다: " + zone.world());
            return;
        }
        if (scanning) {
            player.sendMessage("이미 밭을 찾는 중입니다. 잠시 기다려 주세요.");
            return;
        }
        scanning = true;
        found.remove(player.getUniqueId());
        player.sendMessage("농사 구역에서 밭을 찾습니다. 맵은 바꾸지 않습니다.");
        owners.get().thenCompose(owned -> {
            var reserved = new HashSet<>(owned.keySet());
            now.outside().forEach(plot -> reserved.add(plot.id()));
            return PlotScan.run(plugin, world, now.rules(), reserved).thenAccept(scan -> report(player, now, owned, scan));
        }).whenComplete((ignored, error) -> {
            scanning = false;
            if (error != null) {
                plugin.getLogger().log(Level.WARNING, "[shkmap] 밭을 찾지 못했습니다.", error);
                player.sendMessage("밭을 찾지 못했습니다. 콘솔 기록을 확인하세요.");
            }
        });
    }

    private void report(Player player, Current now, Map<String, UUID> owned, PlotScan.Found scan) {
        var result = scan.result();
        int registered = now.rules().plots().size();
        var lines = new ArrayList<String>();
        lines.add("새로 찾은 밭 " + result.added().size() + "개, 이미 등록된 밭 " + registered + "개"
                + (result.matched() < registered
                ? " (그중 " + (registered - result.matched()) + "개는 바닥이 밭이 아닙니다)" : ""));
        var kept = now.outside().stream().filter(plot -> owned.containsKey(plot.id())).toList();
        var dropped = now.outside().stream().filter(plot -> !owned.containsKey(plot.id())).toList();
        if (!kept.isEmpty()) {
            lines.add("구역 밖에 있지만 주인이 있어 빼지 않는 밭 " + kept.size() + "개: " + kept.stream()
                    .map(plot -> text(plot) + " 주인 " + name(owned.get(plot.id()))).collect(Collectors.joining(" / ")));
        }
        if (!dropped.isEmpty()) {
            lines.add("구역 밖이라 등록할 때 목록에서 빼는 밭 " + dropped.size() + "개: " + text(dropped));
        }
        if (!result.near().isEmpty()) {
            lines.add("다른 블록이 섞여 빠진 밭 " + result.near().size() + "개:");
            result.near().forEach(at -> lines.add("- " + text(at) + "의 밭: " + scan.blocked().get(at)));
        }
        if (!result.ambiguous().isEmpty()) {
            lines.add("밭 블록이 이어져 나눌 수 없는 곳 " + result.ambiguous().size() + "곳 (밭마다 가운데에 물을 두면 찾습니다):");
            result.ambiguous().forEach(at -> lines.add("- " + text(at)));
        }
        plugin.getLogger().info("[shkmap] 밭 찾기 결과\n" + String.join("\n", lines) + "\n새 밭: " + text(result.added()));
        lines.stream().limit(SHOWN).forEach(player::sendMessage);
        if (lines.size() > SHOWN) {
            player.sendMessage("그 밖의 내용은 콘솔에 있습니다.");
        }
        if (!kept.isEmpty()) {
            player.sendMessage("주인이 있는 밭이 구역 밖에 있는 동안에는 등록할 수 없습니다. 그 밭이 들어가도록 구역을 다시 찍거나, "
                    + "회수(/농지관리 회수 <농지> <사유>)한 뒤 다시 찾으세요.");
        } else if (player.isOnline() && !(result.added().isEmpty() && dropped.isEmpty())) {
            found.put(player.getUniqueId(), new Pending(result.added(), dropped));
            player.sendMessage((result.added().isEmpty() ? "목록에서 빼려면" : "새 밭을 등록하려면") + ": /shkmap plots " + CONFIRM
                    + " <사유>");
        }
    }

    private String name(UUID playerId) {
        var name = plugin.getServer().getOfflinePlayer(playerId).getName();
        return name == null ? playerId.toString() : name;
    }

    private static String text(List<Plot> plots) {
        return plots.stream().map(PlotImport::text).collect(Collectors.joining(" / "));
    }

    private static String text(Plot plot) {
        return plot.id() + " " + plot.x() + ", " + plot.y() + ", " + plot.z();
    }

    private static String text(PlotFinder.At at) {
        return at.x() + ", " + at.y() + ", " + at.z();
    }

    /** 찾아 둔 밭을 저장한다. 찾은 뒤에 팔린 밭을 빼지 않도록 주인을 다시 확인한다. 저장했으면 {@code saved}를 부른다. */
    void confirm(Player player, AdminAudit.Request request, Runnable saved) {
        var change = found.remove(player.getUniqueId());
        if (change == null) {
            player.sendMessage("먼저 /shkmap plots로 밭을 찾으세요.");
            return;
        }
        owners.get().whenComplete((owned, failure) -> {
            try {
                if (failure != null) {
                    throw new IllegalArgumentException("농지 주인을 확인하지 못했습니다", failure);
                }
                int before = save(change, owned);
                int after = before - change.dropped().size() + change.added().size();
                audit.recordAsync(request.done(null, FILE + " plots", "밭 등록", before + "개", after + "개 (더함: "
                        + ids(change.added()) + ", 뺌: " + ids(change.dropped()) + ")"));
                player.sendMessage("밭 " + change.added().size() + "개를 " + FILE + "에 저장했습니다."
                        + (change.dropped().isEmpty() ? "" : " 구역 밖의 밭 " + change.dropped().size() + "개는 뺐습니다: "
                        + ids(change.dropped())));
                if (running.get() == null) {
                    player.sendMessage("농사가 꺼져 있습니다. 서버를 재시작하면 적용됩니다.");
                } else {
                    saved.run();
                }
            } catch (IOException | InvalidConfigurationException | IllegalArgumentException error) {
                plugin.getLogger().log(Level.WARNING, "[shkmap] 밭을 저장하지 못했습니다.", error);
                player.sendMessage("저장하지 않았습니다. " + error.getMessage() + ". 확인한 뒤 /shkmap plots로 다시 찾으세요.");
            }
        });
    }

    private static String ids(List<Plot> plots) {
        return plots.isEmpty() ? "없음" : plots.size() == 1 ? plots.getFirst().id()
                : plots.getFirst().id() + "~" + plots.getLast().id();
    }

    /** 다시 읽을 수 있는 내용인지, 다른 밭이 그대로인지 확인한 뒤에만 파일을 바꾼다. 저장 전 밭 수를 돌려준다. */
    private int save(Pending change, Map<String, UUID> owned) throws IOException, InvalidConfigurationException {
        var now = read();
        if (!now.outside().equals(change.dropped()) || now.outside().stream().anyMatch(plot -> owned.containsKey(plot.id()))) {
            throw new IllegalArgumentException("찾은 뒤에 구역 밖의 밭이 바뀌었습니다");
        }
        if (change.added().stream().anyMatch(plot -> owned.containsKey(plot.id()))) {
            throw new IllegalArgumentException("새 밭에 붙일 번호를 이미 누가 가지고 있습니다");
        }
        var changed = PlotFileEdit.change(now.text(), change.dropped().stream().map(Plot::id).toList(), change.added());
        var expected = new ArrayList<>(now.rules().plots());
        expected.addAll(change.added());
        if (!parse(changed).equals(expected)) {
            throw new IllegalArgumentException(FILE + "의 plots 형식을 알아볼 수 없습니다");
        }
        var path = path();
        var temp = path.resolveSibling(FILE + ".tmp");
        Files.writeString(temp, changed);
        Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        return now.rules().plots().size() + now.outside().size();
    }

    private Path path() {
        return plugin.getDataFolder().toPath().resolve(FILE);
    }

    private Current read() throws IOException, InvalidConfigurationException {
        var text = Files.readString(path());
        var outside = new ArrayList<Plot>();
        return new Current(text, FarmingRulesLoader.load(yaml(text), refs.get(), outside::add), outside);
    }

    /** 농사가 실제로 읽는 방식 그대로 읽은 밭. */
    private List<Plot> parse(String text) throws InvalidConfigurationException {
        return FarmingRulesLoader.load(yaml(text), refs.get()).plots();
    }

    private static YamlConfiguration yaml(String text) throws InvalidConfigurationException {
        var yaml = new YamlConfiguration();
        yaml.loadFromString(text);
        return yaml;
    }
}
