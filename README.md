<div align="center">
<img src="fastlane/metadata/android/en-US/images/icon.png" width="160" height="160" style="display: block; margin: 0 auto"/>
<h1>Meld-Improved</h1>
<p>A music client that fuses Spotify and YouTube Music into one seamless experience</p>

[![Latest release](https://img.shields.io/github/v/release/rahmanjimmy504-code/Meld-Improved?style=for-the-badge)](https://github.com/rahmanjimmy504-code/Meld-Improved/releases/latest)
[![GitHub license](https://img.shields.io/github/license/rahmanjimmy504-code/Meld-Improved?style=for-the-badge)](https://github.com/rahmanjimmy504-code/Meld-Improved/blob/main/LICENSE)
[![Downloads](https://img.shields.io/github/downloads/rahmanjimmy504-code/Meld-Improved/total?style=for-the-badge)](https://github.com/rahmanjimmy504-code/Meld-Improved/releases)

</div>

## What is Meld-Improved?

**Meld-Improved** is an Android music client that brings together Spotify and YouTube Music. It uses your Spotify account to power personalized recommendations, search, and home content, while streaming audio through YouTube Music.

It is a fork of [Meld](https://github.com/FrancescoGrazioso/Meld), which is itself a fork of [Metrolist](https://github.com/MetrolistGroup/Metrolist). See [Credits](#credits) for details.

The name "Meld" reflects the core idea: **melding** two music platforms into a single, unified listening experience.

### Why Meld-Improved?

- **Spotify's personalization**: Your top tracks, favorite artists, and curated playlists from Spotify drive the recommendations
- **YouTube Music's catalog**: Access YouTube Music's library for streaming, including rare tracks, live performances, and remixes
- **No setup required**: Log in with your Spotify account directly in the app. No developer dashboard, no Client ID, no extra steps
- **No Spotify Premium required**: Meld-Improved uses Spotify's data APIs (not streaming), so a free Spotify account is enough
- **Built-in recommendation engine**: A custom algorithm builds personalized queues from your Spotify listening history, without relying on deprecated API endpoints

## Features

### Spotify Integration
- **Spotify as search source**: Search results come from Spotify, with automatic YouTube Music matching for playback
- **Spotify as home source**: Home screen populated with your Spotify top tracks, top artists, playlists, and new releases
- **Spotify-only mode**: Hide all YouTube-based content and show only Spotify-powered sections on the home screen
- **Smart queue generation**: A recommendation engine builds radio-like queues from your Spotify taste profile (top tracks and artists across three time ranges, genre similarity, popularity matching)
- **Spotify library sync**: Access your Spotify playlists and liked songs directly in the app
- **Spotify-to-YouTube matching**: Fuzzy matching with local caching for fast, accurate track resolution
- **Manual match override**: If a Spotify track is matched to the wrong YouTube video, paste the correct YouTube link to fix it. The override is saved and takes priority over automatic matching
- **Spotify album browsing**: Dedicated album screen with full tracklist, metadata, and one-tap playback
- **Hybrid profile cache**: A three-tier data strategy (GraphQL, then REST API, then local database) with persistent caching for fast home screen loading on app restart, automatic rate-limit handling, and parallel artist image loading
- **Artist navigation**: Tap any Spotify artist on the home screen to open their YouTube Music artist page

### Lossless Audio (Experimental)
- **Qobuz backend**: Optional FLAC and Hi-Res (up to 24-bit / 192 kHz) streaming from the Qobuz catalog, replacing YouTube Music's lossy audio
- **Deterministic matching**: Uses ISRC (the universal track identifier shared by Spotify and Qobuz) to resolve Spotify tracks to their exact Qobuz counterpart
- **Persistent match cache**: Once a track is resolved on Qobuz, the match is saved locally, so later plays skip the search
- **Multi-backend fallback**: Several independent Qobuz resolvers are tried in sequence if the primary one is rate-limited or unavailable
- **Quality tiers**: Choose AAC 320 kbps, CD quality (16-bit / 44.1 kHz), or Hi-Res (up to 24-bit / 192 kHz)
- **Automatic YouTube fallback**: If a track is not on Qobuz, or all resolvers fail, playback silently falls back to the standard YouTube Music stream
- **Opt-in**: Disabled by default; enable it in the Spotify integration settings

### Core Music Features
- Play any song or video from YouTube Music
- Background playback
- Personalized quick picks
- Library management
- Listen together with friends
- Download and cache songs for offline playback
- Search for songs, albums, artists, videos, and playlists
- Live lyrics
- YouTube Music account login
- Sync of songs, artists, albums, and playlists to and from your account
- Skip silence
- Import playlists
- Audio normalization
- Adjust tempo and pitch
- Local playlist management
- Local file playback
- Reorder songs in a playlist or queue
- Home screen widget with playback controls
- Light, Dark, Black, and Dynamic themes
- Sleep timer
- Material 3 design
- Discord Rich Presence
- SponsorBlock and Musixmatch lyrics

## Download

Download the latest **Meld.apk** from the [Releases page](https://github.com/rahmanjimmy504-code/Meld-Improved/releases/latest) and open it on your Android device. You may need to allow installation from unknown sources in your phone's settings.

> **Only download from this repository's Releases page.** Do not install APKs from third-party sites.

## How the Spotify Integration Works

Meld-Improved connects to your Spotify account through a built-in WebView login. No developer setup or Client ID is required: