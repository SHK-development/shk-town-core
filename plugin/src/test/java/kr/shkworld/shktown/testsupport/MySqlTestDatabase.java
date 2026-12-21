package kr.shkworld.shktown.testsupport;

import com.mysql.cj.jdbc.MysqlDataSource;
import org.testcontainers.mysql.MySQLContainer;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * mysqlTest 전용: 격리된 Docker 컨테이너의 MySQL 8.4를 JVM당 한 번 띄워 여러 테스트 클래스가 공유한다.
 * 운영 config.yml의 jdbc-url은 읽지 않는다. 컨테이너는 JVM 종료 시 Testcontainers가 정리한다.
 *
 * <p>메모리가 부족해 컨테이너를 새로 띄울 수 없을 때는 환경 변수 {@code SHK_TEST_MYSQL_HOSTPORT}(예 {@code 127.0.0.1:33061},
 * 이 PC의 시험용 MySQL만)와 {@code SHK_TEST_MYSQL_USER}·{@code SHK_TEST_MYSQL_PASSWORD}로 이미 떠 있는 서버를 쓴다.
 * 그때도 테스트는 {@code t_<무작위>} 데이터베이스만 만들고 JVM 종료 시 지운다. 다른 데이터베이스는 건드리지 않는다.
 */
public final class MySqlTestDatabase {
    private static final String EXTERNAL = System.getenv("SHK_TEST_MYSQL_HOSTPORT");
    private static MySQLContainer container;
    private static final List<String> created = new ArrayList<>();

    private MySqlTestDatabase() {}

    /** 무작위 이름의 빈 데이터베이스 하나를 만든다. */
    public static DataSource newDatabase() throws SQLException {
        return newDatabase("utf8mb4");
    }

    /** 기본 문자셋을 지정해 만든다 (운영 DB가 utf8mb4가 아닐 때의 테이블 정의 검증용). */
    public static synchronized DataSource newDatabase(String charset) throws SQLException {
        if (!charset.matches("[a-z0-9]+")) {
            throw new IllegalArgumentException(charset);
        }
        String name = "t_" + UUID.randomUUID().toString().replace("-", "");
        try (var c = dataSource("").getConnection(); var s = c.createStatement()) {
            s.execute("CREATE DATABASE " + name + " CHARACTER SET " + charset);
        }
        if (EXTERNAL != null && created.isEmpty()) {
            Runtime.getRuntime().addShutdownHook(new Thread(MySqlTestDatabase::dropCreated));
        }
        created.add(name);
        return dataSource(name);
    }

    private static DataSource dataSource(String database) {
        var db = new MysqlDataSource();
        if (EXTERNAL != null) {
            if (!EXTERNAL.matches("(127\\.0\\.0\\.1|localhost):\\d+")) {
                throw new IllegalStateException("SHK_TEST_MYSQL_HOSTPORT는 이 PC의 주소만 받는다: " + EXTERNAL);
            }
            db.setURL("jdbc:mysql://" + EXTERNAL + "/" + database);
            db.setUser(System.getenv("SHK_TEST_MYSQL_USER"));
            db.setPassword(System.getenv("SHK_TEST_MYSQL_PASSWORD"));
            return db;
        }
        var mysql = container();
        db.setURL("jdbc:mysql://" + mysql.getHost() + ":" + mysql.getMappedPort(3306) + "/" + database);
        db.setUser(mysql.getUsername());
        db.setPassword(mysql.getPassword());
        return db;
    }

    private static synchronized void dropCreated() {
        try (var c = dataSource("").getConnection(); var s = c.createStatement()) {
            for (var name : created) {
                s.execute("DROP DATABASE IF EXISTS " + name);
            }
        } catch (SQLException e) {
            System.err.println("시험 데이터베이스 정리 실패(t_* 수동 삭제 필요): " + e.getMessage());
        }
    }

    private static synchronized MySQLContainer container() {
        if (container == null) {
            container = new MySQLContainer("mysql:8.4.13").withUsername("root").withPassword("test-only");
            container.start();
        }
        return container;
    }
}
