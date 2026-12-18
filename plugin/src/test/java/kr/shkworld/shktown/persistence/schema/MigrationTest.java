package kr.shkworld.shktown.persistence.schema;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MigrationTest {
    private static Migration v(int version) {
        return new Migration(version, "v" + version, change -> {});
    }

    @Test
    void versionsMustStartAtOneWithoutGapsOrRepeats() {
        assertDoesNotThrow(() -> SchemaMigrations.validate(List.of(v(1), v(2), v(3))));
        assertThrows(IllegalArgumentException.class, () -> SchemaMigrations.validate(List.of(v(2))));
        assertThrows(IllegalArgumentException.class, () -> SchemaMigrations.validate(List.of(v(1), v(3))));
        assertThrows(IllegalArgumentException.class, () -> SchemaMigrations.validate(List.of(v(1), v(1))));
        assertThrows(IllegalArgumentException.class, () -> SchemaMigrations.validate(List.of(v(2), v(1))));
    }

    @Test
    void migrationNeedsPositiveVersionAndDescription() {
        assertThrows(IllegalArgumentException.class, () -> new Migration(0, "x", change -> {}));
        assertThrows(IllegalArgumentException.class, () -> new Migration(1, " ", change -> {}));
        assertThrows(NullPointerException.class, () -> new Migration(1, "x", null));
    }

    @Test
    void realHistoryIsValid() {
        assertDoesNotThrow(() -> SchemaMigrations.validate(SchemaHistory.MIGRATIONS));
    }
}
