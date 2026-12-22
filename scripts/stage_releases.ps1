param(
    [string]$Repo = "gcfrxbots/rxdev-core",
    [string]$Branch = "dev",
    [string]$CoreNotes = "RxDev Core release",
    [string]$ClairvoyanceAndroidNotes = "Clairvoyance Android release",
    [string]$KeepebbleNotes = "Keepebble watchapp release",
    [string]$ShutterbeamNotes = "Shutterbeam watchapp release",
    [string]$ClairvoyanceNotes = "Clairvoyance watchapp release"
)

$ErrorActionPreference = "Stop"

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$releasesDir = Join-Path $repoRoot "Releases"
if (-not (Test-Path $releasesDir)) {
    New-Item -ItemType Directory -Path $releasesDir -Force | Out-Null
}

$coreApkSource = Join-Path $repoRoot "rxdev-core\app\build\outputs\apk\release\app-release.apk"
$cvApkSource = Join-Path $repoRoot "rxdev-core\clairvoyance-android\build\outputs\apk\release\clairvoyance-android-release.apk"
$keepebblePbwSource = Join-Path $repoRoot "keepebble-app\build\app.pbw"
$shutterbeamPbwSource = Join-Path $repoRoot "shutterbeam-app\build\app.pbw"
$clairvoyancePbwSource = Join-Path $repoRoot "clairvoyance-app\build\clairvoyance-app.pbw"

$coreGradlePath = Join-Path $repoRoot "rxdev-core\app\build.gradle.kts"
$cvGradlePath = Join-Path $repoRoot "rxdev-core\clairvoyance-android\build.gradle.kts"
$keepebblePkgPath = Join-Path $repoRoot "keepebble-app\package.json"
$shutterbeamPkgPath = Join-Path $repoRoot "shutterbeam-app\package.json"
$clairvoyancePkgPath = Join-Path $repoRoot "clairvoyance-app\package.json"

$coreDest = Join-Path $releasesDir "rxdev-core.apk"
$cvDest = Join-Path $releasesDir "clairvoyance.apk"
$keepebbleDest = Join-Path $releasesDir "keepebble.pbw"
$shutterbeamDest = Join-Path $releasesDir "shutterbeam.pbw"
$clairvoyanceDest = Join-Path $releasesDir "clairvoyance.pbw"

if (Test-Path $coreApkSource) { Copy-Item -Path $coreApkSource -Destination $coreDest -Force }
if (Test-Path $cvApkSource) { Copy-Item -Path $cvApkSource -Destination $cvDest -Force }
if (Test-Path $keepebblePbwSource) { Copy-Item -Path $keepebblePbwSource -Destination $keepebbleDest -Force }
if (Test-Path $shutterbeamPbwSource) { Copy-Item -Path $shutterbeamPbwSource -Destination $shutterbeamDest -Force }
if (Test-Path $clairvoyancePbwSource) { Copy-Item -Path $clairvoyancePbwSource -Destination $clairvoyanceDest -Force }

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
$cvVer = Get-GradleVersion $cvGradlePath
$keepebblePkg = Get-Content -Path $keepebblePkgPath -Raw | ConvertFrom-Json
$shutterbeamPkg = Get-Content -Path $shutterbeamPkgPath -Raw | ConvertFrom-Json
$clairvoyancePkg = Get-Content -Path $clairvoyancePkgPath -Raw | ConvertFrom-Json

$coreMeta = Get-ArtifactMeta -filePath $coreDest -fileName "rxdev-core.apk"
$cvMeta = Get-ArtifactMeta -filePath $cvDest -fileName "clairvoyance.apk"
$keepebbleMeta = Get-ArtifactMeta -filePath $keepebbleDest -fileName "keepebble.pbw"
$shutterbeamMeta = Get-ArtifactMeta -filePath $shutterbeamDest -fileName "shutterbeam.pbw"
$clairvoyanceMeta = Get-ArtifactMeta -filePath $clairvoyanceDest -fileName "clairvoyance.pbw"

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
    companionApps = @(
        [ordered]@{
            id = "clairvoyance_android"
            name = "Clairvoyance"
            packageName = "com.rxdev.clairvoyance"
            versionCode = $cvVer.versionCode
            versionName = $cvVer.versionName
            file = "clairvoyance.apk"
            downloadUrl = $cvMeta.downloadUrl
            sha256 = $cvMeta.sha256
            sizeBytes = $cvMeta.sizeBytes
            notes = $ClairvoyanceAndroidNotes
        }
    )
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
            id = "clairvoyance"
            name = [string]$clairvoyancePkg.pebble.displayName
            watchappUuid = [string]$clairvoyancePkg.pebble.uuid
            version = [string]$clairvoyancePkg.version
            platforms = @($clairvoyancePkg.pebble.targetPlatforms)
            file = "clairvoyance.pbw"
            downloadUrl = $clairvoyanceMeta.downloadUrl
            sha256 = $clairvoyanceMeta.sha256
            sizeBytes = $clairvoyanceMeta.sizeBytes
            notes = $ClairvoyanceNotes
        }
    )
}

$manifestJson = ($manifest | ConvertTo-Json -Depth 6) + "`n"
$manifestPath = Join-Path $releasesDir "manifest.json"
$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
[System.IO.File]::WriteAllText($manifestPath, $manifestJson, $utf8NoBom)

Write-Host "Staged releases in $releasesDir"
Write-Host "  rxdev-core.apk v$($coreVer.versionName) ($($coreVer.versionCode)) sha256=$($coreMeta.sha256)"
Write-Host "  clairvoyance.apk v$($cvVer.versionName) ($($cvVer.versionCode)) sha256=$($cvMeta.sha256)"
Write-Host "  keepebble.pbw v$($keepebblePkg.version) sha256=$($keepebbleMeta.sha256)"
Write-Host "  shutterbeam.pbw v$($shutterbeamPkg.version) sha256=$($shutterbeamMeta.sha256)"
Write-Host "  clairvoyance.pbw v$($clairvoyancePkg.version) sha256=$($clairvoyanceMeta.sha256)"
