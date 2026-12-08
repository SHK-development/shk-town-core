package kr.shkworld.shktown.persistence.market;

import kr.shkworld.shktown.core.economy.EconomyTypes.ActorType;
import kr.shkworld.shktown.service.market.ShopBreaker.Trip;
import kr.shkworld.shktown.service.market.ShopBreaker.TripKind;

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
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;

/**
 * DB에 아직 기록하지 못한 차단을 로컬 파일로 남긴다 (market.md 8, 보완 2).
 *
 * <p>차단을 감지한 순간(메인 스레드) 동기적으로 쓰고 디스크에 강제 기록한다. DB 기록이 끝나면 지운다. 그래서
 * 파일이 남아 있다는 것은 "DB에 없을 수 있는 차단이 있었다"는 뜻이고, 다음 시작 때 DB에 먼저 기록한다.
 * 파일 하나를 임시 파일 + 원자적 이동으로 바꾸므로 반쯤 쓰인 파일은 보이지 않는다(이동 미지원 시 덮어쓰기).
 */
public final class TripMarker {
    private final Path file;

    public TripMarker(Path file) {
        this.file = file;
    }

    public Path file() {
        return file;
    }

    public boolean exists() {
        return Files.exists(file);
    }

    public void write(Trip trip) throws IOException {
        var properties = new Properties();
        properties.setProperty("trip_id", trip.tripId().toString());
        properties.setProperty("kind", trip.kind().name());
        properties.setProperty("actor_type", trip.actorType().name());
        if (trip.actorId() != null) {
            properties.setProperty("actor_uuid", trip.actorId().toString());
        }
        properties.setProperty("at", trip.at().toString());
        properties.setProperty("detail", trip.detail());
        var text = new StringWriter();
        properties.store(text, "SHKTown market breaker: DB 기록 전 차단. 지우지 마세요.");

        Files.createDirectories(file.toAbsolutePath().getParent());
        var temp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.write(temp, text.toString().getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE, StandardOpenOption.SYNC);
        try {
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** 없으면 빈 값. 있는데 읽거나 해석할 수 없으면 예외 (호출자가 "내용 불명 차단"으로 처리한다). */
    public Optional<Trip> read() throws IOException {
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        var properties = new Properties();
        properties.load(new StringReader(Files.readString(file, StandardCharsets.UTF_8)));
        try {
            var actor = properties.getProperty("actor_uuid");
            return Optional.of(new Trip(
                    UUID.fromString(required(properties, "trip_id")),
                    TripKind.valueOf(required(properties, "kind")),
                    ActorType.valueOf(required(properties, "actor_type")),
                    actor == null ? null : UUID.fromString(actor),
                    Instant.parse(required(properties, "at")),
                    required(properties, "detail")));
        } catch (IllegalArgumentException | java.time.format.DateTimeParseException e) {
            throw new IOException("차단 표식을 해석할 수 없습니다: " + file, e);
        }
    }

    /** 표식이 이 차단의 것일 때만 지운다 (그 사이 새 차단의 표식을 지우지 않도록). */
    public void deleteIfFor(UUID tripId) throws IOException {
        Optional<Trip> current;
        try {
            current = read();
        } catch (IOException unreadable) {
            return;
        }
        if (current.isPresent() && current.get().tripId().equals(tripId)) {
            Files.deleteIfExists(file);
        }
    }

    /** 내용을 읽을 수 없는 표식을 DB에 기록한 뒤에만 쓴다. */
    public void delete() throws IOException {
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
