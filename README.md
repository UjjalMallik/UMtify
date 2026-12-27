<div align="center">

# UMtify

**An ad-free Android music player with lossless & Hi-Res streaming, a Float32 DSP engine, and a Liquid Glass interface.**

[![Latest version](https://img.shields.io/github/v/release/UjjalMallik/UMtify?label=latest+version&style=flat-square&color=e53935)](https://github.com/UjjalMallik/UMtify/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/UjjalMallik/UMtify/total?label=downloads&style=flat-square&color=546e7a)](https://github.com/UjjalMallik/UMtify/releases)
[![Android](https://img.shields.io/badge/Android-8.0%2B%20(arm64--v8a)-3a3f4a?style=flat-square)](#install)
[![Languages](https://img.shields.io/badge/languages-18-3a3f4a?style=flat-square)](#themes-backup--localization)
[![License](https://img.shields.io/badge/license-GPLv3-3a3f4a?style=flat-square)](LICENSE)

[Screenshots](#screenshots) · [Features](#features) · [Audio Engine](#audio-engine) · [Install](#install) · [Build](#build) · [License](#license)

</div>

## Screenshots

<div align="center">

<table>
  <tr>
    <td align="center"><img src="assets/Screenshot_Home.jpg" alt="UMtify Home — Listen Now, Recents, Evening Chill Smart Mix and Top Artists" width="240" /><br /><b>Home</b><br /><sub>Recents &amp; Smart Mixes</sub></td>
    <td align="center"><img src="assets/Screenshot_Explore.jpg" alt="UMtify Explore — mood, genre and vibe cards" width="240" /><br /><b>Explore</b><br /><sub>Moods, genres &amp; charts</sub></td>
    <td align="center"><img src="assets/Screenshot_Library.jpg" alt="UMtify Library — listening stats, Downloads, Local Music, Cached songs and playlists" width="240" /><br /><b>Library</b><br /><sub>Stats, downloads &amp; playlists</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="assets/Screenshot_Player.jpg" alt="UMtify Now Playing — square cover art, Stats for nerds pill, synced lyric line and wavy seekbar" width="240" /><br /><b>Now Playing</b><br /><sub>Quality pill &amp; synced lyrics</sub></td>
    <td align="center"><img src="assets/Screenshot_Settings.jpg" alt="UMtify Settings — Account, Listen Together, Audio quality, Downloads, Playback, Appearance" width="240" /><br /><b>Settings</b><br /><sub>Grouped, searchable settings</sub></td>
    <td align="center"><img src="assets/Screenshot_Widgets.jpg" alt="UMtify home-screen widgets — Crystal Vinyl, 2x2 card and 4x1 capsule on a launcher" width="240" /><br /><b>Widgets</b><br /><sub>Crystal Vinyl &amp; capsules</sub></td>
  </tr>
</table>

</div>

---

## At a glance

| | |
| :--- | :--- |
| **Lossless & Hi-Res streaming** | Network-gated quality ceilings per connection; 16-bit Lossless or 24-bit Hi-Res tier, with a fast lossy start that upgrades in the background at the exact playback position. |
| **Float32 DSP engine** | Manual 7-band EQ, Dynamic Tone pad, full PEQ with AutoEQ import/export, 7-preset 3D Surround, Spatial audio, Studio Master Clarity, loudness normalization and a −1.0 dBTP true-peak limiter. |
| **Sources & extensions** | YouTube Music and SoundCloud built in; JioSaavn, Internet Archive and Jamendo optional; addons, JS modules and bundled lossless extensions (Qobuz and Lossless FLAC, seeded on first run) queried in parallel. |
| **Player, your way** | 5 player interfaces, 9 seekbar styles, 9 player colour variants, a customizable bottom action bar, and a dedicated Offline page with Offline Star. |
| **Lyrics that keep up** | 15 selectable providers, word/syllable-synced and multicolor lyrics, translation and romanization, floating lyrics and shareable lyric cards. |
| **Dark, glassy, personal** | Dark / AMOLED / Dynamic Material 3 themes with 9 curated seeds or cover-art colour, Liquid Glass surfaces, custom fonts, font & display scaling, widgets and Android Auto. |

---

## Features

### Audio Engine

Everything runs through a Float32 DSP chain, so EQ, surround and limiting work on full-precision samples instead of a 16-bit bottleneck.

- **Three equalizers, one at a time** — Manual 7-band EQ with presets, a Dynamic Tone pad (tilt/contour), and a full **parametric EQ**: 1–20 bands (bell, shelves, low/high-pass, notch), ±15 dB, Q 0.1–18, with named saved profiles.
- **AutoEQ import/export** — load headphone correction profiles from `.txt` or JSON files (or paste), export your own; the profile preamp is applied exactly once and kept per mode.
- **3D Surround** — a custom Float32 processor (not the platform reverb): bass-anchored widening, crossfeed and room reflections, Center Anchor for vocals, 0–100% intensity, and moving-image speed control. Independent of the EQ master switch.
- **Spatial audio** — stereo widening for a more immersive feel; pauses automatically while 3D Surround or a device-rendered Dolby Atmos track is playing.
- **Studio Master Clarity**, **loudness normalization**, **preamp & balance**, optional speaker DSP bypass, and a **−1.0 dBTP true-peak limiter** as the final stage.
- **Bit-Perfect & USB DAC routing** — direct-sink output for USB DACs, with honest reporting of the negotiated format and sample rate.
- **Dolby, labelled honestly** — plain E-AC-3 is Dolby Digital Plus and is never called Atmos; only true E-AC-3 JOC / AC-4 renditions count as Dolby Atmos, and they are requested only when the device can actually render them, with a built-in binaural spatializer fallback otherwise.
- **Audio Pipeline & Stats for nerds** — a live, factual readout of the exact active stream: codec, measured bitrate, sample rate, bit depth, file size, source, DSP stages and output route. Unknowns say so instead of guessing.

<details>
<summary><b>3D Surround presets (7)</b></summary>

<br />

| Preset | Character |
| :--- | :--- |
| **Studio** | Static, controlled widening (default) |
| **Concert Hall** | Static, larger room reflections |
| **Cinema Sphere** | Static, widest cinematic image |
| **Late Night** | Static, softer and closer |
| **8D Orbit** | Image orbits around you (speed adjustable, 6–20 s) |
| **Wave Drift** | Image drifts side to side |
| **Twin Wave** | Two counter-moving waves |

Moving presets keep the bass anchored in the centre. 3D Surround pauses on the phone speaker (with speaker bypass on), on mono tracks, during device-rendered Dolby Atmos, in Bit-Perfect mode, and on offload/passthrough playback.

</details>

### Streaming, sources & offline

- **Per-network quality ceilings** — separate caps for Wi-Fi and mobile data (Low / Medium / High / Lossless). On a Lossless ceiling, playback instant-starts lossy and upgrades in the background to the best healthy lossless stream at the exact position; on a lower ceiling, lossless sources are bypassed completely.
- **Strict lossless tiers** — *Lossless* means stated 16-bit FLAC only; *Hi-Res Lossless* prioritizes valid 24-bit, keeps hunting across all enabled sources after a fast 16-bit start, and hot-swaps seamlessly when a valid 24-bit file passes verification.
- **Built-in sources** — YouTube Music and SoundCloud enabled out of the box; JioSaavn, Internet Archive and Jamendo available to switch on in Sources.
- **Addons, extensions & modules** — point UMtify at addon servers, install audio/download extensions, or load compatible JS modules. Every enabled source is queried **in parallel** for both streaming and download format picking — a fast answer never cancels the rest — with per-source diagnostics instead of silent absence.
- **Bundled extensions** — Qobuz and Lossless FLAC ship with the app and are seeded on first run; a curated catalog in Sources → Extensions lists more, and community extensions are discovered only when you tap Browse Community. Only login-free audio extensions are kept: anything needing website sign-in/verification is refused and removed.
- **Downloads with real tags** — pick the exact format and size per track; files land in `Music/UMtify` with embedded artwork, metadata and lyrics (FLAC/MP4/WebM taggers), at their own quality setting, with an optional Wi-Fi-only guard.
- **Dedicated Offline page** — Downloads, Local Music, Cached songs and Offline Star in one place; turning Offline Mode on cleanly stops online playback and takes you there, while local playback keeps playing.
- **Your own servers** — browse and stream from **WebDAV** and **SMB** shares, covers included.
- **Cache you control** — audio cache limit from 50 MB to 10 GB (or unlimited), with background eviction at the ceiling.

### Player & visual polish

- **5 player interfaces** — UMtify (Default), Arch Drop, Cassette Deck, Synth Vinyl and Halo Arch, each with **9 colour variants** (Dynamic cover-art colour, Dark, Olive, Terracotta, Ocean, Midnight, Velvet, Espresso, Pine) and a live preview.
- **9 seekbar styles** — Classic Wavy, DNA Helix, Pulse ECG, Segmented Dash, Heartbeat Monitor, Minimal Capsule, Spectrum Equalizer, Orbital Beads and Tactile Ruler.
- **Customizable bottom action bar** — choose which actions sit under the player, including a hideable **Equalizer** button; **Offline Star** for downloaded/local tracks and **Heart** for online tracks, never both at once.
- **Liquid Glass everywhere** — frosted glass cards, floating mini-player and bottom navigation (Home → Library → Search, profile at the thumb), with a translucent fallback for low-RAM devices, Power Saver or Reduce dynamic blur.
- **Full-square cover art** that stays width-first on every portrait phone, animated canvas artwork where available, a wave-ribbon visualizer, and smooth 60–120 Hz rendering with snapshot-first Home/Library (no blank or flickering first frame).
- **Home that knows the time** — Morning, Afternoon, Evening Chill and Late Night Smart Mixes built from your top songs, favourite artists and taste profile, plus Recents, Listen Again, Covers & remixes and Trending.
- **3 launcher icons** (Default, Liquid Glass, Liquid Glass Dark) and **3 home-screen widgets** (Now playing 2×2, Now playing 4×1, Crystal Vinyl).

### Library, lyrics & social

- **Local Music & Local Music Manager** — your on-device files with folders, sorting and artwork, alongside Downloads, Cached songs, Liked Music, playlists and listening history.
- **Lyrics from 15 providers** — word- and syllable-synced where the source supports it, **multicolor** synced highlighting, translation and romanization, floating lyrics over other apps, embedded-lyrics reading, and shareable lyric cards. Provider order and on/off choices are yours.
- **Crossfade & Automix** — gapless-style transitions with beat-aware Automix, plus a **sleep timer**, queue editing, shuffle/repeat and autoplay radio.
- **Listen Together** — share a code and play the same music, in sync, with friends.
- **Discord Rich Presence** — show what's playing, including audio-quality details (Hi-Res / lossless / Dolby) on the presence card.
- **Spotify import** — connect Spotify to bring your playlists in by link; **Android Auto** browsing for Downloads, Local Music and Playlists; **Chromecast** support; podcasts and radio through the catalogue.
- **Listening stats** — minutes, plays, top songs and artists, cached and shown instantly in Library.

<details>
<summary><b>Lyrics providers (15 selectable)</b></summary>

<br />

lrc.red · BiniLyrics · BetterLyrics · BetterLyrics Portato · PaxSenix · PaxSenix: Spotify · PaxSenix: Musixmatch · LyricsPlus · Unison · YouTube captions · YouTube Music · KuGou · LRCLIB · Musixmatch · Genius

Providers that return per-word or per-syllable timings are asked first by default; you can reorder or disable any of them in Settings. Some providers need your own API key, as noted in the app.

</details>

### Themes, backup & localization

- **Dark-only, by design** — Dark theme with optional **AMOLED black**, or **Dynamic** Material 3 colour graded from your cover art or one of **9 curated seeds** (Pixel Blue, Indigo, Soft Violet, Teal, Sage Emerald, Rose, Coral, Warm Amber, Slate Neutral), with an optional custom colour.
- **Typography & scaling** — Plus Jakarta Sans built in, custom font import, and independent font (80–135%) and display scale sliders that apply immediately, no restart.
- **Backup & restore** — export settings and listening history to a file and import them on another device.
- **18 interface languages**, switchable in-app without changing your phone's language.

<details>
<summary><b>Languages (18)</b></summary>

<br />

English · বাংলা (Bengali) · हिन्दी (Hindi) · Español (Spanish) · Français (French) · Deutsch (German) · Italiano (Italian) · Português (Portuguese) · Polski (Polish) · Русский (Russian) · Türkçe (Turkish) · Bahasa Indonesia (Indonesian) · 日本語 (Japanese) · ไทย (Thai) · Tiếng Việt (Vietnamese) · עברית (Hebrew) · 中文简体 (Simplified Chinese) · 中文繁體 (Traditional Chinese)

</details>

> **Desktop status:** UMtify ships for Android. The `:shared` and `:sharedUi` modules already carry JVM targets and desktop host interfaces as groundwork, but there is no desktop app or `.exe` release yet.

---

## Install

Download from [**GitHub Releases**](https://github.com/UjjalMallik/UMtify/releases/latest) — every release publishes **two APKs** with identical features; pick the one for your phone. UMtify can also check for updates from inside Settings, and each package updates itself from its matching release asset.

### Choose your APK

| | Standard | Vivo / iQOO (OriginOS) |
| :--- | :--- | :--- |
| **For** | All Android phones | Vivo / iQOO phones running OriginOS |
| **APK file** | `UMtify-v<version>-arm64-v8a.apk` | `UMtify-Vivo-Iqoo-OriginOS-arm64v8a.apk` |
| **Package ID** | `com.music.umtify` | `com.tencent.qqmusic` |
| **Architecture** | arm64-v8a (64-bit ARM) | arm64-v8a (64-bit ARM) |
| **Why** | The regular UMtify package. | Same app under the package identity OriginOS recognises, so the native **Atomic Island** media capsule works on the lock screen and status bar. |

> The two packages install side by side — switching does not overwrite or migrate the other app. Back up first (Settings → Backup & restore) if you move between them.

| Requirement | |
| :--- | :--- |
| **Android** | 8.0 or newer (minSdk 26, targetSdk 36) |
| **Architecture** | arm64-v8a (64-bit ARM), both packages |

<details>
<summary><b>Permissions, and why</b></summary>

<br />

| Permission | Used for |
| :--- | :--- |
| Internet, network/Wi-Fi state | Streaming, source lookups, per-network quality ceilings |
| Foreground service (media playback / data sync), wake lock, notifications | Background playback, downloads and the media notification |
| Read media audio / storage | Local Music, Downloads in `Music/UMtify`, backup import/export |
| Modify audio settings, Bluetooth connect | Output routing, Bluetooth device handling |
| Vibrate | Haptic feedback |
| Install packages | In-app update installs from GitHub Releases |

</details>

## Build

**Prerequisites:** JDK 17 for the release build (CI runs unit tests on JDK 21) and the Android SDK. The Gradle wrapper is included.

```bash
git clone https://github.com/UjjalMallik/UMtify.git
cd UMtify

# Release APKs (arm64-v8a): Standard + Vivo/iQOO OriginOS
./gradlew assembleProdRelease assembleOriginosRelease

# Unit tests (what CI runs on every push and PR)
./gradlew testProdDebugUnitTest
```

APKs are written to `app/build/outputs/apk/prod/release/app-prod-arm64-v8a-release.apk` and `app/build/outputs/apk/originos/release/app-originos-arm64-v8a-release.apk`. CI ([`android-build.yml`](.github/workflows/android-build.yml)) runs the unit tests first, then builds both release APKs on every push to `main`; a GitHub Release is published only from a manual run or a `v*` tag.

## Community

- **Telegram** — [Official Channel](https://t.me/umtify) for announcements, [Discussion Group](https://t.me/umtifydiscussion) for questions and feedback.
- **GitHub** — [Issues](https://github.com/UjjalMallik/UMtify/issues) for bugs and feature requests, [Releases](https://github.com/UjjalMallik/UMtify/releases) for downloads.

Contributions are welcome — please open an issue first for anything larger than a small fix, so the change can be discussed before you invest in it.

---

## Credits & disclaimer

UMtify is developed by [Ujjal Mallik](https://github.com/UjjalMallik) and is a fork of the open-source [BitChord](https://github.com/kushagrasinghx/BitChord) project by Kushagra Singh and its contributors — sincere thanks to the upstream project for the foundation. The sandboxed extension runner — the engine that installs and runs third-party audio/download extensions — was ported from [Orpheon](https://github.com/kota-zo/Orpheon) (GPL-3.0); Orpheon is that upstream engine, not a music source itself. Plus Jakarta Sans is included under the SIL Open Font License.

### Bundled extensions

Two audio extensions ship with the app and are seeded on first run; full credit to their authors, as named in each extension's manifest:

- **Lossless FLAC** by **Lossless Audio** — login-free lossless streaming and downloads, querying its upstream providers (including NetEase and Monochrome/Tidal) in parallel.
- **Qobuz** by **You** — Qobuz lossless streaming, downloads and lyrics through the extension author's API proxy.

Other extensions you install yourself (from a file, a URL, or Browse Community) are the work of their respective authors and are credited in Sources → Extensions by the name and author in their manifest.

UMtify is an unofficial, personal music client. It is not affiliated with YouTube, Google, Spotify, SoundCloud, JioSaavn, Dolby, Vivo, Tencent, or any other service it can connect to; all trademarks belong to their owners. Streams and lyrics come from the sources and providers you enable, on your own connection.

## License

Released under the **[GNU General Public License v3.0](LICENSE)**.

---
