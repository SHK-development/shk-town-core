package kr.shkworld.shktown.economy.recovery;

import kr.shkworld.shktown.economy.journal.InFlightTransactions.Materials;
import kr.shkworld.shktown.economy.journal.InFlightTransactions.Progress;
import kr.shkworld.shktown.economy.journal.InFlightTransactions.Stage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** S9 H1·D1: 종료 기록 파일. 쓰기·읽기 왕복, 종료마다 새 파일, 불완전한 파일은 전체를 신뢰하지 않음. */
class ShutdownLedgerTest {
    static final Instant AT = Instant.parse("2026-12-08T05:00:00Z");

    @TempDir
    Path folder;

    @Test
    void roundTripsEveryEntry() throws Exception {
        var ledger = new ShutdownLedger(folder.resolve("records"));
        var a = UUID.randomUUID();
        var b = UUID.randomUUID();

        var file = ledger.write(AT, Map.of(
                a, new Progress(Stage.DEBITING, Materials.UNTOUCHED, null),
                b, new Progress(Stage.SETTLED, Materials.TAKEN, "DEBITED MaterialsTaken[]")));
        var record = ledger.read(file);

        assertEquals(AT, record.writtenAt());
        assertEquals(2, record.entries().size());
        var byId = record.entries().stream().collect(java.util.stream.Collectors.toMap(
                ShutdownLedger.Entry::txId, e -> e));
        assertEquals(new ShutdownLedger.Entry(a, Stage.DEBITING, Materials.UNTOUCHED, ""), byId.get(a));
        assertEquals(new ShutdownLedger.Entry(b, Stage.SETTLED, Materials.TAKEN, "DEBITED MaterialsTaken[]"), byId.get(b));
    }

    @Test
    void eachShutdownGetsItsOwnFileAndTempFilesAreIgnored() throws Exception {
        var ledger = new ShutdownLedger(folder);
        var first = ledger.write(AT, Map.of(UUID.randomUUID(), new Progress(Stage.DEBITING, Materials.UNTOUCHED, null)));
        var second = ledger.write(AT, Map.of(UUID.randomUUID(), new Progress(Stage.DEBITING, Materials.UNTOUCHED, null)));
        Files.writeString(folder.resolve("shutdown-0.properties.tmp"), "partial");

        assertNotEquals(first, second, "이전 기록을 덮지 않음");
        assertEquals(2, ledger.files().size());
        assertEquals(List.of(), new ShutdownLedger(folder.resolve("none")).files(), "폴더가 없으면 빈 목록");
    }

    @Test
    void incompleteOrUnknownContentIsRejectedAsAWhole() throws Exception {
        var ledger = new ShutdownLedger(folder);
        var file = ledger.write(AT, Map.of(UUID.randomUUID(), new Progress(Stage.SETTLED, Materials.TAKEN, "x")));
        var original = Files.readString(file, StandardCharsets.UTF_8);

        for (var broken : List.of(
                original.replace("count=1", "count=2"),
                original.replace("count=1", "count=0"),
                original.replace("materials=TAKEN", "materials=MAYBE"),
                original.replace("stage=SETTLED", "stage=LATER"),
                original.replace("format=1", "format=2"),
                original.replaceAll("tx\\.0\\.id=.*", ""),
                original + "\ntx.1.id=" + UUID.randomUUID() + "\n")) {
            Files.writeString(file, broken, StandardCharsets.UTF_8);
            assertThrows(IOException.class, () -> ledger.read(file), broken);
        }
    }
}
