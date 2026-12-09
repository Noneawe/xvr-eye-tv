# XVR eye TV

An Android TV / Google TV app for **XMEye / DVRIP network video recorders**: browse the channels of an NVR or DVR, watch the live picture and
play back recordings with a remote control. It is the big-screen sibling of the XVR eye phone app and uses the same protocol layer.

| | |
|---|---|
| ![Recorders](docs/screenshots/01-recorders.png) | ![Channels](docs/screenshots/02-channels.png) |
| ![Live controls](docs/screenshots/05-live-controls.png) | ![Recordings](docs/screenshots/06-recordings.png) |
| ![Add recorder](docs/screenshots/03-add-recorder.png) | ![Language](docs/screenshots/04-language.png) |

*Screenshots are masked: camera pictures are replaced by a test card, addresses are blurred.*

## Remote control

| Where | Keys |
|---|---|
| Recorders, channels | Arrows move, **OK** opens, **Back** goes up (Back on the recorder list leaves the app) |
| Channels | **Menu** (or Info) opens the recordings of the focused channel |
| Live | **◀ ▶**, **CH+/CH-** or a **number** change channel; **OK** shows the control bar: previous/next channel, recordings, HD/SD, fit/fill |
| Recordings | **◀ ▶** seek, hold to go faster; **OK** pause; **▲ ▼** control bar. **▲** from the buttons focuses the day bar: **◀ ▶** move along the day in big steps (1, 5, 15, 30 min). The bar has previous/next recording, ±10 s, previous/next **event**, **Recent** (1, 2, 5, 10 min back from the recorder's clock), **Zoom in/out** (second bar: 1 h, 15 min; finer seeking), speed 0.5–11×, HD/SD, day, channel; Media Next/Previous jump between events |
| Recorder form | **OK** on a field opens the keyboard, **Back** closes it |

The design rationale is in [docs/TV_DESIGN.md](docs/TV_DESIGN.md).

## Features

- Recorders with 10-foot cards, language picker with flags (15 languages: en, es, es-419, pt, fr, de, it, zh, ja, pl, uk, bg, ro, fi, sv, nb)
- Channel grid with live thumbnails of the sub stream, kept in memory only
- Live view, main (HD) or sub (SD) stream, picture fitted or filled
- Recordings: day map (24 h bar; blue = recorded, orange = motion events), event jumps, zoom (1 h / 15 min bar), "Recent" menu, seek, speed, previous/next recording, day and channel change
- Only protocol commands confirmed on real recorders are used; the app reads only, it never changes a recorder

Not on TV (use the phone app): saving clips, recorder settings and management, accounts, app lock.

## Build and run

Requirements: JDK 17, Android SDK 35. `./gradlew assembleDebug` (with `JAVA_HOME` on JDK 17), then `adb install -r app/build/outputs/apk/debug/app-debug.apk`.
`./gradlew testDebugUnitTest` runs the protocol parser tests.

Emulator: `system-images;android-36;google-tv;x86_64`, device profile `tv_1080p`. Start it with `-gpu host`; the emulator has no native Wayland window,
so under a Wayland session use its X11 backend through Xwayland (`DISPLAY=:0` with the Xwayland auth file), not a forwarded X11 display.
Google TV's first-run wizard can be skipped with `adb shell settings put secure user_setup_complete 1`.

## Status

- Verified on the Google TV emulator (API 36, host GPU): focus and key navigation on every screen, live view, playback, seek, language change, form entry.
- Not yet tried on a real TV or with a real remote.
- One channel's HD recording showed no picture in the emulator while another channel's HD recording played (cause not established: emulator decoder or app); check on a real device.
- Passwords are stored in plain text in the app's private storage (backups are off). Move them to the Keystore before wider use.
- Recorders are added by typing; importing them from the phone app is planned.

## License

[GNU Affero General Public License v3.0](LICENSE). Any version you distribute, or offer to users over a network, must be released under the same license
with its complete source code.
