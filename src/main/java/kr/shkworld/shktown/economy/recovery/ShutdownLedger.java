package kr.shkworld.shktown.economy.recovery;

import kr.shkworld.shktown.economy.journal.InFlightTransactions.Materials;
import kr.shkworld.shktown.economy.journal.InFlightTransactions.Progress;
import kr.shkworld.shktown.economy.journal.InFlightTransactions.Stage;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * 종료 시 끝나지 않은 경제 거래의 ID와 처리 단계를 로컬 파일로 남긴다 (S9 H1·D1, operations.md).
 *
 * <p>{@code onDisable}(메인 스레드)에서 DB 없이 동기로 쓴다. 종료마다 새 파일을 만들어 이전 기록을 덮지 않는다.
 * 임시 파일 + 디스크 강제 기록 + 원자적 이동이라 반쯤 쓰인 파일은 보이지 않는다(이동 미지원 시 덮어쓰기).
 * 읽을 때는 형식·건수·모든 필드를 확인하고, 하나라도 어긋나면 파일 전체를 신뢰하지 않는다
 * (그 거래들은 ECONOMY-DEC-013 수동 복구 대상으로 남는다).
 */
public final class ShutdownLedger {
    static final String FORMAT = "1";
    private static final String PREFIX = "shutdown-";
    private static final String SUFFIX = ".properties";

    public record Entry(UUID txId, Stage stage, Materials materials, String detail) {}

    public record Record(Path file, Instant writtenAt, List<Entry> entries) {}

    private final Path directory;

    public ShutdownLedger(Path directory) {
        this.directory = directory;
    }

    public Path directory() {
        return directory;
    }

    /** 미완료 거래 기록을 새 파일로 쓴다. */
    public Path write(Instant at, Map<UUID, Progress> unfinished) throws IOException {
        var properties = new Properties();
        properties.setProperty("format", FORMAT);
        properties.setProperty("written_at", at.toString());
        properties.setProperty("count", Integer.toString(unfinished.size()));
        int i = 0;
        for (var entry : unfinished.entrySet().stream().sorted(Map.Entry.comparingByKey()).toList()) {
            var progress = entry.getValue();
            properties.setProperty("tx." + i + ".id", entry.getKey().toString());
            properties.setProperty("tx." + i + ".stage", progress.stage().name());
            properties.setProperty("tx." + i + ".materials", progress.materials().name());
            properties.setProperty("tx." + i + ".detail", progress.detail());
            i++;
        }
        var text = new StringWriter();
        properties.store(text, "SHKTown 종료 시 미완료 경제 거래. 다음 시작 때 거래 기록에 반영한 뒤 지워진다. 지우지 마세요.");

        Files.createDirectories(directory);
        var file = directory.resolve(PREFIX + at.toEpochMilli() + "-" + UUID.randomUUID() + SUFFIX);
        var temp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.write(temp, text.toString().getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE, StandardOpenOption.SYNC);
        try {
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, file);
        }
        return file;
    }

    /** 남아 있는 기록 파일 (쓴 순서). 임시 파일은 제외한다. */
    public List<Path> files() throws IOException {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (Stream<Path> paths = Files.list(directory)) {
            return paths.filter(path -> {
                        var name = path.getFileName().toString();
                        return name.startsWith(PREFIX) && name.endsWith(SUFFIX);
                    })
                    .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                    .toList();
        }
    }

    /** @throws IOException 읽을 수 없거나 형식·건수·필드가 맞지 않으면 (파일 전체를 신뢰하지 않음) */
    public Record read(Path file) throws IOException {
        var properties = new Properties();
        properties.load(new StringReader(Files.readString(file, StandardCharsets.UTF_8)));
        try {
            if (!FORMAT.equals(required(properties, "format"))) {
                throw new IllegalArgumentException("지원하지 않는 형식 " + properties.getProperty("format"));
            }
            var writtenAt = Instant.parse(required(properties, "written_at"));
            int count = Integer.parseInt(required(properties, "count"));
            if (count < 1) {
                throw new IllegalArgumentException("건수 " + count);
            }
            var entries = new ArrayList<Entry>();
            for (int i = 0; i < count; i++) {
                entries.add(new Entry(UUID.fromString(required(properties, "tx." + i + ".id")),
                        Stage.valueOf(required(properties, "tx." + i + ".stage")),
                        Materials.valueOf(required(properties, "tx." + i + ".materials")),
                        required(properties, "tx." + i + ".detail")));
            }
            if (properties.containsKey("tx." + count + ".id")) {
                throw new IllegalArgumentException("건수보다 많은 항목");
            }
            return new Record(file, writtenAt, List.copyOf(entries));
        } catch (IllegalArgumentException | DateTimeParseException e) {
            throw new IOException("종료 기록을 해석할 수 없습니다: " + file + " (" + e.getMessage() + ")", e);
        }
    }

    public void delete(Path file) throws IOException {
        Files.deleteIfExists(file);
    }

    private static String required(Properties properties, String key) {
        var value = properties.getProperty(key);
        if (value == null) {
            throw new IllegalArgumentException(key + " 없음");
        }
        return value;
    }
}
