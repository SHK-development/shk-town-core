# SHK TOWN Core

Minecraft Java Edition 서버 **SHK TOWN**(현실경제 RP + Towny)의 핵심 플러그인이다. 라이센스, 경제 거래, 생활 직업(벌목·채광·낚시·농사·도축), 목공·제련 작업대, 상점·재고·편의점, 개인 창고, 선물함·크레딧, 알바 같은 서버 고유 규칙을 구현한다.
기성 플러그인(CraftEngine, MythicMobs, UltimateShop, CustomFishing, CustomCrops, MeowEco 등)과 함께 동작하며 그 연동 계층도 이 저장소에 있다.

- 상태: **개발 중**(알파 이전). 구현·검증 현황은 비공개 문서 저장소 `shk-town-docs`의 `PROJECT_STATUS.md`에서 관리한다.
- 같은 플러그인 식별자(`SHKTown`)를 쓰는 임시 구현 `shk-town-precore`와 **동시에 설치하지 않는다**. 둘 중 하나만 서버에 둔다.

## 구조

Gradle 멀티모듈이며 배포 결과물은 **단일 JAR** 하나다.

| 위치 | 역할 |
|---|---|
| `core/` | 순수 규칙·타입. JDK에만 의존한다(`CoreBoundaryTest`가 DB·파일 API 사용을 막는다). 도메인: `license` `economy` `market` `treasury` `storage` `workbench` `parttime` `living` `combat` `credit` 등 |
| `plugin/` | Paper 플러그인. 명령, 리스너, 서비스, 저장소(DB), 외부 플러그인 연동(`integration/`)을 둔다. `core` 출력을 합쳐 `plugin/build/libs/shk-town-<버전>.jar`를 만든다 |
| `plugin/src/main/resources/` | 서버로 복사되는 **JAR 기본 설정**(아래 "설정"), `plugin.yml`, DB 스키마(`db/`) |
| `tools/runtime-tests/` | 격리 샌드박스에서 실제 서버를 띄워 확인하는 런타임 통합 검증 |
| `tools/check-menus.py` | DeluxeMenus NPC 메뉴 정합성 검사(`python tools/check-menus.py <gui_menus 폴더>`) |
| `libs/` | 공개 저장소에 없는 외부 플러그인 jar(**Git 제외**). 아래 "개발 환경" |

## 개발 환경

- JDK **25**(Gradle toolchain으로 고정), Gradle Wrapper 9.9.1(`gradlew`가 내려받는다)
- Paper API `26.3`, 서버는 Purpur 계열 Paper 서버를 기준으로 한다
- 컴파일에 필요한 외부 jar는 `libs/`에 둔다. 라이센스가 있는 jar라서 Git에 올리지 않는다. 새 worktree를 만들면
  `powershell -ExecutionPolicy Bypass -File tools\copy-libs.ps1`로 서버 설치본(`servers/shk-town-server/plugins`)에서 복사한다(sha1 대조).
  `UltimateShop-5.4.0.jar`, `CustomFishing-2.3.28.jar`, `CustomCrops-3.6.58.jar`, `PlaceholderAPI-2.12.3.jar`, `AxTrade-1.28.2.jar`
  (정확한 버전과 해시는 `tools/copy-libs.ps1`과 `plugin/build.gradle.kts` 주석). 이 jar가 없으면 컴파일이 실패한다.
- `mysqlTest`와 런타임 검증은 Docker Desktop이 필요하다.

## 빌드와 테스트

Windows PowerShell에서 이 폴더로 이동해 실행한다(Git Bash의 `cmd //c`로는 실패했다).
경로에 한글이 있으면 Gradle이 실패할 수 있어 ASCII 정션(예: `mklink /J C:\Users\Public\shk-link-<작업명> <worktree>`)을 만들어 그 경로에서 실행하고, 작업이 끝나면 정션도 지운다.
테스트에는 시간 상한이 있다: `test` 10분(테스트 하나 2분), `mysqlTest` 15분(하나 5분). 넘으면 멈춘 채 남지 않고 실패로 끝난다.

```powershell
.\gradlew.bat test        # 단위 테스트(H2, Docker 불필요)
.\gradlew.bat mysqlTest   # 실제 MySQL 8.4 컨테이너(Docker 필요)
.\gradlew.bat assemble    # 단일 JAR 생성
```

런타임 통합 검증(격리 샌드박스, Docker와 서버 저장소 필요):

```powershell
powershell -ExecutionPolicy Bypass -File tools\runtime-tests\run.ps1
```

실행 방법과 어떤 변경에 무엇을 돌릴지의 기준은 `tools/runtime-tests/README.md`와 비공개 문서의 `RUNTIME_TESTS.md`를 따른다.

## 설정

설정 파일은 JAR 안에 기본값이 들어 있고, 서버의 `plugins/SHKTown/`에 복사된다. 설명은 각 YAML 안의 주석에 있다.

| 파일 | 내용 |
|---|---|
| `config.yml` | DB 연결, 라이센스, 전문 슬롯, 상점, 편의점, 알바, 창고 등 공통 설정 |
| `woodcutting.yml` `mining.yml` `fishing.yml` `farming.yml` `skinning.yml` | 생활 직업(벌목·채광·낚시·농사·도축) |
| `woodworking.yml` `smelting.yml` `workbench.yml` | 목공·제련 생산과 공통 작업대 |
| `messages.yml` | 플레이어 문구(MiniMessage). 없는 키나 잘못된 문구는 JAR 기본값을 쓴다 |

**주의: 이미 서버에 있는 설정 파일은 다시 복사되지 않는다.** Bukkit의 기본 복사는 파일이 없을 때만 동작한다.
직업·생산 설정(`config.yml`, `messages.yml` 외)은 서버 파일에 없는 키를 다음처럼 다룬다.
- 값 하나짜리 키는 JAR 기본값으로 동작한다.
- 라이센스 구매, 승급 재료, 레시피의 망치·도구 같은 선택 구간은 통째로 지우면 그 기능이 꺼지거나 그 조건이 없어진다. JAR 기본값을 쓰지 않는다. 다만 배포 도구의 설정 병합(`tools/deploy/config_merge.py`)은 지운 키를 다음 배포 때 기본값으로 다시 넣으므로, 배포 뒤 변경 목록의 `new-key`를 확인한다.
- 추가 드롭 확률(`drops.extras`)은 서버에 없는 항목만 JAR 값으로 채운다. 끄려면 서버 파일에 `0`으로 넣는다.
- 그 밖의 목록형 섹션(작업대, 교환 등)은 합치지 않는다. 일부러 지운 항목이 되살아나지 않게 하기 위해서다.
- 서버 파일에 없는 JAR 키는 기동 로그에 파일별 경고로 남는다. 통째로 없는 구간과 값 하나가 빠진 것을 나눠 적는다. 의도한 차이가 아니면 서버 파일에 넣는다. 배포 전에 JAR 기본 키와 서버 파일을 대조하는 점검 스크립트가 `tools/deploy-check/check.ps1`에 있다(읽기 전용, 서버 파일을 바꾸지 않는다).

DB 접속(`database.jdbc-url`, `database.username`, `database.password`)은 서버에서 설정한다. 예시는 `jdbc:mysql://localhost:3306/shktown`이다. DB를 미리 만들고, 최초 구동 때 테이블을 만들 수 있는 권한을 준다. 인증정보는 저장소에 올리지 않는다.

## 명령과 권한

플레이어 명령은 한글(`/벌목`, `/채광`, `/낚시`, `/농사`, `/도축`, `/목공`, `/제련`, `/선물함`, `/크레딧`, `/알바`, `/설정`, `/글꼴` 등)이고, 관리 명령은 `shk*`(`/shkstop`, `/shkgift`, `/shkcredit`, `/shkstore`, `/shkstorage`, `/shkworkbench` 등)다. 전체 목록과 권한 노드는 `plugin/src/main/resources/plugin.yml`이 원본이다.
`/shkdev`는 개발 서버 전용이며 `config.yml`의 `dev-commands.enabled`가 꺼져 있으면 쓰이지 않는다.

## 운영 메모

### 튜토리얼 완료 보상

튜토리얼 완료 처리가 성공한 직후 NPC 또는 스크립트에서 서버 콘솔 권한으로 실행한다. `<player-uuid>`는 완료한 플레이어의 UUID다.

```text
shktown-tutorial-complete <player-uuid>
```

기본 설정은 벌목·채광·낚시 라이센스를 9급, 0 XP로 무료 지급한다. 지급은 비동기이며 완료 여부는 서버 로그로 확인한다. 일시적인 DB 장애로 실패하면 같은 UUID로 다시 실행할 수 있고, 기존 라이센스의 등급과 XP는 보존된다.

### 벌목·채광

MythicMobs, ModelEngine, CraftEngine, Vault 경제 플러그인을 함께 쓴다. 노드(나무·광맥)는 서버 설정의 MythicMobs 몹으로 배치한다(참나무 `node_wood_oak`, 채광 돌 `shk_mining_stone`).

- 기존 Skript `woodcutting_test.sk`에서 Java 벌목으로 옮길 때는 먼저 스크립트를 언로드하고 서버 설정에서 `-woodcutting_test.sk`로 이름이 바뀐 상태를 확인한다. 기존 Skript 변수 저장소는 유지한다. 각 플레이어가 처음 Java 벌목을 쓸 때 숙련도·XP·급수별 마지막 납품 날짜를 한 번 가져오며, 기존 Java 기록과 비교해 더 높은 쪽을 유지한다.
- 외형(모델·텍스처)은 서버 저장소의 CraftEngine 설정에서 지정한다. 아이템 ID(`shktown:<직업>_<이름>`)는 바꾸지 않는다.

## 관련 문서

기획·정책·기술 명세는 비공개 저장소 `shk-town-docs`에 있다. 접근 권한이 있다면 다음에서 시작한다.

- `docs/ARCHITECTURE.md`: 구조와 설계 원칙 (4장이 이 저장소의 모듈 구조)
- `docs/specs/README.md`: 기능별 명세 목록, `docs/specs/POLICIES.md`: 확정 정책
- `docs/RUNTIME_TESTS.md`, `docs/DEPLOY_CHECKLIST.md`: 검증과 서버 반영 절차

서버 설정·메뉴·리소스 원본은 별도 저장소 `shk-town-server`(비공개)에 있다.
