<#
빌드에 필요한 로컬 JAR(공개 저장소에 없는 플러그인, git 제외)를 서버 설치본에서 libs\로 복사한다.
새 worktree를 만든 뒤 한 번 실행한다. sha1이 plugin/build.gradle.kts 주석과 다르면 복사하지 않고 멈춘다.

  powershell -ExecutionPolicy Bypass -File tools\copy-libs.ps1
  powershell -ExecutionPolicy Bypass -File tools\copy-libs.ps1 -ServerRepo C:\...\servers\shk-town-server
#>
param([string]$ServerRepo = '')
$ErrorActionPreference = 'Stop'
$Core = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
if (-not $ServerRepo) {
    # 정션에서 불러도 실제 저장소 위치로 찾는다 (run.ps1과 같은 방식)
    $common = git -C $PSScriptRoot rev-parse --path-format=absolute --git-common-dir
    $ServerRepo = Join-Path (Split-Path (Split-Path $common -Parent) -Parent) '..\servers\shk-town-server'
}
if (-not (Test-Path $ServerRepo)) { throw "서버 저장소가 없습니다: $ServerRepo (-ServerRepo로 지정)" }

# 파일 이름 → sha1 (서버 설치본, 2026-12-16 확인). 버전을 올리면 여기와 build.gradle.kts를 함께 바꾼다.
$Jars = [ordered]@{
    'UltimateShop-5.4.0.jar'    = 'bceb76111aec74574c433fa50af12124a3bbaadd'
    'CustomFishing-2.3.28.jar'  = '9544b1c7ee9f1899fe9912d0af4b60fc9f21e201'
    'CustomCrops-3.6.58.jar'    = 'cb038177997b8d7cf96e93cfa138c028e9622b48'
    'PlaceholderAPI-2.12.3.jar' = 'c8ff2d014f159757b0c978a2f49ba7e56c5df467'
    'AxTrade-1.28.2.jar'        = 'a0d1e8662a74be791e2c21438afb14f9b49a709b'
    'Maintenance-Paper-5.1.1.jar' = '02bf3d424296e1882cd57d74e564a3cd66d91510'
    'Glyphwork-1.5.0.jar'       = '8235e37b7cec6063c6ecf047446f45dae2ef3e49'
}
$libs = Join-Path $Core 'libs'
New-Item -ItemType Directory -Force $libs | Out-Null
foreach ($name in $Jars.Keys) {
    $source = Join-Path $ServerRepo "plugins\$name"
    if (-not (Test-Path $source)) { throw "서버 설치본에 없습니다: $source" }
    $hash = (Get-FileHash $source -Algorithm SHA1).Hash.ToLower()
    if ($hash -ne $Jars[$name]) { throw "$name sha1이 다릅니다: $hash (기대 $($Jars[$name])). 버전이 바뀌었으면 이 스크립트와 build.gradle.kts 주석을 갱신하세요." }
    Copy-Item $source (Join-Path $libs $name) -Force
    Write-Host "복사: $name"
}
Write-Host "완료: $libs"
