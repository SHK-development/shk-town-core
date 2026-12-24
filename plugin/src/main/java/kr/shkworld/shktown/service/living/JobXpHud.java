package kr.shkworld.shktown.service.living;

import java.text.NumberFormat;
import java.util.HashMap;
import java.util.Locale;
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
import org.bukkit.SoundCategory;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * 생활 직업 경험치 HUD. 경험치가 저장되면(이벤트) 직업·등급·획득량·다음 등급까지의 진행을 BetterHud 팝업
 * ({@link #POPUP})으로 잠시 보여 준다. 글자는 PlaceholderAPI(`%shktown_xp_*%`, {@link JobXpPlaceholders})로 팝업에
 * 전달하고, 표시 시간은 여기서 관리한다: 팝업은 안전 상한({@link #POPUP_MILLIS})까지 열어 두고 표시 시간이 끝나면 직접 숨긴다.
 * 그래서 연속 획득은 팝업을 다시 띄우지 않고 값(PlaceholderAPI)만 바뀌어 깜빡임이 없다. 가운데 게이지는 BetterHud 이미지(listener,
 * class placeholder)가 `%shktown_xp_current%` / `%shktown_xp_need%` 비율로 채운다. 실제 마인크래프트 경험치(레벨 바)는 건드리지 않는다. 경험치·등급 계산은 기존 DB 값과 승급 설정(`promotions.<등급>.xp`)만 쓴다.
 */
public final class JobXpHud implements Listener {
    /** BetterHud popups/job-xp-popup.yml의 팝업 이름 */
    public static final String POPUP = "shk_job_xp";
    public static final int DEFAULT_GAIN_MILLIS = 4_000;
    public static final int DEFAULT_PROMOTION_MILLIS = 6_000;
    /** 경험치 획득·승급 팝업 표시 시간 (config.yml ui.job-xp-hud). 안전 상한 POPUP_MILLIS보다 짧아야 한다. */
    private volatile long gainMillis = DEFAULT_GAIN_MILLIS;
    private volatile long promotionMillis = DEFAULT_PROMOTION_MILLIS;
    /** 경험치를 얻을 때의 소리 (config.yml ui.job-xp-hud.gain-sound). 빈 값이면 소리를 내지 않는다. */
    private volatile String gainSound = "";
    /** 팝업 yml의 duration(600틱)과 같아야 한다. 표시 시간이 이보다 길어질 때만 다시 띄운다. */
    private static final long POPUP_MILLIS = 30_000;

    private record Job(String name, Map<Integer, Integer> required) {}

    /** 한 번 계산한 화면 내용. 불변이라 BetterHud 스레드에서 읽어도 안전하다. */
    private record Entry(String title, String gain, String detail, int current, int need, long until) {}

    private final JavaPlugin plugin;
    private final LifeLicenseRepository licenses;
    private final PlayerTasks tasks;
    private final Messages messages;
    private final Map<LicenseType, Job> jobs = new ConcurrentHashMap<>();
    private final Map<UUID, Entry> entries = new ConcurrentHashMap<>();
    private final Map<UUID, Long> shown = new ConcurrentHashMap<>();
    /** 표시 시간이 끝나면 팝업을 숨기는 예약. 새 획득이 오면 바꾼다. 메인 스레드 전용. */
    private final Map<UUID, BukkitTask> hides = new HashMap<>();

    private kr.shkworld.shktown.core.common.Preferences preferences = kr.shkworld.shktown.core.common.Preferences.DEFAULTS;

    public JobXpHud(JavaPlugin plugin, LifeLicenseRepository licenses, PlayerTasks tasks, Messages messages) {
        this.plugin = plugin;
        this.licenses = licenses;
        this.tasks = tasks;
        this.messages = messages;
    }

    /** 이 플레이어에게 경험치 팝업이 뜨는가. 뜨면 같은 내용의 액션바는 겹쳐 보이므로 보내지 않는다. */
    public static boolean shows(JavaPlugin plugin, kr.shkworld.shktown.core.common.Preferences preferences, UUID id) {
        return plugin.getServer().getPluginManager().isPluginEnabled("BetterHud")
                && preferences.enabled(id, kr.shkworld.shktown.core.common.Preference.HUD);
    }

    /** 표시 시간을 바꾼다 (500ms 이상, 안전 상한 미만으로 호출자가 검증한다). */
    public void durations(int gainMillis, int promotionMillis) {
        this.gainMillis = gainMillis;
        this.promotionMillis = promotionMillis;
    }

    public void gainSound(String sound) {
        this.gainSound = sound == null ? "" : sound;
    }

    /** 개인 설정(HUD 표시, 효과음)을 읽을 곳. 지정하지 않으면 기본값(켜짐). */
    public void preferences(kr.shkworld.shktown.core.common.Preferences preferences) {
        this.preferences = preferences;
    }

    /** HUD를 끈 플레이어의 팝업을 바로 걷고 예약된 숨김을 취소한다. 메인 스레드에서 호출한다. */
    public void hide(Player player) {
        var id = player.getUniqueId();
        var scheduled = hides.remove(id);
        if (scheduled != null) {
            scheduled.cancel();
        }
        shown.remove(id);
        if (plugin.getServer().getPluginManager().isPluginEnabled("BetterHud")) {
            plugin.getServer().dispatchCommand(plugin.getServer().getConsoleSender(),
                    "hud popup hide " + player.getName() + " " + POPUP);
        }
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
        boolean live = entry != null && System.currentTimeMillis() <= entry.until();
        return switch (key) {
            case "xp_title" -> live ? entry.title() : "";
            case "xp_gain" -> live ? entry.gain() : "";
            case "xp_detail" -> live ? entry.detail() : "";
            // 게이지 숫자는 비어 있으면 안 된다 (숫자로 읽는다). 표시가 끝났으면 0/1
            case "xp_current" -> live ? String.valueOf(entry.current()) : "0";
            case "xp_need" -> live ? String.valueOf(entry.need()) : "1";
            default -> "";
        };
    }

    @EventHandler
    public void onGained(LifeExperienceGainedEvent event) {
        var player = plugin.getServer().getPlayer(event.player());
        if (player != null && !gainSound.isEmpty()
                && preferences.enabled(event.player(), kr.shkworld.shktown.core.common.Preference.SFX)) {
            player.playSound(player.getLocation(), gainSound, SoundCategory.PLAYERS, 0.4f, 1.2f);
        }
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
        var id = event.getPlayer().getUniqueId();
        entries.remove(id);
        shown.remove(id);
        var hide = hides.remove(id);
        if (hide != null) {
            hide.cancel();
        }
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
        String detail;
        int current;
        int max;
        if (need == null || need <= 0) {
            // 최고 등급(다음 승급 기준이 없다): 게이지는 가득
            detail = plain("living.xp.max");
            current = 1;
            max = 1;
        } else {
            // 승급 조건(돈·재료)이 남아 경험치가 기준을 넘어도 게이지는 가득까지만 찬다
            current = (int) Math.min(need, Math.max(0, progress.experience()));
            max = need;
            detail = plain("living.xp.detail", "xp", number(progress.experience()), "need", number(need));
        }
        long now = System.currentTimeMillis();
        var entry = new Entry(plain("living.xp.title", "job", job.name(), "grade", grade),
                promoted ? plain("living.xp.promoted") : plain("living.xp.gain", "xp", number(gained)), detail, current, max,
                now + (promoted ? promotionMillis : gainMillis));
        entries.put(id, entry);
        popup(id, entry.until(), now);
    }

    /**
     * 팝업을 띄우고(이미 떠 있으면 그대로 두어 깜빡임을 피한다) 표시 시간이 끝나면 숨기도록 예약한다.
     * 팝업이 열려 있는 동안 값은 PlaceholderAPI로 바뀐다. BetterHud가 없으면 아무것도 하지 않는다. 메인 스레드에서 호출한다.
     */
    private void popup(UUID id, long until, long now) {
        var server = plugin.getServer();
        var player = server.getPlayer(id);
        if (player == null || !shows(plugin, preferences, id)) {
            return;
        }
        var console = server.getConsoleSender();
        Long start = shown.get(id);
        boolean active = start != null && now < start + POPUP_MILLIS - (until - now);
        if (!active) {
            if (start != null) {
                server.dispatchCommand(console, "hud popup hide " + player.getName() + " " + POPUP);
            }
            server.dispatchCommand(console, "hud popup show " + player.getName() + " " + POPUP);
            shown.put(id, now);
        }
        var previous = hides.remove(id);
        if (previous != null) {
            previous.cancel();
        }
        long delay = Math.max(1, (until - now + 49) / 50);
        hides.put(id, server.getScheduler().runTaskLater(plugin, () -> {
            hides.remove(id);
            var current = entries.get(id);
            if (current != null && current.until() > until) {
                return; // 그 사이 새 획득이 있었다 (그 예약이 숨긴다)
            }
            shown.remove(id);
            var online = server.getPlayer(id);
            if (online != null) {
                server.dispatchCommand(server.getConsoleSender(), "hud popup hide " + online.getName() + " " + POPUP);
            }
        }, delay));
    }

    /** 천 단위 쉼표 (5,000). 로케일과 무관하게 같은 모양이다. */
    private static String number(long value) {
        return NumberFormat.getIntegerInstance(Locale.US).format(value);
    }

    private String plain(String key, Object... pairs) {
        return PlainTextComponentSerializer.plainText().serialize(messages.get(key, pairs));
    }
}
