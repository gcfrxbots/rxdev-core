# RxDev Core

Central Android & Pebble control center plus bundled watchapps (`Keepebble`, `Shutterbeam`).

- **`rxdev-core/`** — Android control center (`:app`) and shared library (`:keep-core`)
- **`keepebble-app/`** — Google Keep checklist watchapp (`emery`, `basalt`, `chalk`, `diorite`)
- **`shutterbeam-app/`** — Camera remote viewfinder & shutter watchapp (`emery`)
- **`launchpad-app/`** — 3-button quick launcher for up to 9 Pebble apps (`emery`)
- **`Releases/`** — Staged APKs, PBWs, and `manifest.json` (`main` and `dev` channels)
- **`scripts/stage_releases.ps1`** — Stages builds and computes SHA-256 hashes

Clairvoyance (Android & Pebble) now lives in its own repository: [gcfrxbots/clairvoyance](https://github.com/gcfrxbots/clairvoyance). RxDev Core still syncs settings to Clairvoyance and pulls Clairvoyance updates automatically from that repo.

## Build
```powershell
# Android
cd rxdev-core
.\gradlew.bat :keep-core:test :app:testDebugUnitTest :app:assembleRelease

# Pebble watchapp (via Docker)
cd keepebble-app
docker run --rm -v "${PWD}:/app" keepebble-builder pebble build
```

## Releases
Switch between `main` (production) and `dev` inside **Software Updates**. Downloads are verified against SHA-256 checksums in `Releases/manifest.json`.
