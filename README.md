<div align="center">

# Resona

**Open-source Android local music player with a custom C++ 64-bit DSP engine, Auto-Mix DJ transitions, syllable-synced lyrics, and ListenBrainz charts.**

[![Latest Release](https://img.shields.io/github/v/release/FixPlot/Resona?style=for-the-badge&color=38bdf8)](https://github.com/FixPlot/Resona/releases/latest)
[![Android](https://img.shields.io/badge/Android-8.0%2B-34d399?style=for-the-badge&logo=android&logoColor=white)](https://github.com/FixPlot/Resona/releases)
[![Kotlin & C++](https://img.shields.io/badge/Kotlin%20%2B%20C%2B%2B17-7f52ff?style=for-the-badge)](https://github.com/FixPlot/Resona)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-f59e0b?style=for-the-badge)](LICENSE)

[Download APK](https://github.com/FixPlot/Resona/releases/latest) · [Features](#-features) · [Audio Engine](#-audio-engine--dsp) · [Build from Source](#-build-from-source)

</div>

---

## Screenshots

<p align="center">
  <img src="screenshots/player.jpg" width="23%" alt="Player" />
  <img src="screenshots/eq.jpg" width="23%" alt="64-bit Equalizer" />
  <img src="screenshots/lyrics.jpg" width="23%" alt="Syllable Lyrics" />
  <img src="screenshots/stats.jpg" width="23%" alt="ListenBrainz Stats" />
</p>

---

## Features

### Audio Engine & DSP
* **Custom C++ 64-bit Audio Pipeline** — native `AAudio` (Exclusive & Shared 32-bit float) and `AudioTrack` output with Media3 + FFmpeg decoding for FLAC, ALAC, Opus, WAV, MP3, and more.
* **Kaiser-Sinc Resampler & TPDF Dithering** — selectable 32-tap / 64-tap (SoX-grade) resampler and clean 16-bit TPDF dithering.
* **Graphic & Parametric Equalizer** — 10-band graphic and up to 32-band parametric EQ with **Classic (RBJ)** and **Analog (Vicanek)** filter curves, live 120Hz mirrored spectrum, and **Poweramp JSON / AutoEQ `.txt`** preset import.
* **Dynamics, Limiter & DVC** — soft-knee compressor with live GR meter, true-peak lookahead limiter, auto-preamp headroom, Direct Volume Control (system FX bypass + dynamic float headroom), and automatic per-device profiles (Speaker / Wired / Bluetooth).

### DJ Mixer & Smart Library
* **Auto-Mix Engine** — dual-deck transitions with beat-phase alignment, tempo matching, Bass Swap, HPF/LPF filter sweeps, dub echo tails, and integrated LUFS loudness normalization.
* **On-Device Audio Analyzer** — automatically extracts BPM, Camelot harmonic key, energy, LUFS, cue points, and 240-bar waveforms right on your phone.
* **Library & Playlists** — Tracks smart hub (New, Recently Played, Unplayed, Forgotten, Top 100), Artists with fetched avatars, Albums, Genres, Folders, Favorites, custom playlists, and `.m3u8` support.

### Lyrics & Personalization
* **Spicy Lyrics** — word- and syllable-synced canvas lyrics with background vocals, elastic cascade scroll, fluid cover artwork background, `.lrc` / `.ttml` import, and optional AI translation with word-by-word breakdown.
* **Poweramp-Style Tape Waveform** — smooth moving waveform scrubbing, classic waveform mode, Cover / Material You / AMOLED palettes, customizable blur & bottom gradient, and a flexible Sleep Timer (clock time, custom duration, end of track/playlist/queue with 10s fade-out).

### Optional Integrations (100% Offline-First)
Resona works completely offline out of the box. All online features are optional:
* **ListenBrainz** — native scrobbling with offline queue + Pano-style Scrobbles feed, period charts (1 week to Overall), listening activity graph, and genre tag cloud.
* **Voice AI DJ (Deck C)** — optional radio host powered by Gemini + Gemini TTS / Edge Neural TTS / local Android TTS with broadcast voice EQ & compression and text/voice vibe requests.
* **Discovery Radio & PC Connect** — mix similar tracks into Auto-Mix or stream your phone's FLAC library over local Wi-Fi.
* **Backup & In-App Updates** — single-file `.json` backup/restore (with optional API key stripping) and built-in GitHub Releases updater.

---

## Installation

1. Download the latest `Resona-v*.apk` from [**GitHub Releases**](https://github.com/FixPlot/Resona/releases/latest).
2. Install the APK on Android 8.0+ (arm64-v8a / armeabi-v7a).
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
