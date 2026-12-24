<#
SHK TOWN 런타임 통합 검증 실행기 (Windows PowerShell 5.1). 실행 방법과 검증 정책은 docs/RUNTIME_TESTS.md.

격리 샌드박스(경로에 runtime-tests-sandbox 포함, localhost 전용, 오프라인 모드)와 전용 MySQL 8.4 컨테이너(shk-rt-*)를 만들고,
RuntimeProbe 단계를 순서대로 실행한다. 운영 서버·운영 DB·servers/ 아래 파일에는 쓰지 않는다 (jar·라이브러리는 복사만,
서버 저장소는 git archive로 커밋된 내용만 읽는다. 예외: 벌목 아이템 정의 logging.yml이 ItemsBranch에 없을 때만 작업 트리에서 읽기 전용 복사).

사용 예 (plugins/shk-town 에서):
  powershell -ExecutionPolicy Bypass -File tools\runtime-tests\run.ps1                 # 운영과 같은 MeowEco SQLite
  powershell -ExecutionPolicy Bypass -File tools\runtime-tests\run.ps1 -Phases main,after-halt -SkipBuild
  powershell -ExecutionPolicy Bypass -File tools\runtime-tests\run.ps1 -Eco mysql      # 경제 저장소 변경 시에만
  powershell -ExecutionPolicy Bypass -File tools\runtime-tests\run.ps1 -Cleanup
  powershell -ExecutionPolicy Bypass -File tools\runtime-tests\run.ps1 -Phases hold -Overlay <폴더> -SkipBuild   # 수동 확인용 대기
실행은 이전 실행이 남긴 샌드박스·DB를 지우고 새로 시작한다. 이어 쓰려면 -Reuse (-SetupOnly 뒤, 단계를 나눠 이어 돌릴 때).
결과: 단계마다 PASS / FAIL(제품 결함) / ENV_BLOCKED(환경) / STALLED(무진행) / NOT_RUN(미실시) 중 하나 (docs/RUNTIME_TESTS.md 3장).
  결과 JSON은 모두, 로그는 PASS가 아닌 단계만 <StateDir>\results\<실행ID>\<Eco>\에 남기고(비밀번호 제거),
  단계별 기록 한 줄을 <StateDir>\history.jsonl에 추가한다 (커밋·JAR sha1·설정 커밋 → 결과 재사용 판단 근거).
  StateDir(결과·기록·라이브러리 캐시)은 -Cleanup이 지우지 않는다. 종료 코드: 0 전부 PASS, 1 FAIL 있음, 2 그 밖(환경·무진행·미실시).
#>
param(
    [ValidateSet('mysql', 'sqlite')][string]$Eco = 'sqlite',
    [string[]]$Phases = @('main', 'after-halt', 'crash', 'after-crash', 'promo-crash-a', 'after-promo-crash-a', 'promo-crash-b', 'after-promo-crash-b', 'trip-pending', 'after-trip', 'variant', 'nodb', 'g2-version', 'g2-novault', 'g2-runtime', 'econ-race', 'after-econ-race', 'shutdown-drain', 'after-shutdown-drain', 'shutdown-timeout-b', 'after-shutdown-timeout-b', 'shutdown-timeout-a', 'after-shutdown-timeout-a', 'badjob'),
    # load 단계(부하 측정, QA.md 3-2): 인원 목록과 시나리오 반복 횟수
    [int[]]$LoadPlayers = @(10),
    [int]$LoadRounds = 5,
    # load-idle(L-0 대기 기준선) 대기 분. 인원 목록마다 이만큼 기다리므로 -PhaseTimeoutMinutes도 함께 늘린다.
    [int]$LoadIdleMinutes = 5,
    [string]$Work = (Join-Path $env:TEMP 'runtime-tests-sandbox'),
    # 비우면 이 worktree가 속한 저장소 기준 SHK-TOWN\servers\shk-town-server (아래에서 계산)
    [string]$ServerRepo = '',
    [string]$ItemsBranch = 'main',
    # 구 SHKShopStock jar. shop-stock-legacy 단계(Core 통합본과의 중복 활성화 방지)에 필요하다.
    [string]$ShopStockJar = '',
    # 서버 저장소의 MeowEco 대신 시험할 jar (새 버전을 서버에 넣기 전 확인용). 비우면 서버 저장소의 것을 쓴다.
    [string]$MeowEcoJar = '',
    # 결과·실행 기록·라이브러리 캐시. 샌드박스($Work)와 분리되어 -Cleanup 뒤에도 남는다.
    [string]$StateDir = (Join-Path $env:TEMP 'runtime-tests-state'),
    # 단계 전체 상한. 실제 무진행은 아래 두 값으로 더 일찍 잡는다. 기록상 가장 긴 단계는 약 6분(farming 372초, 12-16)이라
    # 15분으로 둔다. 부하 단계를 많은 인원으로 돌릴 때는 -PhaseTimeoutMinutes로 늘린다.
    [int]$PhaseTimeoutMinutes = 15,
    # 서버 기동("Done") 대기 상한.
    [int]$BootMinutes = 5,
    # 샌드박스 서버 최대 힙(GB). 기능 단계는 2GB면 충분하다(개발자 지시 2026-12-16, 12-16 저메모리 강제 종료 뒤 3GB에서 낮춤).
    # 많은 인원의 부하 단계에서 GC가 결과를 흐리면 올린다.
    [ValidateRange(1, 8)][int]$ServerMemoryGB = 2,
    # 프로브 로그([RuntimeProbe] 줄)가 이 시간 동안 하나도 없으면 무진행(STALLED)으로 끝낸다. 서버 자동 저장 등 일반 로그는 진행으로 보지 않는다.
    [int]$StallMinutes = 5,
    [switch]$SkipBuild,
    [switch]$SetupOnly,
    # 이전 실행이 남긴 샌드박스 서버·DB 컨테이너를 지우지 않고 이어 쓴다 (-SetupOnly 뒤 실행, 단계를 나눠 이어 돌릴 때만).
    # 없으면 남은 것을 지우고 새로 시작한다. 이어 썼는지는 history.jsonl sandboxReused에 남는다.
    [switch]$Reuse,
    [switch]$Cleanup,
    # 샌드박스 서버 루트 기준 상대 경로 트리. 단계를 시작하기 전에 서버 폴더 위에 복사하고, 실행이 끝나면(정상·오류·Ctrl+C)
    # 원래대로 돌린다: 바꾼 파일은 백업으로 되돌리고 원래 없던 파일·폴더는 지운다. 단계 준비가 같은 파일을 다시 쓰면 그쪽이 이긴다.
    [string]$Overlay = '',
    # hold 단계(검증 없이 서버를 띄워 두는 수동 확인용)의 상한(분). <StateDir>\hold.stop 파일을 만들면 그 전에 정상 종료한다.
    [int]$HoldMinutes = 60
)
# 네이티브 명령(docker, git)의 stderr 경고가 PowerShell 5.1에서 종료 오류가 되지 않도록 Continue로 두고, 종료 코드를 직접 확인한다.
$ErrorActionPreference = 'Continue'
# -File 실행에서는 "a,b"가 문자열 하나로 들어오므로 쉼표로 나눈다.
$Phases = @($Phases | ForEach-Object { $_ -split ',' } | Where-Object { $_ })
$Core = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
if (-not $ServerRepo) {
    # 정션(C:\Users\Public\shk-link-*)에서 불러도 상대 경로가 아니라 git 공통 디렉터리(SHK-TOWN\plugins\shk-town\.git)의 실제
    # 위치로 찾는다. 상대 경로로 풀면 C:\Users\servers\...가 되어 격리 검사가 -Cleanup까지 막았다 (QA 2026-12-16).
    $common = git -C $PSScriptRoot rev-parse --path-format=absolute --git-common-dir 2>$null
    if ($LASTEXITCODE -eq 0 -and $common) {
        $candidate = Join-Path (Split-Path (Split-Path $common -Parent) -Parent) '..\servers\shk-town-server'
        if (Test-Path $candidate) { $ServerRepo = (Resolve-Path $candidate).Path }
    }
    if (-not $ServerRepo) { throw '서버 저장소를 찾지 못했습니다. -ServerRepo로 SHK-TOWN\servers\shk-town-server를 지정하세요.' }
}
$CoreContainer = 'shk-rt-core-db'
$EcoContainer = 'shk-rt-eco-db'
# 이름을 바꾸기 전(S8) 실행기가 만든 컨테이너. -Cleanup이 함께 지운다.
$LegacyContainers = @('shk-s8-core-db', 'shk-s8-eco-db')
$CorePort = 33061
$EcoPort = 33062
$Utf8 = New-Object System.Text.UTF8Encoding $false

function Write-Text([string]$Path, [string]$Text) {
    New-Item -ItemType Directory -Force (Split-Path $Path) | Out-Null
    [System.IO.File]::WriteAllText($Path, $Text, $Utf8)
}

# 직업 설정의 레시피 하나(recipes 아래 2칸 들여쓴 ID)에서 처음 나오는 "<Key>: 값"(기본은 숫자)을 바꾼다. 다음 레시피로 넘어가지
# 않으며, 바꾸지 못하면 멈춘다 (샌드박스 확률·해금 고정용).
function Set-RecipeValue([string]$Text, [string]$Recipe, [string]$Key, [string]$Value, [string]$Pattern = '[0-9.]+') {
    $block = "(?s)(\n  ${Recipe}:(?:(?!\n  \S).)*?\b${Key}: )"
    $out = ([regex]($block + $Pattern)).Replace($Text, '${1}' + $Value, 1)
    if ($out -notmatch ($block + [regex]::Escape($Value) + '(?![0-9.])')) { throw "레시피 $Recipe $Key 치환 실패" }
    return $out
}

# 파일 삭제·이동은 .NET API로 한다. Windows PowerShell 5.1의 Remove-Item·Move-Item은 8.3 짧은 경로
# (예: 한글 사용자 이름의 %TEMP% = C:\Users\6DD9~1\...)를 찾지 못해 오류를 내며, try 안이면 단계가 조용히 건너뛰어졌다 (2026-12-11).
# 실패(잠긴 jar 등)는 조용히 넘기고 호출한 쪽이 Test-Path로 재시도한다.
function Remove-RtPath([string[]]$Paths, [switch]$Recurse) {
    foreach ($p in $Paths) {
        try {
            if ([System.IO.Directory]::Exists($p)) { [System.IO.Directory]::Delete($p, [bool]$Recurse) }
            elseif ([System.IO.File]::Exists($p)) { [System.IO.File]::Delete($p) }
        } catch { }
    }
}
function Move-RtFile([string]$From, [string]$To) {
    try {
        if ([System.IO.File]::Exists($To)) { [System.IO.File]::Delete($To) }
        [System.IO.File]::Move($From, $To)
    } catch { }
}

function Assert-Isolated {
    if ($Work -notmatch 'runtime-tests-sandbox') { throw "샌드박스 경로에 runtime-tests-sandbox가 없습니다: $Work" }
    # 서버 저장소의 상위(servers/) 기준. 정션 경로에서 실행해도 실제 위치를 쓴다.
    $servers = Split-Path (Resolve-Path $ServerRepo).Path -Parent
    if ($Work.StartsWith($servers, [System.StringComparison]::OrdinalIgnoreCase)) { throw "servers/ 아래에는 만들 수 없습니다: $Work" }
    if ($StateDir.StartsWith($servers, [System.StringComparison]::OrdinalIgnoreCase)) { throw "servers/ 아래에는 만들 수 없습니다: $StateDir" }
    # 결과·캐시가 샌드박스 안에 있으면 -Cleanup이 함께 지운다.
    $w = [System.IO.Path]::GetFullPath($Work).TrimEnd('\') + '\'
    if ([System.IO.Path]::GetFullPath($StateDir).StartsWith($w, [System.StringComparison]::OrdinalIgnoreCase)) {
        throw "StateDir는 샌드박스 밖이어야 합니다: $StateDir"
    }
}

# ---------- 실행 잠금 (worktree가 달라도 샌드박스·포트·컨테이너는 하나다) ----------
$LockFile = Join-Path $StateDir 'runner.lock'
function Get-LiveProcess([int]$Id) {
    if ($Id -le 0) { return $null }
    return Get-Process -Id $Id -ErrorAction SilentlyContinue
}
# 다른 실행기가 살아 있거나, 이전 실행이 띄운 서버(java)가 남아 있으면 사유를 돌려준다. 남은 프로세스는 종료하지 않고 보고만 한다.
function Test-RunnerLock {
    if (-not (Test-Path $LockFile)) { return $null }
    try { $lock = Get-Content $LockFile -Raw -Encoding UTF8 | ConvertFrom-Json } catch { return $null }
    $runner = if ($lock.pid -ne $PID) { Get-LiveProcess $lock.pid } else { $null }
    # PID가 재사용됐을 수 있으므로 PowerShell 프로세스일 때만 실행 중으로 본다.
    if ($runner -and $runner.ProcessName -in 'powershell', 'pwsh') {
        return "다른 실행기가 실행 중입니다 (pid $($lock.pid), $($lock.worktree), 시작 $($lock.started))"
    }
    $serverProc = Get-LiveProcess $lock.serverPid
    if ($serverProc -and $serverProc.ProcessName -eq 'java') {
        return "이전 실행($($lock.worktree))이 띄운 샌드박스 서버 java pid $($lock.serverPid)가 남아 있습니다. 직접 확인한 뒤 종료하세요"
    }
    return $null
}
function Write-RunnerLock([int]$ServerPid = 0) {
    $script:LockServerPid = $ServerPid
    Write-Text $LockFile (@{ pid = $PID; serverPid = $ServerPid; worktree = $Core; started = $script:RunStarted } | ConvertTo-Json -Compress)
}
function Remove-RunnerLock {
    if (Test-Path $LockFile) {
        try { $lock = Get-Content $LockFile -Raw -Encoding UTF8 | ConvertFrom-Json } catch { $lock = $null }
        if ($lock -and $lock.pid -eq $PID) { Remove-RtPath $LockFile }
    }
}

function Remove-RuntimeContainers {
    foreach ($name in @($CoreContainer, $EcoContainer) + $LegacyContainers) {
        if (-not ($name.StartsWith('shk-rt-') -or $name.StartsWith('shk-s8-'))) { throw "격리 컨테이너 이름이 아님: $name" }
        $exists = docker ps -a --filter "name=^$name$" --format '{{.Names}}'
        # -v: mysql 이미지가 만든 익명 볼륨도 함께 지운다 (남으면 실행마다 약 200MB 누적)
        if ($exists) { docker rm -f -v $name | Out-Null }
    }
}

$RunStarted = (Get-Date).ToString('s')
$Server = Join-Path $Work 'server'
$SandboxMeta = Join-Path $Work 'sandbox.json'
$Cache = Join-Path $StateDir 'cache'
# 샌드박스를 만들 때 서버 저장소에서 복사하는 외부 플러그인. 바뀌면 샌드박스를 다시 만들어야 한다.
$EcoJarName = if ($MeowEcoJar) { Split-Path $MeowEcoJar -Leaf } else { 'meoweco-paper-26.11.1.jar' }
$BaseJars = @('VaultUnlocked-2.20.3.jar', $EcoJarName, 'craft-engine-paper-plugin-26.11.jar',
    'MythicMobsPremium-5.14.0.jar', 'UltimateShop-5.4.0.jar')
$ExtraJars = @('CustomFishing-2.3.28.jar', 'CustomCrops-3.6.58.jar', 'PlaceholderAPI-2.12.3.jar', 'Glyphwork-1.5.0.jar')

if ($Cleanup) {
    Assert-Isolated
    $held = Test-RunnerLock
    if ($held) { throw "정리하지 않습니다: $held" }
    Remove-RuntimeContainers
    if (Test-Path $Work) { Remove-RtPath $Work -Recurse; if (Test-Path $Work) { throw "샌드박스를 지우지 못했습니다: $Work" } }
    Write-Host "정리 완료: 컨테이너 $CoreContainer, $EcoContainer, $($LegacyContainers -join ', ') / $Work"
    Write-Host "보존: 결과·실행 기록·라이브러리 캐시 $StateDir (필요 없으면 직접 지운다)"
    return
}

Assert-Isolated
$RunId = (Get-Date).ToString('yyyyMMdd-HHmmss')
$Results = Join-Path $StateDir "results\$RunId\$Eco"
New-Item -ItemType Directory -Force $Work, $StateDir | Out-Null
# 단계별 상태. 출력 순서를 지키려고 목록으로 둔다.
$PhaseStatus = New-Object System.Collections.ArrayList
function Add-PhaseStatus([string]$Phase, [string]$Status, [string]$Reason, [string]$Counts = '', [int]$Seconds = 0) {
    [void]$script:PhaseStatus.Add([pscustomobject]@{ phase = $Phase; status = $Status; reason = $Reason; counts = $Counts })
    $record = [ordered]@{
        time = (Get-Date).ToString('s'); run = $RunId; phase = $Phase; eco = $Eco; status = $Status; counts = $Counts; reason = $Reason
        seconds = $Seconds; worktree = $Core; coreCommit = $script:CoreCommit; coreDirty = $script:CoreDirty; jarSha1 = $script:jarHash
        sandboxReused = $script:SandboxReused
        serverMemoryGB = $ServerMemoryGB
        probeSha1 = $script:ProbeHash; runnerSha1 = $script:RunnerHash; itemsBranch = $ItemsBranch; itemsCommit = $script:ItemsCommit
    }
    [System.IO.File]::AppendAllText((Join-Path $StateDir 'history.jsonl'), ($record | ConvertTo-Json -Compress) + "`n", $Utf8)
}
function Write-Summary {
    Write-Host '[RT] ---------- 요약 ----------'
    foreach ($row in $script:PhaseStatus) {
        $detail = (@($row.counts, $row.reason) | Where-Object { $_ }) -join ' / '
        Write-Host ("[RT] {0,-12} {1}  {2}" -f $row.status, $row.phase, $detail)
    }
    $saved = if (Test-Path $Results) { "결과: $Results / " } else { '' }
    Write-Host "[RT] $($saved)기록: $(Join-Path $StateDir 'history.jsonl')"
}
# 남은 단계를 NOT_RUN으로 기록하고 끝낸다. 같은 환경 장애로 다음 단계를 계속 돌리지 않는다 (RUNTIME_TESTS 3장).
function Stop-Run([string]$Status, [string]$Reason, [string[]]$Remaining) {
    Write-Host "[RT] $Status`: $Reason"
    $first = $true
    foreach ($p in $Remaining) {
        if ($script:PhaseStatus | Where-Object { $_.phase -eq $p }) { continue }
        # 첫 미완료 단계에 원인을 적고, 뒤 단계는 그 때문에 실행하지 않은 것으로 남긴다.
        if ($first) { Add-PhaseStatus $p $Status $Reason; $first = $false } else { Add-PhaseStatus $p 'NOT_RUN' "선행 중단($Status)" }
    }
}
$CoreCommit = (git -C $Core rev-parse --short HEAD)
$CoreDirty = [bool](git -C $Core status --porcelain -- core plugin tools/runtime-tests)
$RunnerHash = (Get-FileHash $PSCommandPath -Algorithm SHA1).Hash.ToLower().Substring(0, 12)
$ItemsCommit = ''
$JavaExe = 'java'
$ProbeHash = ''
$jarHash = ''

# ---------- 사전 검사 (실패하면 서버를 띄우지 않고 ENV_BLOCKED) ----------
function Test-Port([int]$Port) {
    $listener = New-Object System.Net.Sockets.TcpListener([System.Net.IPAddress]::Loopback, $Port)
    try { $listener.Start(); return $true } catch { return $false } finally { try { $listener.Stop() } catch { } }
}
# 외부 플러그인 원본 위치. -MeowEcoJar로 지정한 것만 서버 저장소 밖에서 읽는다.
function Get-SourceJar([string]$Name) {
    if ($MeowEcoJar -and $Name -eq $EcoJarName) { return $MeowEcoJar }
    return Join-Path $ServerRepo "plugins\$Name"
}
function Get-JarHashes([string[]]$Names) {
    $map = [ordered]@{}
    foreach ($n in $Names) {
        $p = Get-SourceJar $n
        $map[$n] = if (Test-Path $p) { (Get-FileHash $p -Algorithm SHA1).Hash.ToLower() } else { '' }
    }
    return $map
}
function Get-Preflight {
    $problems = New-Object System.Collections.ArrayList
    $warnings = New-Object System.Collections.ArrayList
    $held = Test-RunnerLock
    if ($held) { [void]$problems.Add($held) }
    docker info --format '{{.ServerVersion}}' 2>$null | Out-Null
    if ($LASTEXITCODE -ne 0) { [void]$problems.Add('Docker 데몬에 연결할 수 없습니다 (Docker Desktop 실행 확인)') }
    # PATH의 java가 실행 대리자(javapath)면 실제 서버가 자식 프로세스로 떠서 종료·감시가 빗나간다. java.home의 실행 파일을 직접 쓴다.
    $javaInfo = (& java -XshowSettings:properties -version 2>&1 | ForEach-Object { "$_" }) -join "`n"
    if ($javaInfo -notmatch 'version "(\d+)') { [void]$problems.Add('PATH에 java가 없습니다 (JDK 25 필요)') }
    elseif ([int]$Matches[1] -lt 25) { [void]$problems.Add("PATH의 java가 $($Matches[1])입니다. Purpur 26.3에는 JDK 25가 필요합니다 (`$env:Path 앞에 JDK 25 bin)") }
    elseif ($javaInfo -match '(?m)^\s*java\.home = (.+)$' -and (Test-Path (Join-Path $Matches[1].Trim() 'bin\java.exe'))) {
        $script:JavaExe = Join-Path $Matches[1].Trim() 'bin\java.exe'
    }
    # 서버(-Xmx${ServerMemoryGB}G)와 빌드(Gradle 데몬·컴파일)가 커밋 메모리를 예약한다. 커밋 한도가 모자라면 JVM이 중간에 실패하므로 먼저 막는다.
    $os = Get-CimInstance Win32_OperatingSystem -ErrorAction SilentlyContinue
    if ($os) {
        $freeCommitGB = [math]::Round($os.FreeVirtualMemory / 1MB, 1)
        # 서버 힙 + JVM 비힙·Docker 여유 1.5GB, 빌드하면 Gradle·컴파일 3GB를 더한다 (3GB 서버 때 4.5/6GB였던 기준과 같은 여유).
        $needGB = $ServerMemoryGB + $(if ($SkipBuild) { 1.5 } else { 3 })
        if ($freeCommitGB -lt $needGB) {
            $top = (Get-Process | Group-Object ProcessName | ForEach-Object { [pscustomobject]@{ n = $_.Name; gb = (($_.Group | Measure-Object PrivateMemorySize64 -Sum).Sum / 1GB) } } |
                Sort-Object gb -Descending | Select-Object -First 5 | ForEach-Object { '{0} {1:N1}GB' -f $_.n, $_.gb }) -join ', '
            [void]$problems.Add("커밋 메모리 여유 ${freeCommitGB}GB < 필요 ${needGB}GB (서버 -Xmx${ServerMemoryGB}G$(if (-not $SkipBuild) { ' + 빌드' })). 큰 사용처: $top")
        }
        # 물리 메모리가 모자라면 서버가 커지는 중에 Claude Code 등 호출한 도구가 실행기를 강제 종료한다 (2026-12-16 main 도중 중단).
        $freeRamGB = [math]::Round($os.FreePhysicalMemory / 1MB, 1)
        if ($freeRamGB -lt $ServerMemoryGB + 1) {
            [void]$problems.Add("물리 메모리 여유 ${freeRamGB}GB < $($ServerMemoryGB + 1)GB (서버가 최대 ${ServerMemoryGB}GB까지 쓴다). Minecraft 클라이언트·다른 빌드·브라우저 등을 줄인 뒤 실행하세요")
        } elseif ($freeCommitGB -lt $needGB + 3) {
            [void]$warnings.Add("커밋 메모리 여유 ${freeCommitGB}GB로 빠듯합니다. 다른 Gradle 빌드·서버를 동시에 돌리지 마세요")
        }
    }
    if (-not (Test-Port 25599)) { [void]$problems.Add('포트 25599가 사용 중입니다 (다른 샌드박스 서버나 실행기 확인)') }
    foreach ($pair in @(@($CoreContainer, $CorePort), @($EcoContainer, $EcoPort))) {
        if ($pair[0] -eq $EcoContainer -and $Eco -ne 'mysql') { continue }
        $exists = docker ps -a --filter "name=^$($pair[0])$" --format '{{.Names}}' 2>$null
        if (-not $exists -and -not (Test-Port $pair[1])) { [void]$problems.Add("포트 $($pair[1])이 다른 프로세스에 사용 중입니다 ($($pair[0]) 생성 불가)") }
        # 남은 컨테이너의 비밀번호는 그 컨테이너를 만든 샌드박스의 secret.txt다. 없거나 다르면 접속 대기만 3분 하다 실패한다.
        if ($exists -and -not (Test-Path (Join-Path $Work 'secret.txt'))) {
            [void]$problems.Add("$($pair[0]) 컨테이너가 남아 있는데 이 샌드박스($Work)에 secret.txt가 없습니다 (다른 샌드박스의 컨테이너). -Cleanup 뒤 다시 실행하세요")
        }
    }
    foreach ($rel in @('purpur-26.3-2655.jar', 'libraries', 'versions\26.3')) {
        if (-not (Test-Path (Join-Path $ServerRepo $rel))) { [void]$problems.Add("서버 저장소에 없음: $rel") }
    }
    foreach ($name in $BaseJars + $ExtraJars) {
        if (-not (Test-Path (Get-SourceJar $name))) { [void]$problems.Add("플러그인 jar 없음: $(Get-SourceJar $name)") }
    }
    $script:ItemsCommit = (git -C $ServerRepo rev-parse --verify --short "$ItemsBranch^{commit}" 2>$null)
    if ($LASTEXITCODE -ne 0) { [void]$problems.Add("서버 저장소에 ItemsBranch가 없습니다: $ItemsBranch") }
    # 빌드에 필요한 로컬 jar(libs/, git 제외). worktree마다 따로 있어 빠지기 쉽다.
    if (-not $SkipBuild) {
        $gradle = [System.IO.File]::ReadAllText((Join-Path $Core 'plugin\build.gradle.kts'))
        foreach ($m in [regex]::Matches($gradle, 'rootProject\.files\("(libs/[^"]+)"\)')) {
            if (-not (Test-Path (Join-Path $Core $m.Groups[1].Value))) { [void]$problems.Add("빌드용 로컬 jar가 없습니다: $($m.Groups[1].Value) (다른 worktree의 libs/에서 복사)") }
        }
    }
    if ($ShopStockJar -and -not (Test-Path $ShopStockJar)) { [void]$problems.Add("ShopStockJar가 없습니다: $ShopStockJar") }
    # 남은 샌드박스가 지금 실행과 맞는지. 다르면 결과가 섞이므로 -Cleanup부터 한다.
    if (Test-Path (Join-Path $Server 'purpur.jar')) {
        if (-not (Test-Path $SandboxMeta)) {
            [void]$warnings.Add('이전 실행기 버전이 만든 샌드박스입니다(구성 기록 없음). 잔여 상태가 순서 의존 단계를 FAIL로 만들 수 있으니 의심되면 -Cleanup')
        } else {
            $meta = Get-Content $SandboxMeta -Raw -Encoding UTF8 | ConvertFrom-Json
            if ($meta.eco -ne $Eco) { [void]$problems.Add("샌드박스가 -Eco $($meta.eco)로 만들어졌습니다. -Cleanup 뒤 다시 실행하세요") }
            $now = Get-JarHashes $BaseJars
            foreach ($n in $BaseJars) {
                if ($meta.jars.$n -and $meta.jars.$n -ne $now[$n]) { [void]$problems.Add("서버 저장소의 $n 이 샌드박스와 다릅니다. -Cleanup 뒤 다시 실행하세요") }
            }
            if ($meta.itemsBranch -ne $ItemsBranch) { [void]$warnings.Add("샌드박스는 ItemsBranch $($meta.itemsBranch)로 만들어졌습니다 (CraftEngine 리소스는 그 커밋). 리소스 차이가 결과에 닿으면 -Cleanup") }
            if ($meta.worktree -ne $Core) { [void]$warnings.Add("샌드박스를 다른 worktree가 만들었습니다: $($meta.worktree)") }
            if (@($meta.phases).Count -gt 0) { [void]$warnings.Add("이 샌드박스에서 이미 실행한 단계: $(@($meta.phases) -join ', ') (잔여 상태 주의)") }
        }
        $ceLibs = Join-Path $Server 'plugins\CraftEngine\libs'
        if (-not (Test-Path $ceLibs) -or -not (Get-ChildItem $ceLibs -Recurse -File -ErrorAction SilentlyContinue | Select-Object -First 1)) {
            [void]$warnings.Add('샌드박스에 CraftEngine 라이브러리가 없어 기동 때 외부 다운로드가 필요합니다')
        }
    } elseif (-not (Test-Path (Join-Path $Cache 'craftengine-libs')) -and -not (Test-Path (Join-Path $ServerRepo 'plugins\CraftEngine\libs'))) {
        [void]$warnings.Add('CraftEngine 라이브러리 캐시가 없어 첫 기동 때 외부 다운로드가 필요합니다 (실패하면 ENV_BLOCKED)')
    }
    return @{ problems = $problems; warnings = $warnings }
}

$check = Get-Preflight
foreach ($w in $check.warnings) { Write-Host "[RT] 경고: $w" }
if ($check.problems.Count -gt 0) {
    foreach ($p in $check.problems) { Write-Host "[RT] 사전 검사 실패: $p" }
    Stop-Run 'ENV_BLOCKED' ($check.problems -join '; ') $Phases
    Write-Summary
    exit 2
}
Write-Host "[RT] 사전 검사 통과: Docker, java, 포트, 서버 저장소($ItemsBranch $ItemsCommit). 실행 $RunId, worktree $Core ($CoreCommit$(if ($CoreDirty) { ' +미커밋' }))"
Write-RunnerLock
# 이전 실행이 남긴 서버·DB를 그대로 쓰면 결과가 이전 상태에 오염된다 (QA 2026-12-16 135328: 선물 기록 2배, 국고·상점 차단기
# 상태가 이어져 거짓 FAIL. 거짓 PASS도 가능). 기본은 지우고 새로 시작한다. 잠금을 잡은 뒤라 다른 실행기의 것을 지우지 않는다.
$script:SandboxReused = $false
$leftover = (Test-Path $Server) -or [bool](docker ps -a --filter "name=^$CoreContainer$" --format '{{.Names}}') -or
    [bool](docker ps -a --filter "name=^$EcoContainer$" --format '{{.Names}}')
if ($leftover -and $Reuse) {
    $script:SandboxReused = $true
    Write-Host '[RT] 이전 샌드박스·DB를 이어 씁니다 (-Reuse). 결과는 이전 상태의 영향을 받을 수 있습니다.'
} elseif ($leftover) {
    Remove-RuntimeContainers
    Remove-RtPath $Work -Recurse
    if (Test-Path $Work) { throw "이전 샌드박스를 지우지 못했습니다: $Work" }
    New-Item -ItemType Directory -Force $Work | Out-Null
    Write-Host '[RT] 이전 실행이 남긴 샌드박스·DB를 지우고 새로 시작합니다 (이어 쓰려면 -Reuse).'
}
# 이 아래는 실행기가 끝날 때(정상·오류·Ctrl+C) 자기가 띄운 서버와 잠금을 정리한다.
try {

# ---------- 비밀번호 (샌드박스 전용, 저장소에 남기지 않음) ----------
$secretFile = Join-Path $Work 'secret.txt'
if (-not (Test-Path $secretFile)) {
    $chars = [char[]]'abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789'
    Write-Text $secretFile (-join (1..24 | ForEach-Object { $chars | Get-Random }))
}
$Password = (Get-Content $secretFile -Raw).Trim()

# ---------- MySQL 컨테이너 ----------
function Start-MySql([string]$Name, [int]$Port, [string]$Database) {
    $exists = docker ps -a --filter "name=^$Name$" --format '{{.Names}}'
    if (-not $exists) {
        docker run -d --name $Name -p "127.0.0.1:${Port}:3306" -e "MYSQL_ROOT_PASSWORD=$Password" `
            -e "MYSQL_DATABASE=$Database" -e 'MYSQL_USER=s8' -e "MYSQL_PASSWORD=$Password" mysql:8.4.13 | Out-Null
    } else {
        # 이전 단계가 pause한 채 강제 종료됐을 수 있다 (promo-crash-b). start는 pause를 풀지 않는다.
        if ((docker inspect -f '{{.State.Paused}}' $Name) -eq 'true') { docker unpause $Name | Out-Null }
        docker start $Name | Out-Null
    }
    for ($i = 0; $i -lt 90; $i++) {
        docker exec $Name mysql -us8 "-p$Password" -e 'SELECT 1' $Database 2>$null | Out-Null
        if ($LASTEXITCODE -eq 0) { return }
        Start-Sleep -Seconds 2
    }
    throw "$Name 준비 실패"
}

function Invoke-CoreSql([string]$Sql) {
    $Sql | docker exec -i $CoreContainer mysql -us8 "-p$Password" shk_core 2>$null
    if ($LASTEXITCODE -ne 0) { throw "SQL 실패: $Sql" }
}

# ---------- 서버 구성 ----------
$fresh = -not (Test-Path (Join-Path $Server 'purpur.jar'))
if ($fresh) {
    Write-Host '[RT] 샌드박스 서버 구성'
    New-Item -ItemType Directory -Force (Join-Path $Server 'plugins') | Out-Null
    Copy-Item (Join-Path $ServerRepo 'purpur-26.3-2655.jar') (Join-Path $Server 'purpur.jar')
    robocopy (Join-Path $ServerRepo 'libraries') (Join-Path $Server 'libraries') /E /NFL /NDL /NJH /NJS /NP | Out-Null
    robocopy (Join-Path $ServerRepo 'versions\26.3') (Join-Path $Server 'versions\26.3') /E /NFL /NDL /NJH /NJS /NP | Out-Null
    foreach ($jar in $BaseJars) {
        Copy-Item (Get-SourceJar $jar) (Join-Path $Server "plugins\$jar")
    }
    # CraftEngine은 첫 기동에 외부 저장소에서 라이브러리를 받는다. 받지 못하면 부팅에 실패하고 프로브도 로드되지 않는다
    # (2026-12-15: maven.aliyun.com 접속 실패로 30분 허비). 서버 저장소에 받아 둔 libs를 먼저 복사하고, 이전 샌드박스가
    # 기동에 성공하며 모은 캐시($StateDir\cache, -Cleanup이 지우지 않음)를 덧붙인다. 서버 저장소는 복사만 한다.
    foreach ($src in @((Join-Path $ServerRepo 'plugins\CraftEngine\libs'), (Join-Path $Cache 'craftengine-libs'))) {
        if (Test-Path $src) { robocopy $src (Join-Path $Server 'plugins\CraftEngine\libs') /E /XO /NFL /NDL /NJH /NJS /NP | Out-Null }
    }
    # 커밋된 CraftEngine 리소스(채광 7종 포함)와 MythicMobs 노드 설정만 가져온다.
    $archive = Join-Path $Work 'repo.tar'
    git -C $ServerRepo archive --format=tar -o $archive $ItemsBranch plugins/CraftEngine/resources/shktown plugins/MythicMobs
    # Git Bash의 GNU tar는 'C:' 경로를 원격 호스트로 읽어 실패하므로 Windows 기본 tar를 직접 쓴다.
    & (Join-Path $env:SystemRoot 'System32\tar.exe') -xf $archive -C $Server
    if ($LASTEXITCODE -ne 0) { throw "tar 풀기 실패 (exit $LASTEXITCODE)" }
    Remove-RtPath $archive
    # 벌목 아이템 정의 logging.yml은 예전에 .gitignore로 제외되어 작업 트리에서 복사했다. 지금은 추적 파일이므로
    # ItemsBranch 커밋에 있으면 그것을 쓴다(작업 트리로 덮어쓰면 ItemsBranch의 벌목 아이템 변경이 빠진다). 없을 때만 작업 트리에서 복사한다.
    $logging = Join-Path $Server 'plugins\CraftEngine\resources\shktown\configuration\items\logging.yml'
    if (-not (Test-Path $logging)) {
        Copy-Item (Join-Path $ServerRepo 'plugins\CraftEngine\resources\shktown\configuration\items\logging.yml') $logging
    }
    Write-Text (Join-Path $Server 'eula.txt') "eula=true`n"
    Write-Text (Join-Path $Server 'server.properties') @"
online-mode=false
server-ip=127.0.0.1
server-port=25599
enable-rcon=false
enable-query=false
level-type=minecraft\:flat
generate-structures=false
spawn-protection=0
view-distance=4
simulation-distance=4
max-players=50
motd=SHK runtime-tests sandbox
"@
    Write-Text (Join-Path $Server 'plugins\UltimateShop\shops\probe.yml') @"
settings:
  shop-name: 'Runtime probe'
items:
  stone:
    display-name: 'stone'
    price-mode: ALL
    product-mode: CLASSIC_ALL
    products:
      1:
        material: STONE
        amount: 1
    buy-prices:
      1:
        economy-plugin: Vault
        amount: 10
    sell-prices:
      1:
        economy-plugin: Vault
        amount: 5
  limited:
    display-name: 'limited'
    price-mode: ALL
    product-mode: CLASSIC_ALL
    shk-refill: true
    products:
      1:
        material: DIRT
        amount: 1
    buy-prices:
      1:
        economy-plugin: Vault
        amount: 10
    buy-limits:
      global: 1
"@
    # 이 샌드박스를 만든 조건. 다음 실행의 사전 검사가 -Eco·외부 jar 불일치와 잔여 단계를 이것으로 판단한다.
    Write-Text $SandboxMeta (@{ eco = $Eco; itemsBranch = $ItemsBranch; itemsCommit = $ItemsCommit; serverRepo = $ServerRepo
        worktree = $Core; created = $RunStarted; jars = (Get-JarHashes $BaseJars); phases = @() } | ConvertTo-Json)
}
function Add-SandboxPhase([string]$Phase) {
    if (-not (Test-Path $SandboxMeta)) { return }
    $meta = Get-Content $SandboxMeta -Raw -Encoding UTF8 | ConvertFrom-Json
    $meta.phases = @(@($meta.phases) + $Phase)
    Write-Text $SandboxMeta ($meta | ConvertTo-Json)
}
# 기동에 성공한 샌드박스의 CraftEngine 라이브러리를 캐시에 덧붙인다 (덮어쓰거나 지우지 않음). 실행마다 한 번만.
$CacheSaved = $false
function Save-LibraryCache {
    if ($script:CacheSaved) { return }
    $script:CacheSaved = $true
    $ceLibs = Join-Path $Server 'plugins\CraftEngine\libs'
    if (Test-Path $ceLibs) { robocopy $ceLibs (Join-Path $Cache 'craftengine-libs') /E /XO /NFL /NDL /NJH /NJS /NP | Out-Null }
}

# 낚시 단계 준비 (S10): CustomFishing jar는 plugins-extra에 두고 낚시 단계에서만 plugins로 복사한다 (다른 단계는 CF 없이 실행).
# 낚시 아이템 정의는 샌드박스가 이미 있어도 매번 서버 저장소 ${ItemsBranch}의 커밋 내용으로 갱신한다.
New-Item -ItemType Directory -Force (Join-Path $Server 'plugins-extra') | Out-Null
Copy-Item (Join-Path $ServerRepo 'plugins\CustomFishing-2.3.28.jar') (Join-Path $Server 'plugins-extra\CustomFishing-2.3.28.jar') -Force
# 농사 단계 준비 (S11): CustomCrops jar도 같은 방식이다.
Copy-Item (Join-Path $ServerRepo 'plugins\CustomCrops-3.6.58.jar') (Join-Path $Server 'plugins-extra\CustomCrops-3.6.58.jar') -Force
# 작업대 단계 준비 (S16): PlaceholderAPI(외부 UI 연동·S14.5/S15 placeholder 확인)와 SHKShopStock도 같은 방식이다.
Copy-Item (Join-Path $ServerRepo 'plugins\PlaceholderAPI-2.12.3.jar') (Join-Path $Server 'plugins-extra\PlaceholderAPI-2.12.3.jar') -Force
# 지정하지 않으면 이전 실행이 남긴 구 플러그인을 지운다 (workbench 단계는 Core의 재고 상점을 확인해야 한다).
# 택시 약도 단계(taxi-map)에서만 plugins로 복사한다.
Copy-Item (Join-Path $ServerRepo 'plugins\Glyphwork-1.5.0.jar') (Join-Path $Server 'plugins-extra\Glyphwork-1.5.0.jar') -Force
if ($ShopStockJar) { Copy-Item $ShopStockJar (Join-Path $Server 'plugins-extra\SHKShopStock.jar') -Force }
else { Remove-RtPath (Join-Path $Server 'plugins-extra\SHKShopStock.jar') }
# ---------- 오버레이 (-Overlay) ----------
# 기록은 샌드박스 안($Work\overlay-state)에 남긴다. 실행기가 강제로 끝나 원복하지 못했으면 다음 -Reuse 실행이 먼저 원복한다.
$OverlayState = Join-Path $Work 'overlay-state'
function Restore-Overlay {
    $manifest = Join-Path $OverlayState 'manifest.json'
    if (-not [System.IO.File]::Exists($manifest)) { return }
    $m = [System.IO.File]::ReadAllText($manifest, [System.Text.Encoding]::UTF8) | ConvertFrom-Json
    foreach ($rel in @($m.replaced)) {
        if ($rel) { [System.IO.File]::Copy((Join-Path $OverlayState "backup\$rel"), (Join-Path $Server $rel), $true) }
    }
    foreach ($rel in @($m.created)) { if ($rel) { Remove-RtPath (Join-Path $Server $rel) } }
    # 오버레이가 만든 폴더는 비었을 때만 지운다 (안쪽부터)
    foreach ($rel in @(@($m.createdDirs) | Where-Object { $_ } | Sort-Object Length -Descending)) {
        $dir = Join-Path $Server $rel
        if ([System.IO.Directory]::Exists($dir) -and [System.IO.Directory]::GetFileSystemEntries($dir).Count -eq 0) { Remove-RtPath $dir }
    }
    Remove-RtPath $OverlayState -Recurse
    Write-Host "[RT] 오버레이 원복: 되돌린 파일 $(@($m.replaced | Where-Object { $_ }).Count)개, 지운 새 파일 $(@($m.created | Where-Object { $_ }).Count)개"
}
function Add-Overlay {
    if (-not [System.IO.Directory]::Exists($Overlay)) { throw "-Overlay 폴더가 없습니다: $Overlay" }
    $root = [System.IO.Path]::GetFullPath($Overlay).TrimEnd('\')
    $serverRoot = [System.IO.Path]::GetFullPath($Server).TrimEnd('\')
    if (($root + '\').StartsWith($serverRoot + '\', [System.StringComparison]::OrdinalIgnoreCase) -or
        ($serverRoot + '\').StartsWith($root + '\', [System.StringComparison]::OrdinalIgnoreCase)) {
        throw "-Overlay 폴더는 샌드박스 서버 폴더와 겹칠 수 없습니다: $Overlay"
    }
    $replaced = New-Object System.Collections.Generic.List[string]
    $created = New-Object System.Collections.Generic.List[string]
    $createdDirs = New-Object System.Collections.Generic.List[string]
    $files = [System.IO.Directory]::GetFiles($root, '*', [System.IO.SearchOption]::AllDirectories)
    # 먼저 원본을 백업하고 기록을 쓴 뒤 복사한다 (복사 도중 끊겨도 원복할 수 있게)
    foreach ($file in $files) {
        $rel = $file.Substring($root.Length + 1)
        $target = Join-Path $serverRoot $rel
        if ([System.IO.File]::Exists($target)) {
            $saved = Join-Path $OverlayState "backup\$rel"
            [void][System.IO.Directory]::CreateDirectory((Split-Path $saved))
            [System.IO.File]::Copy($target, $saved, $true)
            $replaced.Add($rel)
        } else {
            $created.Add($rel)
            $dir = Split-Path $rel
            while ($dir -and -not [System.IO.Directory]::Exists((Join-Path $serverRoot $dir))) {
                if (-not $createdDirs.Contains($dir)) { $createdDirs.Add($dir) }
                $dir = Split-Path $dir
            }
        }
    }
    $record = [ordered]@{ overlay = $root; replaced = @($replaced); created = @($created); createdDirs = @($createdDirs) }
    Write-Text (Join-Path $OverlayState 'manifest.json') ($record | ConvertTo-Json -Depth 3)
    foreach ($file in $files) {
        $target = Join-Path $serverRoot $file.Substring($root.Length + 1)
        [void][System.IO.Directory]::CreateDirectory((Split-Path $target))
        [System.IO.File]::Copy($file, $target, $true)
    }
    Write-Host "[RT] 오버레이 적용: $root (바꾼 파일 $($replaced.Count)개, 새 파일 $($created.Count)개)"
}

# 실제 Glyphwork로 화면을 여는 단계(taxi-map, workbench-scene). 설정과 그림은 ItemsBranch, 저장소에 없는 글꼴 파일은 서버 폴더에서 읽는다.
function Install-Glyphwork {
    $archive = Join-Path $Work 'glyphwork.tar'
    git -C $ServerRepo archive --format=tar -o $archive $ItemsBranch plugins/Glyphwork
    & (Join-Path $env:SystemRoot 'System32\tar.exe') -xf $archive -C $Server
    if ($LASTEXITCODE -ne 0) { throw "tar 풀기 실패 (exit $LASTEXITCODE)" }
    Remove-RtPath $archive
    $fonts = Join-Path $Server 'plugins\Glyphwork\fonts'
    New-Item -ItemType Directory -Force $fonts | Out-Null
    Copy-Item (Join-Path $ServerRepo 'plugins\Glyphwork\fonts\*.ttf') $fonts -Force
    Copy-Item (Join-Path $Server 'plugins-extra\Glyphwork-1.5.0.jar') (Join-Path $Server 'plugins\Glyphwork-1.5.0.jar') -Force
}
function Uninstall-Glyphwork {
    $jar = Join-Path $Server 'plugins\Glyphwork-1.5.0.jar'
    for ($i = 0; $i -lt 30 -and (Test-Path $jar); $i++) {
        Remove-RtPath $jar
        if (Test-Path $jar) { Start-Sleep -Seconds 2 }
    }
}
function Write-FromRepo([string]$RepoPath, [string]$Target) {
    $text = git -C $ServerRepo show "${ItemsBranch}:$RepoPath" | Out-String
    if ($LASTEXITCODE -ne 0) { throw "서버 저장소 $ItemsBranch 에 없음: $RepoPath" }
    New-Item -ItemType Directory -Force (Split-Path $Target) | Out-Null
    Write-Text $Target $text
}
foreach ($items in @('plugins/CraftEngine/resources/shktown/configuration/items/fishing.yml',
        'plugins/CraftEngine/resources/shktown/configuration/items/farming.yml',
        'plugins/CraftEngine/resources/shktown/configuration/crops/farming.yml',
        'plugins/CraftEngine/resources/shktown/configuration/items/woodworking.yml',
        'plugins/CraftEngine/resources/shktown/configuration/items/smelting.yml',
        # 최대 스택 20(POLICIES-POL-057)·나무 열매 검증: 커밋된 버전이 있으면 그것을 쓴다 (logging.yml은 없으면 위 작업 트리 복사본 유지).
        'plugins/CraftEngine/resources/shktown/configuration/items/logging.yml',
        'plugins/CraftEngine/resources/shktown/configuration/items/mining.yml',
        'plugins/CraftEngine/resources/shktown/configuration/items/slaughter.yml',
        'plugins/CraftEngine/resources/shktown/configuration/items/facility.yml')) {
    if (git -C $ServerRepo ls-tree --name-only $ItemsBranch $items) {
        Write-FromRepo $items (Join-Path $Server ($items -replace '/', '\'))
    }
}

Start-MySql $CoreContainer $CorePort 'shk_core'
if ($Eco -eq 'mysql') { Start-MySql $EcoContainer $EcoPort 'meoweco' }

if ($fresh) {
    # 기존 벌목 납품 기록(복사 대상)을 미리 넣는다: 3명 x e/d/c 일부.
    Invoke-CoreSql @"
CREATE TABLE IF NOT EXISTS woodcutting_deliveries (player_uuid CHAR(36) NOT NULL, tier VARCHAR(8) NOT NULL, day_number BIGINT NOT NULL, PRIMARY KEY (player_uuid, tier)) ENGINE=InnoDB;
INSERT IGNORE INTO woodcutting_deliveries VALUES ('00000000-0000-4000-8000-000000000001','e',20000),('00000000-0000-4000-8000-000000000001','d',20000),('00000000-0000-4000-8000-000000000002','c',20001);
"@
}

# ---------- 설정 ----------
$coreUrl = "jdbc:mysql://127.0.0.1:$CorePort/shk_core"
function Write-CoreConfig([string]$JdbcUrl, [int]$DrainTimeout = 30, [string]$Extra = '') {
    # 근접 규칙은 구간이 없으면 Bukkit 기본값 병합이 빈 구간을 만들어 기동 오류가 난다. 기본 config.yml 구간을 그대로 쓴다.
    $defaults = [System.IO.File]::ReadAllText((Join-Path $PSScriptRoot '..\..\plugin\src\main\resources\config.yml'), [System.Text.Encoding]::UTF8)
    $melee = [regex]::Match($defaults, '(?ms)^melee:.*?(?=^[A-Za-z]|\z)').Value
    # 크레딧 카드도 같다: credit.cards가 없으면 빈 구간이 되어 카드 사용이 꺼진다(ROUTE-credit-card).
    $credit = [regex]::Match($defaults, '(?ms)^credit:.*?(?=^[A-Za-z]|\z)').Value
    Write-Text (Join-Path $Server 'plugins\SHKTown\config.yml') @"
database:
  jdbc-url: '$JdbcUrl'
  username: 's8'
  password: '$Password'
economy:
  currency: money
shutdown:
  drain-timeout-seconds: $DrainTimeout
license:
  life:
    tutorial-grant:
      types: [woodcutting, mining, fishing]
      initial-grade: 9
      initial-experience: 0
  professional:
    slots:
      base: 3
      maximum: 9
$melee
$credit
$Extra
"@
}
Write-CoreConfig $coreUrl
# 기본 time.yml은 알파 값이다. 시험은 정식 오픈 값(배율 1.0, 24h)을 기준으로 시간을 센다.
$timeYml = [System.IO.File]::ReadAllText((Join-Path $PSScriptRoot '..\..\plugin\src\main\resources\time.yml'), [System.Text.Encoding]::UTF8)
$liveValue = '(?m)^(  [a-z-]+: )\S+( +# 정식 오픈 값: )(1\.0|24h)'
if ([regex]::Matches($timeYml, $liveValue).Count -ne [regex]::Matches($timeYml, '(?m)^  [a-z-]+: .*# 정식 오픈 값:').Count) { throw 'time.yml에 정식 오픈 값으로 바꾸지 못한 줄이 있습니다.' }
$timeYml = $timeYml -replace $liveValue, '${1}${3}${2}${3}'
Write-Text (Join-Path $Server 'plugins\SHKTown\time.yml') $timeYml

$ecoConfig = git -C $ServerRepo show 'main:plugins/MeowEco/config.example.yml' | Out-String
$ecoConfig = $ecoConfig -replace 'bstats-plugin-id: \d+', 'bstats-plugin-id: 0'
$ecoConfig = $ecoConfig -replace '(update-checker:\s*\r?\n\s*enabled:) true', '$1 false'
$ecoConfig = $ecoConfig -replace '(metrics:\s*\r?\n\s*enabled:) true', '$1 false'
# 샌드박스에서 외부로 통계를 보내지 않는다 (bStats 공용 설정).
Write-Text (Join-Path $Server 'plugins\bStats\config.yml') "enabled: false`nserverUuid: 00000000-0000-0000-0000-000000000000`nlogFailedRequests: false`n"
if ($Eco -eq 'mysql') {
    $ecoConfig = $ecoConfig -replace '(?m)^(storage:\r?\n\s*type:) sqlite', '$1 mysql'
    $ecoConfig = $ecoConfig -replace '(?m)^(\s*host:) localhost', '$1 127.0.0.1'
    $ecoConfig = $ecoConfig -replace '(?m)^(\s*port:) 3306', "`$1 $EcoPort"
    $ecoConfig = $ecoConfig -replace '(?m)^(\s*username:) root', '$1 s8'
    $ecoConfig = $ecoConfig -replace '(?m)^(\s*password:) ""', "`$1 `"$Password`""
    # MySQL 8.4 기본 인증(caching_sha2_password)은 SSL 없이 접속할 때 공개 키 조회 허용이 필요하다.
    # MeowEco 26.11.0은 JDBC URL에 characterEncoding=utf8mb4를 고정해 넣는데, 함께 들어 있는 Connector/J가 이를 Java 인코딩으로
    # 인식하지 못해 풀 초기화가 실패한다 (S8 발견). 드라이버 속성(URL보다 우선)으로 UTF-8을 지정해 우회한다.
    $ecoConfig = $ecoConfig -replace '(?m)^(\s*)properties: \{\}', "`$1properties:`n`$1  allowPublicKeyRetrieval: 'true'`n`$1  characterEncoding: 'UTF-8'"
}
Write-Text (Join-Path $Server 'plugins\MeowEco\config.yml') $ecoConfig

$ecoUrl = if ($Eco -eq 'mysql') { "jdbc:mysql://127.0.0.1:$EcoPort/meoweco" } else { 'jdbc:sqlite:plugins/MeowEco/database.db' }
Write-Text (Join-Path $Server 'plugins\RuntimeProbe\probe.properties') @"
core.url=$coreUrl
core.user=s8
core.password=$Password
core.container=$CoreContainer
eco.kind=$Eco
eco.url=$ecoUrl
eco.user=s8
eco.password=$Password
eco.container=$(if ($Eco -eq 'mysql') { $EcoContainer } else { '' })
load.players=$($LoadPlayers -join ',')
load.rounds=$LoadRounds
load.idle-minutes=$LoadIdleMinutes
"@

# ---------- 빌드 ----------
if (-not $SkipBuild) {
    Push-Location $Core
    try {
        # --no-daemon: 데몬이 실행기의 표준 출력 핸들을 물려받아 남으면, 출력을 파이프로 받는 호출자가 실행기 종료 후에도
        # EOF를 받지 못해 끝없이 기다린다 (2026-12-09 nodb 확인 중 발견). 빌드는 조금 느려진다.
        & .\gradlew.bat assemble --no-daemon --console=plain -q
        if ($LASTEXITCODE -ne 0) { throw 'Core assemble 실패' }
        # 프로브는 샌드박스 plugins의 SHKTown.jar를 보고 컴파일한다. 샌드박스를 지운 첫 실행에서도 되도록 방금 빌드한 jar를 먼저 둔다.
        $buildVersion = (Select-String -Path (Join-Path $Core 'build.gradle.kts') -Pattern 'version\s*=\s*"([^"]+)"').Matches[0].Groups[1].Value
        Copy-Item (Join-Path $Core "plugin\build\libs\shk-town-$buildVersion.jar") (Join-Path $Server 'plugins\SHKTown.jar') -Force
        & .\gradlew.bat -p tools\runtime-tests\probe jar --no-daemon --console=plain -q "-Prt.serverDir=$Server"

        if ($LASTEXITCODE -ne 0) { throw '프로브 빌드 실패' }
    } finally { Pop-Location }
}
# 플러그인 JAR는 plugin 모듈의 정확한 이름 하나만 쓴다 (core 모듈 JAR·이전 산출물을 잘못 고르지 않게).
$version = (Select-String -Path (Join-Path $Core 'build.gradle.kts') -Pattern 'version\s*=\s*"([^"]+)"').Matches[0].Groups[1].Value
$pluginJar = Join-Path $Core "plugin\build\libs\shk-town-$version.jar"
$candidates = @(Get-ChildItem (Join-Path $Core 'plugin\build\libs') -Filter 'shk-town-*.jar' -ErrorAction SilentlyContinue)
if (-not (Test-Path $pluginJar)) { throw "플러그인 JAR가 없습니다: $pluginJar" }
if ($candidates.Count -ne 1) { throw "plugin\build\libs에 shk-town JAR가 여러 개입니다: $($candidates.Name -join ', ') (정리 후 다시 빌드)" }
$jarHash = (Get-FileHash $pluginJar -Algorithm SHA1).Hash.ToLower()
# 소스 지문: core·plugin src/main 파일의 경로와 내용 해시. JAR가 현재 소스로 만들어졌다고 확인될 때(빌드 직후, 또는 JAR가 모든 소스보다 새것일 때)
# worktree별로 기록해 두면, 같은 내용으로 다시 쓴 파일 때문에 mtime만 새로워진 경우를 오래된 JAR로 오판하지 않는다 (2026-12-16 Core 보고).
$srcFiles = @(Get-ChildItem (Join-Path $Core 'core\src\main'), (Join-Path $Core 'plugin\src\main') -Recurse -File)
function Get-SourceFingerprint {
    $lines = foreach ($f in ($srcFiles | Sort-Object FullName)) {
        $f.FullName.Substring($Core.Length) + ':' + (Get-FileHash $f.FullName -Algorithm SHA1).Hash
    }
    $bytes = [Text.Encoding]::UTF8.GetBytes(($lines -join "`n"))
    -join ([Security.Cryptography.SHA1]::Create().ComputeHash($bytes) | ForEach-Object { $_.ToString('x2') })
}
$coreKey = -join ([Security.Cryptography.SHA1]::Create().ComputeHash([Text.Encoding]::UTF8.GetBytes($Core.ToLower())) |
    Select-Object -First 4 | ForEach-Object { $_.ToString('x2') })
$BuildStamp = Join-Path $StateDir "build-stamp-$coreKey.json"
$newest = $srcFiles | Sort-Object LastWriteTime -Descending | Select-Object -First 1
$jarFresh = (-not $SkipBuild) -or ($newest.LastWriteTime -le (Get-Item $pluginJar).LastWriteTime)
if ($SkipBuild -and -not $jarFresh) {
    # 빌드를 건너뛰면 오래된 JAR로 검증하지 않는다. mtime이 새로워도 기록된 지문과 내용이 같으면 통과
    $stamp = if (Test-Path $BuildStamp) { Get-Content $BuildStamp -Raw -Encoding UTF8 | ConvertFrom-Json } else { $null }
    if ($stamp -and $stamp.jarSha1 -eq $jarHash -and $stamp.source -eq (Get-SourceFingerprint)) {
        Write-Host "[RT] 소스 mtime($($newest.Name))은 JAR보다 새롭지만 내용은 JAR를 만든 때와 같습니다 (소스 지문 일치)"
    } else {
        throw "JAR가 소스보다 오래되었습니다 ($($newest.Name), 소스 지문 $(if ($stamp) { '불일치' } else { '기록 없음' })). -SkipBuild 없이 실행하세요."
    }
} elseif ($jarFresh) {
    New-Item -ItemType Directory -Force $StateDir | Out-Null
    [IO.File]::WriteAllText($BuildStamp, (@{ worktree = $Core; jarSha1 = $jarHash; source = (Get-SourceFingerprint); time = (Get-Date -Format s) } |
        ConvertTo-Json), (New-Object Text.UTF8Encoding $false))
}
Write-Host "[RT] SHKTown JAR: $(Split-Path $pluginJar -Leaf) sha1=$jarHash ($((Get-Item $pluginJar).LastWriteTime))"
Copy-Item $pluginJar (Join-Path $Server 'plugins\SHKTown.jar') -Force
Copy-Item (Join-Path $Core 'tools\runtime-tests\probe\build\libs\RuntimeProbe.jar') (Join-Path $Server 'plugins\RuntimeProbe.jar') -Force
$ProbeHash = (Get-FileHash (Join-Path $Server 'plugins\RuntimeProbe.jar') -Algorithm SHA1).Hash.ToLower().Substring(0, 12)

if ($SetupOnly) {
    Write-Host "[RT] 구성만 완료: $Server"
    return
}

# ---------- 단계 실행 ----------
# ENV_BLOCKED·STALLED가 나면 남은 단계는 실행하지 않는다 (앞 단계가 다음 단계의 상태를 만들고, 같은 환경 장애를 반복하지 않는다).
$Halt = $null
$CurrentProcess = $null
$LogOffset = 0
# 서버 로그에서 새로 붙은 완전한 줄만 읽는다 (서버가 쓰는 중에도 읽을 수 있게 공유 모드, 줄 중간에서 끊지 않음).
function Read-NewLogLines([string]$Path) {
    if (-not [System.IO.File]::Exists($Path)) { return @() }
    try {
        $fs = New-Object System.IO.FileStream($Path, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]'ReadWrite,Delete')
    } catch { return @() }
    try {
        if ($fs.Length -lt $script:LogOffset) { $script:LogOffset = 0 }
        $count = [int]($fs.Length - $script:LogOffset)
        if ($count -le 0) { return @() }
        $buf = New-Object byte[] $count
        [void]$fs.Seek($script:LogOffset, [System.IO.SeekOrigin]::Begin)
        $n = $fs.Read($buf, 0, $count)
    } finally { $fs.Dispose() }
    if ($n -le 0) { return @() }
    $last = [Array]::LastIndexOf($buf, [byte]10, $n - 1)
    if ($last -lt 0) { return @() }
    $script:LogOffset += $last + 1
    return @([System.Text.Encoding]::UTF8.GetString($buf, 0, $last + 1) -split "`r?`n" | Where-Object { $_ })
}
# 이 실행기가 띄운 서버와 그 자식 프로세스만 끝낸다 (PID 기준, 이름·명령줄 패턴으로 찾지 않는다).
function Stop-ServerTree([System.Diagnostics.Process]$Proc) {
    if (-not $Proc -or $Proc.HasExited) { return }
    taskkill /PID $Proc.Id /T /F 2>$null | Out-Null
    if (-not $Proc.WaitForExit(60000)) { Write-Host "[RT] 경고: 서버 pid $($Proc.Id)가 60초 안에 끝나지 않았습니다. 직접 확인하세요" }
}
# 단계 하나를 실행하고 상태를 기록한다. 진행 판단은 프로브 로그([RuntimeProbe] [RT] …)만 쓴다. 서버 자동 저장 같은 일반 로그는 진행이 아니다.
function Invoke-Phase([string]$Phase) {
    if ($script:Halt) { Add-PhaseStatus $Phase 'NOT_RUN' "선행 중단($script:Halt)"; return }
    $data = Join-Path $Server 'plugins\RuntimeProbe'
    $json = Join-Path $data "results\$Phase.json"
    $log = Join-Path $Server 'logs\latest.log'
    Write-Text (Join-Path $data 'phase.txt') $Phase
    Remove-RtPath @((Join-Path $data 'done.txt'), $json, $log)
    $script:LogOffset = 0
    Add-SandboxPhase $Phase
    $info = New-Object System.Diagnostics.ProcessStartInfo
    $info.FileName = $JavaExe
    $info.Arguments = "-Xms1G -Xmx${ServerMemoryGB}G -Dfile.encoding=UTF-8 -jar purpur.jar --nogui"
    $info.WorkingDirectory = $Server
    $info.UseShellExecute = $false
    $info.RedirectStandardInput = $true
    $info.RedirectStandardOutput = $true
    $info.RedirectStandardError = $true
    # Process.Start는 표준 입력을 Console.InputEncoding으로 열고 AutoFlush를 켜는 순간 preamble을 보낸다. 코드페이지 65001이면
    # BOM이 첫 명령 앞에 붙어 서버가 그 명령(stop 등)을 거절했다(QA 발견 12-19). 시작하는 동안만 BOM 없는 UTF-8로 바꾼다.
    if ($info.PSObject.Properties['StandardInputEncoding']) { $info.StandardInputEncoding = $Utf8 }
    $savedInput = $null
    try { $savedInput = [Console]::InputEncoding; [Console]::InputEncoding = $Utf8 } catch { Write-Host "[RT] 경고: 콘솔 입력 인코딩을 바꾸지 못해 첫 콘솔 명령이 거절될 수 있습니다: $($_.Exception.Message)" }
    try { $process = [System.Diagnostics.Process]::Start($info) }
    finally { if ($savedInput) { try { [Console]::InputEncoding = $savedInput } catch { } } }
    $script:CurrentProcess = $process
    $process.BeginOutputReadLine()
    $process.BeginErrorReadLine()
    Write-RunnerLock $process.Id
    Write-Host "[RT] $Eco/$Phase 시작 (pid $($process.Id))"

    $started = Get-Date
    $deadline = $started.AddMinutes($PhaseTimeoutMinutes)
    $bootDone = $null; $probeEnabled = $false; $probeFailed = $null; $productFailed = $null; $envHint = $null
    $resultCount = 0; $lastProgress = $null; $ended = $null; $nextBeat = $started.AddMinutes(2)
    $kill = $null; $killReason = ''
    # hold: 검증 없이 서버를 띄워 둔다. 명령은 hold-commands.txt에 한 줄씩(실행기가 콘솔로 보냄), 끄려면 hold.stop을 만든다.
    $isHold = $Phase -eq 'hold'
    $holdStop = Join-Path $StateDir 'hold.stop'
    $holdCommands = Join-Path $StateDir 'hold-commands.txt'
    $holdAnnounced = $false; $stopSent = $null
    if ($isHold) { Remove-RtPath @($holdStop, $holdCommands) }
    while (-not $process.WaitForExit(3000)) {
        foreach ($line in (Read-NewLogLines $log)) {
            if ($line -match '\[RuntimeProbe\] \[RT\] ') {
                $lastProgress = Get-Date
                if ($line -match '\[RT\] [A-Z_]+ \S') {
                    $resultCount++
                    if ($resultCount -eq 1) { Write-Host "[RT] $Phase 첫 결과 (시작 후 $([int]((Get-Date) - $started).TotalSeconds)초)" }
                } elseif ($line -match '\[RT\] 단계 종료') { $ended = Get-Date }
                elseif ($line -match '\[RT\] 단계 실행 중단: (.*(샌드박스 경로가 아님|격리 컨테이너 이름이 아님|로컬 격리 DB가 아님).*)') {
                    $kill = 'ENV_BLOCKED'; $killReason = "프로브 격리 확인 실패: $($Matches[1])"
                }
            } elseif ($line -match '\[RuntimeProbe\] Enabling RuntimeProbe') {
                $probeEnabled = $true
                $lastProgress = Get-Date
                Write-Host "[RT] $Phase 프로브 로드 확인"
                Save-LibraryCache
            } elseif ($line -match "Could not load '?plugins[\\/]RuntimeProbe\.jar") { $probeFailed = $line.Trim() }
            elseif ($line -match "Could not load '?plugins[\\/]SHKTown\.jar|Error occurred while enabling SHKTown") { $productFailed = $line.Trim() }
            elseif ($line -match 'Failed to run bootstrapper|FAILED TO BIND TO PORT|Address already in use|insufficient memory for the Java Runtime|Native memory allocation .*failed') {
                $kill = 'ENV_BLOCKED'; $killReason = "기동 장애: $($line.Trim())"
            } elseif (-not $probeEnabled -and -not $envHint -and $line -match 'UnknownHostException|Connection refused|connect timed out|Failed to download|Could not download|Unable to download') {
                $envHint = $line.Trim()
            } elseif (-not $bootDone -and $line -match '\]: Done \(') { $bootDone = Get-Date }
        }
        $now = Get-Date
        if ($isHold) {
            if (-not $kill) {
                if ($productFailed) { $kill = 'FAIL'; $killReason = "SHKTown 로드 실패: $productFailed" }
                elseif (-not $bootDone -and $now -gt $started.AddMinutes($BootMinutes)) {
                    $kill = 'STALLED'; $killReason = "서버가 ${BootMinutes}분 안에 기동하지 않음$(if ($envHint) { ": $envHint" })"
                } elseif ($stopSent -and $now -gt $stopSent.AddMinutes(2)) {
                    $kill = 'STALLED'; $killReason = 'hold 종료 요청 뒤 2분 동안 서버가 끝나지 않음'
                }
            }
            if ($bootDone -and -not $holdAnnounced) {
                Write-Host "[RT] hold: 서버 대기 중 (localhost:25599). 콘솔 명령은 $holdCommands 에 한 줄씩, 끄려면 $holdStop 생성 (상한 ${HoldMinutes}분). 로그: $log"
                $holdAnnounced = $true
            }
            if (-not $kill -and [System.IO.File]::Exists($holdCommands)) {
                $lines = [System.IO.File]::ReadAllLines($holdCommands, [System.Text.Encoding]::UTF8)
                Remove-RtPath $holdCommands
                foreach ($command in $lines) {
                    $command = $command.Trim().TrimStart('/')
                    if ($command) { Write-Host "[RT] hold 명령: $command"; $process.StandardInput.WriteLine($command) }
                }
            }
            if (-not $kill -and -not $stopSent -and ([System.IO.File]::Exists($holdStop) -or $now -gt $started.AddMinutes($HoldMinutes))) {
                Remove-RtPath $holdStop
                Write-Host '[RT] hold: 서버 정상 종료(stop) 요청'
                $process.StandardInput.WriteLine('stop')
                $stopSent = $now
            }
        } elseif (-not $kill) {
            if ($probeFailed -or ($bootDone -and -not $probeEnabled)) {
                if ($productFailed) { $kill = 'FAIL'; $killReason = "SHKTown 로드 실패로 프로브 미실행: $productFailed" }
                else { $kill = 'ENV_BLOCKED'; $killReason = "프로브가 로드되지 않음: $(@($probeFailed, $envHint, '서버 로그 확인') | Where-Object { $_ } | Select-Object -First 1)" }
            } elseif (-not $bootDone -and $now -gt $started.AddMinutes($BootMinutes)) {
                $kill = 'STALLED'; $killReason = "서버가 ${BootMinutes}분 안에 기동하지 않음$(if ($envHint) { ": $envHint" })"
            } elseif ($ended -and $now -gt $ended.AddMinutes($StallMinutes)) {
                $kill = 'STALLED'; $killReason = "단계 종료 후 ${StallMinutes}분 동안 서버가 끝나지 않음"
            } elseif (-not $ended -and $lastProgress -and $now -gt $lastProgress.AddMinutes($StallMinutes)) {
                $kill = 'STALLED'; $killReason = "프로브 로그가 ${StallMinutes}분 동안 없음 (결과 ${resultCount}건)"
            } elseif ($now -gt $deadline) {
                $kill = 'STALLED'; $killReason = "단계 상한 ${PhaseTimeoutMinutes}분 초과"
            }
        }
        if ($kill) {
            Write-Host "[RT] $Phase 중단($kill): $killReason"
            Stop-ServerTree $process
            break
        }
        if ($now -gt $nextBeat) {
            $since = if ($lastProgress) { "$([int]($now - $lastProgress).TotalSeconds)초 전" } else { '없음' }
            Write-Host "[RT] $Phase 진행 중: $([int]($now - $started).TotalMinutes)분, 결과 ${resultCount}건, 마지막 프로브 로그 $since"
            $nextBeat = $now.AddMinutes(2)
        }
    }
    $script:CurrentProcess = $null
    Write-RunnerLock 0
    $seconds = [int]((Get-Date) - $started).TotalSeconds

    $status = $null; $reason = $killReason; $counts = ''
    New-Item -ItemType Directory -Force $Results | Out-Null
    if ($isHold) {
        # 검증 결과가 없는 단계다. PASS로 세지 않고 HOLD로 남긴다.
        if ($kill) { $status = $kill } else { $status = 'HOLD'; $reason = '검증 없는 대기 단계 (수동 확인용)' }
    } elseif (Test-Path $json) {
        # PowerShell 5.1의 ConvertFrom-Json은 배열을 객체 하나로 내보내므로 @()로 감싸지 않는다 (파이프라인에서 펼쳐짐).
        $rows = Get-Content $json -Raw -Encoding UTF8 | ConvertFrom-Json
        $counts = ($rows | Group-Object status | ForEach-Object { "$($_.Name)=$($_.Count)" }) -join ', '
        Copy-Item $json (Join-Path $Results "$Phase.json") -Force
        $fails = @($rows | Where-Object { $_.status -eq 'FAIL' })
        foreach ($row in $fails) { Write-Host "[RT]   FAIL $($row.id) $($row.detail)" }
        if ($fails.Count -gt 0) { $status = 'FAIL' } elseif ($kill) { $status = $kill } else { $status = 'PASS' }
    } elseif ($kill) {
        $status = $kill
    } elseif (-not $probeEnabled) {
        if ($productFailed) { $status = 'FAIL'; $reason = "SHKTown 로드 실패: $productFailed" }
        else { $status = 'ENV_BLOCKED'; $reason = "프로브가 로드되지 않은 채 서버 종료$(if ($envHint) { ": $envHint" })" }
    } else {
        $status = 'FAIL'; $reason = "결과 파일 없이 서버 종료(exit $($process.ExitCode), 원인 확인 필요)"
    }
    Write-Host "[RT] $Phase $status $(if ($counts) { "($counts) " })$reason"
    if ($status -ne 'PASS' -and (Test-Path $log)) {
        $text = [System.IO.File]::ReadAllText($log, [System.Text.Encoding]::UTF8).Replace($Password, '***')
        Write-Text (Join-Path $Results "$Phase.log") $text
    }
    Add-PhaseStatus $Phase $status $reason $counts $seconds
    if ($status -in 'ENV_BLOCKED', 'STALLED') { $script:Halt = $status }
}

$coreData = Join-Path $Server 'plugins\SHKTown'
# equipment.yml의 items 구간 전체 (다음 빈 줄까지). 시험 단계가 자기 품목으로 바꾼다.
$EquipItems = '(?ms)^items:.*?\r?\n(?=\r?\n)'
$shopJar = Join-Path $Server 'plugins\UltimateShop-5.4.0.jar'
# 단계 하나의 준비·실행·복원. 준비 중 예외는 아래 반복문이 ENV_BLOCKED로 기록한다.
function Invoke-PhaseStep([string]$phase) {
    Start-MySql $CoreContainer $CorePort 'shk_core'
    if ($Eco -eq 'mysql') { Start-MySql $EcoContainer $EcoPort 'meoweco' }
    # 앞 단계가 남긴 재시작 전 SQL (예: 강제 종료된 거래의 updated_at을 앞당겨 10분 경과 모사). 한 번만 실행한다.
    $prestart = Join-Path $Server 'plugins\RuntimeProbe\prestart.sql'
    if (Test-Path $prestart) {
        Invoke-CoreSql ([System.IO.File]::ReadAllText($prestart, [System.Text.Encoding]::UTF8))
        Move-RtFile $prestart "$prestart.done"
    }
    switch ($phase) {
        'after-variant' { }
        'variant' {
            # 선행 조건: Core 기본 설정은 플러그인이 처음 기동할 때 만들어진다. variant만 단독 실행하면 파일이 없어
            # 빈 설정으로 단계가 진행되므로 (2026-12-10 기준선 비교에서 발견) 실행하지 않고 NOT_RUN으로 기록한다.
            if (-not ((Test-Path (Join-Path $coreData 'mining.yml')) -and (Test-Path (Join-Path $coreData 'woodcutting.yml')))) {
                Add-PhaseStatus 'variant' 'NOT_RUN' 'mining.yml/woodcutting.yml 없음: main 같은 단계를 앞에 포함해 먼저 기동'
                Add-PhaseStatus 'after-variant' 'NOT_RUN' 'variant 미실시'
                continue
            }
            Copy-Item (Join-Path $coreData 'mining.yml') (Join-Path $Work 'mining.yml.bak') -Force
            Copy-Item (Join-Path $coreData 'woodcutting.yml') (Join-Path $Work 'woodcutting.yml.bak') -Force
            $mining = [System.IO.File]::ReadAllText((Join-Path $coreData 'mining.yml'), [System.Text.Encoding]::UTF8)
            $mining = $mining -replace "(?m)^(\s*'석탄':.*box: )'shktown:mining_box'", "`$1'shktown:s8_missing_box'"
            # 노드 검증용: 채집 40틱, 재생성 20초, 미등록 추가 아이템 100%, 채광 교환 절 없음 (MINING-AC-006, RN-AC-002·004·011)
            $mining = $mining -replace '(?m)^(\s+ticks: )400', '${1}40'
            # 40틱에서는 숙련 단축(1급당 10틱)과 도구 단축을 빼면 남는 시간이 없어 설정이 거부된다. 숙련 단축만 끈다.
            $mining = $mining -replace '(?m)^(\s+rank-speed-ticks: )10', '${1}0'
            $mining = $mining -replace '(?m)^(\s+respawn-seconds: )1200', '${1}20'
            $mining = $mining -replace '(?m)^(\s+extras:)\r?$', "`$1`n    'shktown:s8_missing_extra': 100"
            $mining = $mining -replace '(?ms)^exchanges:.*?(?=^#|^delivery:)', ''
            Write-Text (Join-Path $coreData 'mining.yml') $mining
            $wood = [System.IO.File]::ReadAllText((Join-Path $coreData 'woodcutting.yml'), [System.Text.Encoding]::UTF8)
            $wood = $wood -replace '(?m)^basic-tool:', 'basic-axe:'
            $wood = $wood.Substring(0, $wood.IndexOf('exchanges:'))
            Write-Text (Join-Path $coreData 'woodcutting.yml') $wood
            Invoke-Phase $phase
            # 같은 설정으로 재시작해 재생성 대기·남은 횟수 유지를 확인한다.
            Invoke-Phase 'after-variant'
            Copy-Item (Join-Path $Work 'mining.yml.bak') (Join-Path $coreData 'mining.yml') -Force
            Copy-Item (Join-Path $Work 'woodcutting.yml.bak') (Join-Path $coreData 'woodcutting.yml') -Force
        }
        { $_ -in 'shutdown-timeout-a', 'shutdown-timeout-b' } {
            # 마감 초과를 빨리 재현한다 (S9 H1·D1).
            Write-CoreConfig $coreUrl 5
            Invoke-Phase $phase
            Write-CoreConfig $coreUrl
        }
        'badjob' {
            # 채광 설정만 깨뜨려 직업 단위 격리를 확인한다 (S9 M2).
            $miningFile = Join-Path $coreData 'mining.yml'
            Copy-Item $miningFile (Join-Path $Work 'mining.yml.badjob') -Force
            Write-Text $miningFile "promotions: [s8 broken
"
            try { Invoke-Phase $phase } finally { Copy-Item (Join-Path $Work 'mining.yml.badjob') $miningFile -Force }
        }
        { $_ -in 'fishing', 'fishing-bad' } {
            # S10: CustomFishing과 서버 저장소의 CF 설정·낚시 상점을 이 단계에서만 넣는다.
            $cfJar = Join-Path $Server 'plugins\CustomFishing-2.3.28.jar'
            $shop = Join-Path $Server 'plugins\UltimateShop\shops\shk_fishing.yml'
            $fishingYml = Join-Path $coreData 'fishing.yml'
            Copy-Item (Join-Path $Server 'plugins-extra\CustomFishing-2.3.28.jar') $cfJar -Force
            Copy-Item (Join-Path $Server 'plugins-extra\PlaceholderAPI-2.12.3.jar') (Join-Path $Server 'plugins\PlaceholderAPI-2.12.3.jar') -Force
            foreach ($f in @('config.yml', 'loot-conditions.yml', 'game-conditions.yml', 'contents/item/shk.yml', 'contents/minigame/shk.yml')) {
                $cfFile = Join-Path $Server ("plugins\CustomFishing\$f" -replace '/', '\')
                Write-FromRepo "plugins/CustomFishing/$f" $cfFile
                # 낚시할 수 있는 월드는 맵 이름이다. 샌드박스 월드로 바꿔 실제로 던져 볼 수 있게 한다.
                $cfText = [System.IO.File]::ReadAllText($cfFile, [System.Text.Encoding]::UTF8)
                Write-Text $cfFile ($cfText -replace '(?m)^(\s+- )"?other"?\s*$', '${1}world')
            }
            Write-FromRepo 'plugins/UltimateShop/shops/shk_fishing.yml' $shop
            # 상품 매칭(products)은 실제 파일 그대로 두고, 서버 거래 횟수 자리표시자를 쓰는 가격식·구매 한도만 고정값으로
            # 바꾼다 (샌드박스 전용. 원래 가격식으로는 샌드박스에서 거래 결과가 ERROR였다).
            $shopText = [System.IO.File]::ReadAllText($shop, [System.Text.Encoding]::UTF8)
            $shopText = $shopText -replace "(?m)^(\s+amount: )'floor[^\r\n]*'", '${1}100'
            $shopText = $shopText -replace "(?m)^\s+buy-limits:\r?\n\s+global:[^\r\n]*\r?\n", ''
            # secret-shop-items: GUI 밖 직접 거래에서는 상품이 숨김으로 판정되어 ERROR가 된다 (UltimateShop getProductNotHidden).
            $shopText = $shopText -replace '(?m)^(\s+secret-shop-items:) true', '$1 false'
            Write-Text $shop $shopText
            if ($phase -eq 'fishing-bad') { Write-Text $fishingYml "catch: [s8 broken`n" }
            if ($phase -eq 'fishing') { Install-Glyphwork } # 낚시 상점과 납품 화면의 단추(PlayedScreenPhases)
            try { Invoke-Phase $phase } finally {
                if ($phase -eq 'fishing') { Uninstall-Glyphwork }
                # Core가 다음 기동 때 기본 fishing.yml을 다시 만든다.
                if ($phase -eq 'fishing-bad') { Remove-RtPath $fishingYml }
                Remove-RtPath $shop
                for ($i = 0; $i -lt 30 -and (Test-Path $cfJar); $i++) {
                    Remove-RtPath $cfJar
                    if (Test-Path $cfJar) { Start-Sleep -Seconds 2 }
                }
            }
        }
        { $_ -in 'farming', 'after-farming', 'farming-bad', 'load-farming' } {
            # S11: CustomCrops와 서버 저장소의 CC 작물·농산물 상점을 이 단계에서만 넣는다.
            $ccJar = Join-Path $Server 'plugins\CustomCrops-3.6.58.jar'
            $shop = Join-Path $Server 'plugins\UltimateShop\shops\shk_farming.yml'
            $farmingYml = Join-Path $coreData 'farming.yml'
            Copy-Item (Join-Path $Server 'plugins-extra\CustomCrops-3.6.58.jar') $ccJar -Force
            foreach ($f in @('contents/crops/soybean.yml', 'contents/crops/shk.yml', 'contents/pots/default.yml', 'contents/fertilizers/.keep',
                    'contents/sprinklers/.keep', 'contents/watering-cans/.keep')) {
                Write-FromRepo "plugins/CustomCrops/$f" (Join-Path $Server ("plugins\CustomCrops\$f" -replace '/', '\'))
            }
            # CraftEngine customcrops 팩(작물 블록 템플릿 customcrops:block_entity, 화분 모델)과 그 팩이 쓰는 기본 팩
            # (default: 블록·전리품 템플릿, internal: 블록 상태 매핑. 없으면 커스텀 블록에 상태가 할당되지 않아 화분이 놓이지 않는다)은
            # 서버 저장소에서 추적하지 않아(.gitignore) 작업 트리를 읽기 전용으로 복사한다 (logging.yml과 같은 예외, DEPLOY_CHECKLIST).
            foreach ($pack in 'customcrops', 'default', 'internal') {
                robocopy (Join-Path $ServerRepo "plugins\CraftEngine\resources\$pack") `
                    (Join-Path $Server "plugins\CraftEngine\resources\$pack") /MIR /NFL /NDL /NJH /NJS /NP | Out-Null
            }
            Write-FromRepo 'plugins/UltimateShop/shops/shk_farming.yml' $shop
            $shopMenu = Join-Path $Server 'plugins\UltimateShop\menus\shop_menu_templates\shk-farming-menu.yml'
            Write-FromRepo 'plugins/UltimateShop/menus/shop_menu_templates/shk-farming-menu.yml' $shopMenu
            $shopText = [System.IO.File]::ReadAllText($shop, [System.Text.Encoding]::UTF8)
            $shopText = $shopText -replace "(?m)^(\s+amount: )'floor[^\r\n]*'", '${1}100'
            $shopText = $shopText -replace "(?m)^\s+buy-limits:\r?\n\s+global:[^\r\n]*\r?\n", ''
            $shopText = $shopText -replace '(?m)^(\s+secret-shop-items:) true', '$1 false'
            Write-Text $shop $shopText
            if ($phase -eq 'farming-bad') {
                Write-Text $farmingYml "crops: [s8 broken`n"
            } elseif ($phase -in 'farming', 'load-farming') {
                # 샌드박스 전용 농사 설정: 구역·밭 16개(world, y=-61), 콩 1분, D급 낫 추가·5급 2배 100%(DEC-007 확인), 동기화 2초.
                $farm = [System.IO.File]::ReadAllText((Join-Path $PSScriptRoot '..\..\plugin\src\main\resources\farming.yml'), [System.Text.Encoding]::UTF8)
                $farm = $farm -replace "(?m)^(\s+soybean:.*minutes: )30", '${1}1'
                $farm = $farm -replace "(?m)^(\s+'shktown:farming_sickle_d': \{extra-percent: )2\}", '${1}100}'
                $farm = $farm -replace "'5': 6\}", "'5': 100}"
                $farm = $farm -replace "(?m)^  world: ''", "  world: 'world'"
                $farm = $farm -replace "(?m)^  min: \[0, 0, 0\]", '  min: [990, -64, 990]'
                $farm = $farm -replace "(?m)^  max: \[0, 0, 0\]", '  max: [1100, -50, 1030]'
                $plots = (0..15 | ForEach-Object { "  - {id: P$_, x: $(1000 + 10 * ($_ % 8)), y: -61, z: $(1000 + 10 * [math]::Floor($_ / 8))}" }) -join "`n"
                $farm = $farm -replace '(?m)^plots: \[\]', "plots:`n$plots"
                $farm = $farm -replace '(?m)^visual-sync-seconds: 10', 'visual-sync-seconds: 2'
                # 시험 밭은 경작지로 만들므로 등록할 때 화분으로 바꾸게 한다 (기본값은 비어 있어 맵의 흙을 바꾸지 않는다).
                $farm = $farm -replace '(?m)^pot-soil: \[\]', 'pot-soil: [FARMLAND, DIRT, COARSE_DIRT, GRASS_BLOCK]'
                Write-Text $farmingYml $farm
            }
            $papi = Join-Path $Server 'plugins\PlaceholderAPI-2.12.3.jar'
            if ($phase -eq 'farming') {
                Install-Glyphwork # 농사 상점의 라이센스 구매 단추(MenuButtonPhases)
                # 농지 서류 값(%shktown_farm_*%) 확인
                Copy-Item (Join-Path $Server 'plugins-extra\PlaceholderAPI-2.12.3.jar') $papi -Force
                # 씨앗 소모 방지 버프를 주는 시험 장비 하나 (장비 품목은 경찰 장비 말고는 기획 대기다).
                $seedGear = [System.IO.File]::ReadAllText((Join-Path $PSScriptRoot '..\..\plugin\src\main\resources\equipment.yml'), [System.Text.Encoding]::UTF8)
                $seedItem = "items:`n  'shktown:facility_hardtack': {slots: [eyes, nose, mouth], category: clothing, buffs: {keep_seed: 100}}"
                if ($seedGear -notmatch $EquipItems) { throw 'equipment.yml 치환 실패: items' }
                Write-Text (Join-Path $coreData 'equipment.yml') ($seedGear -replace $EquipItems, "$seedItem`n")
            }
            try { Invoke-Phase $phase } finally {
                if ($phase -eq 'farming') { Uninstall-Glyphwork }
                Remove-RtPath (Join-Path $coreData 'equipment.yml')
                # 다른 단계는 기본 farming.yml(구역 없음)로 돌아간다. after-farming은 farming과 같은 설정을 쓴다.
                if ($phase -ne 'farming') { Remove-RtPath $farmingYml }
                Remove-RtPath $shop
                Remove-RtPath $shopMenu
                foreach ($jar in $ccJar, $papi) {
                    for ($i = 0; $i -lt 30 -and (Test-Path $jar); $i++) {
                        Remove-RtPath $jar
                        if (Test-Path $jar) { Start-Sleep -Seconds 2 }
                    }
                }
            }
        }
        { $_ -in 'workbench', 'workbench-crash', 'after-workbench-crash', 'stack', 'load-workbench', 'crafting', 'workbench-scene', 'buff' } {
            # S16: PlaceholderAPI·SHKShopStock·목재 상점을 이 단계에서만 넣는다. 생산 주기 1초, 목재 가공대 블록 world,3,-60,3.
            # stack(최대 스택 20 검증)은 같은 설정을 쓰되 재고 플러그인 없이 다량 구매한다.
            $extras = @('PlaceholderAPI-2.12.3.jar')
            if ($phase -ne 'stack' -and (Test-Path (Join-Path $Server 'plugins-extra\SHKShopStock.jar'))) { $extras += 'SHKShopStock.jar' }
            foreach ($jar in $extras) { Copy-Item (Join-Path $Server "plugins-extra\$jar") (Join-Path $Server "plugins\$jar") -Force }
            $res = Join-Path $PSScriptRoot '..\..\plugin\src\main\resources'
            New-Item -ItemType Directory -Force $coreData | Out-Null
            # 글꼴 시험(FontPhases, stack)은 글꼴이 둘일 때의 변경과 저장을 본다. 기본 설정은 글꼴 하나라 여기서만 켠다.
            if ($phase -eq 'stack') { Write-CoreConfig $coreUrl -Extra "ui:`n  fonts: [vanilla, galmuri]" }
            foreach ($f in @('woodworking.yml', 'smelting.yml', 'recycling.yml')) {
                $text = [System.IO.File]::ReadAllText((Join-Path $res $f), [System.Text.Encoding]::UTF8)
                # 생산 시간을 1초로 줄인다 (재활용 10·15·20초 포함)
                $text = $text -replace '(?m)^(\s+seconds: )\d+\b', '${1}1'
                # load-workbench(L-1 작업대 이용료): 기본 이용료가 0이라 E급 목재에만 100원을 붙여 출금 경로를 연다.
                if ($phase -eq 'load-workbench' -and $f -eq 'woodworking.yml') {
                    $text = $text -replace '(?s)(\n  lumber_e:.*?\n    fee: )0\b', '${1}100'
                    if ($text -notmatch '(?s)\n  lumber_e:.*?\n    fee: 100\b') { throw 'woodworking.yml lumber_e 이용료 치환 실패' }
                }
                Write-Text (Join-Path $coreData $f) $text
            }
            # crafting(제작 CraftingPhases): 생산 1초, 확률을 결정적으로 바꾼다. 제작 브랜치(crafting.yml 있음)에서만 돈다.
            if ($phase -in 'crafting', 'workbench-scene') {
                $craftYml = Join-Path $res 'crafting.yml'
                if (-not (Test-Path $craftYml)) { throw 'crafting.yml이 없습니다: 제작 기능이 있는 브랜치에서 실행하세요.' }
                $text = [System.IO.File]::ReadAllText($craftYml, [System.Text.Encoding]::UTF8)
                $text = $text -replace '(?m)^(\s+seconds: )\d+(\.\d+)?\b', '${1}1'
                foreach ($set in @(
                        @('axe_e', 'success-rate', '100'),
                        @('pickaxe_e', 'success-rate', '0'), @('pickaxe_e', 'failure-unit-destroy', '0'), @('pickaxe_e', 'failure-consume', '0'),
                        @('rod_e', 'success-rate', '0'), @('rod_e', 'failure-unit-destroy', '0'), @('rod_e', 'failure-consume', '0'),
                        @('sickle_e', 'success-rate', '0'), @('sickle_e', 'failure-unit-destroy', '0'), @('sickle_e', 'failure-consume', '100'),
                        # 쌓인 도면 공간 확인(CR-split-space): 결과물이 여러 개 쌓이는 유일한 도면 레시피. 준2급 승급 대신 3급 해금으로 연다.
                        @('lockpick_old', 'unlock', 'grade_3', '[a-z_0-9]+'), @('lockpick_old', 'success-rate', '0'),
                        @('lockpick_old', 'failure-unit-destroy', '0'), @('lockpick_old', 'failure-consume', '0'))) {
                    $text = if ($set.Count -gt 3) { Set-RecipeValue $text $set[0] $set[1] $set[2] $set[3] } else { Set-RecipeValue $text $set[0] $set[1] $set[2] }
                }
                Write-Text (Join-Path $coreData 'crafting.yml') $text
            }
            $bench = [System.IO.File]::ReadAllText((Join-Path $res 'workbench.yml'), [System.Text.Encoding]::UTF8)
            $bench = $bench -replace '(?s)(woodworking_basic:.*?blocks: )\[\]', '${1}["world,3,-60,3"]'
            # 맵에 놓고 등록하는 작업대(BenchPlacePhases): 지점 ID만 적어 두고 시험 안에서 /shkmap setblock으로 등록한다.
            foreach ($id in @('recycling_bench', 'smelting_furnace', 'cooking_cutting_board')) {
                $placed = "(?s)(\n  ${id}:.*?blocks: )\[\]"
                if ($bench -notmatch $placed) { throw "workbench.yml 치환 실패: $id" }
                $bench = $bench -replace $placed, ('${1}[{ref: wb_' + $id + '}]')
            }
            if ($phase -eq 'load-workbench') {
                # 부하 시험은 여러 봇이 블록 없이 같은 작업대를 함께 연다.
                $bench = $bench -replace '(?s)(\n  woodworking_basic:.*?max-users: )1\b', '${1}0'
            }
            # 레시피 페이지 검증: 제련 전체 레시피 화면을 2칸으로 줄인다.
            $smeltingList = '(list: \{)(back: [^\n]*workbench_smelting_list)'
            if ($bench -notmatch $smeltingList) { throw 'workbench.yml 제련 목록 화면 치환 실패' }
            $bench = $bench -replace $smeltingList, '${1}recipes: [9, 10], ${2}'
            Write-Text (Join-Path $coreData 'workbench.yml') $bench
            $shop = Join-Path $Server 'plugins\UltimateShop\shops\shk_woodworking.yml'
            $shopMenu = Join-Path $Server 'plugins\UltimateShop\menus\shop_menu_templates\shk-woodworking-menu.yml'
            Write-FromRepo 'plugins/UltimateShop/shops/shk_woodworking.yml' $shop
            Write-FromRepo 'plugins/UltimateShop/menus/shop_menu_templates/shk-woodworking-menu.yml' $shopMenu
            # 낚시·농사와 같은 샌드박스 전용 치환: 서버 거래 횟수 가격식 → 고정가, 구매 한도 제거, 숨김 해제. 재고 상한은 3으로 줄인다.
            $shopText = [System.IO.File]::ReadAllText($shop, [System.Text.Encoding]::UTF8)
            $shopText = $shopText -replace "(?m)^(\s+amount: )'floor[^\r\n]*'", '${1}100'
            $shopText = $shopText -replace "(?m)^\s+buy-limits:\r?\n\s+global:[^\r\n]*\r?\n", ''
            $shopText = $shopText -replace '(?m)^(\s+secret-shop-items:) true', '$1 false'
            if ($phase -ne 'stack') { $shopText = $shopText -replace '(?m)^(\s+max:) 5000', '$1 3' }
            Write-Text $shop $shopText
            # 앞 단계(stack 등)가 남긴 서버 거래 횟수를 비운다. 재고 상한은 구매 누적(bought + max - initial)에 따라 움직여 상한 3 검증이 깨진다.
            $uses = Join-Path $Server 'plugins\UltimateShop\datas\global.yml'
            Remove-RtPath $uses
            # 시연 경로 연결 검증(ROUTE-smelting-flow): workbench 단계에서만 제련 상점도 같은 치환으로 설치한다.
            $smeltShop = Join-Path $Server 'plugins\UltimateShop\shops\shk_smelting.yml'
            $smeltMenu = Join-Path $Server 'plugins\UltimateShop\menus\shop_menu_templates\shk-smelting-menu.yml'
            if ($phase -eq 'workbench') {
                Write-FromRepo 'plugins/UltimateShop/shops/shk_smelting.yml' $smeltShop
                Write-FromRepo 'plugins/UltimateShop/menus/shop_menu_templates/shk-smelting-menu.yml' $smeltMenu
                $smeltText = [System.IO.File]::ReadAllText($smeltShop, [System.Text.Encoding]::UTF8)
                $smeltText = $smeltText -replace "(?m)^(\s+amount: )'floor[^\r\n]*'", '${1}100'
                $smeltText = $smeltText -replace "(?m)^\s+buy-limits:\r?\n\s+global:[^\r\n]*\r?\n", ''
                $smeltText = $smeltText -replace '(?m)^(\s+secret-shop-items:) true', '$1 false'
                Write-Text $smeltShop $smeltText
            }
            $kiosk = Join-Path $Server 'plugins\UltimateShop\shops\shk_kiosk.yml'
            $kioskMenu = Join-Path $Server 'plugins\UltimateShop\menus\shop_menu_templates\shk-kiosk-menu.yml'
            if ($phase -eq 'workbench-scene') {
                Install-Glyphwork
                # PlayedScreenPhases: 생수를 파는 매점, 전당포 화면, 전문 슬롯과 창고 확장 비용, 메뉴의 잔액 표시
                Write-FromRepo 'plugins/UltimateShop/shops/shk_kiosk.yml' $kiosk
                Write-FromRepo 'plugins/UltimateShop/menus/shop_menu_templates/shk-kiosk-menu.yml' $kioskMenu
                Write-Text $kiosk ([System.IO.File]::ReadAllText($kiosk, [System.Text.Encoding]::UTF8) -replace '(?m)^(\s+secret-shop-items:) true', '$1 false')
                Write-CoreConfig $coreUrl -Extra ("pawnshop:`n  enabled: true`n  screen: glyphwork`n  glyphwork-menu: shk-pawnshop`n" +
                    "storage:`n  first-row-price: 30000`n  expansion-credits: [1200, 1700, 2200, 2700, 3200]")
                $coreConfig = Join-Path $coreData 'config.yml'
                Write-Text $coreConfig ([System.IO.File]::ReadAllText($coreConfig, [System.Text.Encoding]::UTF8) -replace '(?m)^(      maximum: 9)',
                    "`$1`n      expansion-credits: [1500, 2100, 2100, 2100, 2100, 2100]")
                $expansions = Join-Path $Server 'plugins\PlaceholderAPI\expansions'
                New-Item -ItemType Directory -Force $expansions | Out-Null
                Copy-Item (Join-Path $ServerRepo 'plugins\PlaceholderAPI\expansions\Expansion-vault.jar') $expansions -Force
                # 도축장 입장 단추(MenuButtonPhases): 샌드박스 우리 하나. 퇴장 0,-60,0 / 닭 우리 (10,-60,10)
                $skin = [System.IO.File]::ReadAllText((Join-Path $res 'skinning.yml'), [System.Text.Encoding]::UTF8)
                if ($skin -notmatch '(?m)^pens: \[\]') { throw 'skinning.yml에 pens: [] 줄이 없습니다 (샌드박스 우리 치환 실패)' }
                Write-Text (Join-Path $coreData 'skinning.yml') ($skin -replace '(?m)^pens: \[\]',
                    "pens:`n  - {id: chicken-1, animal: chicken, world: world, spawn: [10, -60, 10], spread: 3, entry: [10, -60, 4, 0], exit: [0, -60, 0]}")
                # 화면은 서버 저장소의 메뉴가 그린다. 아직 없는 브랜치에서는 값만 보이는 메뉴로 열고 닫기를 본다.
                $menu = Join-Path $Server 'plugins\Glyphwork\menus\shk-workbench.yml'
                if (-not (Test-Path $menu)) {
                    Write-Text $menu (@('title: " "', 'width: 248', 'height: 224', 'font: vanilla', 'elements:',
                            '  - {type: label, x: 8, y: 8, text: "%shkworkbench_recipe_name% %shkworkbench_state% %shkworkbench_progress%"}',
                            '  - {type: label, x: 8, y: 20, text: "%shkworkbench_block% %shkworkbench_gained%"}') -join "`n")
                }
            }
            try { Invoke-Phase $phase } finally {
                if ($phase -eq 'workbench-scene') { Uninstall-Glyphwork; Remove-RtPath @($kiosk, $kioskMenu); Write-CoreConfig $coreUrl }
                Remove-RtPath $uses
                if ($phase -eq 'stack') { Write-CoreConfig $coreUrl }
                foreach ($f in @('woodworking.yml', 'smelting.yml', 'recycling.yml', 'workbench.yml', 'crafting.yml', 'skinning.yml')) {
                    Remove-RtPath (Join-Path $coreData $f)
                }
                Remove-RtPath @($shop, $shopMenu, $smeltShop, $smeltMenu)
                foreach ($jar in $extras) {
                    $path = Join-Path $Server "plugins\$jar"
                    for ($i = 0; $i -lt 30 -and (Test-Path $path); $i++) {
                        Remove-RtPath $path
                        if (Test-Path $path) { Start-Sleep -Seconds 2 }
                    }
                }
            }
        }
        { $_ -in 'bus', 'taxi-train' } {
            # 교통 요금의 국고 몫은 배포 기본 config.yml과 같게 둔다
            Write-CoreConfig $coreUrl 30 "treasury:`n  revenue-percent:`n    TRANSIT_RIDE: 50`n    TRANSIT_TICKET: 50`n"
            if ($phase -eq 'taxi-train') {
                # VIP 택시의 도로 블록(customblock:road_*)이 쓰는 기본 팩의 템플릿과 블록 상태 배치
                foreach ($pack in @('default', 'internal')) {
                    robocopy (Join-Path $ServerRepo "plugins\CraftEngine\resources\$pack") `
                        (Join-Path $Server "plugins\CraftEngine\resources\$pack") /MIR /NFL /NDL /NJH /NJS /NP | Out-Null
                }
                Invoke-Phase $phase
                continue
            }
            Copy-Item (Join-Path $Server 'plugins-extra\PlaceholderAPI-2.12.3.jar') (Join-Path $Server 'plugins\PlaceholderAPI-2.12.3.jar') -Force
            # 기존 설치 갱신 (rep-pc-apply 2절): 옛 transit.yml은 이름을 바꿔 치우고, 옛 지점이 든 locations.yml은 그대로 두고 켠다.
            New-Item -ItemType Directory -Force $coreData | Out-Null
            $transitYml = Join-Path $coreData 'transit.yml'
            if (Test-Path $transitYml) { Move-RtFile $transitYml (Join-Path $coreData 'transit-old.yml') }
            $places = [System.IO.File]::ReadAllText((Join-Path $PSScriptRoot '..\..\plugin\src\main\resources\locations.yml'), [System.Text.Encoding]::UTF8)
            if ($places -notmatch '(?m)^points: \{\}') { throw 'locations.yml에 points: {} 줄이 없습니다 (옛 지점 치환 실패)' }
            $old = @(
                "  train_plaza: {world: world, x: 0.5, y: -60, z: 46.5, note: '옛 광장역'}",
                "  taxi_plaza: {world: world, x: 24.5, y: -60, z: 36.5, note: '옛 택시 승강장'}",
                "  bus_lumberyard: {world: world, x: 0.5, y: -60, z: 24.5, note: '옛 버스 정류장'}",
                "  train_lumberyard: {world: world, x: 0.5, y: -60, z: 10.5, note: '옛 벌목장역'}") -join "`n"
            Write-Text (Join-Path $coreData 'locations.yml') ($places -replace '(?m)^points: \{\}', "points:`n$old")
            Invoke-Phase $phase
        }
        'taxi-map' {
            # 택시 약도 (TRANSIT-REQ-071): 실제 Glyphwork로 화면을 연다. 설정과 그림은 ItemsBranch, 저장소에 없는 글꼴 파일은 서버 폴더에서 읽는다.
            # 앞 단계가 등록한 정류장이 시험 약도 범위 밖이면 목록 화면이 열리므로 지점을 비우고 시작한다.
            Copy-Item (Join-Path $PSScriptRoot '..\..\plugin\src\main\resources\locations.yml') (Join-Path $coreData 'locations.yml') -Force
            Install-Glyphwork
            try { Invoke-Phase $phase } finally { Uninstall-Glyphwork }
        }
        { $_ -in 'slaughter', 'load-slaughter' } {
            # 도축장 (slaughter.md 8.2): MythicMobs 동물(서버 저장소 mobs/slaughter)과 샌드박스 전용 우리 4개. 제한시간 12초, 완료 대기 1초.
            # 평지 월드(y=-61 바닥)의 스폰 근처에 둔다: 퇴장 0,-60,0 / 닭 우리 (10,-60,10)·(-10,-60,10) / 돼지 우리 (10,-60,-10) / 소 우리 (-10,-60,-10).
            $skinningYml = Join-Path $coreData 'skinning.yml'
            $skin = [System.IO.File]::ReadAllText((Join-Path $PSScriptRoot '..\..\plugin\src\main\resources\skinning.yml'), [System.Text.Encoding]::UTF8)
            $skin = $skin -replace 'seconds: 300, complete-delay-seconds: 3', 'seconds: 12, complete-delay-seconds: 1'
            $pens = @(
                '  - {id: chicken-1, animal: chicken, world: world, spawn: [10, -60, 10], spread: 3, entry: [10, -60, 4, 0], exit: [0, -60, 0]}',
                '  - {id: chicken-2, animal: chicken, world: world, spawn: [-10, -60, 10], spread: 3, entry: [-10, -60, 4, 0], exit: [0, -60, 0]}',
                '  - {id: pig-1, animal: pig, world: world, spawn: [10, -60, -10], spread: 3, entry: [10, -60, -4, 180], exit: [0, -60, 0]}') -join "`n"
            if ($skin -notmatch '(?m)^pens: \[\]') { throw 'skinning.yml에 pens: [] 줄이 없습니다 (샌드박스 우리 치환 실패)' }
            $skin = $skin -replace '(?m)^pens: \[\]', "pens:`n$pens"
            Write-Text $skinningYml $skin
            # 시연 경로 연결 검증(ROUTE-slaughter-flow): 고기 상점을 다른 상점 단계와 같은 샌드박스 치환(고정가·구매 한도 제거·숨김 해제)으로 설치한다.
            $meatShop = Join-Path $Server 'plugins\UltimateShop\shops\shk_slaughter.yml'
            $meatMenu = Join-Path $Server 'plugins\UltimateShop\menus\shop_menu_templates\shk-slaughter-menu.yml'
            Write-FromRepo 'plugins/UltimateShop/shops/shk_slaughter.yml' $meatShop
            Write-FromRepo 'plugins/UltimateShop/menus/shop_menu_templates/shk-slaughter-menu.yml' $meatMenu
            $meatText = [System.IO.File]::ReadAllText($meatShop, [System.Text.Encoding]::UTF8)
            $meatText = $meatText -replace "(?m)^(\s+amount: )'floor[^\r\n]*'", '${1}100'
            $meatText = $meatText -replace "(?m)^\s+buy-limits:\r?\n\s+global:[^\r\n]*\r?\n", ''
            $meatText = $meatText -replace '(?m)^(\s+secret-shop-items:) true', '$1 false'
            Write-Text $meatShop $meatText
            # 도축 HUD 값(%shktown_slaughter_*%)이 PlaceholderAPI로 실제 나오는지 확인한다 (QA L4-16: 아이템 로드 뒤 연결 누락)
            $extras = @('PlaceholderAPI-2.12.3.jar')
            foreach ($jar in $extras) { Copy-Item (Join-Path $Server "plugins-extra\$jar") (Join-Path $Server "plugins\$jar") -Force }
            try { Invoke-Phase $phase } finally {
                Remove-RtPath @($skinningYml, $meatShop, $meatMenu)
                foreach ($jar in $extras) {
                    $path = Join-Path $Server "plugins\$jar"
                    for ($i = 0; $i -lt 30 -and (Test-Path $path); $i++) {
                        Remove-RtPath $path
                        if (Test-Path $path) { Start-Sleep -Seconds 2 }
                    }
                }
            }
        }
        { $_ -in 'shop-stock', 'shop-stock-legacy', 'load' } {
            # Core에 통합한 재고 상점·시세 이력. 실제 가격식을 쓰고 재고 상한만 60으로 줄인다. 이력 주기 1분.
            $extras = @('PlaceholderAPI-2.12.3.jar')
            if ($phase -eq 'shop-stock-legacy') {
                if (-not $ShopStockJar) { throw 'shop-stock-legacy 단계는 -ShopStockJar가 필요합니다' }
                $extras += 'SHKShopStock.jar'
            }
            foreach ($jar in $extras) { Copy-Item (Join-Path $Server "plugins-extra\$jar") (Join-Path $Server "plugins\$jar") -Force }
            $shop = Join-Path $Server 'plugins\UltimateShop\shops\shk_woodworking.yml'
            $shopMenu = Join-Path $Server 'plugins\UltimateShop\menus\shop_menu_templates\shk-woodworking-menu.yml'
            $uses = Join-Path $Server 'plugins\UltimateShop\datas\global.yml'
            Write-FromRepo 'plugins/UltimateShop/shops/shk_woodworking.yml' $shop
            Write-FromRepo 'plugins/UltimateShop/menus/shop_menu_templates/shk-woodworking-menu.yml' $shopMenu
            $shopText = [System.IO.File]::ReadAllText($shop, [System.Text.Encoding]::UTF8)
            $shopText = $shopText -replace '(?m)^(\s+secret-shop-items:) true', '$1 false'
            $shopText = $shopText -replace '(?m)^(\s+max:) 5000', '$1 60'
            Write-Text $shop $shopText
            # 돈 + 재료(price-mode ALL) 상품의 부족 판정(SS-buyblock-cost): 고기 조리 상점을 숨김만 풀어 설치한다.
            $cookShop = Join-Path $Server 'plugins\UltimateShop\shops\shk_slaughter_cooking.yml'
            $cookMenu = Join-Path $Server 'plugins\UltimateShop\menus\shop_menu_templates\shk-slaughter-cooking-menu.yml'
            Write-FromRepo 'plugins/UltimateShop/shops/shk_slaughter_cooking.yml' $cookShop
            Write-FromRepo 'plugins/UltimateShop/menus/shop_menu_templates/shk-slaughter-cooking-menu.yml' $cookMenu
            $cookText = [System.IO.File]::ReadAllText($cookShop, [System.Text.Encoding]::UTF8)
            Write-Text $cookShop ($cookText -replace '(?m)^(\s+secret-shop-items:) true', '$1 false')
            # 샌드박스 서버 거래 횟수와 이력을 비우고 시작한다.
            Remove-RtPath $uses
            Invoke-CoreSql 'DROP TABLE IF EXISTS shop_price_history, shop_price_history_off;'
            if ($phase -eq 'shop-stock') {
                $schema = [System.IO.File]::ReadAllText((Join-Path $PSScriptRoot '..\..\plugin\src\main\resources\db\shop_price_history.sql'))
                $base = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds() - 86400000
                $seed = (0..20 | ForEach-Object { "('shk_woodworking','A',8000,7200,10,$($base + 30000 * $_))" }) -join ','
                Invoke-CoreSql "$schema;`nINSERT INTO shop_price_history VALUES $seed;"
            }
            Write-CoreConfig $coreUrl 30 "market:`n  history:`n    interval-minutes: 1"
            try { Invoke-Phase $phase } finally {
                Write-CoreConfig $coreUrl
                Remove-RtPath @($shop, $shopMenu, $uses, $cookShop, $cookMenu)
                foreach ($jar in $extras) {
                    $path = Join-Path $Server "plugins\$jar"
                    for ($i = 0; $i -lt 30 -and (Test-Path $path); $i++) {
                        Remove-RtPath $path
                        if (Test-Path $path) { Start-Sleep -Seconds 2 }
                    }
                }
            }
        }
        { $_ -in 'health', 'health-stop', 'after-health-stop', 'medical', 'medical-crash', 'after-medical-crash' } {
            # 공통 체력(T-CORE-030)·119(medical.md): %shktown_health_*% 확인에 PlaceholderAPI만 이 단계에서 넣는다. 설정은 JAR 기본값.
            $papi = Join-Path $Server 'plugins\PlaceholderAPI-2.12.3.jar'
            Copy-Item (Join-Path $Server 'plugins-extra\PlaceholderAPI-2.12.3.jar') $papi -Force
            # 메뉴가 잔액 비교에 쓰는 %vault_eco_balance% 확장 (MONEY-balance-text)
            $expansions = Join-Path $Server 'plugins\PlaceholderAPI\expansions'
            New-Item -ItemType Directory -Force $expansions | Out-Null
            Copy-Item (Join-Path $ServerRepo 'plugins\PlaceholderAPI\expansions\Expansion-vault.jar') $expansions -Force
            try { Invoke-Phase $phase } finally {
                for ($i = 0; $i -lt 30 -and (Test-Path $papi); $i++) {
                    Remove-RtPath $papi
                    if (Test-Path $papi) { Start-Sleep -Seconds 2 }
                }
            }
        }
        { $_ -in 'equipment', 'after-equipment', 'look', 'after-look' } {
            # 경찰 장비 말고는 장비 품목이 기획 대기다. 있는 아이템을 이 샌드박스의 equipment.yml에만 장비로 적는다.
            Copy-Item (Join-Path $Server 'plugins-extra\PlaceholderAPI-2.12.3.jar') (Join-Path $Server 'plugins\PlaceholderAPI-2.12.3.jar') -Force
            $equipYml = Join-Path $coreData 'equipment.yml'
            $text = [System.IO.File]::ReadAllText((Join-Path $PSScriptRoot '..\..\plugin\src\main\resources\equipment.yml'), [System.Text.Encoding]::UTF8)
            $items = @(
                'items:'
                "  'shktown:woodworking_lumber_d': {slots: [head], category: clothing, buffs: {max_health: 10}}"
                "  'shktown:woodworking_lumber_c': {slots: [outer, top], category: clothing, buffs: {max_health: 20}}"
                "  'shktown:log_a': {slots: [top], category: clothing, look: shirt}"
                "  'shktown:facility_hardtack': {slots: [eyes, nose, mouth], category: clothing, look: mask, buffs: {max_health: 5}}"
                "  'shktown:log_e': {slots: [eyes], category: accessory}"
                "  'shktown:woodworking_lumber_e': {slots: [ring], category: accessory, wedding: true}"
                "  'shktown:police_uniform_head': {slots: [head], category: clothing, buffs: {max_health: 5}}"
                "  'shktown:log_b': {slots: [waist], category: clothing, buffs: {max_health: -8, speed: -0.01, sneak_speed: 20, breath: 100, back_speed: 20, climb_speed: 30, swim_speed: 20, fall_guard: 50, save_hunger: 50, damage_fist: 3, knockback: 50}}"
            ) -join "`n"
            $changes = [ordered]@{
                $EquipItems = "$items`n"
                '(?m)^revive-item: .*$' = "revive-item: 'shktown:log_d'"
            }
            foreach ($change in $changes.GetEnumerator()) {
                if ($text -notmatch $change.Key) { throw "equipment.yml 치환 실패: $($change.Key)" }
                $text = $text -replace $change.Key, $change.Value
            }
            Write-Text $equipYml $text
            # 인첸트 시험은 개조의 확률을 바꿔 가며 다시 읽는다. 끝나면 배포 기본값으로 돌아간다.
            try { Invoke-Phase $phase } finally { Remove-RtPath $equipYml; Remove-RtPath (Join-Path $coreData 'enchant-mod.yml') }
        }
        'police' {
            # 배포 기본 설정에 본부 시설 한 곳과 짧은 접속 종료 유예만 더한다. 지점은 시험이 /shkmap으로 등록한다.
            Copy-Item (Join-Path $Server 'plugins-extra\PlaceholderAPI-2.12.3.jar') (Join-Path $Server 'plugins\PlaceholderAPI-2.12.3.jar') -Force
            $civilYml = Join-Path $coreData 'civil-service.yml'
            $text = [System.IO.File]::ReadAllText((Join-Path $PSScriptRoot '..\..\plugin\src\main\resources\civil-service.yml'), [System.Text.Encoding]::UTF8)
            if ($text -notmatch '(?m)^    facilities: \[\]') { throw 'civil-service.yml 치환 실패: facilities' }
            $text = $text -replace '(?m)^    facilities: \[\]', "    facilities:`n      - {ref: police_hq, name: '본부', kind: hq}"
            $text = $text -replace 'disconnect-grace-minutes: 5', 'disconnect-grace-minutes: 1'
            Remove-RtPath (Join-Path $coreData 'equipment.yml')
            Write-Text $civilYml $text
            try { Invoke-Phase $phase } finally { Remove-RtPath $civilYml }
        }
        'profile' {
            # 상대 프로필 창: 거래 신청까지 보려고 AxTrade를 이 단계에서만 넣는다. 설정은 ItemsBranch 값에서
            # AxTrade 자체의 웅크리고 우클릭 신청만 끈다. 켜 두면 같은 동작을 AxTrade가 먼저 가져간다.
            $axTrade = 'plugins\AxTrade-1.28.2.jar'
            Copy-Item (Join-Path $Server 'plugins-extra\PlaceholderAPI-2.12.3.jar') (Join-Path $Server 'plugins\PlaceholderAPI-2.12.3.jar') -Force
            Copy-Item (Join-Path $ServerRepo $axTrade) (Join-Path $Server $axTrade) -Force
            $axConfig = git -C $ServerRepo show "${ItemsBranch}:plugins/AxTrade/config.yml" | Out-String
            if ($axConfig -notmatch 'shift-click-send-request:') { throw 'AxTrade config.yml에 shift-click-send-request가 없습니다' }
            Write-Text (Join-Path $Server 'plugins\AxTrade\config.yml') ($axConfig -replace 'shift-click-send-request: true', 'shift-click-send-request: false')
            Write-FromRepo 'plugins/AxTrade/lang.yml' (Join-Path $Server 'plugins\AxTrade\lang.yml') # 한국어 신청 글
            Write-CoreConfig $coreUrl -Extra "ui:`n  transfer-menu: 'shk-transfer'`n  phone-menu: 'shk-phone'`ntheft:`n  enabled: true"
            Write-Text (Join-Path $coreData 'theft-sites.yml') "vending: ['world,3,-60,5']`n"
            $benchYml = Join-Path $coreData 'workbench.yml'
            $bench = [System.IO.File]::ReadAllText((Join-Path $PSScriptRoot '..\..\plugin\src\main\resources\workbench.yml'), [System.Text.Encoding]::UTF8)
            foreach ($place in @(@('woodworking_basic', 3), @('cooking_cutting_board', 7))) {
                $empty = "(?s)(\n  $($place[0]):.*?blocks: )\[\]"
                if ($bench -notmatch $empty) { throw "workbench.yml 치환 실패: $($place[0])" }
                $bench = $bench -replace $empty, ('${1}["world,3,-60,' + $place[1] + '"]')
            }
            Write-Text $benchYml $bench
            try { Invoke-Phase $phase } finally {
                Remove-RtPath (Join-Path $coreData 'theft-sites.yml'); Remove-RtPath $benchYml
                Write-CoreConfig $coreUrl
                Remove-RtPath (Join-Path $Server $axTrade); Remove-RtPath (Join-Path $Server 'plugins\AxTrade')
            }
        }
        'clicks' {
            # 사람과 NPC 우클릭: GSit와 Citizens를 이 단계에서만 넣는다. GSit 설정은 서버 저장소가 추적하지 않아 작업 트리 값을 쓴다
            $extra = @('GSit-3.8.0.jar', 'Citizens-2.0.44-b4269.jar')
            foreach ($jar in $extra) { Copy-Item (Join-Path $ServerRepo "plugins\$jar") (Join-Path $Server "plugins\$jar") -Force }
            New-Item -ItemType Directory -Force (Join-Path $Server 'plugins\GSit') | Out-Null
            Copy-Item (Join-Path $ServerRepo 'plugins\GSit\config.yml') (Join-Path $Server 'plugins\GSit\config.yml') -Force
            try { Invoke-Phase $phase } finally {
                foreach ($name in $extra + 'GSit', 'Citizens') { Remove-RtPath (Join-Path $Server "plugins\$name") }
            }
        }
        'deposit-fail' {
            # D-005 F 입금 실패 주입(T-CORE-021): 전당포는 기본 꺼짐이라 이 단계에서만 켠다.
            Write-CoreConfig $coreUrl 30 "pawnshop:`n  enabled: true"
            try { Invoke-Phase $phase } finally { Write-CoreConfig $coreUrl }
        }
        'load-service' {
            # 알파 직전 부하(T-CORE-005): 전당포 대리 감정과 시청 물품 주문은 기본 꺼짐이라 이 단계에서만 켠다. 시청 주문은 공무원(clerk)만 한다.
            # 시청 상점은 products가 있어야 켜지므로 기본 config.yml의 cityhall 구간을 그대로 쓰고 상점 사용·주문자만 바꾼다.
            # 감정 국고 귀속은 25565 설정과 같은 60%(기본 config.yml은 0%라 국고 증가를 볼 수 없다).
            $defaults = [System.IO.File]::ReadAllText((Join-Path $PSScriptRoot '..\..\plugin\src\main\resources\config.yml'), [System.Text.Encoding]::UTF8)
            $cityhall = [regex]::Match($defaults, '(?ms)^cityhall:.*?(?=^[A-Za-z]|\z)').Value
            $cityhall = $cityhall -replace '(?m)^(  shop:\r?\n    )enabled: false', '$1enabled: true' -replace '(?m)^(    orderers:) \[mayor\]', '$1 [clerk]'
            if ($cityhall -notmatch '(?m)^    enabled: true' -or $cityhall -notmatch '(?m)^    orderers: \[clerk\]') { throw 'config.yml cityhall.shop 구간을 바꾸지 못했다(형식 변경?)' }
            Write-CoreConfig $coreUrl 30 "pawnshop:`n  enabled: true`ntreasury:`n  revenue-percent:`n    PAWN_APPRAISAL: 60`n$cityhall"
            try { Invoke-Phase $phase } finally { Write-CoreConfig $coreUrl }
        }
        'load-facility' {
            # L-1 알바 급여(QA.md 3-2): 자리는 동시에 1명이라 봇 수만큼 자리를 더 만든다(서 있는 곳에서 근무).
            $count = ($LoadPlayers | Measure-Object -Maximum).Maximum
            $seats = (0..($count - 1) | ForEach-Object { "    ld$($_): {name: 'load $_'}" }) -join "`n"
            Write-CoreConfig $coreUrl 30 "parttime:`n  seats:`n$seats"
            try { Invoke-Phase $phase } finally { Write-CoreConfig $coreUrl }
        }
        'nodb' {
            Write-CoreConfig ''
            Invoke-Phase $phase
            Write-CoreConfig $coreUrl
        }
        'g2-version' {
            Add-Type -AssemblyName System.IO.Compression.FileSystem
            Copy-Item $shopJar (Join-Path $Work 'UltimateShop.jar.bak') -Force
            $zip = [System.IO.Compression.ZipFile]::Open($shopJar, 'Update')
            try {
                $entry = $zip.GetEntry('plugin.yml')
                $reader = New-Object System.IO.StreamReader($entry.Open(), [System.Text.Encoding]::UTF8)
                $yml = $reader.ReadToEnd(); $reader.Close()
                $entry.Delete()
                $writer = New-Object System.IO.StreamWriter($zip.CreateEntry('plugin.yml').Open(), $Utf8)
                $writer.Write(($yml -replace "version: '5.4.0'", "version: '5.4.0-s8'")); $writer.Close()
            } finally { $zip.Dispose() }
            Invoke-Phase $phase
            Copy-Item (Join-Path $Work 'UltimateShop.jar.bak') $shopJar -Force
        }
        'g2-novault' {
            # MeowEco를 빼고 기동: Vault 경제 서비스 없음 (MARKET-DEC-007 시작 실패 조건)
            $ecoJar = Join-Path (Join-Path $Server 'plugins') $EcoJarName
            $off = Join-Path $Work 'meoweco.jar.off'
            # 앞 단계의 java 프로세스가 jar를 잠시 잡고 있을 수 있어 옮겨질 때까지 재시도하고, 끝내 못 옮기면 단계를 실행하지 않는다.
            for ($i = 0; $i -lt 30 -and (Test-Path $ecoJar); $i++) {
                Move-RtFile $ecoJar $off
                if (Test-Path $ecoJar) { Start-Sleep -Seconds 2 }
            }
            if (Test-Path $ecoJar) { throw "MeowEco jar를 옮기지 못해 g2-novault를 실행할 수 없습니다" }
            try { Invoke-Phase $phase } finally {
                for ($i = 0; $i -lt 30 -and (Test-Path $off); $i++) {
                    Move-RtFile $off $ecoJar
                    if (Test-Path $off) { Start-Sleep -Seconds 2 }
                }
            }
        }
        default { Invoke-Phase $phase }
    }
}
if ([System.IO.Directory]::Exists($OverlayState)) {
    # 앞 실행이 원복하지 못한 오버레이. 이어 쓰는 샌드박스면 되돌리고, 새로 만든 샌드박스면 기록만 버린다.
    if ($Reuse) { Restore-Overlay } else { Remove-RtPath $OverlayState -Recurse }
}
if ($Overlay) { Add-Overlay }
foreach ($phase in $Phases) {
    if ($Halt) { Invoke-Phase $phase; continue }
    try { Invoke-PhaseStep $phase }
    catch {
        if ($CurrentProcess -and -not $CurrentProcess.HasExited) { throw }
        $Halt = 'ENV_BLOCKED'
        Add-PhaseStatus $phase 'ENV_BLOCKED' "단계 준비·복원 중 오류: $($_.Exception.Message)"
        Write-Host "[RT] $phase ENV_BLOCKED: $($_.Exception.Message)"
    }
    if (-not ($PhaseStatus | Where-Object { $_.phase -eq $phase })) { Add-PhaseStatus $phase 'NOT_RUN' '실행되지 않음 (위 로그 참고)' }
}
} catch {
    Stop-Run 'NOT_RUN' "실행기 준비·실행 오류: $($_.Exception.Message)" $Phases
} finally {
    # 이 실행기가 띄운 서버(PID 기록)만 종료한다. 다른 java 프로세스는 건드리지 않는다.
    if ($CurrentProcess -and -not $CurrentProcess.HasExited) {
        Write-Host "[RT] 실행기 종료: 이 실행이 띄운 서버 pid $($CurrentProcess.Id) 종료"
        Stop-ServerTree $CurrentProcess
    }
    if ($Overlay) {
        try { Restore-Overlay } catch { Write-Host "[RT] 오버레이 원복 실패 (다음 -Reuse 실행이 다시 시도): $($_.Exception.Message)" }
    }
    Remove-RunnerLock
}
Write-Summary
$statuses = @($PhaseStatus | ForEach-Object { $_.status })
if ($statuses -contains 'FAIL') { exit 1 }
if (@($statuses | Where-Object { $_ -notin 'PASS', 'HOLD' }).Count -gt 0) { exit 2 }
Write-Host '[RT] 완료: 모든 단계 PASS (UNVERIFIED·DEVELOPER 항목은 위 단계 요약 참고)'
