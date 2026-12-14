<div align="center">

<img src="https://img.shields.io/badge/%E2%99%AB%20SONGLY-Hi--Fi%20Android%20Music%20Client-0F172A?style=for-the-badge&labelColor=6366F1&color=0F172A" alt="Songly Banner" height="44" />

<h3>Liquid Glass • Smart DJ Crossmix • Party Sync • Multi-Source Streaming</h3>

<p>
  <strong>Native Android music player</strong> built with Kotlin, Jetpack Compose, and Media3 ExoPlayer.<br/>
  Designed &amp; developed by <strong>Sadik</strong>.
</p>

<p>
  <a href="https://github.com/Sadik47x/Songly/releases/latest">
    <img src="https://img.shields.io/badge/Download-APK%20v1.0.0-10B981?style=for-the-badge&logo=android&logoColor=white" alt="Download APK" />
  </a>
  <a href="https://github.com/Sadik47x">
    <img src="https://img.shields.io/badge/GitHub-Sadik47x-24292F?style=for-the-badge&logo=github&logoColor=white" alt="GitHub Sadik47x" />
  </a>
  <a href="https://www.linkedin.com/in/sadik-mondal">
    <img src="https://img.shields.io/badge/LinkedIn-sadik--mondal-0A66C2?style=for-the-badge&logo=linkedin&logoColor=white" alt="LinkedIn sadik-mondal" />
  </a>
  <a href="https://www.instagram.com/sadik.yr/">
    <img src="https://img.shields.io/badge/Instagram-%40sadik.yr-E4405F?style=for-the-badge&logo=instagram&logoColor=white" alt="Instagram @sadik.yr" />
  </a>
  <a href="https://x.com/sadik_fr">
    <img src="https://img.shields.io/badge/X-%40sadik__fr-111111?style=for-the-badge&logo=x&logoColor=white" alt="X @sadik_fr" />
  </a>
</p>

<p>
  <img src="https://img.shields.io/badge/Kotlin-2.1.20-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin 2.1.20" />
  <img src="https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?style=flat-square&logo=jetpackcompose&logoColor=white" alt="Jetpack Compose" />
  <img src="https://img.shields.io/badge/Media3-1.6.1-0EA5E9?style=flat-square" alt="Media3 1.6.1" />
  <img src="https://img.shields.io/badge/Android-8.0%2B%20(API%2026)-3DDC84?style=flat-square&logo=android&logoColor=black" alt="Android 8.0+" />
  <img src="https://img.shields.io/badge/License-MIT-F59E0B?style=flat-square" alt="MIT License" />
</p>

</div>

---

## Core Capabilities

| Feature | Details |
| :--- | :--- |
| **Liquid Glass Player** | Dynamic artwork palette extraction, frosted RenderEffect surfaces, drag-to-collapse sheet, and reorderable queue. |
| **Smart DJ & Crossmix** | Dual-deck ExoPlayer transitions (`Smooth Blend`, `Bass Swap`, `Pro Club Mix`, `Echo-Out Drop`, `Filter Sweep`) with BPM beat-matching and headroom limiting. |
| **Audio Lab & Sleep Timer** | 10-band RBJ peaking EQ, sub-bass shelf, mid-side stereo width, loudness normalization, silence skip, and fade-out Sleep Timer (`10m–60m` or end of track). |
| **Party Sync & Friends** | Global PIN rooms (`AES-256-GCM` encrypted), Host Allow/Decline entry review, shared playback controls, min-RTT NTP + elastic speed sync (`<= 40ms` deadband), and `ECDSA`-signed `@username` invites. |
| **Spotify Importer & Library** | Zero-login full playlist/album matching (`>100` tracks paginated), playlist renaming, offline downloads, and local `MediaStore` Hi-Fi scanner. |
| **Synced Lyrics & Stats** | Multi-provider word-level/line lyrics (`TTML`/`ELRC`/`LRC`), offline lyrics cache, optional AI Mix/Translation, ListenBrainz/Last.fm scrobbling, and exact Listening Stats with share cards. |
| **Battery & Update Ready** | Media3 Hardware Audio Offload when DSP is bypassed, Smart Party Socket Sleep, GitHub soft/force updater, and privacy-safe opt-in diagnostics. |

---

## Modular Architecture

```text
Songly/
├── core/
│   ├── model/       # Immutable domain models (Track, Playlist, LyricsDocument, PlaybackUiState)
│   ├── network/     # OkHttp + Ktor + Kotlinx Serialization networking stack
│   ├── database/    # Room DB (v3) with @Upsert integrity + encrypted DataStore settings
│   └── ui/          # Theme, Palette accent extraction, Liquid Glass modifiers & shared rows
├── source/
│   ├── api/         # MusicSource & SourceRegistry abstraction
│   ├── local/       # Android MediaStore local Hi-Fi audio scanner
│   ├── innertube/   # YouTube Music catalog & stream pipeline
│   └── extra/       # Extended audio catalogs, Navidrome/Subsonic & custom extension servers
├── lyrics/          # Multi-provider lyrics resolver, cache & translation helpers
├── playback/        # Dual-deck SonglyMediaService, Audio Offload, DSP processor, Crossmix & Queue
└── app/             # Jetpack Compose UI, Party Sync, Spotify importer, Updater & Telemetry
```

---

## Build & Release Configuration

### Run Tests & Debug Build

```powershell
.\gradlew.bat :core:model:test testDebugUnitTest
.\gradlew.bat :app:assembleDebug
```

### Signed Release APK

1. Keep your signing keystore and `keystore.properties` **local only** (both are ignored in `.gitignore`).
2. Configure optional launch endpoints in `local.properties` before compiling:

```properties
UPDATE_MANIFEST_URL=https://raw.githubusercontent.com/Sadik47x/Songly/main/release/update.json
TELEMETRY_ENDPOINT=https://your-worker.workers.dev/event
FEEDBACK_URL=https://github.com/Sadik47x/Songly/issues
SONGLY_DISCORD_APP_ID=YOUR_DISCORD_APP_ID
```

3. Build the minified signed release APK:

```powershell
.\gradlew.bat :app:assembleRelease
```

---

## Privacy & Connect

- **Privacy First:** Anonymous usage/crash counters use a random SHA-256 install hash only when configured and opted in under **Settings → Updates & Privacy**. Tokens, handles, and listening histories are never collected.
- **Developer:** **Sadik Mondal** — [GitHub (Sadik47x)](https://github.com/Sadik47x) • [LinkedIn (sadik-mondal)](https://www.linkedin.com/in/sadik-mondal) • [Instagram (@sadik.yr)](https://www.instagram.com/sadik.yr/) • [X (@sadik_fr)](https://x.com/sadik_fr)

---

<div align="center">
  <sub>Licensed under the <a href="./LICENSE">MIT License</a> • Built with care by Sadik</sub>
</div>
