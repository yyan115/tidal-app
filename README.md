<p align="center">
  <img src="docs/branding/opentune-mark.svg" width="96" alt="OpenTune icon">
</p>

<h1 align="center">OpenTune</h1>

<p align="center">An unofficial, full-featured open source music player for TIDAL, with local playback support.</p>

<p align="center">
  <a href="https://github.com/yyan115/tidal-app/actions/workflows/check.yml"><img src="https://github.com/yyan115/tidal-app/actions/workflows/check.yml/badge.svg" alt="Check"></a>
  <a href="https://github.com/yyan115/tidal-app/releases"><img src="https://img.shields.io/github/v/release/yyan115/tidal-app?include_prereleases" alt="Release"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/yyan115/tidal-app" alt="License"></a>
  <a href="https://github.com/yyan115/tidal-app/stargazers"><img src="https://img.shields.io/github/stars/yyan115/tidal-app?style=flat" alt="Stars"></a>
</p>

Stream your TIDAL library in lossless quality, with synced lyrics, offline listening, and more. Add your own music files and folders, and listen to them alongside your TIDAL library. OpenTune has no ads, analytics or tracking whatsoever. TIDAL's own data collection still applies.

> [!NOTE]
> OpenTune is currently in early access, so features may change or break between versions. If you find a bug or have an idea for a feature, please open an issue. Your feedback is welcome!
>
> If you like OpenTune or find it helpful, please consider starring the repository.

<p align="center">
  <img src="docs/screenshots/home.png" width="23%" alt="Home with a track to continue and saved albums">
  <img src="docs/screenshots/player.png" width="23%" alt="Player showing the source format">
  <img src="docs/screenshots/lyrics.png" width="23%" alt="Lyrics that follow the song">
  <img src="docs/screenshots/themes.png" width="23%" alt="The theme picker with a live preview">
</p>

## Install

OpenTune needs Android 10 or later. Download the APK from the [Releases](https://github.com/yyan115/tidal-app/releases) page.

[Obtainium](https://obtainium.imranr.dev/) users can add `https://github.com/yyan115/tidal-app` and turn on **Include prereleases** to receive updates automatically.

Signing certificate SHA-256:

```text
4C:75:C0:15:05:B6:F2:A3:CF:88:57:6E:D4:A6:DA:93:AF:BD:13:D1:17:CF:7A:3A:C3:41:0C:AB:B9:66:B6:24
```

To verify the build provenance attestation:

```sh
gh attestation verify opentune-<version>.apk --repo yyan115/tidal-app
```

## Features

**TIDAL**

Fully fledged TIDAL support, such as:
- Lossless streaming up to 24-bit/192 kHz
- Home page with mixes, radio, new releases, genres and moods
- Artist and album pages with biographies, reviews and credits
- Full library and playlist management
- Track and artist radio with autoplay
- Queue reordering, shuffle, sleep timer and volume normalization
- Android Auto, lock screen and notification controls
- And more

**Custom features**

Features added by OpenTune, some of which are experimental:
- Full transparency of the source codec, bit depth and sample rate shown in the player
- Avoid repeats, with a custom time period
- Listening history and statistics, with backup and restore
- Music visualizer
- Equalizer (EQ)
- Bit-perfect USB output (Android 14 and later)
- ListenBrainz support

## Privacy

OpenTune has no ads or analytics of its own and never receives your password. Sign-in is handled on TIDAL's own website through OAuth. Depending on the features you use, data is sent to:
- TIDAL for music playback
- GitHub to check for updates **(on by default, recommended)**
- ListenBrainz for scrobbling

OpenTune asks for minimal permissions, which are all optional:
- Notifications on Android 13 and later, to show download progress
- App links, to open supported TIDAL links in the app

## Disclaimer

OpenTune is an independent project and is not affiliated with, endorsed by or sponsored by TIDAL. TIDAL is a trademark of its owner.

Streaming requires a TIDAL subscription. OpenTune uses TIDAL's unofficial interfaces, so TIDAL can change or block them without notice. You are responsible for following TIDAL's terms of service.

## Build

JDK 21, Android SDK 37.1 and Android build tools 36.0.0 are required.

Set `ANDROID_HOME` or put the SDK path in an untracked `local.properties` file.

```sh
./gradlew :app:assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`. Debug and release builds use different application IDs, so both can be installed together.

## Contributing

If you find a bug or have an idea for a feature, please [open an issue](https://github.com/yyan115/tidal-app/issues/new/choose). For any security issues, you can report them privately [here](https://github.com/yyan115/tidal-app/security/advisories/new). Code contributions are not accepted at the moment.

## License

Licensed under [Apache-2.0](LICENSE). The licenses of the libraries and fonts used are listed under Settings in the app and in [THIRD_PARTY_NOTICES.txt](app/src/main/assets/licenses/THIRD_PARTY_NOTICES.txt).
