<div align="center">

<img src="https://img.shields.io/badge/%E2%99%AB%20SONGLY-Android%20Music%20Player-0F172A?style=for-the-badge&labelColor=6366F1&color=0F172A" alt="Songly Banner" height="44" />

<h3>Liquid Glass UI • Dual-Deck Crossmix • 10-Band EQ • Synced Lyrics • Party Sync</h3>

<p>
  Native Android music player built with Kotlin, Jetpack Compose, and Media3 ExoPlayer.<br/>
  No ads, no subscriptions, and full support for multi-source streaming, local audio, and real-time shared listening.
</p>

<p>
  <a href="https://github.com/Sadik47x/Songly/releases/latest">
    <img src="https://img.shields.io/badge/Download-APK%20v1.0.6-10B981?style=for-the-badge&logo=android&logoColor=white" alt="Download APK v1.0.6" />
  </a>
  <a href="https://applix-store.pages.dev/apps/songly">
    <img src="https://img.shields.io/badge/Get%20on-Applix%20Store-18181B?style=for-the-badge" alt="Applix Store" />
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

## Install APK

1. Download **`Songly-v1.0.6.apk`** from [**Applix Store**](https://applix-store.pages.dev/apps/songly) or [**GitHub Releases**](https://github.com/Sadik47x/Songly/releases/latest).
2. Open the APK on your Android device (**Android 8.0 Oreo** or newer) and tap **Install**.
3. If Google Play Protect asks to scan an app installed outside the Play Store, allow the quick scan or choose **Install anyway** — Songly is open source and built directly from this repository.

> **In-App Updates:** Songly checks [GitHub Releases](https://github.com/Sadik47x/Songly/releases) for newer versions so you can download and install updates without hunting for links again.

---

## Features

### Playback, Search & Discovery
- **Home, Daily Mixes, On Repeat & Live Charts:** Real-time **Top 50** & **Trending 20** streaming charts with country switcher, **Daily Mix 1–3**, 30-day **On Repeat**, and seasonal/mood shelves.
- **Zero-Repeat Featured For You:** Recommends brand-new unheard tracks beyond your history & likes and rotates fresh selections across app launches and refreshes.
- **Artist Profiles, Lyric/Mood Search & Swipe Gestures:** Rich artist pages (Popular Songs, Albums/EPs, Similar Artists), mood/genre & lyric/typo search across parallel sources, voice search (`RecognizerIntent`), swipe-right to **Play Next**, and swipe-left to **Like/Save**.
- **Spotify Playlist Importer:** Paste any public Spotify playlist or album link (handles 100+ track playlists automatically, no Spotify login needed), rename playlists anytime, and download tracks for offline playback.
- **Full Queue, Shuffle & Repeat Control:** In-place non-destructive shuffle, seamless `Repeat All` / `Repeat Once (1)` sync across Dual-Deck Crossmix, drag-to-reorder tracks, and optional mini-player toggle.

### Audio Lab, Smart DJ & Sleep Timer
- **Dual-Deck Crossmix (`Deck A` / `Deck B`):** Beat-aware transitions with 6 selectable styles — **Smooth Blend**, **Pro Club Mix**, **Echo-Out Drop**, **Bass Swap**, **Filter Sweep**, and **Chill Drop**.
- **Auto-Cut Mix:** Automatic highlight segment transitions with BPM beat tracking and soft-knee headroom limiting.
- **10-Band Studio Equalizer & Vibe DSP:** ISO bands (`32 Hz` to `16 kHz`) with presets (**Flat**, **Deep Bass**, **Audiophile**, **Vocal Focus**, **Club / EDM**, **Warm Acoustic**, **Late Night**, **Custom**), preamp, sub-bass shelf, mid-side stereo spatializer, live **Slowed + Reverb**, **8D Spatial Orbit**, **Karaoke Vocal Cut**, RMS loudness auto-leveling, and silence skipping.
- **Sleep Timer:** Preset countdown timers (`10m` – `60m`) or **End of Current Track** with a smooth volume fade-out before pausing.
- **Custom AI Mixes & Flow:** Optional bring-your-own OpenAI-compatible key for prompt-driven mixes (plus an offline local taste engine fallback) and **Flow**, a vertical full-screen track discovery feed.

### Liquid Glass UI, Beat Glow & Lyrics Story Cards
- **4K Artwork & Adaptive Glow Player:** Ultra-HD CDN artwork upgrader (`1200x1200` Apple/YTM + `maxresdefault` YouTube fallback interceptor), layered Home hero banners, dynamic Palette accent extraction, sub-bass Beat-Reactive Player Glow (auto hardware-offload handoff), frosted glass blur (`RenderEffect`), Pure Black AMOLED theme, and smooth swipe-down collapse.
- **Lyrics Engine v2 & Story Cards:** Multi-provider parallel fetching across Unison, BetterLyrics, YouLyPlus, LrcLib (two-pass), YouTube Music Official Lyrics, Paxsenix, SimpMusic, YouTube Captions & KuGou, with one-tap **Source Switcher**, **Manual Song Search**, `Aa` Romanization/Translation, `Normal/Large` typography toggle, animated instrumental `• • •` interlude dots, and auto-fit 1080x1920 PNG Story Cards.

### Party Sync, Blends, Friends & Ecosystem
- **Low-Ping Edge & Hotspot/Wi-Fi Direct Rooms:** Host or join synchronized listening rooms over encrypted Cloudflare Edge WebSockets + automatic Wi-Fi Direct / hotspot LAN socket upgrade, min-RTT NTP clock compensation, Bluetooth offset slider, **Friend & Room Taste Blend (`% Match`)**, **Guest Queue Suggestions**, and collapsible room invites.
- **Permanent `@username` Registry & Zero-Knowledge PIN:** Cloudflare D1 permanent handles with 24h cooldown, automatic `@username` rename sync to existing friends, 30-day persistent D1 friend inbox, and encrypted AES-GCM **Recovery PIN** restore across devices.
- **Privacy-Safe Diagnostics & Ecosystem:** **Last.fm** scrobbling, **ListenBrainz**, **Discord Rich Presence** (via optional user token in Settings), **Android Auto** playback controls, opt-in anonymous daily usage batching, and direct in-app feedback connected to [Applix](https://applix-store.pages.dev).

---

## Privacy, Battery & Permissions

Songly contains **zero ads**, **zero analytics brokers**, and never uploads your listening history or third-party account tokens.

| Feature / Permission | Why Songly Requests It |
| :--- | :--- |
| `INTERNET` / `ACCESS_NETWORK_STATE` | Streaming audio, synced lyrics, Party Sync rooms, scrobbling, and update checks. |
| `READ_MEDIA_AUDIO` / `READ_EXTERNAL_STORAGE` (<= Android 12) | Scanning local music folders already on your phone. |
| `POST_NOTIFICATIONS` | Media controls, Party Sync admission prompts, and friend invites. |
| `REQUEST_INSTALL_PACKAGES` | Strictly optional — only used when you tap **Update Now** inside Settings. |

- **Hardware Audio Offload:** When EQ and DSP effects are switched off, ExoPlayer hands audio decoding off to hardware for lower battery drain.
- **Clean Shutdown:** Swiping Songly away from Recents tears down active playback and stops the foreground media service cleanly.

---

## Modular Architecture

```text
Songly/
├── core/
│   ├── model/       # Domain models (Track, Playlist, LyricsDocument, DSP & UI state)
│   ├── network/     # OkHttp + Ktor + Kotlinx Serialization networking layer
│   ├── database/    # Room database (with @Upsert playlist safety) + DataStore preferences
│   └── ui/          # Compose Material 3 theme, dynamic artwork palette & Liquid Glass surfaces
├── source/
│   ├── api/         # Unified MusicSource & SourceRegistry contracts
│   ├── local/       # MediaStore local audio scanner
│   ├── innertube/   # YouTube Music search, browse & stream resolution
│   └── extra/       # Extended streaming sources & custom server addons
├── lyrics/          # Multi-provider lyric resolver, parser & offline cache
├── playback/        # Dual-deck Media3 service, Audio Offload, Biquad DSP, Crossmix & Queue
└── app/             # Compose UI, Party Sync, Spotify importer, Scrobbling & In-App Updater
```

---

## Build from Source

**Requirements:** JDK 17+, Android SDK Platform 36 (`minSdk 26`, `targetSdk 36`).

```powershell
# Run unit tests
.\gradlew.bat :core:model:test :lyrics:testDebugUnitTest :app:testDebugUnitTest

# Build debug APK
.\gradlew.bat :app:assembleDebug
```

**Core Stack:** Kotlin `2.1.20` • Jetpack Compose (`2025.04.01` BOM) • AndroidX Media3 `1.6.1` • Hilt `2.56.1` • Room `2.7.1` • Ktor `3.1.2` • OkHttp `4.12.0` • Coil `3.1.0`

---

## Connect

Developed by **Sadik Mondal**

- **GitHub:** [@Sadik47x](https://github.com/Sadik47x)
- **LinkedIn:** [sadik-mondal](https://www.linkedin.com/in/sadik-mondal)
- **Instagram:** [@sadik.yr](https://www.instagram.com/sadik.yr/)
- **X (Twitter):** [@sadik_fr](https://x.com/sadik_fr)

---

<div align="center">
  <sub>Released under the <a href="./LICENSE">MIT License</a></sub>
</div>
