# Revera OriginOS Edition

Personal ARM64 builds for the Vivo X300 Ultra. The application uses Revera's existing playback service and player UI. This fork retains Myspoti's attribution and GPL-3.0 licensing. [Revera](https://github.com/caruno-git/Revera) · [Myspoti](https://github.com/kota-zo/myspoti)

## Build and sign

Install JDK 17 and 21, Android SDK Platform 37.0, Android Build Tools 37.0.0, and platform-tools. Gradle runs on 21 and compiles the JVM modules with the Java 17 toolchain. Run the Gradle wrapper from `base/`. The version and version code are explicit inputs for upgrades. Keep the same key and increase the version code for subsequent installs.

| Profile | Release package | Intended use |
| --- | --- | --- |
| `revera` | `app.revera.dev` | Standard Revera package |
| `apple` | `com.apple.android.music` | OriginPlayer recognition candidate for global ROMs |
| `luna` | `com.luna.music` | OriginPlayer recognition candidate for ROMs that whitelist Luna |
| `spotify` | `com.spotify.music` | Personal Revera build with the Spotify launcher label and package recognition |

The compatibility profiles default to ARM64. For a standard build, explicitly pass `-Pabis=arm64-v8a` for one ARM64 APK. Debug builds append `.debug`, which excludes them from the package recognition test. The app's production package for the standard profile stays `app.revera.dev`.

Use an existing personal Android signing key, or create one with your JDK's `keytool`. Supply `MYSPOTI_KEYSTORE`, `MYSPOTI_KEYSTORE_PASSWORD`, `MYSPOTI_KEY_ALIAS`, and `MYSPOTI_KEY_PASSWORD` through the local process environment. Back up the key and password separately outside the checkout.

On Windows, the build script assembles each requested release, checks the package and ABI, verifies its signature, and emits an APK and a SHA-256 file in `artifacts/`.

```powershell
.\tools\build_originos.ps1
.\tools\build_originos.ps1 -Identity apple -VersionName 1.1.0-originos.2 -VersionCode 100107
.\tools\build_originos.ps1 -Identity spotify
```

The Spotify profile is an unofficial Revera build. Its release overlay in `base/app/src/spotify/res` supplies the Spotify icon and localized labels. All launcher aliases use the same mark, including after an upgrade. The account picker uses the Spotify full logo in both layouts. Project credits, support links and extension compatibility information still identify Revera.

On macOS or Linux, build and verify one profile at a time from `base/`. Copy its APK before building the next profile because the output filename is shared.

```sh
./gradlew :app:assembleRelease -Pabis=arm64-v8a -PoriginOsIdentity=revera \
  -PappVersionName=1.1.0-originos.1 -PappVersionCode=100106
apk=app/build/outputs/apk/release/app-release.apk
"$ANDROID_HOME/build-tools/37.0.0/aapt2" dump badging "$apk"
"$ANDROID_HOME/build-tools/37.0.0/apksigner" verify --verbose --print-certs "$apk"
shasum -a 256 "$apk"
```

GitHub Actions runs JVM tests and verifies the package identities using CI test signing. Personal release signing and APK distribution remain local. The Spotify profile can check a private update feed when built with one.

## Install on the Vivo

1. Choose one profile and verify its SHA-256 against the matching checksum file.
2. Check for an installed copy with that identity. Android allows one package per identity and requires the same signer for an update. Upstream Revera, Apple Music, Luna, and Spotify can each conflict with their corresponding personal build. Use a different profile or back up the installed app before removing it manually. Package IDs have separate application data and sign-in.
3. Enable USB debugging and accept your computer's ADB prompt. Replace the example filename with the APK you selected.

```text
adb devices
adb shell pm list packages app.revera.dev
adb shell pm list packages com.apple.android.music
adb shell pm list packages com.luna.music
adb shell pm list packages com.spotify.music
adb install -r artifacts/Revera-apple-arm64.apk
```

For manual sideloading, transfer the verified APK, open it through the phone's file manager, and allow that installer to install unknown apps when OriginOS prompts. Open Revera and sign in through its normal provider interface.

To update an existing installation, use the same package identity and signing key. Android keeps app data and the existing permissions with a normal replacement install. On Windows, select the connected device and installed profile. The script chooses a higher version code when `-VersionCode` is omitted.

```powershell
adb devices
$serial = Read-Host 'ADB device serial'
.\tools\build_originos.ps1 -Identity spotify -VersionName 1.1.0-originos.2 -UpdateDevice $serial
```

### Public update prompts

Starting with the first build containing this change, ARM64 Spotify releases without a private feed check [Sonolyth releases](https://github.com/ezrasong/sonolyth/releases). Install that first build manually. Checks are on by default at launch or resume (at most hourly after success) and every six hours while open. **Later** hides that version until you check manually in **Settings > About**. **Open page** takes you to the release to download and install the APK.

Publish a stable release tagged like `originos-1.1.0-16` with a matching `1.1.0-originos.16` version name, a higher Android version code and `Spotify-OriginOS-arm64.apk` signed with the same key. Merging source alone does not publish an update. Private builds use only their configured feed.

### In-app updates from the PC

On a Spotify build with the private feed configured, open **Settings → About → Check for updates** and choose **Update**. Android asks for confirmation and may ask you to allow installs from Spotify once. The PC must be online and reachable from the phone on the private network.

Publish a new build from Windows with the same signing key used for the app on the phone. The script chooses a higher Android version code when you omit it.

```powershell
$feed = Join-Path $env:LOCALAPPDATA 'ReveraUpdates'
.\tools\build_originos.ps1 -Identity spotify -VersionName 1.1.0-originos.5 -PublishTo $feed
```

The server reads `feed.json`, `certificate.pem`, and `private-key.pem` from that directory. The config holds an HTTPS `url` with a private path and the public `certificate` as base64 DER. The certificate must cover the PC's LAN address. Keep the whole directory outside Git. Start the server with `python tools/serve_personal_updates.py $feed`. If the PC address changes, reserve the old address on the LAN or configure the new address and install a bootstrap build for the new feed.

## Interoperability

Origin Ghost Player's public documentation describes the package allowlist and an Android media-session bridge. Revera owns its playback, so it publishes its own single `MediaSessionCompat` and MediaStyle notification from `PlaybackService`. The session exposes title, artist, album, duration, position, 640-pixel artwork when available, transport actions, and an activity intent. The implementation uses Android APIs. It requires neither a relay app nor notification access to other apps. [Origin Ghost Player](https://github.com/fvhde/origin-ghost-player) · [Media session guidance](https://developer.android.com/media/legacy/mediasession)

ROM allowlists can differ by region and update. Origin Ghost Player documents Apple Music for global ROMs and Luna for Chinese ROMs, including the larger lock-screen surface. On a Vivo X300 Ultra running Chinese OriginOS 7, the Spotify profile appeared in the lock-screen Origin Player and on the home-screen Origin Island. Verify each surface on other firmware, including always-on display. Revera provides lyrics in its own UI. Native synchronized lyrics would need a verified OriginOS interface. [Origin Ghost Player development notes](https://github.com/fvhde/origin-ghost-player/blob/main/docs/DEV.md) · [OriginPlayer discussion](https://www.reddit.com/r/Vivo/comments/1vrpqra/bring_any_media_player_to_originplayer/)

## Playback and SpotX research

SpotX patches installed desktop files, principally the `Apps/xpui.spa` archive, using client-version-specific patterns. Its installer validates the desktop version and archive entries. Separate JavaScript helpers and patch sets handle feature switches, ads, UI sections, and telemetry. The ARM64 Android app hosts the live Spotify Web Player, discovers its services at runtime, and uses a WebView message bridge. Versioned desktop archive patterns and telemetry rules would have different failure modes against the live web app. The fork uses a document generation on bridge messages and keeps existing client compatibility hooks in their original layer. [SpotX desktop patches at a583e60](https://github.com/SpotX-Official/SpotX/blob/a583e609ef2daf7702663538082043aa66a6b537/patches/patches.json)

The playback audit covered page readiness, renderer recreation, session refresh and 401/403/429 responses, Widevine probing, default-network changes, native transport, and extension handoff. A new page report used to replenish the timestamp that governed the buffering timeout. Recovery also reset its own retry counter after reloading, and queue restoration could compare against the cached old queue. The recovery budget now lives across those reports and page reloads. Audio-element progress establishes recovery. Requests are less likely to compete after a skip or reload, and an exhausted request clears its loading state. Renderer replacement, sign-in, native audio, Connect, and external source ownership continue to use their existing paths.

On native playback the first audio request waits for Android's foreground service confirmation. Prepared and recently played tracks can reuse their encrypted starting ranges in memory. The player keeps up to two previous ranges, each capped at 1 MiB, checks file identity and expiry, and releases them when the player stops. The WebView checks its active device and the live queue before preparing the next track. A lost skip or ad transition triggers a fresh state read before a retry or reload.

A paused local ad can get one resume attempt after a second. The page checks current Connect ownership again before sending it. An ad's end uses the same deferred-pick path whether observed through an event or a state read. The local watchdog leaves active ads alone and no longer uses the optional Connect ad setting to pre-skip songs or force an early WebView reload. A media error or ended element needs a second observation at least one second later before recovery. A stationary media clock gets eight seconds and a missing one gets twelve. The page can recover once in two minutes. Empty state updates during the break preserve the pending selection. Native recovery starts with the first ad event and stops on device change. The existing configurable Connect behavior stays in its own module. Spotify authentication, DRM, entitlements, and playback reporting continue through the provider. YouTube Music uses the shared page interface and now distinguishes a local timeout from cancellation of an obsolete request.

Settings → App → Playback diagnostics shows the last local timings per control and player. Both times start at the control handler. Dispatch ends at the call to the page or native audio player. Start ends at the first moving, unmuted media clock sample on the page or the native player's playing event. These estimates exclude speaker and Bluetooth output latency. The screen exports a report from a fixed set of state labels, timings, and counters. The playback report contains no account identifiers, raw application logs, authentication material, track metadata, or URLs.

## Verification tiers

- **JVM** exercises the page bridge, stale generations, skips and ads, the network hold, retry limits, auth and renderer-recovery fixtures, extension routing, and Android service helper logic.
- **Android emulator** can exercise WebView host detach, ordinary package startup, and the media-session contract using the debug package and instrumentation. To run the media-session test on an x86_64 emulator, use `./gradlew :app:connectedDebugAndroidTest -Pabis=x86_64 -Pandroid.testInstrumentationRunnerArguments.class=app.myspoti.host.android.PlaybackMediaSessionTest` from `base/`.
- **Physical X300 Ultra** verifies native discovery and output. Note the OriginOS region and version. Play and change tracks with the screen on and off, confirm one active session, check title/artist/album/artwork/progress/duration, use play/pause/next/previous/seek, and tap the native player to open Revera. Test lock screen, Origin Island, AOD, Bluetooth, Wi-Fi-to-cellular switching, and stop cleanup separately. Use `adb shell dumpsys media_session` to inspect Android's session while checking the actual Vivo surfaces on the phone.

## Update from upstream

[Sync Revera into OriginOS](https://github.com/ezrasong/sonolyth/actions/workflows/sync-originos.yml) runs daily at 09:23 UTC. To check sooner, select **Run workflow** on `main`. The workflow checks both [GitHub](https://github.com/caruno-git/Revera) and [Forgejo](https://revera.caruno.wtf/carunodev/Revera) and updates `feature/originos-edition`.

The [sync script](https://github.com/ezrasong/sonolyth/blob/main/.github/sync_originos.py) keeps the complete OriginOS versions of protected files, including playback, updates, package identity and regression tests. Review upstream changes to these files separately. The merge log lists each file kept. Add new personal files to the protection list on `main` when they need the same treatment.

The workflow checks the Android debug build, unit tests, instrumentation compilation and a test-signed Spotify ARM64 build. A separate job recreates the tested tree before pushing. Unresolved conflicts, failed checks or a changed revision stop publication. After resolving a conflict locally, rerun the checks and verify the Vivo surfaces when playback or WebView behavior changes. Personal release signing and installation stay local.
