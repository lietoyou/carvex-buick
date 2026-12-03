# carvex-buick

carvex-buick displays Xiaomi CarWith on a Buick head unit over wireless CarPlay and plays music, navigation prompts and Xiaomi voice assistant replies through the car speakers.

Other GM vehicles with wide displays may work by adjusting the canvas size. The dimensions reported in `/info` can differ from the physical screen, as observed on Buick wide displays.

- **Projection.** Size the output canvas and CarWith window independently, position the window, and set the output frame rate and H.264 encoding options.
- **Audio sources and calls.** When the receiver takes main audio, the app closes the active music or assistant stream. When the receiver returns it, the app opens the stream requested by CarWith. If a hands-free call interrupted music, the app can request a temporary loan under the receiver's declared terms once the call ends, hands-free audio is released and CarWith supplies non-silent music. Sending resumes after teardown and loan confirmation. Navigation uses its own channel.
- **Call status.** With Android's optional Phone permission, the app reports system call activity to the receiver during projection. It also accepts call state changes from the receiver. Without this permission it uses Android's telephony audio mode. Session diagnostics include the observation source and receiver response.
- **Music card.** Under Settings → Music card options, the default **CarWith + player** mode gets titles and lyrics from CarWith and artwork from the phone player. **Player only** uses the player's title, artwork and lyrics, including timestamped lyrics. On a manual skip or automatic track change, the app sends the new title with a blank cover first. It sends artwork as soon as it is available and updates it whenever a different cover arrives for the current track, independently of lyrics. Enable notification access under **Player access**. Without access, mixed mode still shows CarWith text and player-only mode has no track information.
- **Navigation card.** Shows the next turn, distance to the junction and road name. With Amap route data, it also shows the remaining distance, travel time and estimated arrival time.
- **Day and night wallpapers.** Choose two images and switch between them at local sunrise and sunset or when the head unit changes day/night mode.
- **Remote controls.** Tap, swipe and pinch directly, or switch to mouse mode to move the on-screen pointer and tap to click. Back acts on the current CarWith page; Close only exits the phone touchpad. Home, playback controls and supported head-unit track buttons remain available.
- **Live diagnostics.** The device page shows projection frame rates, audio and video encoding settings, and the display and audio capabilities reported by the head unit.
- **Diagnostics tab.** View the live log or export a snapshot during projection. Every connection attempt has its own local log; export or delete it under Session logs. An interrupted recording is marked incomplete on the next launch.

This unofficial fork of [CarVeX](https://github.com/iamr0s/carvex-android) continues under [GPLv3](LICENSE). The first public Xiaomi build is `v0.9.34` (2026-11-27). [Download the latest APK](../../releases/latest) · [中文](README.md)
