package kr.shkworld.shktown.gathering;

import kr.shkworld.shktown.platform.db.MySqlTestDatabase;
import org.junit.jupiter.api.Tag;

import javax.sql.DataSource;
import java.sql.SQLException;

/** S9 M1: 기본 문자셋이 latin1인 운영 스키마에서도 납품 기록 계약이 그대로 성립하는가 (테이블 정의가 문자셋을 정함). */
@Tag("mysql")
class DeliveryStorageLatin1MySqlTest extends DeliveryStorageContract {
    @Override
    DataSource newDatabase() throws SQLException {
        return MySqlTestDatabase.newDatabase("latin1");
    }
}
