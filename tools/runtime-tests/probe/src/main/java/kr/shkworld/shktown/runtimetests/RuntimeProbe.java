package kr.shkworld.shktown.runtimetests;

import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * S8 통합 검증 프로브. 서버 시작 후 {@code plugins/RuntimeProbe/phase.txt}의 단계를 별도 스레드에서 실행하고,
 * 결과를 {@code plugins/RuntimeProbe/results/<단계>.json}에 쓴 뒤 단계가 정한 방식(정상 종료 또는 강제 종료)으로 끝낸다.
 * 샌드박스 전용이며 운영 서버에 설치하지 않는다 (격리 확인에 실패하면 아무것도 하지 않는다).
 */
public final class RuntimeProbe extends JavaPlugin {
    @Override
    public void onEnable() {
        var phaseFile = getDataFolder().toPath().resolve("phase.txt");
        if (!Files.exists(phaseFile)) {
            getLogger().warning("phase.txt가 없어 아무것도 하지 않습니다.");
            return;
        }
        Properties cfg;
        String phase;
        try {
            phase = Files.readString(phaseFile, StandardCharsets.UTF_8).trim();
            cfg = new Properties();
            try (Reader reader = Files.newBufferedReader(getDataFolder().toPath().resolve("probe.properties"),
                    StandardCharsets.UTF_8)) {
                cfg.load(reader);
            }
            Class.forName("com.mysql.cj.jdbc.Driver");
            Class.forName("org.sqlite.JDBC");
        } catch (IOException | ClassNotFoundException e) {
            getLogger().severe("프로브 설정을 읽지 못했습니다: " + e);
            return;
        }
        if (phase.equals("hold")) {
            // 실행기의 수동 확인용 대기 단계: 검증도 종료도 하지 않는다 (실행기가 stop을 보낸다).
            getLogger().info("[RT] 대기 단계(hold): 검증 없이 서버를 유지합니다.");
            return;
        }
        // 서버 시작이 끝난 뒤(첫 틱) 시작한다.
        Bukkit.getScheduler().runTaskLater(this, () -> start(phase, cfg), 40L);
    }

    private void start(String phase, Properties cfg) {
        var thread = new Thread(() -> {
            Ctx ctx = null;
            String ending = "stop";
            try {
                ctx = new Ctx(this, cfg, phase);
                ending = Phases.run(ctx);
            } catch (Throwable error) {
                getLogger().severe("[RT] 단계 실행 중단: " + error);
                error.printStackTrace();
                if (ctx != null) {
                    ctx.record("phase-abort", phase, Ctx.Status.FAIL, error.toString());
                }
            } finally {
                if (ctx != null) {
                    try {
                        ctx.write(getDataFolder().toPath().resolve("results").resolve(phase + ".json"));
                    } catch (IOException e) {
                        getLogger().severe("[RT] 결과 기록 실패: " + e);
                    }
                }
                finish(ending);
            }
        }, "RuntimeProbe-" + phase);
        thread.setDaemon(true);
        thread.start();
    }

    private void finish(String ending) {
        getLogger().info("[RT] 단계 종료: " + ending);
        try {
            Files.writeString(getDataFolder().toPath().resolve("done.txt"), ending, StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // 실행기는 프로세스 종료로도 끝을 안다.
        }
        if (ending.equals("drain")) {
            // Core 안전 종료(/shkstop)가 서버를 끈다. 프로브는 기다리기만 한다.
            return;
        }
        if (ending.equals("halt")) {
            // 비정상 종료 모사: 저장·onDisable 없이 즉시 끝낸다.
            Runtime.getRuntime().halt(0);
        } else {
            Bukkit.getScheduler().runTask(this, Bukkit::shutdown);
        }
    }

    static Path serverRoot() {
        return Path.of("").toAbsolutePath();
    }
}
