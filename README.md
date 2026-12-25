<h1 align="center">
  <picture>
    <source media="(prefers-reduced-motion: reduce)" srcset="docs/media/rhythmos-banner-static.svg">
    <img src="docs/media/rhythmos-banner.svg" alt="Rhythmos" width="1120">
  </picture>
</h1>

<p align="center">An open-source Android music player by TAIKORIS with background playback, offline listening, and song identification.</p>

<p align="center">
  <a href="https://github.com/taikoris/Rhythmos/releases/latest/download/Rhythmos.apk"><strong>Download APK</strong></a>
  &nbsp;·&nbsp;
  <a href="https://github.com/taikoris/Rhythmos/releases/latest">Release notes</a>
</p>

<p align="center">
  <a href="https://github.com/taikoris/Rhythmos/releases/latest"><img src="https://img.shields.io/github/v/release/taikoris/Rhythmos?label=Latest%20release&amp;style=flat-square&amp;labelColor=252831&amp;color=ffc17a" alt="Latest Rhythmos release"></a>
  <a href="https://github.com/taikoris/Rhythmos/releases"><img src="https://img.shields.io/github/downloads/taikoris/Rhythmos/Rhythmos.apk?displayAssetName=false&amp;label=APK%20downloads&amp;style=flat-square&amp;labelColor=252831&amp;color=ffc17a" alt="Total Rhythmos APK downloads on GitHub"></a>
</p>

## Install and update

Rhythmos runs on **Android 8.0 and newer**. Open the downloaded APK in Android's installer. Rhythmos shows a pop-up when it finds a new release while open and can send an Android notification in the background. Use **Settings → App updates** to check manually or enable auto-download on unmetered connections. Rhythmos verifies the APK before opening the installer.

The download badge totals downloads of **Rhythmos.apk** across GitHub Releases. Repeat downloads and updates can increase the count. The badge reads public release statistics and requires no in-app tracking.

## Playback and library

- **Discover and search** YouTube Music charts, playlists, releases, and public YouTube videos. **For you** mixes songs based on recent plays and likes. Search by title or artist, filter by media type, or paste a YouTube link.
- **Play in the background** with Android notification and lock-screen controls. Switch between Audio and Video from Now Playing, change speed from 0.5× to 2×, or set a sleep timer for 1 to 180 minutes. Rhythmos remembers your playback position and speed.
- **Manage the queue** by reordering songs, removing played tracks, shuffling upcoming tracks, or saving the queue as a playlist. Rhythmos fetches additional playlist pages near the end. Turn on **Autoplay related songs** or start song radio to keep listening.
- **Tune streaming** with Standard, Adaptive, or Data Saver audio quality. Rhythmos preloads the next track when bandwidth allows.
- **Follow lyrics and captions** in Now Playing. Tap a timestamped line to seek, or open **Captions** for the video's YouTube transcript when available. Rhythmos caches lyrics and captions it has loaded. [LRCLIB](https://lrclib.net)
- **Listen offline** by downloading tracks or entire playlists. **Library → Downloads** shows transfer speed, time remaining, and pause or resume controls. Completed songs are saved as `.m4a` files in **Downloads/Rhythmos**. Enable **Wi-Fi-only downloads** to wait for an unmetered connection, or import your own audio under **Library → On this device**.

## Identify music

Open **Identify → Listen** to match music with Shazam without an API key. **Auto Identify** listens in the background until you tap **Stop**. On Android 10 and newer, **Identify device audio** can listen to audio from an app that allows capture. The launcher shortcut, widget, and Quick Settings tile open Identify.

Rhythmos generates an audio fingerprint on your device and sends it via an unofficial Shazam interface. AudD is available as an optional provider with your own API token. You can retry or delete a saved clip after a failed connection, and star, share, or search for matches from your local history. [Shazam](https://www.shazam.com/) · [AudD](https://audd.io/)

## Build from source

Use **JDK 17**, Android SDK Platform **36**, and Android SDK Build-Tools **36.0.0**. Set `ANDROID_HOME` to your SDK path or select the SDK in Android Studio.

```sh
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

<details>
<summary>Package and publish a signed release</summary>

Export `RHYTHMOS_RELEASE_KEYSTORE`, `RHYTHMOS_RELEASE_KEY_ALIAS`, `RHYTHMOS_RELEASE_STORE_PASSWORD`, and `RHYTHMOS_RELEASE_KEY_PASSWORD`, then run `bash scripts/package-release.sh`. The script checks alignment and verifies the signature before writing `Rhythmos.apk`. Set `RHYTHMOS_EXPECTED_SIGNER_SHA256` to check the signing certificate against a previous release.

Increase `versionCode`, publish a stable GitHub release with a matching `vX.Y.Z` tag, and attach the signed `Rhythmos.apk`. Keep the package ID and signing certificate for in-place Android updates. Rhythmos checks the asset digest from the release feed.

</details>

## Credits

- **TAIKORIS** publishes Rhythmos. [TAIKORIS on GitHub](https://github.com/taikoris)
- **FarhanZihadi** leads core development and maintenance. [GitHub](https://github.com/FarhanZihadi) · [Facebook](https://www.facebook.com/Farhan.Zihadi) · [Instagram](https://www.instagram.com/farhan.zihadi)
- **Sakibul Hasan Nirob (Heisenberg)** contributed the original idea.

Rhythmos uses Jetpack Media3 for playback and downloads. The music catalog depends on what YouTube serves to guest clients in your region. The app credits ytm-rs and Brave Shields as design references and includes the Instrument Sans and ShazamIO license notices. [Jetpack Media3](https://developer.android.com/media/media3) · [ytm-rs](https://github.com/grapedjuice/ytm-rs) · [Brave Shields](https://github.com/brave/adblock-rust) · [License notices](licenses)

## License

This fork is distributed under the **GNU General Public License v3.0** (see [LICENSE](LICENSE)), because it bundles [zemer-cipher](https://github.com/ZemerTeam/zemer-cipher) by ZemerTeam (GPL-3.0, pinned commit `792714e`) for YouTube signature/n deciphering and BotGuard PoToken generation. Its license text is in [licenses/zemer-cipher-GPL-3.0.txt](licenses/zemer-cipher-GPL-3.0.txt). Existing credits above (TAIKORIS, FarhanZihadi as lead developer, Sakibul Hasan Nirob for the original idea) remain unchanged.
