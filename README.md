<div align="center">

<img src="src-tauri/icons/128x128@2x.png" width="112" alt="TKPlay logo">

# TKPlay

**A music and video player, downloader and built-in browser for Windows and Android: Ciel Edition.**

[![Latest release](https://img.shields.io/github/v/release/TKaanYT/TKPlay?label=download&color=22d3ee)](https://github.com/TKaanYT/TKPlay/releases/latest)
![Platform](https://img.shields.io/badge/platform-Windows%20%7C%20Android-blue)
[![Downloads](https://img.shields.io/github/downloads/TKaanYT/TKPlay/total?color=10b981)](https://github.com/TKaanYT/TKPlay/releases)

[Türkçe](README.tr.md)

![Player](screenshots/player.png)

</div>

## Download for Windows

For phones, see [Android app](#android-app).

1. Open the [latest release](https://github.com/TKaanYT/TKPlay/releases/latest).
2. Download `TKPlay_X.Y.Z_x64-setup.exe` and run it.
3. Install FFmpeg once. TKPlay needs it to convert audio and video:

```powershell
winget install Gyan.FFmpeg
```

> Windows SmartScreen may warn you because the installer is not code-signed. Click **More info → Run anyway**.

The app is in English and Turkish. It follows your Windows language, and you can change it in **Settings & Themes → Background & Look**.

## Features

- **Downloader.** Search or paste a link, pick audio, video or only the cover picture, quality, codec (H.264, H.265, VP9 or AV1), aspect ratio and subtitles. Downloads run in a queue you can pause and resume.
- **Clips.** Choose a part of a video on a timeline and download only that part, as a video or as sound.
- **Spotify, Deezer, Apple Music and Tidal lists.** Paste a public playlist, album, artist or song link. These sites lock their audio, so TKPlay reads the song names, finds each song on YouTube and downloads that. Songs that aren't on YouTube are listed with a warning and a copy button.
- **Player.** Local folders, mixed playlists and online streaming in one place, with synced lyrics, cover art, shuffle and repeat.
- **Built-in browser.** Tabs, private tabs, ad blocking, your own scripts, and one click to grab the media on a page.
- **Music finder.** Recognizes a song from your microphone or from the sound playing on your PC.
- **Copyright check.** Drop a file or paste a video link. It recognizes the music and estimates how risky it is to use in a video. This is an estimate, not legal advice.
- **Sound studio.** Removes background noise from voice recordings without the internet, changes the voice and pitch, 7-band equalizer, before/after listening. Saves as WAV, MP3, FLAC or M4A.
- **Automatic updates.** New versions are found here on GitHub and downloaded in the background. You choose when to install, and your music and settings stay.
- **56 themes.** Tensura, neon, nature and AMOLED looks, or your own background.
- **Quiet in the background.** When it is minimized, in the tray or behind other windows, it stops drawing and puts silent browser tabs to sleep. Music keeps playing.

## Screenshots

| Sound studio | Downloader |
|---|---|
| ![Sound studio](screenshots/studio.png) | ![Downloader](screenshots/downloader.png) |

| Copyright check | Themes |
|---|---|
| ![Copyright check](screenshots/copyright.png) | ![Themes](screenshots/themes.png) |

## Android app

TKPlay also runs on phones and tablets with Android 10 or newer.

1. Open the [latest release](https://github.com/TKaanYT/TKPlay/releases/latest) on your phone.
2. Download `TKPlay_X.Y.Z_android.apk`. If your phone says it can't install it, take the `_android_32bit.apk` file.
3. Tap the file and allow installing from this source. Play Protect may warn you because the app isn't from Google Play.

- The PC features except the sound studio: search and streaming, downloads, song lists, browser with tabs, music finder, copyright check and themes.
- A 10-band equalizer, and remote control of TKPlay on the PC.
- The playing song shows in the notifications and on the lock screen. When nothing is playing and you switch to another app, TKPlay closes itself to save battery.

The code is in [`mobile/`](mobile/) under the GPL-3.0 license.

## Build from source

You need [Node.js](https://nodejs.org) and [Rust](https://rustup.rs). It is built and tested with the `stable-x86_64-pc-windows-gnu` toolchain.

```powershell
npm install
npx tauri build --bundles nsis
```

If the folder path has non-English letters, set `CARGO_TARGET_DIR` to a plain path first, for example `C:\tkplay-target`.

Tests:

```powershell
cd src-tauri
cargo test --release --lib
```

## Notes

- Download and use only content you have the right to. You are responsible for following the law and each site's rules.
- TKPlay is a fan-made project. It is not affiliated with the creators of Tensura, YouTube, Shazam or any other service named here.
- Built with [Tauri](https://tauri.app), [React](https://react.dev), [yt-dlp](https://github.com/yt-dlp/yt-dlp), [FFmpeg](https://ffmpeg.org), [DeepFilterNet](https://github.com/Rikorose/DeepFilterNet) and [LRCLIB](https://lrclib.net).
