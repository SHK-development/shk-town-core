<#
 SHK TOWN Core 배포 도구 (개발 서버 전용). 사용법·규칙은 README.md.

   plan     (기본) 빌드·테스트·JAR 식별·중복 JAR 검사·설정 3방향 병합 계획·리소스 점검. 서버 파일을 바꾸지 않는다.
   apply    plan을 다시 수행한 뒤, 서버가 꺼져 있을 때만 백업 → JAR·설정 반영. 실패하면 자동으로 되돌린다.
   rollback 지정한 배포(-DeployId)의 백업으로 JAR·설정을 되돌린다 (DB는 되돌리지 않고 명령만 안내).
   status   최근 배포 기록과 현재 서버 JAR 대조.
   verify   서버를 켠 뒤: 포트, DB 표, (선택) 기동 로그의 SHKTown 활성화·오류.

 이 도구는 서버를 켜거나 끄지 않는다. 운영(kind != dev) 대상은 거부한다.
 예) powershell -ExecutionPolicy Bypass -File tools\deploy\deploy.ps1 plan
     powershell -ExecutionPolicy Bypass -File tools\deploy\deploy.ps1 apply -ServerOnly keep
     powershell -ExecutionPolicy Bypass -File tools\deploy\deploy.ps1 plan -Source C:\Users\Public\shk-link-<작업명>   # 다른 Core worktree를 빌드·배포
#>
param(
    [ValidateSet('plan', 'apply', 'rollback', 'status', 'verify')]
    [string]$Command = 'plan',
    [string]$Target = 'dev',
    [string]$TargetsFile,
    [string]$Source,   # 빌드·배포할 Core worktree (ASCII 경로·정션 권장). 생략하면 이 도구가 있는 worktree
    [ValidateSet('', 'keep', 'drop')]
    [string]$ServerOnly = '',
    [string[]]$DropKeys = @(),   # 서버에만 있는 키 중 지울 것: '파일:키경로' (예 'woodcutting.yml:exchanges.사과')
    [switch]$SkipTests,
    [switch]$SkipBuild,
    [switch]$SkipDbBackup,
    [switch]$ScanLog,
    [string]$DeployId,
    [string]$FailAfter   # 테스트 전용: 'jar' 또는 'config' 단계 뒤에 일부러 실패시켜 자동 복구를 확인한다
)

$ErrorActionPreference = 'Stop'
$Utf8 = New-Object System.Text.UTF8Encoding($false)
$Root = if ($Source) { (Resolve-Path $Source).Path } else { (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path }
# Store 별칭(WindowsApps\python.exe·py)은 부를 때마다 AppXSvc가 메모리를 회수하지 못하고 쌓으므로 쓰지 않고, PATH의 python으로도 돌아가지 않는다
# (2026-12-19 실측). 선택 규칙은 작업 공간 루트 tools/Get-PythonExe.ps1과 같다:
# 환경변수 SHK_PYTHON > %LOCALAPPDATA%\Python\pythoncore-* 중 3.11 이상에서 가장 높은 버전 > Python Manager 셔틀(Python\bin\python.exe). 없으면 중단.
function Get-PythonExe {
    if ($env:SHK_PYTHON -and (Test-Path -LiteralPath $env:SHK_PYTHON)) { return $env:SHK_PYTHON }
    if (-not $env:LOCALAPPDATA) { return $null }
    $base = Join-Path $env:LOCALAPPDATA 'Python'
    $best = Get-ChildItem (Join-Path $base 'pythoncore-*\python.exe') -ErrorAction SilentlyContinue |
        ForEach-Object { if ($_.FullName -match 'pythoncore-(\d+)\.(\d+)') { [pscustomobject]@{ Path = $_.FullName; V = [version]"$($Matches[1]).$($Matches[2])" } } } |
        Where-Object { $_.V -ge [version]'3.11' } | Sort-Object V -Descending | Select-Object -First 1
    if ($best) { return $best.Path }
    $shim = Join-Path $base 'bin\python.exe'
    if (Test-Path -LiteralPath $shim) { return $shim }
    return $null
}
$Python = Get-PythonExe
if (-not $Python) { throw 'Python 3.11 이상 실제 인터프리터를 찾지 못했다. SHK_PYTHON에 python.exe 경로를 지정한다 (Store 별칭·PATH의 python은 쓰지 않는다).' }
$Merge = Join-Path $PSScriptRoot 'config_merge.py'
# 덮어쓰기 파일: 운영자가 바꾼 키만 두고 나머지는 플러그인이 실행 중에 JAR 값으로 채운다 (Core Messages)
$OverlayFiles = @('messages.yml')
$script:Fail = New-Object System.Collections.ArrayList
$script:Warn = New-Object System.Collections.ArrayList

function Say([string]$Tag, [string]$Text) { Write-Host ("[{0}] {1}" -f $Tag, $Text) }
function Fail([string]$Text) { [void]$script:Fail.Add($Text); Say 'FAIL' $Text }
function Warn([string]$Text) { [void]$script:Warn.Add($Text); Say 'WARN' $Text }
# 임시 파일을 만든 뒤 한 번에 바꾼다 (.NET File.Replace: 같은 볼륨에서 원자적 교체)
function Set-FileAtomic([string]$Source, [string]$Dest) {
    $tmp = "$Dest.deploy-tmp"
    [System.IO.File]::Copy($Source, $tmp, $true)
    if ([System.IO.File]::Exists($Dest)) { [System.IO.File]::Replace($tmp, $Dest, [NullString]::Value) } else { [System.IO.File]::Move($tmp, $Dest) }
}
function Sha1([string]$Path) { (Get-FileHash $Path -Algorithm SHA1).Hash.ToLower() }
function Write-Text([string]$Path, [string]$Text) {
    New-Item -ItemType Directory -Force (Split-Path $Path) | Out-Null
    [System.IO.File]::WriteAllText($Path, $Text, $Utf8)
}
# PowerShell 5.1은 Stop 모드에서 외부 명령의 stderr를 예외로 바꾼다. 외부 명령은 이 안에서 실행하고 종료 코드로 판단한다.
function Invoke-Native([scriptblock]$Block) { $old = $ErrorActionPreference; $ErrorActionPreference = 'Continue'; try { & $Block } finally { $ErrorActionPreference = $old } }
function Invoke-Git([string]$Dir) { $a = $args; $out = Invoke-Native { & git.exe -C $Dir @a 2>$null }; if ($LASTEXITCODE -ne 0) { return $null }; return $out }

# ---------- 대상 ----------
# 작업 공간 경로는 git 공통 디렉터리(plugins/shk-town/.git)에서 찾는다. 정션에서 실행해도 실제 경로가 나온다.
$common = (Invoke-Git $Root rev-parse --path-format=absolute --git-common-dir)
if (-not $common) { throw "Core 저장소가 아닙니다: $Root" }
$Workspace = (Resolve-Path (Join-Path $common '..\..\..')).Path
if (-not $TargetsFile) { $TargetsFile = Join-Path $PSScriptRoot 'targets.json' }
$targets = Get-Content $TargetsFile -Raw -Encoding UTF8 | ConvertFrom-Json
$t = $targets.$Target
if (-not $t) { throw "대상 없음: $Target ($TargetsFile)" }
if ($t.kind -ne 'dev') { throw "운영 대상($Target, kind=$($t.kind))은 이 도구로 반영하지 않는다. 운영 반영은 별도 승인 절차를 따른다." }
$Server = ($t.server -replace '\{workspace\}', $Workspace)
if (-not [System.IO.Path]::IsPathRooted($Server)) { $Server = Join-Path (Split-Path $TargetsFile) $Server }
if (-not (Test-Path (Join-Path $Server 'server.properties'))) { throw "서버 폴더가 아닙니다: $Server" }
$Server = (Resolve-Path $Server).Path
$Plugins = Join-Path $Server 'plugins'
$JarName = $t.jar_name
$DeployDir = Join-Path $Server '_deploy'
$History = Join-Path $DeployDir 'history.jsonl'
Say 'INFO' "대상 $Target ($($t.description)) : $Server"

function Test-ServerRunning {
    if (Get-NetTCPConnection -LocalPort ([int]$t.game_port) -State Listen -ErrorAction SilentlyContinue) { return $true }
    # 기동 중이라 아직 포트를 열지 않았어도 JVM은 플러그인 JAR을 열고 있다: 독점으로 열리지 않으면 켜진 것으로 본다
    $jar = Join-Path $Plugins $JarName
    if (Test-Path $jar) {
        try { $fs = [System.IO.File]::Open($jar, 'Open', 'ReadWrite', 'None'); $fs.Dispose() } catch { return $true }
    }
    return $false
}

function Read-ZipYaml([string]$Jar, [string]$OutDir) {
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    New-Item -ItemType Directory -Force $OutDir | Out-Null
    $names = @()
    $zip = [System.IO.Compression.ZipFile]::OpenRead($Jar)
    try {
        foreach ($e in $zip.Entries) {
            if ($e.FullName -notmatch '^[^/]+\.yml$' -or $e.FullName -eq 'plugin.yml') { continue }
            [System.IO.Compression.ZipFileExtensions]::ExtractToFile($e, (Join-Path $OutDir $e.FullName), $true)
            $names += $e.FullName
        }
        $py = $zip.GetEntry('plugin.yml')
        $ver = ''
        if ($py) {
            $r = New-Object System.IO.StreamReader($py.Open(), [Text.Encoding]::UTF8)
            $m = [regex]::Match($r.ReadToEnd(), '(?m)^version:\s*[''"]?([^''"\r\n]+)'); $r.Close()
            if ($m.Success) { $ver = $m.Groups[1].Value.Trim() }
        }
    } finally { $zip.Dispose() }
    return @{ names = $names; version = $ver }
}

# ---------- status / rollback / verify ----------
if ($Command -eq 'status') {
    $jar = Join-Path $Plugins $JarName
    $cur = if (Test-Path $jar) { Sha1 $jar } else { '(없음)' }
    Say 'INFO' "현재 서버 JAR $JarName sha1 $cur"
    if (Test-Path $History) {
        $last = Get-Content $History -Encoding UTF8 | Select-Object -Last 5 | ForEach-Object { $_ | ConvertFrom-Json }
        foreach ($h in $last) { Say 'HIST' "$($h.id) $($h.state) core $($h.coreBranch)@$($h.coreCommit) jar $($h.jarSha1.Substring(0,8))" }
        if ($last -and $last[-1].state -eq 'applied' -and $last[-1].jarSha1 -ne $cur) { Warn '서버 JAR이 마지막 배포 기록과 다르다 (수동 교체?)' }
    } else { Say 'INFO' '배포 기록 없음' }
    exit 0
}

function Restore-Backup([string]$Dir) {
    $m = Get-Content (Join-Path $Dir 'manifest.json') -Raw -Encoding UTF8 | ConvertFrom-Json
    $oldJar = Join-Path $Dir 'jar.old'
    $jar = Join-Path $Plugins $JarName
    if (Test-Path $oldJar) { Copy-Item $oldJar $jar -Force }
    elseif (-not $m.hadJar -and (Test-Path $jar)) { Remove-Item $jar -Force }
    foreach ($f in $m.configFiles) {
        $src = Join-Path $Dir "SHKTown\$($f.name)"
        $dst = Join-Path $Plugins "SHKTown\$($f.name)"
        if ($f.existed) { Copy-Item $src $dst -Force } elseif (Test-Path $dst) { Remove-Item $dst -Force }
    }
    $ok = (-not (Test-Path $oldJar)) -or ((Sha1 $jar) -eq $m.oldJarSha1)
    return $ok
}

function Add-History($Manifest) {
    New-Item -ItemType Directory -Force $DeployDir | Out-Null
    [System.IO.File]::AppendAllText($History, ($Manifest | ConvertTo-Json -Compress -Depth 5) + "`n", $Utf8)
}

if ($Command -eq 'rollback') {
    if (-not $DeployId) { throw 'rollback에는 -DeployId가 필요하다 (status로 확인)' }
    if (Test-ServerRunning) { throw "서버(포트 $($t.game_port))가 켜져 있다. 끈 뒤 실행" }
    $dir = Join-Path $DeployDir $DeployId
    if (-not (Test-Path (Join-Path $dir 'manifest.json'))) { throw "백업 없음: $dir" }
    $ok = Restore-Backup $dir
    $m = Get-Content (Join-Path $dir 'manifest.json') -Raw -Encoding UTF8 | ConvertFrom-Json
    $m.state = 'rolled-back'; $m | Add-Member -Force NoteProperty rolledBackAt (Get-Date).ToString('s')
    Write-Text (Join-Path $dir 'manifest.json') ($m | ConvertTo-Json -Depth 5)
    Add-History $m
    Say ($(if ($ok) { 'OK' } else { 'FAIL' })) "JAR·설정을 $DeployId 이전 상태로 되돌렸다"
    if ($m.dbDump) { Say 'INFO' "DB는 되돌리지 않았다. 필요하면(데이터 변경, 승인 필요): docker cp '$($m.dbDump)' $($t.db_container):/tmp/shk-restore.sql; docker exec $($t.db_container) sh -c 'mysql -uroot -p"`$MYSQL_ROOT_PASSWORD" --default-character-set=utf8mb4 $($t.db_schema) < /tmp/shk-restore.sql; rm -f /tmp/shk-restore.sql'" }
    exit $(if ($ok) { 0 } else { 1 })
}

if ($Command -eq 'verify') {
    if (-not (Test-ServerRunning)) { Fail "서버 포트 $($t.game_port)가 열려 있지 않다 (기동 전이거나 실패)" } else { Say 'OK' "포트 $($t.game_port) 리슨" }
    if ($t.db_container) {
        $n = Invoke-Native { docker exec $t.db_container sh -c "mysql -uroot -p`"`$MYSQL_ROOT_PASSWORD`" -N -B -e 'SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()' $($t.db_schema) 2>/dev/null" }
        if ($LASTEXITCODE -ne 0) { Fail "DB 컨테이너 $($t.db_container) 조회 실패" } else { Say 'OK' "DB $($t.db_schema) 표 $($n)개" }
    }
    if ($ScanLog) {
        $log = Join-Path $Server 'logs\latest.log'
        $text = if (Test-Path $log) { Get-Content $log -Encoding UTF8 } else { @() }
        if ($text -match 'Enabling SHKTown') { Say 'OK' 'SHKTown 활성화 로그 있음' } else { Fail 'SHKTown 활성화 로그 없음' }
        $bad = $text | Where-Object { $_ -match '(ERROR|SEVERE)' -and $_ -match '(SHKTown|shk-town|kr\.shkworld)' } | Select-Object -First 10
        foreach ($b in $bad) { Fail "로그: $b" }
    } else { Say 'INFO' '기동 로그는 -ScanLog로 확인 (AI 세션은 logs 읽기 금지 규칙이 있어 개발자가 실행)' }
    exit $(if ($script:Fail.Count) { 1 } else { 0 })
}

# ---------- plan (apply도 먼저 수행) ----------
$coreBranch = Invoke-Git $Root branch --show-current
$coreCommit = Invoke-Git $Root rev-parse --short HEAD
# 빌드 입력만 본다 (tools·문서 변경은 JAR에 들어가지 않는다)
$BuildInputs = @('core', 'plugin', 'build.gradle.kts', 'settings.gradle.kts', 'gradle', 'gradle.properties')
$coreDirty = @(Invoke-Git $Root status --porcelain -- @BuildInputs | Where-Object { $_ }).Count
Say 'INFO' "Core $coreBranch@$coreCommit$(if ($coreDirty) { " (미커밋 $coreDirty)" })"
if ($coreDirty -and $Command -eq 'apply') { Fail 'Core 작업 트리에 미커밋 변경이 있다. 커밋된 상태만 배포한다' }
$srvBranch = Invoke-Git $Server branch --show-current
$srvCommit = Invoke-Git $Server rev-parse --short HEAD
$srvDirty = @(Invoke-Git $Server status --porcelain --untracked-files=no | Where-Object { $_ }).Count
Say 'INFO' "서버 저장소 $srvBranch@$srvCommit$(if ($srvDirty) { " (추적 파일 변경 $srvDirty)" })"
if ($srvDirty) { Warn '서버 저장소 추적 파일에 미커밋 변경이 있다 (배포 기록의 커밋과 실제가 다를 수 있음)' }

# 빌드·테스트 (Gradle은 한글 경로에서 실패하므로 ASCII 경로·정션에서 실행한다)
if (-not $SkipBuild) {
    if ($Root -match '[^\x00-\x7F]') { throw "Gradle은 한글 경로에서 실패한다. ASCII 정션 경로에서 실행 (예: C:\Users\Public\shk-link-<worktree>\tools\deploy\deploy.ps1). 현재 $Root" }
    if (-not $env:JAVA_HOME -or -not (Test-Path (Join-Path $env:JAVA_HOME 'bin\java.exe')) -or ($env:JAVA_HOME -notmatch 'jdk-?25')) {
        $jdk = Get-ChildItem 'C:\Program Files\Java' -Directory -Filter 'jdk-25*' -ErrorAction SilentlyContinue | Sort-Object Name -Descending | Select-Object -First 1
        if ($jdk) { $env:JAVA_HOME = $jdk.FullName; Say 'INFO' "JAVA_HOME=$($jdk.FullName)" }
    }
    # @(...)로 감싼다: if 식은 원소 1개 배열을 문자열로 펼쳐 @tasks 스플랫이 글자 단위로 나뉜다 (Infrastructure 신고 2026-12-16, -SkipTests)
    $tasks = @(if ($SkipTests) { 'assemble' } else { 'test', 'assemble' })
    # 데몬을 남기지 않는다: 25565·런타임 샌드박스와 메모리를 나눠 쓰므로 빌드가 끝나면 JVM을 내린다 (2026-12-16 메모리 부족 중단)
    Say 'INFO' "gradlew $($tasks -join ' ')"
    Push-Location $Root
    try { Invoke-Native { & .\gradlew.bat @tasks --no-daemon --console=plain -q 2>&1 | Select-Object -Last 15 | ForEach-Object { Write-Host "  $_" } } } finally { Pop-Location }
    if ($LASTEXITCODE -ne 0) { Fail "Gradle $($tasks -join ',') 실패 (exit $LASTEXITCODE)" }
} else { Warn '-SkipBuild: 기존 빌드 JAR을 그대로 쓴다' ; if (-not $SkipTests) { Warn '-SkipBuild는 테스트도 건너뛴다' } }

# 배포 JAR 식별
$built = @(Get-ChildItem (Join-Path $Root 'plugin\build\libs') -Filter 'shk-town-*.jar' -ErrorAction SilentlyContinue | Where-Object { $_.Name -notmatch '-(plain|sources|javadoc)\.jar$' })
if ($built.Count -ne 1) { Fail "plugin/build/libs의 배포 JAR이 1개가 아니다 ($($built.Count)개)"; $built = $null } else { $built = $built[0] }
if ($built) {
    $headTime = [DateTimeOffset]::FromUnixTimeSeconds([long](Invoke-Git $Root log -1 --format=%ct -- @BuildInputs)).LocalDateTime
    if ($built.LastWriteTime -lt $headTime) { Fail "빌드 JAR($($built.LastWriteTime))이 빌드 입력의 마지막 커밋($headTime)보다 오래됐다. -SkipBuild 없이 다시 실행" }
    $newSha = Sha1 $built.FullName
}

# 서버의 중복·구버전 JAR
$jars = @(Get-ChildItem $Plugins -Filter '*.jar' | Where-Object { $_.Name -match '^(shk-town|SHKTown|shktown)' })
foreach ($j in $jars) { if ($j.Name -ne $JarName) { Fail "서버 plugins에 다른 Core JAR이 있다: $($j.Name) (중복 로드 위험. 직접 치운 뒤 다시 실행)" } }
$stock = @(Get-ChildItem $Plugins -Filter '*.jar' | Where-Object { $_.Name -match 'ShopStock' })
foreach ($j in $stock) { Warn "별도 재고 상점 JAR $($j.Name): 재고 상점은 Core에 통합됐다" }
$curJar = Join-Path $Plugins $JarName
$oldSha = if (Test-Path $curJar) { Sha1 $curJar } else { $null }

$Id = (Get-Date).ToString('yyyyMMdd-HHmmss')
$Work = Join-Path ([System.IO.Path]::GetTempPath()) "shk-deploy\$Id"
$merged = @()
$changeCount = @{}
$serverOnlyKeys = @()
if ($built) {
    Say 'INFO' "배포 JAR $($built.Name) sha1 $newSha / 서버 현재 $(if ($oldSha) { $oldSha } else { '(없음)' })"
    $newInfo = Read-ZipYaml $built.FullName (Join-Path $Work 'new')
    $baseInfo = if ($oldSha) { Read-ZipYaml $curJar (Join-Path $Work 'base') } else { @{ names = @(); version = '' } }
    Say 'INFO' "버전 $($baseInfo.version) → $($newInfo.version)"
    foreach ($f in $newInfo.names) {
        $srvFile = Join-Path $Plugins "SHKTown\$f"
        if (-not (Test-Path $srvFile)) { Say 'PLAN' "$f : 서버에 없음 → 첫 기동 때 플러그인이 기본값으로 만든다"; continue }
        $base = Join-Path $Work "base\$f"; if (-not (Test-Path $base)) { $base = '-' }
        $out = Join-Path $Work "merged\$f"
        New-Item -ItemType Directory -Force (Split-Path $out) | Out-Null
        $mergeArgs = @('-I', $Merge, $base, $srvFile, (Join-Path $Work "new\$f"), $out, '--json')
        if ($OverlayFiles -contains $f) { $mergeArgs += '--overlay' }
        if ($ServerOnly -eq 'drop') { $mergeArgs += '--drop-server-only' }
        # -File 호출은 목록을 문자열 하나로 넘기므로 쉼표로 나눈다
        foreach ($d in ($DropKeys -split ',' | ForEach-Object { $_.Trim() } | Where-Object { $_ })) { if ($d.StartsWith("${f}:")) { $mergeArgs += @('--drop', $d.Substring($f.Length + 1)) } }
        $json = Invoke-Native { & $Python @mergeArgs }
        if ($LASTEXITCODE -ne 0) { Fail "$f 병합 실패"; continue }
        # PowerShell 5.1의 ConvertFrom-Json은 배열을 객체 하나로 내보낸다: foreach로 풀어 담는다
        $changes = @(); foreach ($x in (($json -join '') | ConvertFrom-Json)) { $changes += $x }
        $same = ([System.IO.File]::ReadAllText($out)) -eq ([System.IO.File]::ReadAllText($srvFile))
        $merged += [pscustomobject]@{ name = $f; changed = -not $same }
        $groups = $changes | Group-Object kind
        $summary = ($groups | ForEach-Object { "$($_.Name) $($_.Count)" }) -join ', '
        Say 'PLAN' "$f : $(if ($same) { '변경 없음' } else { $summary })"
        foreach ($c in $changes) {
            $changeCount[$c.kind] = 1 + [int]$changeCount[$c.kind]
            if ($c.kind -in 'conflict', 'server-only', 'server-only-dropped', 'removed') { Say '    ' "$($c.kind)  $($c.path)" }
            if ($c.kind -eq 'conflict') { Warn "$f $($c.path): 운영자 값과 새 기본값이 모두 바뀌었다. 서버 값을 유지한다 (확인 필요)" }
            if ($c.kind -eq 'server-only') { $serverOnlyKeys += "$f $($c.path)" }
        }
    }
    if ($serverOnlyKeys.Count -and -not $ServerOnly) {
        $msg = "서버에만 있는 키 $($serverOnlyKeys.Count)개(서버 고유 값인지 낡은 값인지 자동 판단 불가). -ServerOnly keep(유지) 또는 drop(제거)을 고른다"
        if ($Command -eq 'apply') { Fail $msg } else { Warn $msg }
    }
}

# Git 밖 필수 파일 (글꼴 등, tools/ui/README.md 4장): 없으면 HUD·글꼴 팩이 로드되지 않는다 (2026-12-16 25565 BetterHud 글꼴 누락)
foreach ($rf in @($t.required_files)) {
    if (-not $rf) { continue }
    if (Test-Path (Join-Path $Server $rf)) { Say 'OK' "필수 파일 있음: $rf" } else { Fail "Git 밖 필수 파일 없음: $rf (tools/ui/README.md 4장대로 복사)" }
}

# 리소스팩 점검 (UI 도구 재사용, 생성 자체는 서버 기동 때 플러그인이 한다)
$checkPack = Join-Path $Server 'tools\ui\check_pack.py'
if (Test-Path $checkPack) {
    $out = Invoke-Native { & $Python -I $checkPack $Server 2>&1 }
    if ($LASTEXITCODE -eq 0) { Say 'OK' 'check_pack 통과' } else { Warn "check_pack 실패 (Glyphwork 팩은 기동 때 다시 만들어진다. 기동 후 verify와 함께 다시 확인): $(($out | Select-Object -Last 2) -join ' / ')" }
}

Say 'INFO' "실패 $($script:Fail.Count), 경고 $($script:Warn.Count)"
if ($Command -eq 'plan') {
    Remove-Item $Work -Recurse -Force -ErrorAction SilentlyContinue
    exit $(if ($script:Fail.Count) { 1 } else { 0 })
}

# ---------- apply ----------
if ($script:Fail.Count) { Say 'STOP' '실패 항목이 있어 반영하지 않았다 (서버 파일 변경 없음)'; exit 1 }
if (Test-ServerRunning) { Say 'STOP' "서버가 켜져 있다(포트 $($t.game_port) 또는 플러그인 JAR 사용 중). 이 도구는 서버를 끄지 않는다. 서버를 안전 종료한 뒤 다시 실행"; exit 1 }

$Backup = Join-Path $DeployDir $Id
New-Item -ItemType Directory -Force (Join-Path $Backup 'SHKTown') | Out-Null
if ($oldSha) { Copy-Item $curJar (Join-Path $Backup 'jar.old') }
$cfg = @()
foreach ($m in $merged) {
    $src = Join-Path $Plugins "SHKTown\$($m.name)"
    Copy-Item $src (Join-Path $Backup "SHKTown\$($m.name)")
    $cfg += @{ name = $m.name; existed = $true }
}
# 반영하지 않는 SHKTown yml도 참고용으로 사본을 둔다(rollback 대상 아님). 배포 뒤 수동으로 고친 설정을 되찾을 수 있게 한다
New-Item -ItemType Directory -Force (Join-Path $Backup 'SHKTown-all') | Out-Null
Get-ChildItem (Join-Path $Plugins 'SHKTown') -Filter '*.yml' -File | ForEach-Object { Copy-Item $_.FullName (Join-Path $Backup "SHKTown-all\$($_.Name)") }
$dump = $null
$dumpSha = $null
if ($t.db_container -and -not $SkipDbBackup) {
    $dump = Join-Path $Backup "$($t.db_schema).sql"
    $running = Invoke-Native { docker inspect -f '{{.State.Running}}' $t.db_container 2>$null }
    if ($running -ne 'true') { Say 'STOP' "DB 컨테이너 $($t.db_container)가 실행 중이 아니다. 켜거나 -SkipDbBackup"; exit 1 }
    # 덤프는 컨테이너 안에서 파일로 만들고 docker cp로 바이트 그대로 가져온다. PowerShell 파이프는 출력을 문자열로 다시 인코딩해
    # BLOB(storage_boxes.contents 등)과 한글을 깨뜨린다(QA N5). --hex-blob으로 이진 값은 16진수 리터럴로 쓴다.
    $inner = "/tmp/shk-deploy-$Id.sql"
    Invoke-Native { docker exec $t.db_container sh -c "mysqldump -uroot -p`"`$MYSQL_ROOT_PASSWORD`" --hex-blob --default-character-set=utf8mb4 --single-transaction --routines --result-file=$inner $($t.db_schema) 2>/dev/null" }
    $dumpExit = $LASTEXITCODE
    if ($dumpExit -eq 0) { Invoke-Native { docker cp "$($t.db_container):$inner" $dump 2>$null }; $dumpExit = $LASTEXITCODE }
    Invoke-Native { docker exec $t.db_container rm -f $inner 2>$null } | Out-Null
    $tail = if (Test-Path $dump) { $fs = [System.IO.File]::OpenRead($dump); try { $n = [Math]::Min(400, $fs.Length); [void]$fs.Seek(-$n, 'End'); $buf = New-Object byte[] $n; [void]$fs.Read($buf, 0, $n); [Text.Encoding]::ASCII.GetString($buf) } finally { $fs.Dispose() } } else { '' }
    if ($dumpExit -ne 0 -or $tail -notmatch 'Dump completed') { Say 'STOP' "DB 덤프가 완전하지 않다: $dump"; exit 1 }
    $dumpSha = Sha1 $dump
    Say 'OK' "DB 백업 $dump"
}
$manifest = [ordered]@{
    id = $Id; state = 'applying'; target = $Target; server = $Server; started = (Get-Date).ToString('s')
    coreBranch = $coreBranch; coreCommit = $coreCommit; serverBranch = $srvBranch; serverCommit = $srvCommit
    jar = $JarName; jarSha1 = $newSha; jarVersion = $newInfo.version; hadJar = [bool]$oldSha; oldJarSha1 = $oldSha
    configFiles = $cfg; changes = $changeCount; serverOnlyChoice = $ServerOnly; dbDump = $dump; dbDumpSha1 = $dumpSha
}
Write-Text (Join-Path $Backup 'manifest.json') ($manifest | ConvertTo-Json -Depth 5)
Say 'OK' "백업 $Backup"

try {
    Set-FileAtomic $built.FullName $curJar
    if ((Sha1 $curJar) -ne $newSha) { throw 'JAR 복사 후 sha1 불일치' }
    if ($FailAfter -eq 'jar') { throw '테스트용 실패 (-FailAfter jar)' }
    foreach ($m in $merged) {
        if (-not $m.changed) { continue }
        $dst = Join-Path $Plugins "SHKTown\$($m.name)"
        Set-FileAtomic (Join-Path $Work "merged\$($m.name)") $dst
    }
    if ($FailAfter -eq 'config') { throw '테스트용 실패 (-FailAfter config)' }
    $manifest.state = 'applied'; $manifest.finished = (Get-Date).ToString('s')
    Write-Text (Join-Path $Backup 'manifest.json') ($manifest | ConvertTo-Json -Depth 5)
    Add-History ([pscustomobject]$manifest)
    Say 'DONE' "배포 $Id 반영: JAR $($newSha.Substring(0,8)) (core $coreBranch@$coreCommit), 설정 $(@($merged | Where-Object changed).Count)개 변경"
    Say 'NEXT' "서버 기동(개발자) → deploy.ps1 verify [-ScanLog]. 되돌리기: deploy.ps1 rollback -DeployId $Id"
} catch {
    Say 'FAIL' "반영 중 실패: $($_.Exception.Message) → 자동 복구"
    Get-ChildItem $Plugins -Recurse -Filter '*.deploy-tmp' -ErrorAction SilentlyContinue | Remove-Item -Force
    $ok = Restore-Backup $Backup
    $manifest.state = if ($ok) { 'failed-restored' } else { 'failed-restore-incomplete' }
    Write-Text (Join-Path $Backup 'manifest.json') ($manifest | ConvertTo-Json -Depth 5)
    Add-History ([pscustomobject]$manifest)
    Say ($(if ($ok) { 'OK' } else { 'FAIL' })) "복구 $(if ($ok) { '완료: 배포 전 JAR·설정' } else { '불완전: ' + $Backup + ' 에서 직접 복사' })"
    exit 2
} finally {
    Remove-Item $Work -Recurse -Force -ErrorAction SilentlyContinue
}
exit 0
