<div align="center">

# Resona

**Open-source, offline-first Android music player with a custom C++ 64-bit DSP engine, Auto-Mix DJ transitions, offline Daylist, syllable-synced lyrics, and rich audio personalization.**

[![Latest Release](https://img.shields.io/github/v/release/FixPlot/Resona?style=for-the-badge&color=38bdf8)](https://github.com/FixPlot/Resona/releases/latest)
[![Telegram](https://img.shields.io/badge/Telegram-@resona__player-26A5E4?style=for-the-badge&logo=telegram&logoColor=white)](https://t.me/resona_player)
[![Android](https://img.shields.io/badge/Android-8.0%2B-34d399?style=for-the-badge&logo=android&logoColor=white)](https://github.com/FixPlot/Resona/releases)
[![Kotlin & C++](https://img.shields.io/badge/Kotlin%20%2B%20C%2B%2B17-7f52ff?style=for-the-badge)](https://github.com/FixPlot/Resona)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-f59e0b?style=for-the-badge)](LICENSE)

[Download APK](https://github.com/FixPlot/Resona/releases/latest) · [Telegram Channel](https://t.me/resona_player) · [Features](#features) · [Audio Engine](#audio-engine--dsp) · [Build from Source](#build-from-source)

</div>

---

## Screenshots

<p align="center">
  <img src="screenshots/player.jpg" width="23%" alt="Player" />
  <img src="screenshots/eq.jpg" width="23%" alt="64-bit Equalizer" />
  <img src="screenshots/lyrics.jpg" width="23%" alt="Syllable Lyrics" />
  <img src="screenshots/stats.jpg" width="23%" alt="Listening Stats" />
</p>

---

## Features

### Audio Engine & DSP
* **Custom C++ 64-bit Audio Pipeline** — native `AAudio` (Exclusive & Shared 32-bit float) and `AudioTrack` output with Media3 + FFmpeg decoding for FLAC, ALAC, Opus, WAV, MP3, and more.
* **Kaiser-Sinc Resampler & TPDF Dithering** — selectable 32-tap / 64-tap (SoX-grade) resampler and clean 16-bit TPDF dithering.
* **Graphic & Parametric Equalizer** — 10-band graphic and up to 32-band parametric EQ with **Classic (RBJ)** and **Analog (Vicanek)** filter curves, live 120Hz mirrored spectrum, and **Poweramp JSON / AutoEQ `.txt`** preset import.
* **Dynamics, Limiter & DVC** — soft-knee compressor with live GR meter, true-peak lookahead limiter, auto-preamp headroom, Direct Volume Control (system FX bypass + dynamic float headroom), and automatic per-device profiles (Speaker / Wired / Bluetooth).

### Smart Library, Daylist & Auto-Mix
* **Offline Daylist & Home Hub** — personalized time-of-day mixes across 6 daily slots built offline from your listening history, TasteGraph, genres, and track moods, with one-tap save as playlist.
* **Pinch-to-Zoom Track Lists** — two-finger pinch smoothly switches between 6 layouts (from 2-column compact lists to large artwork grids), plus instant fast-scroll and custom `.m3u8` / in-app playlists.
* **TasteGraph & Smart Shuffle** — offline track-relation graph, time-of-day taste profile, session steering, and 36-hour anti-repeat cooldown.
* **Auto-Mix DJ Engine** — dual-deck transitions with beat-phase alignment, tempo matching, Bass Swap, HPF/LPF filter sweeps, dub echo tails, and integrated LUFS loudness normalization.
* **On-Device Audio Analyzer** — extracts BPM, Camelot harmonic key, energy, LUFS, cue points, and 240-bar waveforms locally on your device.
* **Track Moods & Valence (21 tags)** — view and manually edit each track's emotional valence and mood tags (or apply artist-wide with overwrite lock), with optional batch AI indexing from cached lyrics.

### Lyrics, Visuals & Navigation
* **Spicy Lyrics** — word- and syllable-synced canvas lyrics with background vocals, elastic cascade scroll, fluid artwork background, built-in `.lrc` / `.ttml` editor & import, and optional AI translation.
* **Visualizers & Themes** — live visualizers (background, immersive stage, and Desk Mode), moving Tape / Static / Squiggly / Minimal waveforms, Cover / Material You / AMOLED / Monochrome palettes, custom app icon & name, and per-section Back navigation with double-back exit protection.

### Optional Integrations (100% Offline-First)
Resona works completely offline out of the box — no account, no subscription, and no API keys required. Optional features include:
* **Local Listening Stats & ListenBrainz** — full on-device playback charts & history plus optional ListenBrainz scrobbling.
* **Discovery Radio & Plugins** — mix similar tracks into Auto-Mix via NewPipeExtractor + YT Music Automix, with extensible companion APK plugin support.
* **Voice AI DJ (Deck C)** — optional radio host supporting Gemini, OpenAI, Claude, and OpenAI-compatible proxies with mood-aware text/voice requests and neural/local TTS.
* **PC Connect & Jam** — stream and control playback across devices over local Wi-Fi.
* **Backup & In-App Updates** — single-file `.json` backup/restore (with optional API key stripping) and built-in GitHub Releases updater.

---

## Installation

1. Download the latest `Resona-v*.apk` from [**GitHub Releases**](https://github.com/FixPlot/Resona/releases/latest) or the [**Telegram channel**](https://t.me/resona_player).
2. Install the APK on Android 8.0+ (`arm64-v8a` / `armeabi-v7a`).
3. Future updates can be downloaded and installed directly inside **Settings → Backup & Updates**.

---

## Build from Source

Requirements: **JDK 17**, **Android SDK (API 35)**, **Android NDK + CMake**.

~~~bash
git clone https://github.com/FixPlot/Resona.git
cd Resona
gradle assembleRelease
~~~

---

## License

Released under the [GNU GPL v3.0 License](LICENSE).
