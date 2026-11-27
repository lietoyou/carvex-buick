# carvex-buick

An Android bridge that brings Xiaomi CarWith video and audio to Buick head units over wireless CarPlay. It supports a configurable projection canvas, music and navigation cards, and touch and media controls.

This unofficial fork of [CarVeX](https://github.com/iamr0s/carvex-android) continues under [GPLv3](LICENSE). The first public Xiaomi build is `v0.9.34` (2026-11-27). [Download the APK](../../releases/tag/v0.9.34) · [中文](README.md)

**Provisional audio baseline: Xiaomi v0.9.23** (versionCode `20041`, build commit `6eb3526`, 2026-11-26). The baseline assumes audio mixing is enabled in **CarWith**. CarWith mixes music, navigation prompts and assistant replies into category `1`; the bridge sends that mix as `PCM16` on CarPlay `100/media` without separating it again. Music was audible in the test vehicle, and its log recorded `PCM16 / 48 kHz / stereo`. This baseline covers mixed playback, not microphone input or cellular calls.

**BOX OFF Xiaomi port**: based on upstream `aa7b750` and the `8.1.1-carplay.C+modes3` reference APK
(SHA-256 `f7a2ffed8dcfbad6125a6bae3712392a1e7f8379b638db58abecba7f2edff0a8`). Building does not require the original APK.
On Xiaomi v0.9.28, Devices > CarPlay-Bluetooth only targets the selected vehicle's Classic Bluetooth connection and never opens CarWith settings. On Android 17 or later an existing link is left alone; otherwise the app requests a connection to that address. A submitted request is not a confirmed link. Android may ask for a companion association for that vehicle; canceling stops the action. On older systems or if Android cannot accept the request, the app suggests manually connecting the vehicle in Bluetooth settings. Only a host start request begins the iAP2 handshake. The bridge registers cast and PCM callbacks after the receiver accepts video `RECORD`, then hands CarWith its input Surface. A receiver without a display gets audio only, without a cast request. The app composites CarWith onto the output canvas and H.264-encodes it once; there is no local splash or desktop fallback. A written frame does not confirm receiver display.
After control publication, a current authenticated iAP `0x4301` endpoint can connect without waiting for unobserved Bonjour or an invitation. Observed Bonjour metadata still participates in validation. Unreachable direct addresses fall back to the discovered address and its own port; discovery is still needed without `0x4301`. Bluetooth, pairing checks and encoding parameters are unchanged.
v0.9.12 fixes an empty `modesChanged` notification sent after declining `changeModes`, which could elicit a 422 and tear down the session. Only accepted, committed resource changes are announced. Resource arbitration, Bluetooth detection, Wi-Fi and control-stream disconnect handling are unchanged.
In v0.9.13 Xiaomi uses the modes3-B Bluetooth startup sequence: dial the selected accessory first, then listen for that same peer only if RFCOMM establishment fails. The first round waits for accessory detection and SYN; only synchronization silence reopens RFCOMM in the same direction for a phone-initiated second round. The captured path authenticates before identification and sends `4300` before `5702` when both handoff exchanges are declared. No unimplemented USB transport is advertised. Authentication never switches direction or round. Screen take, borrow and return use the reference priorities and loan IDs without stopping media. Wi-Fi, pairing and CarWith media still use this project's implementations. Vehicle validation is pending.
On Xiaomi, v0.9.14 reuses an identifiable, already connected vehicle Wi-Fi without asking Android to join again. If the SSID is hidden, the interface must match a specific IPv6 link-local peer from the current handshake; a frequency band alone is not vehicle identity. Otherwise each start may issue one exact-SSID request with a channel scan hint where supported. Android may ask for approval. After cancellation or timeout, start projection again to retry. `Wi-Fi path` shows reuse versus request, internet validation and whether the projection path is the system default. The app does not change the phone's default route.
In Xiaomi v0.9.16, Settings → Encoding settings → CarPlay music channel offers `100/media` (default), `102/media` and `100/compatibility` for the next connection. Upgrades preserve the v0.9.15 route but ignore old codec and sample-rate preferences. The app negotiates a supported output format only within the selected route's `/info` capabilities. If there is no match it reports music unavailable without switching routes. Navigation and voice assistant negotiate separately.
When the receiver declares an iAP2 media key component, the app decodes previous and next track from its descriptor and maps them to CarWith keys `8101` and `8102`. Holding or releasing the button does not skip another track. This input path is independent of the music audio channel. `iAP track key` identifies the press; `queued=true` only confirms enqueueing. Actual player behavior still needs an in-car test.
In v0.9.18, Devices → Encoding information shows the vehicle's last day/night mode, source, local receipt time and report count for this connection. Diagnostics record the initial `/info.nightMode` and each valid `setNightMode`, including repeats; a missing value does not imply daytime. The last 128 receiver samples are retained separately for export after restart and removed by Clear logs. Host theme changes are not vehicle samples.
In v0.9.19, Wallpaper settings → Auto switch → Follow vehicle (CarPlay) uses the chosen daytime slot by day and the other slot by night. Until the first recognized report, it uses the manually selected slot. The editor and export keep their selected slot. Independently of wallpaper settings, the Xiaomi bridge sends the latest known state after CarWith binds, then forwards changes. Unknown values are logged without changing the theme; reconnecting starts without a reading. CarWith 4.0.21 (`classes6.dex`, `com.xiaomi.ucar.carlife.j.r`, starting at `+0x35b`) accepts `carlife_change_theme` with integer `mode=0` for day or `1` for night only when its `day_night_mode=0`. `Host vehicle theme request` logs the Binder call, not proof that the UI changed. Vehicle validation is pending.
In v0.9.20, manually selected `102/media` with negotiated AAC-LC 48 kHz stereo requests `SETUP.audioLatencyMs=1000` instead of 100, matching iPhone requests on the same receiver. Sender pacing, other music formats, navigation and voice are unchanged. `Music host PCM first nonzero block` identifies nonzero CarWith media data. `Music receiver feedback` observes only the current 102 stream; `advancing` means its reported sample position increased, not that the speakers produced sound.
Xiaomi v0.9.21 removes the music route selector and ignores old selections on upgrade. No audio stream opens in advance. Explicit CarWith category `1` start/stop opens/closes `100/media`, without fallback to `102/media` or `100/compatibility`. Category `2` uses only `101/default`. When CarWith mixes music, navigation prompts and assistant replies into category `1`, they share that one playback stream; the bridge does not split them. Vehicle microphone input is separate.
v0.9.22 keeps these routes. For `100/media` PCM with negotiated RED, the writer includes the previous block only when the complete packet fits the vehicle Wi-Fi link MTU (1280 bytes assumed when unspecified). Otherwise it retains RED and sends the full current block. Diagnostics include the second music packet's actual size, any OS process exit description, and any warning before a reused Wi-Fi network is lost. Audible playback and the cause of link loss still need vehicle verification.
Xiaomi v0.9.23 adds Settings → Keep Bluetooth after CarPlay connects. On by default, it preserves the previous behavior (no disconnect request). When off, the next session sends the `disableBluetooth` request observed in the original APK and iPhone logs exactly once after projection handoff and authenticated runtime iAP control are both ready. Neither mode toggles the phone's Bluetooth radio or forces hands-free calling. `Vehicle HFP` logs report the selected car's hands-free profile, not the call audio route or audibility.
Assistant playback `3` and the host's vehicle microphone request share `100/speechRecognition` until both stop. Keys, arriving PCM and silent gaps do not change demand. Overlapping requests for one type wait until the host stops the incumbent and the receiver acknowledges its single-stream `TEARDOWN`. An unconfirmed teardown blocks reuse of that type for this connection. The test tone can borrow an active music route, not open one for the host. Audible output awaits in-car verification.
Diagnostics distinguish the host lease, video readiness, media callback registration, Surface handoff and the first written frame. An attempt that only bound the host releases it without calling `stopCast()`.
On Android 11 and later, exports also include recent system exit records for the app's main process. Compare timestamps with the session; reopening the device page does not prove a crash.
Settings → Video size shows separate width and height fields for the output and CarWith canvases, plus the lower-left position of CarWith. Position is in pixels measured right and up from the bottom left of the output canvas. Leave either dimension pair blank to use the selected `/info` display size. Both canvases follow the receiver by default, with CarWith at `(0,0)`. Saved changes apply on reconnect. Wallpaper is visible only in the margins.
A rectangle that no longer fits or an unsupported custom AVC canvas falls back to full-display composition for this session without overwriting preferences. An enabled, explicitly saved legacy layout keeps its visual position by converting its top offset to a bottom offset. The implicit legacy template is not retained.
The canvas requests `viewAreas`; touch mapping follows the effective layout and ignores border touches. The Xiaomi CarLife+ 8.8.5 host callback distinguishes `1` media, `2` TTS (such as navigation prompts), and `3` VR (assistant playback). The bridge preserves each PCM category and its start/stop events. CarVex still negotiates output with the receiver; three simultaneous streams are not guaranteed.
Users can select the phone microphone or retain the upstream negotiated route.

Xiaomi v0.9.26 forwards the current CarWith cover to the vehicle's native media card when authenticated iAP2 subscribes to artwork and negotiates a file session. Text and audio do not wait for the JPEG. The bridge accepts the host bitmap, bounded image bytes, granted `content:` URIs and HTTPS covers on selected music CDNs (no redirects). Unsupported URLs are not fetched. Repeated images are deduplicated and outdated conversions discarded. `Artwork SETUP`, `START` and `SUCCESS` distinguish an offer, a request for bytes and receiver acceptance; none proves the dashboard displayed it. A missing image does not force the dashboard to clear its cache. In-car validation pending.

On Xiaomi, Settings → Encoding settings → Output canvas frame rate accepts integers from 1 to 240; leave it empty for Automatic. Changes apply on the next connection. A manual value sets the compositor cadence and H.264 target, even above the receiver's `/info` `maxFPS`. Only Automatic uses the negotiated receiver and encoder rate. A previously selected limit becomes the fixed target on upgrade. CarWith controls its own input cadence. After the first real image, each output tick samples the latest image, repeating it if needed (e.g. 15 input fps to 60 output fps). No motion interpolation or catch-up bursts after a stall.
Keyframe interval, AVC profile (Baseline, Main, High), level (common levels from 3.0 to 5.2), and bitrate mode (VBR, CBR) configure the final canvas encoder without CarWith overriding them. Target bitrate can still adapt. Selecting only profile or level finds a compatible pair. If the phone cannot encode the selected dimensions, frame rate and AVC options together, setup reports the error instead of silently switching presets. Devices shows input callbacks, compositor submissions, encoded frames, frames written to CarPlay, and the actual SPS; none measures the receiver's display refresh.
Devices → Encoding information shows the actual output codec and sample rate for each established channel. The bridge resamples when input and output rates differ; the current PCM16 sender does not support 44.1 kHz. Microphone input is negotiated independently.
On Xiaomi, Devices → Encoding information shows the effective canvas sizes and bottom-left position. Totals and rates are sampled separately at the CarWith input Surface callback, successful compositor submission, and encoded picture output. Still-picture repeats do not count as new input callbacks; none of these rates measure receiver presentation. The panel also shows the H.264 configuration and output SPS, established playback formats for each audio category, and a summary of receiver `/info` capabilities. Disconnecting clears the live readings.
Xiaomi v0.9.27: Settings > Navigation card is enabled by default and can be changed while connected. CarWith HUD supplies the maneuver, distance to it and next road. The footer uses only authorized Amap Link route distance and time remaining; arrival is the report receipt time plus those seconds, never a segment or speed estimate. HUD updates do not wait for Amap. Ending guidance or turning the card off clears the subscribed displays and updates navigation mode without interrupting projection or prompts. No lane messages are sent. Vehicle verification is pending.
In v0.9.28 the authenticated Wi-Fi runtime also handles `5200`/`5203`. Route (`5201`) and maneuver (`5202`) updates target the subscribed components, stop on unsubscribe and never reuse a previous connection's subscription.
v0.9.29 binds the artwork transfer ID and subscribed current-item metadata in the same `5001`, retaining the ID on subsequent media item updates. `Artwork SETUP` logs a short JPEG hash to distinguish same-size images across skips. Audio is unchanged; dashboard rendering is not verified.
Xiaomi v0.9.30 supersedes the v0.9.28 manual entry described above: on supported Android versions an existing Classic link to the selected vehicle starts the bridge; an accepted connection request waits for that peer to connect. Cancellation, rejection and timeout do not start the service or open CarWith settings. The service binds the real CarWith host and uses the existing handshake and media order.
The card still forwards CarWith's lyric titles. Once the displayed header identifies the stable song/artist label, changing only the lyric line does not reset artwork. An identified track change offers a fresh file, even for identical album art. `Artwork item` and `Artwork source` correlate an item revision with its input JPEG digest; `Artwork SUCCESS` does not confirm dashboard rendering. Audio routing is unchanged; vehicle testing is pending.
v0.9.31: HUD changes and receiver subscriptions wake the navigation publisher without waiting for `/feedback`. Both route and maneuver updates carry the intersection distance; the footer still uses Amap Link only. A vehicle music Intent title is display text (including lyrics), not a track change by itself. A readable current-item cover URI takes precedence over a cached bitmap. While the vehicle owns main audio, an outstanding CarWith demand waits for its return. This does not press Play, retry refused SETUPs or reuse an unconfirmed teardown. `Vehicle HFP audio` describes only the hands-free audio link; `Media window` shows cumulative media and non-silent input blocks for the session. Pending vehicle verification.
From v0.9.7 on Xiaomi, Settings → Wallpaper settings opens a separate page. The preview and image details (name, original dimensions, format, and size when available) stay pinned above the scrolling menu. Choose an image from Gallery or Files for each of the two slots; each keeps its own placement and adjustments. Free (1:1), Cover, Stretch and Solid remain available. Only Solid offers a color control. Empty or unavailable images use a neutral background, not the bundled wallpaper. Existing images and placements are retained; previous display and export opacity values are ignored.
Fix one slot, alternate every N minutes, or switch at sunrise/sunset by city or coordinates. Polar day and night use the daytime slot. Switching works within a session; the background is hidden when CarWith fills the canvas. Export crops the **selected slot** underneath the CarWith window, without host UI. It uses the effective window during a connection and requires both sizes to be explicit offline. Select the exported PNG from `Pictures/BOXOFF` manually in CarWith. No handshake, audio or codec protocol changes.
In v0.9.10, the Enable wallpaper checkbox is pinned beside Back at the top left of Wallpaper settings, above the preview. Tap the box or its label to toggle it. The empty box remains visible when off, and upgrading preserves the saved state. The preview immediately below follows the output canvas aspect ratio without reserving vertical margins for ultrawide canvases.
v0.9.11 fixes the preview background painting over the toolbar by clipping all preview drawing to its own rectangle. The toolbar position, wallpaper settings and projected output are unchanged.
Under Auto switch → Sunrise / sunset, enter longitude on the left and latitude on the right, or search for a place name. Search checks the built-in city list before the system geocoder. One match fills both fields automatically; for multiple matches, select one. Failed or empty searches leave the existing coordinates intact.
From v0.9.9, valid coordinates show today's estimated sunrise and sunset below the fields in 24-hour time, labeled with the date and phone time zone. These use the same calculation as wallpaper switching. Polar day and polar night are labeled instead of displaying fictitious times.
v0.9.5 adds corner snapping and picture adjustments from the enhanced BOX OFF editor. In Free and Cover modes, a selected image corner aligns to the matching output canvas corner. Pixel nudges remain available and the anchor follows receiver size changes. Each slot independently stores live and export grades: exposure, highlights, shadows, warmth, gamma, brightness, contrast, saturation, left-edge blending and mask compensation, with original-color comparison, a wide-display preset and resets. Save commits a draft; existing configurations default to neutral. Edge effects start at the left of the output canvas or the left of the exported crop respectively. Host UI is not graded.
Accessibility services, ESP peripherals and proprietary Bluetooth hooks are not ported.
Vehicle operation is unverified. The package ID is unchanged; do not uninstall a working installation just to test.

[中文](README.md) | English

[![Android signed APK](https://github.com/lietoyou/carvex-buick/actions/workflows/android.yml/badge.svg)](https://github.com/lietoyou/carvex-buick/actions/workflows/android.yml)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)

> An Android implementation of multi-protocol vehicle connectivity; CarPlay is the first
> protocol being reproduced from iPhone firmware.
>
> **Status: research preview.** The CarPlay path is the most complete; HiCar, CarLife,
> ICCOA and others are not implemented yet. Local tests and compilation do not prove
> interoperability with a real head unit, and anything without evidence stays `OPEN`.

On Xiaomi v0.9.32, Devices > Keys / Touch becomes available after the first CarWith projection frame is written. The pad maps to the CarWith input canvas, excluding wallpaper. Taps, swipes and two-finger pinches go to the host; zoom depends on the projected page. Home and media buttons control CarWith, while Back exits the remote. Commands do not carry over to another projection.

On Xiaomi v0.9.33 the Bluetooth button still starts the handshake. After the receiver accepts video, the app hands off projection when CarWith sends its start request for this connection. The app reports a timeout after 15 seconds. On a track change, text updates immediately. A JPEG identical to the previous track is held until a different image arrives or a new cover address confirms shared artwork. Credits that follow a duration change can complete the same transition. Vehicle verification is pending.

## Why this exists

The era seems to open wider and close tighter at the same time. Each vendor turns its protocol into a fence and its ecosystem into a rope, claiming openness while enclosing territory; users are lifted high and then discarded when no longer useful.

We want interoperability to return to the protocol itself: not a vendor configuration table, not a lock-in to one ecosystem, but behavior derived from the protocol stack, negotiated fields and capability bits so that phones and head units can connect as broadly as possible.

> “These walls are funny. First you hate 'em, then you get used to 'em. Enough time passes, you get so you depend on them. That's institutionalized.”
>
> — Red, *The Shawshank Redemption*

## Donation

If this project has helped you, you are welcome to donate as a thank-you. Donations are optional and do not constitute any support commitment.

<p align="center">
  <img src="assets/donation/alipay.jpg" width="200" alt="Alipay">
  <img src="assets/donation/wxpay.jpg" width="200" alt="WeChat Pay">
  <img src="assets/donation/binance.jpg" width="200" alt="Binance Pay">
</p>

<p align="center">Alipay · WeChat Pay · Binance Pay</p>

## Community

The CarVeX developer group on QQ, for protocol work, head-unit compatibility and field
debugging.

<p align="center">
  <a href="https://qm.qq.com/cgi-bin/qm/qr?k=KyWBLDmahaZW2TKDU51x3hs-6irSn6UX&amp;jump_from=webapi&amp;authKey=qFX04xLs8pXluNhr7O18mECpkt8MP3ooZzKf81NPWjq9C4QDf42TixqzTWrEXQG1">
    <img src="https://pub.idqqimg.com/wpa/images/group.png" alt="CarVeX developer group (QQ)">
  </a>
</p>

## What this is

CarVeX is the Android implementation of multi-protocol vehicle connectivity, currently CarPlay-first. The goal is not CarPlay-only: HiCar, CarLife and ICCOA plug into the same session, platform and host framework. The CarPlay chain implemented so far matches the research docsets:

Protocol research, connection analysis and firmware evidence live in the separate repository: [`iamr0s/carvex-carplay-research`](https://github.com/iamr0s/carvex-carplay-research).

```text
Bluetooth RFCOMM
  -> iAP2 link
  -> Identification / Authentication
  -> Wi-Fi handoff
  -> AirPlay control
  -> RTSP SETUP
  -> video / audio / microphone
  -> normal teardown and reconnect
```

The implementation is organized so protocol logic can be tested on the JVM without a
phone, while Android-specific transport stays in platform modules. It also embeds a
CarLife mixing host adapter so the same session can be launched from several vendor
head-unit ecosystems.

The Android side is modular: `:protocol-api` defines protocol contracts,
`:protocol-carplay` implements CarPlay, `:bridge` only orchestrates sessions,
`:platform-android` provides platform capabilities, and `:app` assembles modules and
injects hosts. Adding HiCar, CarLife, ICCOA or another protocol means adding a separate
`:protocol-*` module and wiring it into `:bridge`/`:app`; the CarPlay implementation does
not need to change. `:protocol-carlife` is currently a reserved skeleton. Host and
mirroring integrations use separate `:host-*` modules: Xiaomi CarWith, OPPO CAR+ and
similar ecosystems plug in as host adapters without changing the protocol stack.

This repository can also live inside the larger research workspace at
`D:\carvex-research\android`; in that layout, the workspace rules in the parent
`AGENT.en.md` apply as well.

## Current CarPlay capabilities

- Paired-device list, explicit connect/disconnect, per-device settings and diagnostics.
- iAP2 link establishment, identification flow and control-session routing.
- Wi-Fi handoff and AirPlay control / RTSP setup pipeline.
- Protocol and pipeline modules for video, audio, microphone, RTP timing and
  retransmission. Vehicle audio and microphone transfer are not implemented yet; video,
  touch and compatibility still require vehicle acceptance.
- CarLife mixing host for Xiaomi, OPPO, vivo and Samsung; Honor is packaging-only.
- Structured bridge logs with copy and export.
- Shizuku-assisted read of the phone Bluetooth MAC address, used by the identity
  handshake when the system does not expose it.
- Local mirror pages (connection splash and no-host screen) on non-Xiaomi builds.
- Light/dark/system theme and a permission onboarding flow.

## Connection methods and current limits

The UI exposes three method entries, but the active bridge backs only one today:

| UI method | Bridge status |
|---|---|
| `CarPlay-Bluetooth` | Supported: `ConnectionMode.CARPLAY_BLUETOOTH` |
| `CarPlay-WIFI` | Listed in the UI; no separate bridge mode |
| `CarPlay-USB` | Listed in the UI; no separate bridge mode |

Authentication is experimental. The UI reports that the experimental connection flow
verifies challenge signatures, pairing signatures and encrypted data, but production
certificate-chain trust is **not** established. Treat a successful connection in one
environment as a data point, not as general compatibility.

## Requirements

- Android 10 or newer (`minSdk 29`); `compileSdk` and `targetSdk` are 37.
- A device with Bluetooth; Wi-Fi and local-network permissions for the handoff path.
- Android SDK platform 37 and build-tools 36.0.0.
- JDK 17 or newer for Gradle. CI uses Temurin 17; Android Studio's bundled JBR also works.
- Gradle Wrapper from this repository, Kotlin 2.4.21, AGP 9.4.1.
- A signing keystore, published in this repository. Debug and release intentionally share one key.

Shizuku is optional. It is only used to read the phone's Bluetooth MAC address on systems
that restrict `Settings.Secure.bluetooth_address`.

## Build

1. Point Gradle at your SDK. Create `local.properties` if it is missing:

   ```properties
   sdk.dir=C\:\\Users\\<you>\\AppData\\Local\\Android\\Sdk
   ```

2. Signing material is already published in this repository:
   `.signing/keystore.properties` and `.signing/release.jks`. The build uses them directly.
   Only copy `.signing/keystore.properties.example` if you intentionally replace the key.

   `storeFile` is resolved relative to the repository root; an absolute path also works.
   The build fails at configuration time if the properties file, any of the four values,
   or the keystore itself is missing. This is deliberate: a silently unsigned or
   debug-signed build would fail later for reasons that are harder to diagnose.

3. Compile and run the protocol tests:

   ```powershell
   .\gradlew.bat :protocol-carplay:testDebugUnitTest :app:compileXiaomiDebugKotlin
   ```

4. Build one brand:

   ```powershell
   .\gradlew.bat :app:assembleXiaomiDebug --no-daemon
   ```

5. Build all five brands and the host tests:

   ```powershell
   .\gradlew.bat :host-carlife-mixing:test :app:assembleXiaomiDebug :app:assembleOppoDebug `
     :app:assembleVivoDebug :app:assembleSamsungDebug :app:assembleHonorDebug --no-daemon
   ```

APK output:

```text
app/build/outputs/apk/<brand>/<debug|release>/CarVex_<brand>_<buildType>_<version>.apk
```

`versionCode` and the default `versionName` are `20000 + git commit count`. To build a named
Xiaomi release, run `.\gradlew.bat -PxiaomiVersionName=v0.9 :app:assembleXiaomiRelease`.
Only the Xiaomi display version and artifact names change; upgrades still use `versionCode`.
Build distributable artifacts from a checkout with full Git history. Debug and release use the same key.

Release builds enable R8 and resource shrinking. Lint is configured with
`abortOnError = true`, and warnings that fail lint fail the build.

## CI and signing

The workflow at `.github/workflows/android.yml` runs on pushes to `main`, on pull requests
and manually, in three parts:

- `protocol-tests`: the pure-JVM tests of `:protocol-carplay`, `:pcm-core`, `:host-api`,
  `:bridge` and `:host-carlife-mixing`.
- `apk`: a flavor matrix, one job per brand running its own tests, lint and build in
  parallel (`:app:test<Brand>DebugUnitTest`, `:app:lint<Brand>Release`,
  `:app:assemble<Brand>Release`). Lint has to name the flavor: with flavors AGP generates
  `lint<Brand>Release` only, and there is no aggregate `lintRelease`. `fail-fast: false`,
  so one brand failing does not cancel the others.
- `publish`: collects the five APKs, bundles them into
  `CarVex_all_flavors_release_<version>.zip` (the version comes from the APK filenames, so
  it matches the loose APKs), writes `SHA256SUMS` and `build-info.txt`, and on non-PR runs
  publishes the prerelease.

CI uses the public `.signing/keystore.properties` and `.signing/release.jks` tracked in
this repository; it no longer depends on repository secrets. Fork PRs use the same public
signing material.

Every non-PR run publishes the loose APKs, `CarVex_all_flavors_release_<version>.zip` and
`SHA256SUMS` as a prerelease named `build-<run>` under GitHub Releases. These are
experimental builds: audio and microphone transfer to the vehicle is not implemented yet,
and video, touch and compatibility still
require vehicle acceptance.

This repository intentionally publishes `.signing/keystore.properties` and `release.jks`
for reproducible builds; they are not a security boundary. Do not commit `local.properties`,
device-private logs or real user data.

## Module map

```text
:protocol-carplay    carplay.core primitives + Android CarPlay session
:pcm-core            pure-JVM PCM conversion and resampling
:platform-android    Bluetooth, network, NSD and Surface adapters
:protocol-api        protocol contracts (pure JVM)
:protocol-carlife    CarLife protocol skeleton (reserved)
:host-api            host contract
:core                shared state, events and diagnostics
:bridge              session orchestration; host-agnostic
:host-carlife-mixing CarLife mixing host shared by all brands
:app                 application, UI, services, flavors and host wiring
```

Dependency direction is strictly downward. `:bridge` never depends on a host module; `:app`
injects the host through `SessionController`. `:protocol-carplay` must not depend on
`:app`, `:bridge` or any Koin/Compose setup.

## Adding protocols and hosts

To add HiCar, CarLife, ICCOA or another protocol:

1. Create a new `:protocol-<name>` module implementing the `:protocol-api` contracts.
2. Keep platform differences in `:platform-android` or a new platform module; keep host
   services and permissions in `:host-*`.
3. `:bridge` orchestrates only through contracts; `:app` performs assembly and flavor
   selection.
4. Do not modify the existing `:protocol-carplay` state machine.

To add a mirroring ecosystem such as Xiaomi CarWith or OPPO CAR+, create or extend a
`:host-*` adapter without changing `:protocol-*`. `:protocol-carlife` is currently a
reserved skeleton and must not be presented as a working CarLife connection.

## Brand flavors

Each flavor changes the application ID and selects a host plugin. There is no automatic
fallback to Xiaomi when a flavor is unknown.

| Flavor | Application ID | Host package | Service |
|---|---|---|---|
| `xiaomi` | `com.baidu.carlife.xiaomi` | `com.miui.carlink` | `com.xiaomi.ucar.carlife.CarlifeConnService` |
| `oppo` | `com.baidu.carlife.oppo` | `com.oplus.ocar` | `com.oplus.ocar.connect.carlife.CarlifeCastManagerService` |
| `vivo` | `com.baidu.carlife.vivo` | `com.vivo.car.networking` | `com.vivo.vivo_car_service.CarLifeMixingService` |
| `samsung` | `com.baidu.carlife.samsung` | `com.samsung.android.carlink` | `com.samsung.android.carlink.mixing.CarLifeMixingService` |
| `honor` | `com.baidu.carlife.honor` | `com.hihonor.auto` | No confirmed public mixing endpoint |

The Honor flavor builds for packaging, but its host plugin reports unavailable. "APK
installed" is not evidence that a third-party app can bind the Honor system service.

## Tests

```powershell
.\gradlew.bat :protocol-carplay:testDebugUnitTest
.\gradlew.bat :pcm-core:test :host-api:test :bridge:testDebugUnitTest
.\gradlew.bat :host-carlife-mixing:testDebugUnitTest
.\gradlew.bat :app:testXiaomiDebugUnitTest
```

Tests prove only the checked conditions. They are not a substitute for a head-unit
capture or a field test.

## Status and non-goals

- This repository does not modify head-unit firmware or third-party receiver software.
- No vehicle model is hardcoded; compatibility must follow negotiated fields, not a model
  name.
- Do not close a connection issue based on one successful run.
- State machines are determined by the protocol stack and negotiated fields, not by a
  per-vehicle or configuration-table state machine.
- `CONFIRMED`, `INFERRED` and `OPEN` are kept separate in the research workspace. This
  README only summarizes; it is not a protocol specification.
- Before changing code, read [`AGENT.en.md`](AGENT.en.md) for module, evidence, signing and test
  rules.

## License

GNU General Public License v3.0. See [`LICENSE`](LICENSE).

Not affiliated with Apple, Baidu, or any phone, vehicle or head-unit vendor. CarPlay is a trademark of Apple Inc.
