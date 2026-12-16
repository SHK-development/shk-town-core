package kr.shkworld.shktown.persistence.civil;

import kr.shkworld.shktown.persistence.JdbcTransaction;
import kr.shkworld.shktown.persistence.civil.CivilStorage.Member;
import kr.shkworld.shktown.testsupport.MySqlTestDatabase;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;

@Tag("mysql")
class CivilStorageMySqlTest extends CivilStorageContract {
    @Override
    DataSource newDatabase() throws SQLException {
        return MySqlTestDatabase.newDatabase();
    }

    private enum Outcome { HIRED, FULL, ROLLED_BACK }

    /**
     * 정원 1인 빈 직급에 두 연결이 동시에 임명한다 (CivilCommands.full과 같은 순서: 잠그며 세기 → 넣기).
     * 둘 다 세기를 마친 뒤 넣도록 맞춰도, 한쪽은 정원 초과로 거절되거나 교착으로 되돌려져 최종 인원은 1이다.
     */
    @Test
    void concurrentHiresNeverExceedRankQuota() throws Exception {
        var db = MySqlTestDatabase.newDatabase();
        var storage = new CivilStorage();
        storage.initialize(db);
        var bothCounted = new CyclicBarrier(2);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var futures = new ArrayList<java.util.concurrent.Future<Outcome>>();
            for (int i = 0; i < 2; i++) {
                var member = new Member(UUID.randomUUID(), "Medic" + i, "medical", "professor");
                futures.add(pool.submit(() -> {
                    try {
                        return JdbcTransaction.run(db, c -> {
                            int count = storage.countForUpdate(c, "medical", "professor");
                            try {
                                // 빈 범위면 둘 다 여기까지 온다. 한쪽이 잠금을 기다리면 시간 초과 뒤 그냥 진행한다.
                                bothCounted.await(3, TimeUnit.SECONDS);
                            } catch (InterruptedException | BrokenBarrierException | TimeoutException ignored) {
                                // 직렬화된 경우
                            }
                            if (count >= 1) {
                                return Outcome.FULL;
                            }
                            storage.put(c, member, "test", System.currentTimeMillis());
                            return Outcome.HIRED;
                        });
                    } catch (SQLException e) {
                        return Outcome.ROLLED_BACK; // 교착 희생자: JdbcTransaction이 롤백하고 예외를 던진다
                    }
                }));
            }
            var outcomes = new ArrayList<Outcome>();
            for (var future : futures) {
                try {
                    outcomes.add(future.get(30, TimeUnit.SECONDS));
                } catch (ExecutionException e) {
                    throw new AssertionError("예상하지 못한 실패", e.getCause());
                }
            }
            assertEquals(1, outcomes.stream().filter(o -> o == Outcome.HIRED).count(), "한 명만 임명된다: " + outcomes);
            int count = JdbcTransaction.run(db, c -> storage.count(c, "medical", "professor"));
            assertEquals(1, count, "정원 1을 넘지 않는다");
        } finally {
            pool.shutdownNow();
        }
    }
}
