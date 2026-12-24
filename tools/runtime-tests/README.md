# 런타임 통합 검증 도구 (runtime-tests)

플러그인 JAR(`SHKTown.jar`)를 실제 Purpur 서버에 올려 인수 기준을 자동으로 확인하는 도구다 (S8에서 만들었고 2026-12-09에
`tools/s8`에서 이름을 바꿨다). 언제 무엇을 실행하는지와 검증 정책은 `docs/RUNTIME_TESTS.md`에 있다.
**운영 JAR에 포함되지 않는다** (별도 Gradle 빌드).

## 구성

| 경로 | 역할 |
|---|---|
| `run.ps1` | 실행기. 샌드박스 구성, 전용 MySQL 컨테이너, 빌드, 단계별 서버 실행, 결과·로그 수집 |
| `probe/` | `RuntimeProbe` 플러그인 (독립 Gradle 빌드). 가짜 플레이어, 시나리오, 장애 주입, 결과 JSON |
| `probe/.../Phases.java` | 시나리오 목록. 시나리오 ID와 대응 AC·위험이 코드에 함께 있다 |

## 격리 원칙

- 샌드박스는 `%TEMP%\runtime-tests-sandbox`(경로에 `runtime-tests-sandbox` 필수, `servers/` 아래 금지)에 만든다.
- 서버는 `server-ip=127.0.0.1`, `online-mode=false`, 포트 25599. localhost에서만 접속할 수 있다.
- DB는 전용 컨테이너 `shk-rt-core-db`(127.0.0.1:33061), `shk-rt-eco-db`(127.0.0.1:33062, MeowEco MySQL 실행 시)만 쓴다.
  프로브는 시작할 때 샌드박스 경로·컨테이너 이름(`shk-rt-` 접두사)·DB 주소(127.0.0.1 또는 sqlite)를 확인하고,
  하나라도 다르면 아무 시나리오도 실행하지 않는다. `docker stop/start`도 이 이름에만 허용한다.
- 서버 저장소 `servers/shk-town-server`에서는 Purpur jar·`libraries`·`versions`·플러그인 jar를 **복사만** 하고, 설정은 `-ItemsBranch`(기본 `main`)의 커밋 내용을 읽는다 (작업 트리를 바꾸지 않는다). `servers/test_server`는 2026-12-09 프로젝트 밖 보관 폴더 `SHK-TOWN-ARCHIVE/test_server/`로 옮겼다.
- `servers/shk-town-server`에서는 `git archive`로 **커밋된** CraftEngine 리소스와 MythicMobs 설정만 가져온다.
  예외: 벌목 아이템 정의 `logging.yml`은 `-ItemsBranch` 커밋에 있으면 그것을 쓰고, 없을 때만(예전 `.gitignore` 제외 브랜치) 작업 트리 파일을 읽기 전용으로 복사한다.
- 비밀번호는 실행마다 샌드박스의 `secret.txt`에 생성하고 저장소에 남기지 않는다. 수집한 로그에서는 `***`로 바꾼다.
- 외부 통계 전송(bStats, MeowEco metrics·업데이트 확인)은 끈다.

## 실행

`plugins/shk-town`에서 Windows PowerShell로 실행한다. Docker Desktop, PATH의 Java 25가 필요하다.
Gradle이 한글 경로의 wrapper jar를 읽지 못하면 영문 정션 경로(예: `C:\Users\Public\shk-link`)에서 실행하고 `-ServerRepo`에
실제 경로를 준다. 빌드에는 `JAVA_HOME`이 JDK 25여야 한다(프로브가 `release 25`로 컴파일된다).

```powershell
powershell -ExecutionPolicy Bypass -File tools\runtime-tests\run.ps1                       # 기본: 운영과 같은 MeowEco SQLite, 전체 단계
powershell -ExecutionPolicy Bypass -File tools\runtime-tests\run.ps1 -Phases main,after-halt -SkipBuild
powershell -ExecutionPolicy Bypass -File tools\runtime-tests\run.ps1 -Cleanup              # 컨테이너·샌드박스 삭제 (결과·기록·캐시는 남김)
powershell -ExecutionPolicy Bypass -File tools\runtime-tests\run.ps1 -Eco mysql            # MeowEco MySQL (경제 저장소 변경 시에만)
```

`-Eco`를 바꿀 때는 먼저 `-Cleanup`으로 샌드박스를 지운다 (플레이어 데이터와 MeowEco 저장소가 섞이지 않게).
`-Cleanup`은 이름을 바꾸기 전의 컨테이너(`shk-s8-*`)도 지운다. 옛 샌드박스 `%TEMP%\s8-sandbox`는 필요하면 직접 지운다.

### 사전 검사·진행 감시·결과 (2026-12-15)

- **사전 검사** (실패하면 서버를 띄우지 않고 `ENV_BLOCKED`, 몇 초 안에 끝남): 다른 실행기·남은 샌드박스 서버(잠금 파일),
  Docker 데몬, PATH의 java 25, 포트 25599·DB 포트, 서버 저장소의 jar·`ItemsBranch`, 빌드용 `libs/` jar, `-ShopStockJar`,
  남은 `shk-rt-*` 컨테이너와 이 샌드박스 `secret.txt`의 짝, 샌드박스를 만든 조건(`sandbox.json`의 `-Eco`·외부 jar sha1).
  `ItemsBranch`·worktree가 다르거나 이미 실행한 단계가 있으면 경고만 한다(잔여 상태 주의).
- **메모리** (2026-12-16 추가): 커밋 메모리 여유가 4.5GB(`-SkipBuild`가 아니면 6GB) 미만이거나 물리 메모리 여유가 4GB 미만이면
  큰 사용처 5개를 함께 보여 주고 `ENV_BLOCKED`. 여유가 빠듯하면 경고. 서버 로그의 JVM 메모리 할당 실패도 즉시 `ENV_BLOCKED`.
  물리 메모리가 모자라면 실행기를 띄운 도구(Claude Code 등)가 실행기를 강제 종료할 수 있다(2026-12-16 main 도중 중단).
  빌드는 먼저 끝내고 런타임은 `-SkipBuild`로 따로 돌리며, 실행 중에는 다른 Gradle 빌드·서버를 돌리지 않는다.
- **진행 감시**: 서버 로그에서 프로브 줄(`[RuntimeProbe] [RT] …`)만 진행으로 본다(자동 저장 같은 일반 로그는 무시).
  `Failed to run bootstrapper`·포트 바인드 실패는 즉시 `ENV_BLOCKED`, 기동("Done") 뒤 프로브 미로드는 `ENV_BLOCKED`
  (SHKTown 로드 실패면 `FAIL`), 기동이 `-BootMinutes`(5분)를 넘기거나 프로브 로그가 `-StallMinutes`(5분) 동안 없거나
  단계 종료 뒤 서버가 끝나지 않으면 `STALLED`. 2분마다 진행 줄(결과 수, 마지막 프로브 로그 시각)을 출력한다.
- **상태**: 단계마다 `PASS` / `FAIL` / `ENV_BLOCKED` / `STALLED` / `NOT_RUN`(`docs/RUNTIME_TESTS.md` 3장). `ENV_BLOCKED`·`STALLED`가
  나면 남은 단계는 `NOT_RUN`으로 두고 끝낸다. 종료 코드: 0 전부 PASS, 1 FAIL 있음, 2 그 밖.
- **기록·캐시** (`-StateDir`, 기본 `%TEMP%\runtime-tests-state`, `-Cleanup`이 지우지 않음):
  `history.jsonl`(단계마다 한 줄: 상태·건수·사유·Core 커밋과 미커밋 여부·JAR·프로브·실행기 sha1·`ItemsBranch` 커밋. 결과 재사용 판단 근거),
  `results\<실행ID>\<eco>\`(결과 JSON 전부, PASS가 아닌 단계의 로그), `cache\craftengine-libs`(기동에 성공한 샌드박스의
  CraftEngine 라이브러리. 새 샌드박스를 만들 때 서버 저장소 libs 위에 덧붙인다).
- **자원 정리**: 서버는 PATH 대리자(javapath)가 아닌 `java.home`의 `java.exe`로 띄우고, 중단할 때는 그 PID의 프로세스 트리만
  끝낸다. 실행기가 강제로 끊겨 잠금이 남아도 기록된 PID가 살아 있지 않으면 다음 실행이 무시한다.

- **JAR**: `plugin\build\libs\shk-town-<version>.jar` 하나만 쓴다. 후보가 여러 개면 실패한다. `-SkipBuild`이면 JAR가
  `core`·`plugin` 소스보다 오래됐을 때 실패한다. 단, mtime만 새롭고 내용이 JAR를 만든 때와 같으면 통과한다
  (JAR가 현재 소스와 맞다고 확인될 때마다 소스 지문을 `<StateDir>uild-stamp-<worktree 키>.json`에 기록해 대조. 2026-12-16).
  쓴 JAR의 sha1과 시각을 출력한다.
- **결과**: 콘솔에 단계별 요약(`PASS=n, FAIL=n, ...`)과 FAIL 항목, 마지막에 단계별 상태 표를 출력한다. 저장 위치는 위 '기록·캐시'(로그는 비밀번호 제거).

## 단계

서버를 단계마다 새로 시작한다. 순서가 의미를 가진다 (앞 단계가 다음 단계의 재시작 전 상태를 만든다).

| 단계 | 내용 | 끝내는 방식 |
|---|---|---|
| `main` | A 기동·스키마·납품 복사·아이템 등록, B 라이선스 지급, D 승급(채광·벌목), E 납품·교환·도구 구매, E2c 같은 플레이어 벌목·채광 동시 거래, G 상점 차단기, F Core DB·MeowEco DB·둘 다 장애, C 채집(시도), H 측정, 오래된 INTENT 주입, 수동 차단, 납품 직후 강제 종료 | `Runtime.halt` |
| `after-halt` | 납품 직후 강제 종료의 인벤토리·잔액 정합, 라이선스·차단 상태 유지, 납품 복사 멱등, T5 자동 점검(취소·보류), MeowEco 비활성 시 승급 거부 | 정상 종료 |
| `crash` | 다른 플레이어로 납품 직후 강제 종료 (인벤토리 전체 기록), 상점 판매 직후 강제 종료 | `Runtime.halt` |
| `after-crash` | 재시작 후 인벤토리·잔액 대조 (납품, 상점 판매) | 정상 종료 |
| `promo-crash-a` | 승급 ① INTENT·출금 후, ② 재료 차감 전 실제 강제 종료 (틱 시작 이벤트에서 메인 스레드를 붙잡음) | `Runtime.halt` |
| `after-promo-crash-a` | 자동 점검 보류(`STALE_RECEIPT_DEBITED`), 재료 유지, 확정·무보정 취소 거부, 보정 후 `cancel compensated`, 재요청 승급 | 정상 종료 |
| `promo-crash-b` | 승급 ② 재료 차감·저장 후, ③ 결과 기록 전 실제 강제 종료 (Core DB `pause`) | `Runtime.halt` |
| `after-promo-crash-b` | 자동 점검 보류, 재료 0, `promote materials_settled`로 확정, 추가 출금 없음 | 정상 종료 |
| `trip-pending` | Core DB 정지 중 상점 이상 → 로컬 표식으로 차단 | `Runtime.halt` (Core DB 정지 상태) |
| `after-trip` | 재시작 후 표식으로 차단 복구, DB 기록, 해제 | 정상 종료 |
| `variant` | 이전 형식 `woodcutting.yml`(`basic-axe`, 교환·납품 없음), 미등록 상자 아이템. 채광 변형(채집 40틱, 재생성 20초, 미등록 추가 아이템 100%, 교환 절 없음)으로 노드 채집·소진·재생성, 재생성 대기 노드 준비 | 정상 종료 |
| `after-variant` | (`variant`가 이어서 실행) 같은 설정으로 재시작: 재생성 대기 노드가 정확히 1개 재생성, 채집 중 노드의 남은 횟수 유지 | 정상 종료 |
| `nodb` | `database.jdbc-url` 비움: Core 유지, 상점 fail-closed | 정상 종료 |
| `shop` | 상점 관련 변경만: 정상 거래·이상 감지·차단·해제와 재고 충전 (기본 목록에 없음, `-Phases shop`. `-Work`를 새로 지정해 샌드박스를 새로 만든다) | 정상 종료 |
| `g2-version` | UltimateShop 버전 불일치 복사본: 일반 퇴장, bypass 접속, 거래 취소, 해제 거부 | 정상 종료 |
| `g2-novault` | MeowEco를 빼고 기동 (Vault 경제 서비스 없음): 일반 퇴장, bypass 접속, bypass 거래 취소 | 정상 종료 |
| `g2-runtime` | 운영 중 보호 리스너 해제(MARKET-DEC-007 조건): 접속자 퇴장, 재접속 거부 | 정상 종료 |
| `econ-race` | S9 H2: 비동기 영수증 출금(서로 다른 reference, 4스레드, 라운드당 3초, 출금 사이 5ms)과 메인 스레드 Classic Vault 입출금(틱마다 20회씩)을 같은 계정에 동시에 실행, 5라운드. 잔액·영수증 상태·성공 수 대조(불일치 FAIL, 겹친 틱 20 미만이면 UNVERIFIED). 측정 `H2-burst-same/other`: 쉬지 않는 연속 출금 중 메인 스레드 틱 수(같은 계정/다른 계정) | 정상 종료 |
| `after-econ-race` | 재시작 후 저장된 잔액이 재시작 전 마지막 잔액과 같은지 | 정상 종료 |
| `shutdown-drain` | S9 H1: 승급 ③ 기록을 Core DB `pause`로 붙잡은 채 `/shkstop`. 드레인 중 직업 명령·상점 거래·신규 접속 거부, 3초 뒤에도 서버가 기다리는지. 결과를 먼저 쓰고 unpause | Core 안전 종료 (`drain`) |
| `after-shutdown-drain` | 거래 `CONFIRMED`, 승급·재료·잔액 정상, 종료 기록 파일·`SHUTDOWN_RECORD` 없음 | 정상 종료 |
| `shutdown-timeout-b` | 마감 5초. ② 재료 차감·저장 후 ③ 대기(Core DB `pause`) 중 `/shkstop` → 마감 초과, 종료 기록 | Core 안전 종료 (`drain`, Core DB `pause` 유지) |
| `after-shutdown-timeout-b` | 보류 `SHUTDOWN_AFTER_MATERIALS`, 재료 0, `inspect`에 단계 기록, 파일 삭제, `promote materials_settled`로 확정(추가 출금 없음) | 정상 종료 |
| `shutdown-timeout-a` | (MeowEco MySQL 전용) 마감 5초. MeowEco DB `pause`로 ① 출금이 끝나지 않은 채 `/shkstop` → 마감 초과, 종료 기록. SQLite에서는 `OUT_OF_SCOPE` | Core 안전 종료 (`drain`) |
| `after-shutdown-timeout-a` | 보류 `SHUTDOWN_BEFORE_MATERIALS`, 재료 그대로, 파일 삭제 (출금 여부는 영수증으로 관리자가 판단) | 정상 종료 |
| `badjob` | S9 M2: 문법이 깨진 `mining.yml`로 기동 → 벌목 명령은 동작, 채광만 꺼짐 (실행기가 원본 복원) | 정상 종료 |
| `fishing` | S10 낚시 (기본 목록에 없음, `-Phases fishing,fishing-bad -ItemsBranch main`. 서버 main에 CF 설정·낚시 상점이 있다). CustomFishing jar(`plugins-extra`)·서버 저장소의 CF 설정·낚시 상점을 이 단계에서만 넣는다. 가짜 플레이어는 실제로 던질 수 없어 CF 2.3.28의 실제 이벤트(`RodCastEvent` → `FishingEffectApplyEvent` FISHING → `FishingResultEvent`)를 같은 순서로 발생시킨다. 기동(CraftEngine 로드 뒤 활성화), 섭취 차단, 낚싯대 구매, 시작 허용·거부, 대기 보정, 보상·XP·중복 결과·실패, 낚시찌 모드, 승급, 납품, 상점 매칭, 드레인 중 거부. 상점은 가격식·구매 한도·`secret-shop-items`만 샌드박스용으로 바꾼다 | Core 안전 종료 (`drain`) |
| `fishing-bad` | 깨진 `fishing.yml`(실행기가 쓰고 지움): 낚시만 꺼지고 CF 시작·성공 결과는 가드가 차단, 벌목은 동작 | 정상 종료 |
| `farming` | S11 농사 (기본 목록에 없음, `-Phases farming,after-farming,farming-bad -ItemsBranch feat/farming`. 병합 뒤에는 `main`). CustomCrops jar(`plugins-extra`)·서버 저장소의 CC 작물·`.keep`·농산물 상점·메뉴를 이 단계에서만 넣고, 미추적 CraftEngine customcrops 팩은 서버 작업 트리에서 읽기 전용으로 복사한다. 샌드박스 전용 `farming.yml`(콩 1분, D급 낫·5급 2배 100%, 평지 밭 P0~P15, 외형 동기화 2초)을 실행기가 쓴다. 가짜 플레이어는 실제로 심고 캘 수 없어 CC 3.6.58 API(`CropPlantEvent`, `simulatePlayerBreakCrop`)와 서류 우클릭 `PlayerInteractEvent`를 발생시킨다. 기동, 섭취 차단, 라이센스 지급, 낫·서류 구매·중복 거부, 양도 불가, 서류 사용·경합, 심기 허용·거부, 덜 자람·타인·낫 없음 수확 거부, 수확 보상·외형·중복, 수량(낫 +1 → 2배), 보호, 승급, 상점 매칭, 회수, 드레인. 맵 덮어쓰기 금지: 다른 블록이 섞인 밭(P12)의 등록 거절과 25칸·서류 유지, 회수 때 장식 유지(P14). 재시작 준비로 P13의 바닥을 다른 블록으로 바꾸고 P5의 심은 시각을 `prestart.sql`로 과거로 옮긴다 | Core 안전 종료 (`drain`) |
| `vitals` | 능력치(배고픔·목마름, T-CORE-024, 기본 목록에 없음, `-Phases vitals,after-vitals`). 0일 때 효과·작업 거부·섭취 회복, 리스폰 재적용, 재접속 저장, Core DB 중지로 읽기 실패, 종료 직전 값 43 | 정상 종료 |
| `after-vitals` | 재기동 뒤 DB 값과 접속 값이 43 | 정상 종료 |
| `equipment`, `after-equipment` | 장비 착용·겹침·갑옷 칸 직접 착용·같은 번호 사본·장비창 클릭·사망 내구도와 파괴·보관·재접속·재시작 (기본 목록에 없음, 이어서 실행). 시험 서버의 equipment.yml에만 품목을 적는다 | 정상 종료 |
| `look`, `after-look` | 외형 장비창 해금·외형·숨기기·겹쳐 그린 모습·출근 중 원래 모습·재접속·재시작 (기본 목록에 없음, 이어서 실행, `-ItemsBranch feat/equipment-looks`) | 정상 종료 |
| `police` | 경찰 방탄복과 제복: 세트 구매, 착용 효과, 사망 내구도, 본부 출퇴근, 무기고 열기, 액자 차단, 퇴근 때 소멸(직접·강제·비접속), 청장 예외 (기본 목록에 없음, `-ItemsBranch feat/equipment-looks`). 본부 시설 한 곳과 접속 종료 유예 1분을 이 단계에서만 적는다 | 정상 종료 |
| `buff` | 버프 합산과 판정 연결 (기본 목록에 없음, `-Phases buff`). 시험용 출처를 더해 최대 체력·허기, 회복량, 자연회복, 맨손 피해와 목공 생산(시간·성공·+1·2배·재료 보존·파괴 방지·경험치·받을 칸 부족)을 확인 | 정상 종료 |
| `health` | 공통 체력(T-CORE-030, 기본 목록에 없음, `-Phases health`). PlaceholderAPI만 이 단계에서 넣는다. 일반·낙하·몹 피해 ×5, 바닐라 체력 가득, 0HP 기절(실제 사망 이벤트 없음), 기절 중 채팅·이동·작업·공격 차단, 기절 체력 0 → 부활 30, 배고픔 가득일 때만 30까지 자연 회복, 바닐라 회복 취소. 기절 5분 만료는 단위 테스트 | 정상 종료 |
| `after-farming` | 재시작 뒤 소유·재배 기록 유지, 주인 있는 밭(P13)의 바닥 25칸 유지와 콘솔 경고, 오프라인 성장(과거 시각 작물 즉시 수확), 외형 동기화 | 정상 종료 |
| `farming-bad` | 깨진 `farming.yml`(실행기가 쓰고 지움): 농사만 꺼지고 CC 심기는 가드가 차단, 벌목은 동작 | 정상 종료 |
| `load-idle`·`load-transit`·`load-service` | 알파 직전 부하 측정(T-CORE-005, POL-076, 기본 목록에 없음, `-Phases load-idle,load-transit,load-service -LoadPlayers 10,30`). `load-idle`: L-0 대기 기준선(N명 접속만 `-LoadIdleMinutes`분, 기본 5, MSPT·최대 틱·힙)과 SHKTown 기동 시간(로그 `기동 소요 N ms`). `load-transit`: 버스·기차·택시 요금을 N명이 같은 틱에 `/교통 이용`(프로브가 `transit.yml`·`locations.yml`을 단계 안에서 바꾸고 되돌림). `load-service`: 수리비·전당포 대리 감정(500원, 국고 300)·일반 치료비(구급대원 N명 별도 접속)·시청 물품 주문(공금·재고 대조)을 같은 틱에 낸다(전당포·시청 상점 설정은 실행기가 이 단계에서만 켬). 잔액·거래 유형별 확정 영수증·국고 대조는 `load`와 같고, 측정 구간은 준비를 뺀 같은 틱 실행~정산이다. 인원 목록마다 대기·반복하므로 `-PhaseTimeoutMinutes`를 늘린다 | 정상 종료 |
| `bus` | 1섬 순환버스(transit.md 9장, 기본 목록에 없음, `-Phases bus`). 배포 기본 `transit.yml` 그대로 `/shkmap set`으로 남부 순환 세 곳과 객실을 등록해 등록 즉시 운행, 객실 없는·있는 탑승, 요금 500원 1회, 대기 취소·이탈 무료, 하차 벨, 한 바퀴 하차, 객실에서 접속 종료 뒤 복귀, 탑승 중 노선 변경을 확인한다 | 정상 종료 |
| `taxi-map` | 택시 약도 화면(TRANSIT-REQ-071, 기본 목록에 없음, `-Phases taxi-map`). 이 단계에서만 실제 Glyphwork와 서버 저장소의 그림을 넣는다. 섬 전체 → 구역 → 요금 확인 → 결제, 확인 뒤 요금이 바뀌거나 승강장을 벗어나거나 돈이 부족해졌을 때 내지 않는지, 약도를 쓸 수 없을 때 목록이 열리는지 본다. 보이는 모양과 마우스 클릭은 클라이언트에서 확인한다 | 정상 종료 |
| `clicks` | 사람과 NPC 우클릭 (기본 목록에 없음, `-Phases clicks`). GSit와 Citizens를 이 단계에서만 넣는다. 사람을 우클릭해도 올라타지 않는지, NPC를 빠르게 여러 번 눌러도 영어 안내가 없는지 본다 | 정상 종료 |
| `diag` | 가짜 플레이어 패킷 수신 점검 (도구 확인용, 기본 목록에 없음) | 정상 종료 |

결과 상태: `PASS`(통과) / `FAIL`(실패) / `UNVERIFIED`(미검증) / `DEVELOPER`(개발자 배정) / `OUT_OF_SCOPE`(범위 밖).
`H*` 항목은 측정값이며 판정 기준이 없다.

## 한계

- 가짜 플레이어는 네트워크 없이 서버 내부 API(Mojang 매핑, Purpur 26.3)로 만든다. GUI·클라이언트 패킷·시점 조작은
  재현하지 못한다. 서버 버전이 바뀌면 `Bot.java`를 다시 확인한다.
- 강제 종료 후 오래된 거래(10분)를 모사하려고, 단계가 남긴 `plugins/RuntimeProbe/prestart.sql`을 실행기가 다음 기동 전에
  Core DB에 실행한다 (`updated_at`만 30분 앞당김). pause된 컨테이너는 다음 단계 전에 unpause한다.
- 실제 접속처럼 저장된 플레이어 데이터(인벤토리 등)를 `loadPlayerData`로 읽는다. 이 처리가 없으면 재시작 후 인벤토리가
  비어 보여 강제 종료 검증이 거짓 실패한다 (S8 중 발견·수정).
- 상점 거래는 UltimateShop 공개 메서드(`BuyProductMethod.startBuy`, `SellProductMethod.startSell`) 직접 호출이다.
- 실제 자정 경과 대신 DB 날짜를 바꿔 일자 경계를 모사한다.
- 운영 설정·월드·다른 플러그인(LuckPerms 등)은 없다. 권한은 Bukkit 권한 부착(attachment)으로 준다.
