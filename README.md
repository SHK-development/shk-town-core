# SHK TOWN Core

## 구조와 빌드

Gradle 멀티모듈이며 결과물은 단일 JAR이다. 구조와 설계 원칙은 `docs/ARCHITECTURE.md` 4장을 따른다.

- `core/`: 순수 규칙·타입. JDK에만 의존한다 (`CoreBoundaryTest`가 DB·파일 API 사용을 막는다).
- `plugin/`: Paper 플러그인 (명령, 리스너, 서비스, 저장소, 외부 플러그인 연동). core 출력을 합쳐 `plugin/build/libs/shk-town-<버전>.jar`를 만든다.
- `tools/runtime-tests/`: 격리 샌드박스 런타임 통합 검증. 실행 방법과 정책은 `docs/RUNTIME_TESTS.md`.

```powershell
.\gradlew.bat test        # 단위 테스트 (H2)
.\gradlew.bat mysqlTest   # 실제 MySQL 8.4 (Docker 필요)
.\gradlew.bat assemble    # 단일 JAR (libs/의 로컬 jar 필요, git 제외)
```

플레이어 문구는 `plugins/SHKTown/messages.yml`(MiniMessage)에서 바꾼다. 없는 키나 잘못된 문구는 JAR 기본값을 쓴다.


## 튜토리얼 완료 보상

`plugins/SHKTown/config.yml`의 `database.jdbc-url`, `database.username`, `database.password`를 서버에서 설정한다. JDBC URL의 예시는 `jdbc:mysql://localhost:3306/shktown`이다. DB를 미리 생성하고 최초 구동 시 테이블 생성 권한을 부여한다.

튜토리얼 완료 처리가 성공한 직후 NPC 또는 스크립트에서 다음 명령을 서버 콘솔 권한으로 실행한다. `<player-uuid>`에는 완료한 플레이어의 UUID를 넣는다.

```text
shktown-tutorial-complete <player-uuid>
```

기본 설정은 벌목·채광·낚시 라이센스를 9급, 0 XP로 무료 지급한다. 지급은 비동기로 실행되며 완료 여부는 서버 로그에서 확인한다. 일시적인 DB 장애로 실패했을 때 같은 UUID로 재실행할 수 있고, 기존 라이센스의 등급과 XP는 보존된다.

## 벌목과 채광

Core 설정은 `plugins/SHKTown/woodcutting.yml`과 `plugins/SHKTown/mining.yml`에 각각 생성된다. MythicMobs, ModelEngine, CraftEngine 및 Vault 경제 플러그인을 함께 사용한다.

- 서버 설정을 함께 배포한다. 기존 참나무 배치의 몹 ID는 `node_wood_oak`이다. 채광할 돌을 `/mm mobs spawn shk_mining_stone`으로 배치한다.
- CraftEngine에서 `/ce item give <플레이어> shktown:mining_pickaxe_basic 1`로 검증용 곡괭이를 지급한다. 벌목은 `/벌목 도끼구매` 또는 기존 CraftEngine 도끼를 이용한다. 새 채광 아이템의 외형을 바꿀 때는 서버의 CraftEngine `mining.yml`에서 모델을 지정한다.
- 벌목 업그레이드 전에 기존 `woodcutting_test.sk`를 언로드하고 서버 설정에서 `-woodcutting_test.sk`로 이름이 바뀐 상태를 확인한다. 기존 Skript 변수 저장소는 유지한다. 각 플레이어가 처음으로 Java 벌목을 사용할 때 숙련도·XP·등급별 마지막 납품 날짜를 한 번 가져온다. 이관 시 기존 Java 기록과 비교해 더 높은 숙련도 또는 같은 급수의 더 높은 XP를 유지한다.
- 개발 서버에서 20초 채광·벌목, 광맥·나무 고갈 및 20분 재생성, 기존 이용자의 숙련도 이관, `/벌목승급`, `/벌목교환`, `/벌목납품`을 확인한다.
