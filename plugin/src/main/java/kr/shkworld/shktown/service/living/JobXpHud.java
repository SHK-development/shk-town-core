package kr.shkworld.shktown.service.living;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import kr.shkworld.shktown.command.living.LivingJobCommands;
import kr.shkworld.shktown.config.living.LivingJobOffers;
import kr.shkworld.shktown.core.license.LicenseType;
import kr.shkworld.shktown.listener.living.LicenseGradeChangedEvent;
import kr.shkworld.shktown.listener.living.LifeExperienceGainedEvent;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.persistence.license.LifeLicenseRepository;
import kr.shkworld.shktown.task.PlayerTasks;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 생활 직업 경험치 HUD. 경험치가 저장되면(이벤트) 직업·등급·획득량·다음 등급까지의 진행을 BetterHud 팝업
 * ({@link #POPUP})으로 잠시 보여 준다. 글자는 PlaceholderAPI(`%shktown_xp_*%`, {@link JobXpPlaceholders})로 팝업에
 * 전달하고, 표시 시간은 여기서 관리한다 (BetterHud는 같은 팝업을 다시 띄웠을 때의 동작을 문서화하지 않아 직접 다시 띄운다).
 * 실제 마인크래프트 경험치(레벨 바)는 건드리지 않는다. 경험치·등급 계산은 기존 DB 값과 승급 설정(`promotions.<등급>.xp`)만 쓴다.
 */
public final class JobXpHud implements Listener {
    /** BetterHud popups/job-xp-popup.yml의 팝업 이름 */
    public static final String POPUP = "shk_job_xp";
    private static final long GAIN_MILLIS = 4_000;
    private static final long PROMOTION_MILLIS = 6_000;
    /** 팝업 yml의 duration(140틱)과 같아야 한다. 다시 띄울 필요를 판단할 때만 쓴다. */
    private static final long POPUP_MILLIS = 7_000;
    private static final int BAR_CELLS = 10;

    private record Job(String name, Map<Integer, Integer> required) {}

    /** 한 번 계산한 화면 내용. 불변이라 BetterHud 스레드에서 읽어도 안전하다. */
    private record Entry(String title, String gain, String bar, String detail, long until) {}

    private final JavaPlugin plugin;
    private final LifeLicenseRepository licenses;
    private final PlayerTasks tasks;
    private final Messages messages;
    private final Map<LicenseType, Job> jobs = new ConcurrentHashMap<>();
    private final Map<UUID, Entry> entries = new ConcurrentHashMap<>();
    private final Map<UUID, Long> shown = new ConcurrentHashMap<>();

    public JobXpHud(JavaPlugin plugin, LifeLicenseRepository licenses, PlayerTasks tasks, Messages messages) {
        this.plugin = plugin;
        this.licenses = licenses;
        this.tasks = tasks;
        this.messages = messages;
    }

    /** 켜진 직업만 등록한다. 승급 설정이 없는 직업은 항상 최고 등급처럼 보인다. */
    public void register(LivingJobCommands.Profile profile, LivingJobOffers offers) {
        var required = new java.util.HashMap<Integer, Integer>();
        offers.promotions().forEach((grade, rule) -> required.put(grade, rule.xp()));
        jobs.put(profile.license(), new Job(profile.name(), Map.copyOf(required)));
    }

    /** PlaceholderAPI 값. 표시 시간이 지났거나 기록이 없으면 빈 문자열이라 팝업에 아무것도 그려지지 않는다. */
    public String text(UUID player, String key) {
        var entry = entries.get(player);
        if (entry == null || System.currentTimeMillis() > entry.until()) {
            return "";
        }
        return switch (key) {
            case "xp_title" -> entry.title();
            case "xp_gain" -> entry.gain();
            case "xp_bar" -> entry.bar();
            case "xp_detail" -> entry.detail();
            default -> "";
        };
    }

    @EventHandler
    public void onGained(LifeExperienceGainedEvent event) {
        refresh(event.player(), event.license(), event.experience(), false);
    }

    @EventHandler
    public void onGradeChanged(LicenseGradeChangedEvent event) {
        if (event.promoted()) {
            refresh(event.player(), event.license(), 0, true);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        entries.remove(event.getPlayer().getUniqueId());
        shown.remove(event.getPlayer().getUniqueId());
    }

    private void refresh(UUID id, LicenseType type, int gained, boolean promoted) {
        var job = jobs.get(type);
        if (job == null) {
            return;
        }
        // 표시용 조회라 실패해도 보상에는 영향이 없다 (HUD만 갱신되지 않는다).
        tasks.run(id, connection -> licenses.findProgress(connection, id, type), progress -> {
            if (progress.isPresent()) {
                show(id, job, progress.get(), gained, promoted);
            }
        }, () -> { });
    }

    private void show(UUID id, Job job, LifeLicenseRepository.Progress progress, int gained, boolean promoted) {
        int grade = progress.grade();
        var need = job.required().get(grade);
        String bar;
        String detail;
        if (need == null) {
            bar = bar(100);
            detail = plain("living.xp.max");
        } else {
            int percent = need <= 0 ? 100 : (int) Math.min(100, progress.experience() * 100L / need);
            bar = bar(percent);
            detail = plain("living.xp.detail", "xp", progress.experience(), "need", need, "percent", percent);
        }
        long now = System.currentTimeMillis();
        var entry = new Entry(plain("living.xp.title", "job", job.name(), "grade", grade),
                promoted ? plain("living.xp.promoted") : plain("living.xp.gain", "xp", gained), bar, detail,
                now + (promoted ? PROMOTION_MILLIS : GAIN_MILLIS));
        entries.put(id, entry);
        popup(id, entry.until(), now);
    }

    /** 팝업이 곧 사라질 것 같으면 숨겼다가 다시 띄워 표시 시간을 늘린다. BetterHud가 없으면 아무것도 하지 않는다. */
    private void popup(UUID id, long until, long now) {
        var server = plugin.getServer();
        var player = server.getPlayer(id);
        if (player == null || !server.getPluginManager().isPluginEnabled("BetterHud")) {
            return;
        }
        Long start = shown.get(id);
        boolean active = start != null && now < start + POPUP_MILLIS;
        if (active && until <= start + POPUP_MILLIS - 500) {
            return;
        }
        var console = server.getConsoleSender();
        if (active) {
            server.dispatchCommand(console, "hud popup hide " + player.getName() + " " + POPUP);
        }
        server.dispatchCommand(console, "hud popup show " + player.getName() + " " + POPUP);
        shown.put(id, now);
    }

    private static String bar(int percent) {
        int filled = Math.min(BAR_CELLS, percent * BAR_CELLS / 100);
        return "■".repeat(filled) + "□".repeat(BAR_CELLS - filled);
    }

    private String plain(String key, Object... pairs) {
        return PlainTextComponentSerializer.plainText().serialize(messages.get(key, pairs));
    }
}
