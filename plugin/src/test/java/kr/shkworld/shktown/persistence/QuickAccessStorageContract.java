package kr.shkworld.shktown.persistence;

import kr.shkworld.shktown.core.common.QuickAccess;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** H2(MySQL 모드)와 실제 MySQL에서 같은 동작을 확인한다. 재시작 유지는 새 저장소·새 연결로 읽어 확인한다. */
abstract class QuickAccessStorageContract {
    abstract DataSource newDatabase() throws Exception;

    @Test
    void keepsOrderPerPlayerAndScopeAcrossNewInstances() throws Exception {
        var db = newDatabase();
        var storage = new QuickAccessStorage();
        storage.initialize(db);
        var player = UUID.randomUUID();
        var other = UUID.randomUUID();
        var wood = new QuickAccess(List.of("lumber_c", "lumber_e"), List.of("lumber_d", "lumber_c"));

        JdbcTransaction.run(db, c -> {
            storage.save(c, player, "workbench:woodworking_basic", wood);
            storage.save(c, player, "workbench:smelting_furnace", new QuickAccess(List.of(), List.of("copper_ingot")));
            return null;
        });

        var restarted = new QuickAccessStorage();
        restarted.initialize(db);
        try (var c = db.getConnection()) {
            assertEquals(wood, restarted.load(c, player, "workbench:woodworking_basic"));
            assertEquals(List.of("copper_ingot"), restarted.load(c, player, "workbench:smelting_furnace").recent());
            assertEquals(QuickAccess.EMPTY, restarted.load(c, other, "workbench:woodworking_basic"));
        }
    }

    @Test
    void saveReplacesTheWholeList() throws Exception {
        var db = newDatabase();
        var storage = new QuickAccessStorage();
        storage.initialize(db);
        var player = UUID.randomUUID();
        JdbcTransaction.run(db, c -> {
            storage.save(c, player, "s", new QuickAccess(List.of("a", "b", "c"), List.of("a")));
            return null;
        });

        JdbcTransaction.run(db, c -> {
            storage.save(c, player, "s", new QuickAccess(List.of("c"), List.of()));
            return null;
        });

        try (var c = db.getConnection()) {
            assertEquals(new QuickAccess(List.of("c"), List.of()), storage.load(c, player, "s"));
        }
    }
}
