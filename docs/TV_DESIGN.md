# Designing XVR eye TV for a remote control

Notes that drive the TV app. The sources are Google's Android TV and Compose for TV guidance (navigation, 10-foot UI, catalog browsing) and
the Compose focus rules; the decisions below say how this app applies them.

## The constraint

The only input is a remote: four arrows, OK, Back, Home, and on most remotes Menu, play/pause, rewind, fast-forward and channel keys. There is no
touch, no pinch, no swipe, no long press you can rely on, and typing is slow. The screen is read from about 3 m (10 feet), on panels that may be
badly calibrated, and the edges of the picture may be cropped (overscan).

## Rules we follow

| Rule | How it shows in the app |
|---|---|
| Something is always focused, and the focus is obvious | Every screen requests initial focus (`FocusRequester` in a `LaunchedEffect`); one white 4 dp ring and a small zoom on every card, text fields and buttons use the TV Material focus style |
| Use the 2-D focus search; add links only for real exceptions | No hard-coded `focusProperties` links into lazy lists (an off-screen item has no live requester). Grids and rows use `focusRestorer()` so coming back to a grid returns to the card you left |
| One axis for browsing, one for details | Recorders and channels: grid, rows read left to right, scrolling is vertical. Controls: horizontal bars |
| Back is predictable and never gated | Back goes one level up. The recorder list is the root: Back leaves the app at once, with no "exit?" dialog. On the live and playback screens the first Back hides the control bar, the second leaves. No on-screen back button |
| Nothing that exists only as a touch gesture | Phone gestures have key equivalents (see below). No pinch zoom on TV; "Fit / Fill" replaces it |
| Overscan | 48 dp at the sides and 27 dp at the top and bottom around all content |
| Large type, high contrast | Dark theme only, body text at least 14 sp equivalent on a 1080p canvas, titles 22 sp and up, light text on dark panels, a scrim under overlays |
| Text entry is the worst part | The recorder form is five fields, OK opens the on-screen keyboard, Next moves down, Back closes the keyboard without leaving. Typing is a one-time setup; importing recorders from the phone app is on the backlog |
| Few buttons, short rows | The control bar has at most seven buttons per row; labels are short and translated |

## Key map

Live: `Left`/`Right` or `CH+`/`CH-` or a number key = channel; `OK`/`Up`/`Down` = control bar (hides after 6 s without a key).
Recordings: `Left`/`Right` = seek (10 s per press; hold: 30 s, 1 min, 5 min steps; the seek is sent when the key rests for 0.7 s);
`OK` = pause or resume; `Up`/`Down` = control bar; play/pause, fast-forward (+30 s), rewind (-30 s), next and previous media keys work at any time;
`CH+`/`CH-` = other channel. With the control bar open the day bar itself takes focus (`Up` from the buttons): `Left`/`Right` move 1, 5, 15, 30 min per step. Events are the motion minutes of the recorder's day map (bit 1); motion less than 3 minutes apart counts as one event. Media Next/Previous (and the bell buttons) jump to the next/previous event. "Recent" expands 1/2/5/10 min buttons; the time is the recorder's clock (OPTimeQuery), not the TV's. Channels grid: `OK` = live, `Menu` (or Info) = recordings of that channel. **Zoom in / Zoom out** buttons add a second, magnified bar under the day bar (1 h, then 15 min; frame in the day bar marks the window). The window opens around the current position and follows it only when the position leaves it; with the zoom on, `Left`/`Right` on the focused bar take finer steps (10 s…5 min for 1 h, 2 s…1 min for 15 min).

## Not copied from the phone app

Download and record-to-file, the settings and recorder-management tabs, account management, the 2x2 live wall, pinch zoom and the app lock. Several of these need
typing or fine pointing and are better done on the phone. A live wall needs several hardware decoders at once, which cheap TV chips do not have.

## Testing

Only the remote's input model is used: `adb shell input keyevent DPAD_*`, `BACK`, `MENU`, `MEDIA_*`, `CHANNEL_*` and screenshots of the focus
after each key. See the README for the emulator set-up.
