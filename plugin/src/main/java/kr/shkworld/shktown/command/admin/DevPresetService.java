package kr.shkworld.shktown.command.admin;

import kr.shkworld.shktown.core.audit.AdminAction;
import kr.shkworld.shktown.message.Messages;
import kr.shkworld.shktown.service.audit.AdminAudit;
import net.kyori.adventure.text.Component;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * 프리셋·계정 초기화 단계를 {@link DevPresetRunner}로 실행하고 진행을 실행자에게 알리며 운영 행위 기록을 남긴다.
 * 메인 스레드에서만 부른다. 서버·스케줄러·기록을 주입받아 서버 없이 시험할 수 있다.
 *
 * <p>기록 약속 (POL-101): {@code {reason}}으로 끝나는 명령은 스스로 기록하고, 그 밖의 단계는 여기서 단계마다 실행자 이름으로
 * 남긴다. 그에 더해 실행마다 요약 한 줄(완료 또는 중단 지점)을 남긴다. 콘솔로 부르는 명령의 실행자는 console이므로 요약이
 * 실제로 누가 실행했는지를 보여 준다.
 */
final class DevPresetService {
    private final Server server;
    private final DevPresetRunner.Host host;
    private volatile DevPresets.Options options;
    private final Messages messages;
    private final Consumer<AdminAction> record;
    /** 실행 중인 대상. 같은 대상에게 두 실행이 겹치지 않게 한다. */
    private final Set<UUID> running = new HashSet<>();

    DevPresetService(Server server, DevPresetRunner.Host host, DevPresets.Options options, Messages messages,
                     Consumer<AdminAction> record) {
        this.server = server;
        this.host = host;
        this.options = options;
        this.messages = messages;
        this.record = record;
    }

    void reload(DevPresets.Options options) {
        this.options = options;
    }

    /**
     * 콘솔 명령 한 줄을 부르는 단계. 거부(false)나 예외는 실패다.
     *
     * @param selfAudited 그 명령이 스스로 운영 행위를 기록하는가 (틀이 {@code {reason}}으로 끝남, {@link DevPresets#selfAudited})
     */
    DevPresetRunner.Step consoleStep(String line, boolean selfAudited) {
        return new DevPresetRunner.Step(line, selfAudited, context -> {
            var sender = options.captureOutput() ? CapturingConsole.create(server, context::out) : server.getConsoleSender();
            if (!server.dispatchCommand(sender, line)) {
                context.fail("명령이 실행되지 않았습니다 (없는 명령이거나 사용법이 맞지 않음)");
            }
        });
    }

    /**
     * @param kind  문구 종류: {@code preset} 또는 {@code reset} (messages.yml dev-preset.&lt;kind&gt;-start 등)
     * @param title 기록에 쓸 이름 (예: "프리셋 p1")
     * @return 같은 대상에게 이미 실행 중이면 false (시작하지 않음)
     */
    boolean start(CommandSender executor, UUID targetId, String targetName, String kind, String title,
                  List<DevPresetRunner.Step> steps, AdminAudit.Request request) {
        if (!running.add(targetId)) {
            return false;
        }
        messages.send(executor, "dev-preset." + kind + "-start", "title", title, "player", targetName,
                "count", steps.size());
        var listener = new DevPresetRunner.Listener() {
            @Override
            public void stepDone(int number, int total, DevPresetRunner.Step step, List<String> output, String failure) {
                messages.send(executor, failure == null ? "dev-preset.line" : "dev-preset.line-failed",
                        "n", number, "total", total, "command", step.label());
                for (var text : output) {
                    messages.send(executor, "dev-preset.output", "text", text);
                }
                if (failure != null) {
                    messages.send(executor, "dev-preset.failure", "reason", failure);
                } else if (!step.selfAudited()) {
                    record.accept(request.done(targetId, targetName,
                            title + " " + number + "/" + total + "번째 줄: " + step.label(), null, null));
                }
            }

            @Override
            public void finished(int ran, int total, boolean ok) {
                running.remove(targetId);
                record.accept(request.done(targetId, targetName, ok ? title + " 완료 (" + total + "줄)"
                        : title + " 중단 (" + ran + "/" + total + "번째 줄 실패)", null, null));
                executor.sendMessage(ok ? messages.get("dev-preset." + kind + "-done", "title", title, "count", total)
                        : messages.get("dev-preset." + kind + "-stopped", "title", title, "n", ran, "done", ran - 1));
            }
        };
        new DevPresetRunner(host, steps, options.settleTicks(), options.timeoutTicks(), safe(listener)).start();
        return true;
    }

    /** 알림·기록 중 예외가 나도 실행 중 표시가 남지 않게 한다. */
    private DevPresetRunner.Listener safe(DevPresetRunner.Listener inner) {
        return new DevPresetRunner.Listener() {
            @Override
            public void stepDone(int number, int total, DevPresetRunner.Step step, List<String> output, String failure) {
                try {
                    inner.stepDone(number, total, step, output, failure);
                } catch (RuntimeException error) {
                    // 알림 실패가 실행을 멈추지는 않는다. 서버 로그에 남긴다.
                    server.getLogger().log(java.util.logging.Level.WARNING, "프리셋 단계 알림 실패", error);
                }
            }

            @Override
            public void finished(int ran, int total, boolean ok) {
                try {
                    inner.finished(ran, total, ok);
                } catch (RuntimeException error) {
                    server.getLogger().log(java.util.logging.Level.WARNING, "프리셋 종료 알림 실패", error);
                }
            }
        };
    }

    /** 문구를 평문으로 (테스트·로그용). */
    static String plain(Component component) {
        return CapturingConsole.plain(component);
    }
}
