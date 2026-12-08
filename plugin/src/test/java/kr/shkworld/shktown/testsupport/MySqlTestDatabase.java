package kr.shkworld.shktown.testsupport;

import com.mysql.cj.jdbc.MysqlDataSource;
import org.testcontainers.mysql.MySQLContainer;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.util.UUID;

/**
 * mysqlTest 전용: 격리된 Docker 컨테이너의 MySQL 8.4를 JVM당 한 번 띄워 여러 테스트 클래스가 공유한다.
 * 운영 config.yml의 jdbc-url은 읽지 않는다. 컨테이너는 JVM 종료 시 Testcontainers가 정리한다.
 */
public final class MySqlTestDatabase {
    private static MySQLContainer container;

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
        return dataSource(name);
    }

    private static DataSource dataSource(String database) {
        var mysql = container();
        var db = new MysqlDataSource();
        db.setURL("jdbc:mysql://" + mysql.getHost() + ":" + mysql.getMappedPort(3306) + "/" + database);
        db.setUser(mysql.getUsername());
        db.setPassword(mysql.getPassword());
        return db;
    }

    private static synchronized MySQLContainer container() {
        if (container == null) {
            container = new MySQLContainer("mysql:8.4.13").withUsername("root").withPassword("test-only");
            container.start();
        }
        return container;
    }
}
