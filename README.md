# SHK TOWN Core

## 튜토리얼 완료 보상

`plugins/SHKTown/config.yml`의 `database.jdbc-url`, `database.username`, `database.password`를 서버에서 설정한다. JDBC URL의 예시는 `jdbc:mysql://localhost:3306/shktown`이다. DB를 미리 생성하고 최초 구동 시 테이블 생성 권한을 부여한다.

튜토리얼 완료 처리가 성공한 직후 NPC 또는 스크립트에서 다음 명령을 서버 콘솔 권한으로 실행한다. `<player-uuid>`에는 완료한 플레이어의 UUID를 넣는다.

```text
shktown-tutorial-complete <player-uuid>
```

기본 설정은 벌목·채광·낚시 라이센스를 9급, 0 XP로 무료 지급한다. 지급은 비동기로 실행되며 완료 여부는 서버 로그에서 확인한다. 일시적인 DB 장애로 실패했을 때 같은 UUID로 재실행할 수 있고, 기존 라이센스의 등급과 XP는 보존된다.
