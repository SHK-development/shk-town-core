<#
SHK TOWN 런타임 통합 검증 실행기 (Windows PowerShell 5.1). 실행 방법과 검증 정책은 docs/RUNTIME_TESTS.md.

격리 샌드박스(경로에 runtime-tests-sandbox 포함, localhost 전용, 오프라인 모드)와 전용 MySQL 8.4 컨테이너(shk-rt-*)를 만들고,
RuntimeProbe 단계를 순서대로 실행한다. 운영 서버·운영 DB·servers/ 아래 파일에는 쓰지 않는다 (jar·라이브러리는 복사만,
서버 저장소는 git archive로 커밋된 내용만 읽는다. 예외: .gitignore로 제외된 벌목 아이템 정의 logging.yml 읽기 전용 복사).

사용 예 (plugins/shk-town 에서):
  powershell -ExecutionPolicy Bypass -File tools\runtime-tests\run.ps1                 # 운영과 같은 MeowEco SQLite
  powershell -ExecutionPolicy Bypass -File tools\runtime-tests\run.ps1 -Phases main,after-halt -SkipBuild
  powershell -ExecutionPolicy Bypass -File tools\runtime-tests\run.ps1 -Eco mysql      # 경제 저장소 변경 시에만
  powershell -ExecutionPolicy Bypass -File tools\runtime-tests\run.ps1 -Cleanup
결과: 콘솔에 단계별 요약. 실패(FAIL)·결과 없음 단계만 <Work>\results\<Eco>\<단계>.json·.log로 남긴다 (비밀번호 제거).
#>
param(
    [ValidateSet('mysql', 'sqlite')][string]$Eco = 'sqlite',
    [string[]]$Phases = @('main', 'after-halt', 'crash', 'after-crash', 'promo-crash-a', 'after-promo-crash-a', 'promo-crash-b', 'after-promo-crash-b', 'trip-pending', 'after-trip', 'variant', 'nodb', 'g2-version', 'g2-novault', 'g2-runtime', 'econ-race', 'after-econ-race', 'shutdown-drain', 'after-shutdown-drain', 'shutdown-timeout-b', 'after-shutdown-timeout-b', 'shutdown-timeout-a', 'after-shutdown-timeout-a', 'badjob'),
    [string]$Work = (Join-Path $env:TEMP 'runtime-tests-sandbox'),
    [string]$ServerRepo = (Resolve-Path (Join-Path $PSScriptRoot '..\..\..\..\servers\shk-town-server')).Path,
    [string]$ItemsBranch = 'main',
    # 구 SHKShopStock jar. shop-stock-legacy 단계(Core 통합본과의 중복 활성화 방지)에 필요하다.
    [string]$ShopStockJar = '',
    [int]$PhaseTimeoutMinutes = 30,
    [switch]$SkipBuild,
    [switch]$SetupOnly,
    [switch]$Cleanup
)
# 네이티브 명령(docker, git)의 stderr 경고가 PowerShell 5.1에서 종료 오류가 되지 않도록 Continue로 두고, 종료 코드를 직접 확인한다.
$ErrorActionPreference = 'Continue'
# -File 실행에서는 "a,b"가 문자열 하나로 들어오므로 쉼표로 나눈다.
$Phases = @($Phases | ForEach-Object { $_ -split ',' } | Where-Object { $_ })
$Core = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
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
}

function Remove-RuntimeContainers {
    foreach ($name in @($CoreContainer, $EcoContainer) + $LegacyContainers) {
        if (-not ($name.StartsWith('shk-rt-') -or $name.StartsWith('shk-s8-'))) { throw "격리 컨테이너 이름이 아님: $name" }
        $exists = docker ps -a --filter "name=^$name$" --format '{{.Names}}'
        if ($exists) { docker rm -f $name | Out-Null }
    }
}

if ($Cleanup) {
    Assert-Isolated
    Remove-RuntimeContainers
    if (Test-Path $Work) { Remove-RtPath $Work -Recurse; if (Test-Path $Work) { throw "샌드박스를 지우지 못했습니다: $Work" } }
    Write-Host "정리 완료: 컨테이너 $CoreContainer, $EcoContainer, $($LegacyContainers -join ', ') / $Work"
    return
}

Assert-Isolated
$Server = Join-Path $Work 'server'
$Results = Join-Path $Work "results\$Eco"
New-Item -ItemType Directory -Force $Work, $Results | Out-Null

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
    foreach ($jar in @('VaultUnlocked-2.20.3.jar', 'meoweco-paper-26.11.0.jar', 'craft-engine-paper-plugin-26.11.jar',
            'MythicMobsPremium-5.14.0.jar', 'UltimateShop-5.4.0.jar')) {
        Copy-Item (Join-Path $ServerRepo "plugins\$jar") (Join-Path $Server "plugins\$jar")
    }
    # 커밋된 CraftEngine 리소스(채광 7종 포함)와 MythicMobs 노드 설정만 가져온다.
    $archive = Join-Path $Work 'repo.tar'
    git -C $ServerRepo archive --format=tar -o $archive $ItemsBranch plugins/CraftEngine/resources/shktown plugins/MythicMobs
    # Git Bash의 GNU tar는 'C:' 경로를 원격 호스트로 읽어 실패하므로 Windows 기본 tar를 직접 쓴다.
    & (Join-Path $env:SystemRoot 'System32\tar.exe') -xf $archive -C $Server
    if ($LASTEXITCODE -ne 0) { throw "tar 풀기 실패 (exit $LASTEXITCODE)" }
    Remove-RtPath $archive
    # 벌목 아이템 정의는 서버 저장소 .gitignore로 제외되어 있어(커밋 이력 없음) 작업 트리 파일을 읽기 전용으로 복사한다.
    Copy-Item (Join-Path $ServerRepo 'plugins\CraftEngine\resources\shktown\configuration\items\logging.yml') `
        (Join-Path $Server 'plugins\CraftEngine\resources\shktown\configuration\items\logging.yml')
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
}

# 낚시 단계 준비 (S10): CustomFishing jar는 plugins-extra에 두고 낚시 단계에서만 plugins로 복사한다 (다른 단계는 CF 없이 실행).
# 낚시 아이템 정의는 샌드박스가 이미 있어도 매번 서버 저장소 $ItemsBranch의 커밋 내용으로 갱신한다.
New-Item -ItemType Directory -Force (Join-Path $Server 'plugins-extra') | Out-Null
Copy-Item (Join-Path $ServerRepo 'plugins\CustomFishing-2.3.28.jar') (Join-Path $Server 'plugins-extra\CustomFishing-2.3.28.jar') -Force
# 농사 단계 준비 (S11): CustomCrops jar도 같은 방식이다.
Copy-Item (Join-Path $ServerRepo 'plugins\CustomCrops-3.6.58.jar') (Join-Path $Server 'plugins-extra\CustomCrops-3.6.58.jar') -Force
# 작업대 단계 준비 (S16): PlaceholderAPI(외부 UI 연동·S14.5/S15 placeholder 확인)와 SHKShopStock도 같은 방식이다.
Copy-Item (Join-Path $ServerRepo 'plugins\PlaceholderAPI-2.12.3.jar') (Join-Path $Server 'plugins-extra\PlaceholderAPI-2.12.3.jar') -Force
# 지정하지 않으면 이전 실행이 남긴 구 플러그인을 지운다 (workbench 단계는 Core의 재고 상점을 확인해야 한다).
if ($ShopStockJar) { Copy-Item $ShopStockJar (Join-Path $Server 'plugins-extra\SHKShopStock.jar') -Force }
else { Remove-RtPath (Join-Path $Server 'plugins-extra\SHKShopStock.jar') }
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
$Extra
"@
}
Write-CoreConfig $coreUrl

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
if ($SkipBuild) {
    # 빌드를 건너뛰면 오래된 JAR로 검증하지 않도록 소스·리소스보다 새 JAR인지 확인한다.
    $newest = Get-ChildItem (Join-Path $Core 'core\src\main'), (Join-Path $Core 'plugin\src\main') -Recurse -File |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if ($newest.LastWriteTime -gt (Get-Item $pluginJar).LastWriteTime) {
        throw "JAR가 소스보다 오래되었습니다 ($($newest.Name)). -SkipBuild 없이 실행하세요."
    }
}
$jarHash = (Get-FileHash $pluginJar -Algorithm SHA1).Hash.ToLower()
Write-Host "[RT] SHKTown JAR: $(Split-Path $pluginJar -Leaf) sha1=$jarHash ($((Get-Item $pluginJar).LastWriteTime))"
Copy-Item $pluginJar (Join-Path $Server 'plugins\SHKTown.jar') -Force
Copy-Item (Join-Path $Core 'tools\runtime-tests\probe\build\libs\RuntimeProbe.jar') (Join-Path $Server 'plugins\RuntimeProbe.jar') -Force

if ($SetupOnly) {
    Write-Host "[RT] 구성만 완료: $Server"
    return
}

# ---------- 단계 실행 ----------
$FailedPhases = @()
# 실제로 서버를 띄운 단계. 준비 중 오류로 건너뛴 단계를 통과로 보지 않는다.
$RanPhases = @()
function Invoke-Phase([string]$Phase) {
    $data = Join-Path $Server 'plugins\RuntimeProbe'
    Write-Text (Join-Path $data 'phase.txt') $Phase
    Remove-RtPath (Join-Path $data 'done.txt')
    $info = New-Object System.Diagnostics.ProcessStartInfo
    $info.FileName = 'java'
    $info.Arguments = '-Xms1G -Xmx3G -Dfile.encoding=UTF-8 -jar purpur.jar --nogui'
    $info.WorkingDirectory = $Server
    $info.UseShellExecute = $false
    $info.RedirectStandardInput = $true
    $info.RedirectStandardOutput = $true
    $info.RedirectStandardError = $true
    $process = [System.Diagnostics.Process]::Start($info)
    $process.BeginOutputReadLine()
    $process.BeginErrorReadLine()
    Write-Host "[RT] $Eco/$Phase 시작 (pid $($process.Id))"
    $script:RanPhases += $Phase
    if (-not $process.WaitForExit($PhaseTimeoutMinutes * 60 * 1000)) {
        Write-Host "[RT] $Phase 시간 초과: 강제 종료"
        $process.Kill()
        $process.WaitForExit()
    }
    # 콘솔 요약이 기본이다. 실패(FAIL)가 있거나 결과 파일이 없는 단계만 결과·로그를 남긴다.
    $json = Join-Path $data "results\$Phase.json"
    $failed = $true
    if (Test-Path $json) {
        # PowerShell 5.1의 ConvertFrom-Json은 배열을 객체 하나로 내보내므로 @()로 감싸지 않는다 (파이프라인에서 펼쳐짐).
        $rows = Get-Content $json -Raw -Encoding UTF8 | ConvertFrom-Json
        $failed = @($rows | Where-Object { $_.status -eq 'FAIL' }).Count -gt 0
        $summary = $rows | Group-Object status | ForEach-Object { "$($_.Name)=$($_.Count)" }
        Write-Host "[RT] $Phase 결과: $($summary -join ', ') (exit $($process.ExitCode))"
        foreach ($row in @($rows | Where-Object { $_.status -eq 'FAIL' })) { Write-Host "[RT]   FAIL $($row.id) $($row.detail)" }
    } else {
        Write-Host "[RT] $Phase 결과 파일 없음 (exit $($process.ExitCode))"
    }
    if ($failed) {
        $script:FailedPhases += $Phase
        if (Test-Path $json) { Copy-Item $json (Join-Path $Results "$Phase.json") -Force }
        $log = Join-Path $Server 'logs\latest.log'
        if (Test-Path $log) {
            $text = [System.IO.File]::ReadAllText($log, [System.Text.Encoding]::UTF8).Replace($Password, '***')
            Write-Text (Join-Path $Results "$Phase.log") $text
        }
    }
}

$coreData = Join-Path $Server 'plugins\SHKTown'
$shopJar = Join-Path $Server 'plugins\UltimateShop-5.4.0.jar'
foreach ($phase in $Phases) {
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
            # 빈 설정으로 단계가 진행되므로 (2026-12-10 기준선 비교에서 발견) 실행하지 않고 실패로 기록한다.
            if (-not ((Test-Path (Join-Path $coreData 'mining.yml')) -and (Test-Path (Join-Path $coreData 'woodcutting.yml')))) {
                Write-Host '[RT] variant 건너뜀: mining.yml/woodcutting.yml이 없습니다. main 같은 단계를 앞에 포함해 먼저 기동하세요.'
                $FailedPhases += $phase
                continue
            }
            Copy-Item (Join-Path $coreData 'mining.yml') (Join-Path $Work 'mining.yml.bak') -Force
            Copy-Item (Join-Path $coreData 'woodcutting.yml') (Join-Path $Work 'woodcutting.yml.bak') -Force
            $mining = [System.IO.File]::ReadAllText((Join-Path $coreData 'mining.yml'), [System.Text.Encoding]::UTF8)
            $mining = $mining -replace "(?m)^(\s*'석탄':.*box: )'shktown:mining_box'", "`$1'shktown:s8_missing_box'"
            # 노드 검증용: 채집 40틱, 재생성 20초, 미등록 추가 아이템 100%, 채광 교환 절 없음 (MINING-AC-006, RN-AC-002·004·011)
            $mining = $mining -replace '(?m)^(\s+ticks: )400', '${1}40'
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
            foreach ($f in @('config.yml', 'loot-conditions.yml', 'game-conditions.yml', 'contents/item/shk.yml')) {
                Write-FromRepo "plugins/CustomFishing/$f" (Join-Path $Server ("plugins\CustomFishing\$f" -replace '/', '\'))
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
            try { Invoke-Phase $phase } finally {
                # Core가 다음 기동 때 기본 fishing.yml을 다시 만든다.
                if ($phase -eq 'fishing-bad') { Remove-RtPath $fishingYml }
                Remove-RtPath $shop
                for ($i = 0; $i -lt 30 -and (Test-Path $cfJar); $i++) {
                    Remove-RtPath $cfJar
                    if (Test-Path $cfJar) { Start-Sleep -Seconds 2 }
                }
            }
        }
        { $_ -in 'farming', 'after-farming', 'farming-bad' } {
            # S11: CustomCrops와 서버 저장소의 CC 작물·농산물 상점을 이 단계에서만 넣는다.
            $ccJar = Join-Path $Server 'plugins\CustomCrops-3.6.58.jar'
            $shop = Join-Path $Server 'plugins\UltimateShop\shops\shk_farming.yml'
            $farmingYml = Join-Path $coreData 'farming.yml'
            Copy-Item (Join-Path $Server 'plugins-extra\CustomCrops-3.6.58.jar') $ccJar -Force
            foreach ($f in @('contents/crops/soybean.yml', 'contents/crops/shk.yml', 'contents/fertilizers/.keep',
                    'contents/sprinklers/.keep', 'contents/watering-cans/.keep')) {
                Write-FromRepo "plugins/CustomCrops/$f" (Join-Path $Server ("plugins\CustomCrops\$f" -replace '/', '\'))
            }
            # CraftEngine customcrops 팩(작물 블록 템플릿 customcrops:block_entity, 화분 모델)은 서버 저장소에서 추적하지 않아
            # (.gitignore) 작업 트리를 읽기 전용으로 복사한다 (logging.yml과 같은 예외, DEPLOY_CHECKLIST).
            robocopy (Join-Path $ServerRepo 'plugins\CraftEngine\resources\customcrops') `
                (Join-Path $Server 'plugins\CraftEngine\resources\customcrops') /MIR /NFL /NDL /NJH /NJS /NP | Out-Null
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
            } elseif ($phase -eq 'farming') {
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
                Write-Text $farmingYml $farm
            }
            try { Invoke-Phase $phase } finally {
                # 다른 단계는 기본 farming.yml(구역 없음)로 돌아간다. after-farming은 farming과 같은 설정을 쓴다.
                if ($phase -ne 'farming') { Remove-RtPath $farmingYml }
                Remove-RtPath $shop
                Remove-RtPath $shopMenu
                for ($i = 0; $i -lt 30 -and (Test-Path $ccJar); $i++) {
                    Remove-RtPath $ccJar
                    if (Test-Path $ccJar) { Start-Sleep -Seconds 2 }
                }
            }
        }
        { $_ -in 'workbench', 'workbench-crash', 'after-workbench-crash', 'stack' } {
            # S16: PlaceholderAPI·SHKShopStock·목재 상점을 이 단계에서만 넣는다. 생산 주기 1초, 목재 가공대 블록 world,3,-60,3.
            # stack(최대 스택 20 검증)은 같은 설정을 쓰되 재고 플러그인 없이 다량 구매한다.
            $extras = @('PlaceholderAPI-2.12.3.jar')
            if ($phase -ne 'stack' -and (Test-Path (Join-Path $Server 'plugins-extra\SHKShopStock.jar'))) { $extras += 'SHKShopStock.jar' }
            foreach ($jar in $extras) { Copy-Item (Join-Path $Server "plugins-extra\$jar") (Join-Path $Server "plugins\$jar") -Force }
            $res = Join-Path $PSScriptRoot '..\..\plugin\src\main\resources'
            New-Item -ItemType Directory -Force $coreData | Out-Null
            foreach ($f in @('woodworking.yml', 'smelting.yml')) {
                $text = [System.IO.File]::ReadAllText((Join-Path $res $f), [System.Text.Encoding]::UTF8)
                Write-Text (Join-Path $coreData $f) ($text -replace '(?m)^(\s+seconds: )5\b', '${1}1')
            }
            $bench = [System.IO.File]::ReadAllText((Join-Path $res 'workbench.yml'), [System.Text.Encoding]::UTF8)
            $bench = $bench -replace '(?s)(woodworking_basic:.*?blocks: )\[\]', '${1}["world,3,-60,3"]'
            # 레시피 페이지 검증: 제련 전체 레시피 화면을 2칸으로 줄인다 (기본 설정에는 gui 항목이 없다).
            $bench += "`ngui:`n  layouts:`n    smelting:`n      list:`n        recipes: [9, 10]`n"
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
            try { Invoke-Phase $phase } finally {
                Remove-RtPath $uses
                foreach ($f in @('woodworking.yml', 'smelting.yml', 'workbench.yml')) {
                    Remove-RtPath (Join-Path $coreData $f)
                }
                Remove-RtPath @($shop, $shopMenu)
                foreach ($jar in $extras) {
                    $path = Join-Path $Server "plugins\$jar"
                    for ($i = 0; $i -lt 30 -and (Test-Path $path); $i++) {
                        Remove-RtPath $path
                        if (Test-Path $path) { Start-Sleep -Seconds 2 }
                    }
                }
            }
        }
        'slaughter' {
            # 도축장 (slaughter.md 8.2): MythicMobs 동물(서버 저장소 mobs/slaughter)과 샌드박스 전용 우리 3개. 제한시간 12초, 완료 대기 1초.
            # 평지 월드(y=-61 바닥)의 스폰 근처에 둔다: 퇴장 0,-60,0 / 닭 우리 (10,-60,10)·(-10,-60,10) / 돼지 우리 (10,-60,-10).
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
            try { Invoke-Phase $phase } finally { Remove-RtPath @($skinningYml, $meatShop, $meatMenu) }
        }
        { $_ -in 'shop-stock', 'shop-stock-legacy' } {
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
                Remove-RtPath @($shop, $shopMenu, $uses)
                foreach ($jar in $extras) {
                    $path = Join-Path $Server "plugins\$jar"
                    for ($i = 0; $i -lt 30 -and (Test-Path $path); $i++) {
                        Remove-RtPath $path
                        if (Test-Path $path) { Start-Sleep -Seconds 2 }
                    }
                }
            }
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
            $ecoJar = Join-Path (Join-Path $Server 'plugins') 'meoweco-paper-26.11.0.jar'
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
    if ($RanPhases -notcontains $phase) {
        Write-Host "[RT] $phase 실행되지 않음 (준비 중 오류, 위 로그 참고): 실패로 기록"
        $FailedPhases += $phase
    }
}
if ($FailedPhases.Count -gt 0) {
    Write-Host "[RT] 완료: 실패 단계 $($FailedPhases -join ', '). 결과·로그: $Results"
    exit 1
}
Write-Host "[RT] 완료: 모든 단계에 FAIL 없음 (UNVERIFIED·DEVELOPER 항목은 위 요약 참고)"
