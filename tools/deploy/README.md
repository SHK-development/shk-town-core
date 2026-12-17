# 배포 도구 (`tools/deploy`)

Core JAR과 SHKTown 설정을 **개발 서버**에 반영한다. 운영 서버(`kind`가 `dev`가 아닌 대상)는 거부한다.
서버를 켜거나 끄지 않는다. 기동·종료는 서버 저장소의 콘솔 호스트(`tools/server/console-host.ps1`, `send.ps1`)로 담당 에이전트가 한다(docs DEPLOY_CHECKLIST 0.3).

| 파일 | 역할 |
|---|---|
| `deploy.ps1` | 진입점. `plan`(기본)·`apply`·`rollback`·`status`·`verify` |
| `config_merge.py` | SHKTown yml 3방향 병합 (표준 라이브러리만) |
| `test_config_merge.py` | 병합 규칙 테스트: `python -I tools/deploy/test_config_merge.py` |
| `rehearse_backup.py` | 백업·복구 리허설: 덤프를 임시 스키마에 복구해 비교, SQLite 사본 무결성 (docs DEPLOY_CHECKLIST 2.1) |
| `alpha_setup.py` | 알파 참가자 표(CSV) → 라이센스·공무직·창고·선물·시작 자금 콘솔 명령, 기본 미리보기 (DEPLOY_CHECKLIST 2.2) |
| `targets.json` | 대상 서버. 지금은 `dev`(25565) 하나. 경로의 `{workspace}`는 SHK-TOWN 작업 공간 |

## 실행

Gradle은 한글 경로에서 실패하므로 ASCII 정션 경로에서 실행한다 (예: `C:\Users\Public\shk-link-<worktree>`). 스크립트가 자기 위치의 정션을 실제(한글) 경로로 풀기 때문에, 빌드할 때는 `-Source C:\Users\Public\shk-link-<worktree>`로 정션 경로를 직접 지정한다 (지정하지 않으면 한글 경로 검사에 걸린다). JDK 25가 `C:\Program Files\Java\jdk-25*`에 있으면 `JAVA_HOME`을 자동으로 맞춘다.

```powershell
# 배포할 Core 브랜치로 짧은 worktree를 만들고 ASCII 정션을 건다. 배포가 끝나면 정션(rmdir)과 worktree를 함께 지운다.
git -C plugins\shk-town worktree add --detach ..\shk-town-deploy main   # main은 plugins\shk-town에 체크아웃돼 있어 커밋으로 고정한다
cmd /c mklink /J C:\Users\Public\shk-link-deploy plugins\shk-town-deploy
cd C:\Users\Public\shk-link-deploy
powershell -ExecutionPolicy Bypass -File tools\copy-libs.ps1   # Git 밖 libs\ JAR 5개를 서버 설치본에서 복사(sha1 대조). 새 worktree마다 한 번
powershell -ExecutionPolicy Bypass -File tools\deploy\deploy.ps1 plan
powershell -ExecutionPolicy Bypass -File tools\deploy\deploy.ps1 apply -ServerOnly keep -DropKeys 'woodcutting.yml:exchanges.사과'
# 다른 Core worktree(예: 병합 전 작업 브랜치)를 빌드·배포: 병합 없이 -Source로 그 worktree의 정션을 지정
powershell -ExecutionPolicy Bypass -File tools\deploy\deploy.ps1 plan -Source C:\Users\Public\shk-link-<작업명>
# 서버 기동(콘솔 호스트) 뒤
powershell -ExecutionPolicy Bypass -File tools\deploy\deploy.ps1 verify -ScanLog
powershell -ExecutionPolicy Bypass -File tools\deploy\deploy.ps1 status
powershell -ExecutionPolicy Bypass -File tools\deploy\deploy.ps1 rollback -DeployId <id>
```

## 하는 일

`plan`(서버 파일을 바꾸지 않음)
1. Core·서버 저장소의 브랜치·커밋·미커밋 변경 확인 (Core는 빌드 입력 `core`·`plugin`·Gradle 파일만 본다)
2. `gradlew test assemble --no-daemon` (빌드 뒤 Gradle JVM을 남기지 않는다) (`-SkipTests`, `-SkipBuild` 가능. `-SkipBuild`는 JAR이 빌드 입력의 마지막 커밋보다 오래되면 실패)
3. 배포 JAR 식별(`plugin/build/libs`에 정확히 1개), sha1, `plugin.yml` 버전
4. 서버 `plugins`의 다른 Core JAR(중복·구버전) → 실패. 별도 SHKShopStock JAR → 경고
5. JAR 안의 기본 yml마다 3방향 병합 계획 (아래 규칙)
6. 서버의 `tools/ui/check_pack.py`가 있으면 실행 (Glyphwork 팩은 기동 때 다시 만들어져 기동 전에는 실패할 수 있어 경고로만 본다)

`apply` = `plan` + 실패 0 + 서버 포트가 닫혀 있을 때만
1. 백업 `<서버>/_deploy/<id>/`: 이전 JAR, 바꿀 yml, DB 덤프(`db_container`가 있으면 필수, `-SkipDbBackup`으로 생략), `manifest.json`
2. JAR·yml을 임시 파일로 쓴 뒤 `File.Replace`로 교체
3. 중간에 실패하면 백업으로 자동 복구하고 종료 코드 2 (`failed-restored`)
4. `_deploy/history.jsonl`에 기록 (서버 저장소 `.gitignore`가 모두 무시하는 위치)

`rollback`은 JAR·yml만 되돌린다. DB 복원은 데이터 변경이라 명령만 출력한다.
`verify`는 포트·DB 표 수, `-ScanLog`이면 `logs/latest.log`의 SHKTown 활성화와 오류를 본다.

## 설정 병합 규칙 (`config_merge.py`)

base = 서버에 있던 이전 JAR의 기본값, server = 서버 파일, new = 새 JAR의 기본값. 키 단위로 비교한다.

| 경우 | 결과 | 표시 |
|---|---|---|
| new에만 있는 키 | 새 기본값 추가 | `new-key` |
| server == base | 새 기본값으로 (기본값 변경 전파) | `default-changed` |
| server != base | 서버 값 유지 (운영자 값) | `kept` |
| server·new 모두 base와 다름 | 서버 값 유지 + 경고 | `conflict` |
| DB 연결·인증정보 키 (`password`, `username`, `jdbc`, `url`, `token`, `secret` …) | 항상 서버 값 | `kept-protected` |
| 서버에만 있는 키 | `-ServerOnly keep`이면 유지, `drop`이면 제거, `-DropKeys '파일:키'`로 골라 제거 | `server-only` |
| base·server에 있고 new에 없는 키 | 파일 끝에 주석으로 남김 | `removed` |

**덮어쓰기 파일 모드 (`messages.yml`)**: Core는 서버 파일에 없는 문구 키를 실행 중에 JAR 기본값으로 채운다. 그래서 이 파일은 운영자가 바꾼 키만 둔다.
새 키를 넣지 않고, 서버 값이 base 기본값과 같은 키는 지운다(`overlay-dropped-default`, 새 JAR 문구가 적용됨). base와 다른 키는 유지하고, base를 모르면 아무것도 지우지 않는다.
기본값 전체 사본인 서버 파일은 머리말만 남는다(2026-12-16 25565 사본 333키 → 0키).

서버에만 있는 키는 서버 고유 값(농장 좌표, UI 자산)인지 낡은 값인지 자동으로 알 수 없다. 이런 키가 있으면 `apply`는 `-ServerOnly`를 고르기 전까지 멈춘다.
출력은 새 기본 파일의 순서·주석을 따르고 서버 파일의 줄바꿈을 유지한다. 지원하지 않는 YAML: 앵커·병합 키(`<<`).

## 아직 수동인 것

- 서버 기동·종료: 콘솔 호스트로 한다(이 도구 밖).
- 서버 저장소의 Git 반영(브랜치 전환·병합)과 리소스 생성기(UI `tools/ui`의 메뉴·잠금 모델 생성): 소유 세션이 다르고 생성물이 Git 밖이라 이 도구가 하지 않는다. `plan`은 `check_pack`만 본다.
- 다른 플러그인 설정(UltimateShop·LuckPerms 등)과 LuckPerms 권한: 서버 콘솔·RCON 명령.
- DB 마이그레이션·데이터 보정: 승인 대상이라 하지 않는다.

## 검증 (2026-12-16, 모의 대상)

25565 전환 전 백업(이전 JAR 07afbb7b + 당시 서버 yml)으로 만든 모의 서버에 b26f856 JAR(3d534378)을 대상으로 실행했다.
운영 대상 거부, `plan`, 서버 전용 키 미선택 시 `apply` 거부(파일 변경 없음), JAR 교체 뒤·설정 교체 뒤 강제 실패 → 자동 복구(원본 해시 일치), 정상 `apply`, `rollback`(원본 해시 일치), `status`를 확인했다.
병합 결과는 25565 수동 병합(QA 확인)과 config·farming·fishing·mining·smelting·woodworking이 같고, 나머지 차이는 위 규칙대로다.
