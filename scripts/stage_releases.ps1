param(
    [string]$Repo = "gcfrxbots/rxdev-pebble-core",
    [string]$Branch = "main",
    [string]$CoreNotes = "RxDev Pebble Core release",
    [string]$KeepebbleNotes = "Keepebble watchapp release",
    [string]$ShutterbeamNotes = "Shutterbeam watchapp release",
    [string]$ClairvoyanceNotes = "Clairvoyance Skyrim compass release",
    [string]$QuestLogNotes = "Quest Log Skyrim timeline release"
)

$ErrorActionPreference = "Stop"

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$releasesDir = Join-Path $repoRoot "Releases"
if (-not (Test-Path $releasesDir)) {
    New-Item -ItemType Directory -Path $releasesDir -Force | Out-Null
}

$coreApkSource = Join-Path $repoRoot "rxdev-pebble-core\app\build\outputs\apk\release\app-release.apk"
$keepebblePbwSource = Join-Path $repoRoot "keepebble-app\build\app.pbw"
$shutterbeamPbwSource = Join-Path $repoRoot "shutterbeam-app\build\app.pbw"
$clairvoyancePbwSource = Join-Path $repoRoot "clairvoyance-app\build\app.pbw"
$questlogPbwSource = Join-Path $repoRoot "questlog-app\build\app.pbw"
$coreGradlePath = Join-Path $repoRoot "rxdev-pebble-core\app\build.gradle.kts"
$keepebblePkgPath = Join-Path $repoRoot "keepebble-app\package.json"
$shutterbeamPkgPath = Join-Path $repoRoot "shutterbeam-app\package.json"
$clairvoyancePkgPath = Join-Path $repoRoot "clairvoyance-app\package.json"
$questlogPkgPath = Join-Path $repoRoot "questlog-app\package.json"

$requiredFiles = @(
    $coreApkSource,
    $keepebblePbwSource,
    $shutterbeamPbwSource,
    $clairvoyancePbwSource,
    $questlogPbwSource,
    $coreGradlePath,
    $keepebblePkgPath,
    $shutterbeamPkgPath,
    $clairvoyancePkgPath,
    $questlogPkgPath
)

foreach ($file in $requiredFiles) {
    if (-not (Test-Path $file)) {
        Write-Error "Missing required build artifact or metadata file: $file"
        exit 1
    }
}

$coreDest = Join-Path $releasesDir "rxdev-pebble-core.apk"
$keepebbleDest = Join-Path $releasesDir "keepebble.pbw"
$shutterbeamDest = Join-Path $releasesDir "shutterbeam.pbw"
$clairvoyanceDest = Join-Path $releasesDir "clairvoyance.pbw"
$questlogDest = Join-Path $releasesDir "questlog.pbw"

Copy-Item -Path $coreApkSource -Destination $coreDest -Force
Copy-Item -Path $keepebblePbwSource -Destination $keepebbleDest -Force
Copy-Item -Path $shutterbeamPbwSource -Destination $shutterbeamDest -Force
Copy-Item -Path $clairvoyancePbwSource -Destination $clairvoyanceDest -Force
Copy-Item -Path $questlogPbwSource -Destination $questlogDest -Force

$gradleText = Get-Content -Path $coreGradlePath -Raw
$versionCodeMatch = [regex]::Match($gradleText, 'versionCode\s*=\s*(\d+)')
$versionNameMatch = [regex]::Match($gradleText, 'versionName\s*=\s*"([^"]+)"')
if (-not $versionCodeMatch.Success -or -not $versionNameMatch.Success) {
    Write-Error "Could not parse versionCode / versionName from $coreGradlePath"
    exit 1
}

$coreVersionCode = [int]$versionCodeMatch.Groups[1].Value
$coreVersionName = $versionNameMatch.Groups[1].Value

$keepebblePkg = Get-Content -Path $keepebblePkgPath -Raw | ConvertFrom-Json
$shutterbeamPkg = Get-Content -Path $shutterbeamPkgPath -Raw | ConvertFrom-Json
$clairvoyancePkg = Get-Content -Path $clairvoyancePkgPath -Raw | ConvertFrom-Json
$questlogPkg = Get-Content -Path $questlogPkgPath -Raw | ConvertFrom-Json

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

$coreMeta = Get-ArtifactMeta -filePath $coreDest -fileName "rxdev-pebble-core.apk"
$keepebbleMeta = Get-ArtifactMeta -filePath $keepebbleDest -fileName "keepebble.pbw"
$shutterbeamMeta = Get-ArtifactMeta -filePath $shutterbeamDest -fileName "shutterbeam.pbw"
$clairvoyanceMeta = Get-ArtifactMeta -filePath $clairvoyanceDest -fileName "clairvoyance.pbw"
$questlogMeta = Get-ArtifactMeta -filePath $questlogDest -fileName "questlog.pbw"

$manifest = [ordered]@{
    schemaVersion = 1
    repo = $Repo
    branch = $Branch
    updatedAtUtc = [DateTime]::UtcNow.ToString("yyyy-MM-ddTHH:mm:ssZ")
    core = [ordered]@{
        versionCode = $coreVersionCode
        versionName = $coreVersionName
        file = "rxdev-pebble-core.apk"
        downloadUrl = $coreMeta.downloadUrl
        sha256 = $coreMeta.sha256
        sizeBytes = $coreMeta.sizeBytes
        notes = $CoreNotes
    }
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
        },
        [ordered]@{
            id = "questlog"
            name = [string]$questlogPkg.pebble.displayName
            watchappUuid = [string]$questlogPkg.pebble.uuid
            version = [string]$questlogPkg.version
            platforms = @($questlogPkg.pebble.targetPlatforms)
            file = "questlog.pbw"
            downloadUrl = $questlogMeta.downloadUrl
            sha256 = $questlogMeta.sha256
            sizeBytes = $questlogMeta.sizeBytes
            notes = $QuestLogNotes
        }
    )
}

$manifestJson = ($manifest | ConvertTo-Json -Depth 6) + "`n"
$manifestPath = Join-Path $releasesDir "manifest.json"
$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
[System.IO.File]::WriteAllText($manifestPath, $manifestJson, $utf8NoBom)

Write-Host "Staged releases in $releasesDir"
Write-Host "  rxdev-pebble-core.apk v$coreVersionName ($coreVersionCode) sha256=$($coreMeta.sha256)"
Write-Host "  keepebble.pbw v$($keepebblePkg.version) sha256=$($keepebbleMeta.sha256)"
Write-Host "  shutterbeam.pbw v$($shutterbeamPkg.version) sha256=$($shutterbeamMeta.sha256)"
Write-Host "  clairvoyance.pbw v$($clairvoyancePkg.version) sha256=$($clairvoyanceMeta.sha256)"
Write-Host "  questlog.pbw v$($questlogPkg.version) sha256=$($questlogMeta.sha256)"
