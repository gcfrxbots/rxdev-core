param(
    [string]$Repo = "gcfrxbots/rxdev-core",
    [string]$Branch = "dev",
    [string]$CoreNotes = "RxDev Core release",
    [string]$KeepebbleNotes = "Keepebble watchapp release",
    [string]$ShutterbeamNotes = "Shutterbeam watchapp release",
    [string]$LaunchpadNotes = "Launchpad 3-button quick launcher watchapp",
    [string]$HealthLogNotes = "HealthLog VitalGauge-style stress, heart rate & activity tracker",
    [string]$ObeliskNotes = "Obelisk voice-first Gemini AI assistant for Pebble",
    [string]$FoodvisorNotes = "Foodvisor remaining daily calories tracker",
    [string]$SlidesOfTimeRxNotes = "Slides of Time RX exact watchface replica with all 57 options"
)

$ErrorActionPreference = "Stop"

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$releasesDir = Join-Path $repoRoot "Releases"
if (-not (Test-Path $releasesDir)) {
    New-Item -ItemType Directory -Path $releasesDir -Force | Out-Null
}

function Get-NewestPbw([string]$buildDir) {
    $candidate = Get-ChildItem -Path $buildDir -Filter "*.pbw" -ErrorAction SilentlyContinue |
        Sort-Object LastWriteTime -Descending |
        Select-Object -First 1
    if ($candidate) { return $candidate.FullName }
    return ""
}

$coreApkSource = Join-Path $repoRoot "rxdev-core\app\build\outputs\apk\release\app-release.apk"
$keepebblePbwSource = Get-NewestPbw (Join-Path $repoRoot "keepebble-app\build")
$shutterbeamPbwSource = Get-NewestPbw (Join-Path $repoRoot "shutterbeam-app\build")
$launchpadPbwSource = Get-NewestPbw (Join-Path $repoRoot "launchpad-app\build")
$healthlogPbwSource = Get-NewestPbw (Join-Path $repoRoot "healthlog-app\build")
$obeliskPbwSource = Get-NewestPbw (Join-Path $repoRoot "obelisk-app\build")
$foodvisorPbwSource = Get-NewestPbw (Join-Path $repoRoot "foodvisor-app\build")
$slidesOfTimeRxPbwSource = Get-NewestPbw (Join-Path $repoRoot "slides-of-time-rx\build")

$coreGradlePath = Join-Path $repoRoot "rxdev-core\app\build.gradle.kts"
$keepebblePkgPath = Join-Path $repoRoot "keepebble-app\package.json"
$shutterbeamPkgPath = Join-Path $repoRoot "shutterbeam-app\package.json"
$launchpadPkgPath = Join-Path $repoRoot "launchpad-app\package.json"
$healthlogPkgPath = Join-Path $repoRoot "healthlog-app\package.json"
$obeliskPkgPath = Join-Path $repoRoot "obelisk-app\package.json"
$foodvisorPkgPath = Join-Path $repoRoot "foodvisor-app\package.json"
$slidesOfTimeRxPkgPath = Join-Path $repoRoot "slides-of-time-rx\package.json"

$coreDest = Join-Path $releasesDir "rxdev-core.apk"
$keepebbleDest = Join-Path $releasesDir "keepebble.pbw"
$shutterbeamDest = Join-Path $releasesDir "shutterbeam.pbw"
$launchpadDest = Join-Path $releasesDir "launchpad.pbw"
$healthlogDest = Join-Path $releasesDir "healthlog.pbw"
$obeliskDest = Join-Path $releasesDir "obelisk.pbw"
$foodvisorDest = Join-Path $releasesDir "foodvisor.pbw"
$slidesOfTimeRxDest = Join-Path $releasesDir "slides-of-time-rx.pbw"

if (Test-Path $coreApkSource) { Copy-Item -Path $coreApkSource -Destination $coreDest -Force }
if ($keepebblePbwSource -and (Test-Path $keepebblePbwSource)) { Copy-Item -Path $keepebblePbwSource -Destination $keepebbleDest -Force }
if ($shutterbeamPbwSource -and (Test-Path $shutterbeamPbwSource)) { Copy-Item -Path $shutterbeamPbwSource -Destination $shutterbeamDest -Force }
if ($launchpadPbwSource -and (Test-Path $launchpadPbwSource)) { Copy-Item -Path $launchpadPbwSource -Destination $launchpadDest -Force }
if ($healthlogPbwSource -and (Test-Path $healthlogPbwSource)) { Copy-Item -Path $healthlogPbwSource -Destination $healthlogDest -Force }
if ($obeliskPbwSource -and (Test-Path $obeliskPbwSource)) { Copy-Item -Path $obeliskPbwSource -Destination $obeliskDest -Force }
if ($foodvisorPbwSource -and (Test-Path $foodvisorPbwSource)) { Copy-Item -Path $foodvisorPbwSource -Destination $foodvisorDest -Force }
if ($slidesOfTimeRxPbwSource -and (Test-Path $slidesOfTimeRxPbwSource)) { Copy-Item -Path $slidesOfTimeRxPbwSource -Destination $slidesOfTimeRxDest -Force }

function Get-GradleVersion([string]$path) {
    $text = Get-Content -Path $path -Raw
    $vc = [int]([regex]::Match($text, 'versionCode\s*=\s*(\d+)').Groups[1].Value)
    $vn = [regex]::Match($text, 'versionName\s*=\s*"([^"]+)"').Groups[1].Value
    return @{ versionCode = $vc; versionName = $vn }
}

function Get-ArtifactMeta([string]$filePath, [string]$fileName) {
    $hash = (Get-FileHash -Algorithm SHA256 -Path $filePath).Hash.ToLowerInvariant()
    $size = (Get-Item -Path $filePath).Length
    $url = "https://raw.githubusercontent.com/$Repo/$Branch/Releases/$fileName"
    return @{
        sha256 = $hash
        sizeBytes = $size
        downloadUrl = $url
    }
}

$coreVer = Get-GradleVersion $coreGradlePath
$keepebblePkg = Get-Content -Path $keepebblePkgPath -Raw | ConvertFrom-Json
$shutterbeamPkg = Get-Content -Path $shutterbeamPkgPath -Raw | ConvertFrom-Json
$launchpadPkg = Get-Content -Path $launchpadPkgPath -Raw | ConvertFrom-Json
$healthlogPkg = Get-Content -Path $healthlogPkgPath -Raw | ConvertFrom-Json
$obeliskPkg = Get-Content -Path $obeliskPkgPath -Raw | ConvertFrom-Json
$foodvisorPkg = Get-Content -Path $foodvisorPkgPath -Raw | ConvertFrom-Json
$slidesOfTimeRxPkg = Get-Content -Path $slidesOfTimeRxPkgPath -Raw | ConvertFrom-Json

$coreMeta = Get-ArtifactMeta -filePath $coreDest -fileName "rxdev-core.apk"
$keepebbleMeta = Get-ArtifactMeta -filePath $keepebbleDest -fileName "keepebble.pbw"
$shutterbeamMeta = Get-ArtifactMeta -filePath $shutterbeamDest -fileName "shutterbeam.pbw"
$launchpadMeta = Get-ArtifactMeta -filePath $launchpadDest -fileName "launchpad.pbw"
$healthlogMeta = Get-ArtifactMeta -filePath $healthlogDest -fileName "healthlog.pbw"
$obeliskMeta = Get-ArtifactMeta -filePath $obeliskDest -fileName "obelisk.pbw"
$foodvisorMeta = Get-ArtifactMeta -filePath $foodvisorDest -fileName "foodvisor.pbw"
$slidesOfTimeRxMeta = Get-ArtifactMeta -filePath $slidesOfTimeRxDest -fileName "slides-of-time-rx.pbw"

$manifest = [ordered]@{
    schemaVersion = 1
    repo = $Repo
    branch = $Branch
    updatedAtUtc = [DateTime]::UtcNow.ToString("yyyy-MM-ddTHH:mm:ssZ")
    core = [ordered]@{
        versionCode = $coreVer.versionCode
        versionName = $coreVer.versionName
        file = "rxdev-core.apk"
        downloadUrl = $coreMeta.downloadUrl
        sha256 = $coreMeta.sha256
        sizeBytes = $coreMeta.sizeBytes
        notes = $CoreNotes
    }
    companionApps = @()
    watchapps = @(
        [ordered]@{
            id = "keepebble"
            name = [string]$keepebblePkg.pebble.displayName
            watchappUuid = [string]$keepebblePkg.pebble.uuid
            version = [string]$keepebblePkg.version
            platforms = @($keepebblePkg.pebble.targetPlatforms)
            file = "keepebble.pbw"
            downloadUrl = $keepebbleMeta.downloadUrl
            sha256 = $keepebbleMeta.sha256
            sizeBytes = $keepebbleMeta.sizeBytes
            notes = $KeepebbleNotes
        },
        [ordered]@{
            id = "shutterbeam"
            name = [string]$shutterbeamPkg.pebble.displayName
            watchappUuid = [string]$shutterbeamPkg.pebble.uuid
            version = [string]$shutterbeamPkg.version
            platforms = @($shutterbeamPkg.pebble.targetPlatforms)
            file = "shutterbeam.pbw"
            downloadUrl = $shutterbeamMeta.downloadUrl
            sha256 = $shutterbeamMeta.sha256
            sizeBytes = $shutterbeamMeta.sizeBytes
            notes = $ShutterbeamNotes
        },
        [ordered]@{
            id = "launchpad"
            name = [string]$launchpadPkg.pebble.displayName
            watchappUuid = [string]$launchpadPkg.pebble.uuid
            version = [string]$launchpadPkg.version
            platforms = @($launchpadPkg.pebble.targetPlatforms)
            file = "launchpad.pbw"
            downloadUrl = $launchpadMeta.downloadUrl
            sha256 = $launchpadMeta.sha256
            sizeBytes = $launchpadMeta.sizeBytes
            notes = $LaunchpadNotes
        },
        [ordered]@{
            id = "healthlog"
            name = [string]$healthlogPkg.pebble.displayName
            watchappUuid = [string]$healthlogPkg.pebble.uuid
            version = [string]$healthlogPkg.version
            platforms = @($healthlogPkg.pebble.targetPlatforms)
            file = "healthlog.pbw"
            downloadUrl = $healthlogMeta.downloadUrl
            sha256 = $healthlogMeta.sha256
            sizeBytes = $healthlogMeta.sizeBytes
            notes = $HealthLogNotes
        },
        [ordered]@{
            id = "obelisk"
            name = [string]$obeliskPkg.pebble.displayName
            watchappUuid = [string]$obeliskPkg.pebble.uuid
            version = [string]$obeliskPkg.version
            platforms = @($obeliskPkg.pebble.targetPlatforms)
            file = "obelisk.pbw"
            downloadUrl = $obeliskMeta.downloadUrl
            sha256 = $obeliskMeta.sha256
            sizeBytes = $obeliskMeta.sizeBytes
            notes = $ObeliskNotes
        },
        [ordered]@{
            id = "foodvisor"
            name = [string]$foodvisorPkg.pebble.displayName
            watchappUuid = [string]$foodvisorPkg.pebble.uuid
            version = [string]$foodvisorPkg.version
            platforms = @($foodvisorPkg.pebble.targetPlatforms)
            file = "foodvisor.pbw"
            downloadUrl = $foodvisorMeta.downloadUrl
            sha256 = $foodvisorMeta.sha256
            sizeBytes = $foodvisorMeta.sizeBytes
            notes = $FoodvisorNotes
        },
        [ordered]@{
            id = "slides-of-time-rx"
            name = [string]$slidesOfTimeRxPkg.pebble.displayName
            watchappUuid = [string]$slidesOfTimeRxPkg.pebble.uuid
            version = [string]$slidesOfTimeRxPkg.version
            platforms = @($slidesOfTimeRxPkg.pebble.targetPlatforms)
            file = "slides-of-time-rx.pbw"
            downloadUrl = $slidesOfTimeRxMeta.downloadUrl
            sha256 = $slidesOfTimeRxMeta.sha256
            sizeBytes = $slidesOfTimeRxMeta.sizeBytes
            notes = $SlidesOfTimeRxNotes
        }
    )
}

$manifestJson = ($manifest | ConvertTo-Json -Depth 6) + "`n"
$manifestPath = Join-Path $releasesDir "manifest.json"
$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
[System.IO.File]::WriteAllText($manifestPath, $manifestJson, $utf8NoBom)

Write-Host "Staged releases in $releasesDir ($Branch)"
Write-Host "  rxdev-core.apk v$($coreVer.versionName) ($($coreVer.versionCode)) sha256=$($coreMeta.sha256)"
Write-Host "  keepebble.pbw v$($keepebblePkg.version) sha256=$($keepebbleMeta.sha256)"
Write-Host "  shutterbeam.pbw v$($shutterbeamPkg.version) sha256=$($shutterbeamMeta.sha256)"
Write-Host "  launchpad.pbw v$($launchpadPkg.version) sha256=$($launchpadMeta.sha256)"
Write-Host "  healthlog.pbw v$($healthlogPkg.version) sha256=$($healthlogMeta.sha256)"
Write-Host "  obelisk.pbw v$($obeliskPkg.version) sha256=$($obeliskMeta.sha256)"
Write-Host "  foodvisor.pbw v$($foodvisorPkg.version) sha256=$($foodvisorMeta.sha256)"
Write-Host "  slides-of-time-rx.pbw v$($slidesOfTimeRxPkg.version) sha256=$($slidesOfTimeRxMeta.sha256)"
