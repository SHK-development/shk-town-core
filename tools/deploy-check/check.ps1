<#
 S13 반복 점검 자동화 (읽기 전용, 서버 파일을 바꾸지 않는다).
 1) 빌드 JAR ↔ 서버 JAR sha1 비교  2) JAR 기본 설정 키 ↔ 서버 설정 키 비교(새 키 누락 탐지)
 3) CraftEngine 생성 리소스팩 ↔ 호스팅본 sha1 비교
 사용: powershell -ExecutionPolicy Bypass -File tools\deploy-check\check.ps1 [-Build]
 -Build: 먼저 gradlew assemble을 실행한다. 서버 JAR 반영(복사)은 이 스크립트가 하지 않는다 (개발자가 서버를 끈 뒤 직접).
#>
param([switch]$Build)

$ErrorActionPreference = 'Stop'
$project = Resolve-Path (Join-Path $PSScriptRoot '..\..')
$server = Resolve-Path (Join-Path $project '..\..\servers\shk-town-server')
$failed = 0

function Report($ok, $label, $detail) {
    $mark = if ($ok) { 'OK  ' } else { 'FAIL' }
    Write-Output "[$mark] $label  $detail"
    if (-not $ok) { $script:failed++ }
}

if ($Build) {
    Push-Location $project
    & .\gradlew.bat assemble | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'assemble 실패' }
    Pop-Location
}

# 1) JAR 해시
$built = Get-ChildItem (Join-Path $project 'plugin\build\libs') -Filter 'shk-town-*.jar' | Sort-Object LastWriteTime -Descending | Select-Object -First 1
$deployed = Join-Path $server 'plugins\shk-town-0.1.0-SNAPSHOT.jar'
$builtHash = (Get-FileHash $built.FullName -Algorithm SHA1).Hash
$deployedHash = if (Test-Path $deployed) { (Get-FileHash $deployed -Algorithm SHA1).Hash } else { '(없음)' }
Report ($builtHash -eq $deployedHash) 'JAR sha1' "빌드=$($builtHash.Substring(0,8)) 서버=$($deployedHash.Substring(0, [Math]::Min(8,$deployedHash.Length)))"

# 2) 설정 키 비교 (JAR 안의 기본 파일 키가 서버 파일에 모두 있는지)
function Get-YamlKeys($lines) {
    $stack = New-Object System.Collections.ArrayList
    $keys = New-Object System.Collections.Generic.List[string]
    foreach ($line in $lines) {
        $trim = $line.TrimStart()
        if ($trim.Length -eq 0 -or $trim.StartsWith('#') -or $trim.StartsWith('-')) { continue }
        $colon = $trim.IndexOf(':')
        if ($colon -lt 1) { continue }
        if ($colon -lt $trim.Length - 1 -and $trim[$colon + 1] -ne ' ') { continue }
        $indent = $line.Length - $trim.Length
        $name = $trim.Substring(0, $colon).Trim('"', "'")
        while ($stack.Count -gt 0 -and $stack[$stack.Count - 1].Indent -ge $indent) { $stack.RemoveAt($stack.Count - 1) }
        $path = (@($stack | ForEach-Object { $_.Name }) + $name) -join '.'
        $keys.Add($path)
        # 한 줄 맵 {ref: <id>}: locations.yml 지점·구역을 가리킨다 (아래 누락 판정에서 그 섹션의 좌표 키를 빼는 데 쓴다)
        if (($trim.Substring($colon + 1) -replace '\s#.*$', '') -match '^\s*\{.*\bref\s*:') { $keys.Add("$path.ref") }
        [void]$stack.Add([pscustomobject]@{ Indent = $indent; Name = $name })
    }
    return $keys
}
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::OpenRead($built.FullName)
try {
    foreach ($file in 'config.yml', 'messages.yml', 'mining.yml', 'woodcutting.yml', 'fishing.yml', 'farming.yml', 'skinning.yml') {
        $entry = $zip.GetEntry($file)
        if (-not $entry) { continue }
        $reader = New-Object System.IO.StreamReader($entry.Open(), [Text.Encoding]::UTF8)
        $jarKeys = Get-YamlKeys ($reader.ReadToEnd() -split "`r?`n"); $reader.Close()
        $serverFile = Join-Path $server "plugins\SHKTown\$file"
        if (-not (Test-Path $serverFile)) { Report $false "키 $file" '서버 파일 없음'; continue }
        $serverKeys = Get-YamlKeys (Get-Content $serverFile -Encoding UTF8)
        # 서버가 위쪽 섹션을 {ref: <id>}로 적었으면 그 아래 좌표 키는 빠진 것이 아니다 (ServerYaml.missingKeys와 같은 규칙)
        $serverSet = [System.Collections.Generic.HashSet[string]]::new([string[]]@($serverKeys))
        $missing = $jarKeys | Where-Object {
            $key = $_
            if ($serverSet.Contains($key)) { return $false }
            $parts = $key.Split('.')
            for ($i = $parts.Length - 1; $i -gt 0; $i--) {
                if ($serverSet.Contains((($parts[0..($i - 1)]) -join '.') + '.ref')) { return $false }
            }
            return $true
        }
        # messages.yml은 JAR 기본값과 병합되어 누락돼도 동작한다 → 실패가 아니라 참고(WARN)로만 낸다.
        if ($file -eq 'messages.yml') {
            Write-Output ("[INFO] 키 messages.yml  서버 파일에 없는 키 {0}개 (JAR 기본값과 병합되어 동작에는 영향 없음)" -f @($missing).Count)
        } else {
            Report (-not $missing) "키 $file" $(if ($missing) { '서버에 없는 키: ' + ($missing -join ', ') } else { '' })
        }
    }
} finally { $zip.Dispose() }

# 3) 리소스팩
$generated = Join-Path $server 'plugins\CraftEngine\generated\resource_pack.zip'
$hosted = Join-Path $server 'plugins\CraftEngine\cache\hosted\default\resource_pack.zip'
if ((Test-Path $generated) -and (Test-Path $hosted)) {
    $g = (Get-FileHash $generated -Algorithm SHA1).Hash; $h = (Get-FileHash $hosted -Algorithm SHA1).Hash
    Report ($g -eq $h) '리소스팩 생성본↔호스팅본' "생성=$($g.Substring(0,8)) 호스팅=$($h.Substring(0,8))"
} else {
    Report $false '리소스팩' '생성본 또는 호스팅본 없음'
}

if ($failed -gt 0) { Write-Output "점검 실패 $failed 건"; exit 1 }
Write-Output '모든 점검 통과'
