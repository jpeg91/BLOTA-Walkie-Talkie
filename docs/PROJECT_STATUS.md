# Project status

Developer notes for BLOTA Walkie-Talkie: what exists, what has been decided, what has been measured, and what is next. See `README.md` for the user-facing description, `docs/BLOTA.md` for the packet standard and `docs/WALKIE_TALKIE.md` for the voice format.

Current version: **0.8** (early working version; behaviour and the protocol may still change).

---

## 1. What this project is

An Android push-to-talk walkie-talkie that sends live compressed speech as connectionless Bluetooth Low Energy (BLE) advertisements: no pairing, no server, no internet. **One APK, one launcher icon:**

- **BLOTA Walkie-Talkie** (`WalkieActivity`): the app.
- **BLE Lab** (`MainActivity`): capability report, manual TX/RX, Big Test, Voice Lab. It is not a separate icon; it is a screen opened from the walkie-talkie with the **Open test bed (BLE Lab)** button (listening and talking pause while it is open and resume on return).

**BLOTA** (BLuetooth On The Air) is the name of the packet protocol: sending data in BLE advertisements. Codec 2 speech is this app's use of it, not part of the protocol idea itself. BLOTA is meant as a general standard for any kind of data sent in the 27 bytes of a legacy advertisement; the walkie-talkie is its first application. The current layout is **BLOTA draft 2**, developed on the `standard` branch and not yet locked (draft 1, a 2-byte header made for voice only, is the version on `main` until draft 2 has been tested).

The project began from an exploratory design that assumed BLE 5 extended advertising and optional encryption. The implementation differs: legacy advertising, no encryption, and a short random talker tag instead of a sender ID.

---

## 2. Working constraints

- **No Android Studio.** Everything builds from the repo with Gradle in GitHub Actions.
- **Untested changes stay flagged.** Features are verified on real devices, not only in CI. When a CI step fails, the failing step's `error:` lines are the starting point.
- New behaviour usually goes in as a **setting** rather than replacing what works.
- Package: `io.github.jpeg91.blota`. Source under `app/src/main/java/io/github/jpeg91/blota/`.

---

## 3. Decisions already made (do not reopen without a reason)

| Area | Decision |
|---|---|
| Compatibility | Maximum compatibility is the priority; old devices must work (tested down to Android 7). |
| Transport | Legacy BLE advertising (31-byte PDU, 27 bytes of manufacturer data, ID `0xFFFF`). A "Modern" mode using extended advertising is **parked**: only one available device (an Android 10 device) supports extended advertising, so it cannot be tested end to end. |
| Protocol | No sender ID, no FEC, no authentication or encryption (raw analogue-radio behaviour). A short random **talker tag** (0-15, new for every transmission, chosen to avoid tags heard or used in the last 30 s) lets a receiver follow one talker and ignore others. BLOTA is a general standard: voice is one application of it. |
| Distribution | APK; app store policy is not a constraint. |
| Root | Root-level options are **postponed**. |
| Packet | **BLOTA draft 2:** 3-byte header (channel 5 bits, version 2, end flag 1, application type 6, talker tag 4, sequence 6) plus a 24-byte payload. Voice modes are application types 16-19, so listeners follow the sender's quality automatically. Type map: 0 reserved, 1 announce (reserved), 2-15 future standard, 16-31 audio, 32-47 registered apps, 48-62 experimental (Big Test), 63 escape. The hardware filter matches channel, version and a block of types. See `docs/BLOTA.md`. Decided: no "to" field in the header, no encryption in this version, no message layer in the walkie-talkie. |
| Codec modes | Codec 2 **700C** (6 frames = 240 ms per packet; was 7 frames, 280 ms, in draft 1), **1200** (default; 4 frames = 160 ms), **1600** (3 frames = 120 ms), **2400** (4 x 20 ms frames = 80 ms, experimental). The sender picks the quality; better modes need more packets per second. |
| Parallel sets | Selectable on the sender: 1 set, 2 or 3 sets each sending every packet ("redundant"), or 2 or 3 sets taking turns ("interleaved"). **Default: 2 interleaved** (with 1200 and a 100 ms reorder hold it lost 1.6% in the v5 Big Test). Defaults only apply on a fresh install; stored settings win. Needs Android 8+ and multi-advertisement; Android 7 falls back to 1 set. |
| Receiver reorder hold | Off / 100 / 150 / 200 / 250 ms, default **100 ms**: a packet that arrives ahead of a missing one waits that long for it. |
| Background running | One setting, **on by default** (a stored choice wins): a foreground service with a notification (Quit button) and a CPU wake lock held for as long as the service runs; the separate wake lock option is gone. **Quit** (button and notification action) stops everything, cancels the notifications, removes the task and ends the process. |
| Background hands-free | Its own opt-in checkbox (off by default), separate from background listening because it broadcasts whatever the microphone hears. Adds the `microphone` foreground type while hands-free is on, a notification action "Hands-free off" and a 30-minute reminder notification (tickbox, on by default). VOX itself still starts off every launch. |
| Test bed | Embedded as a screen in the app; no separate launcher icon. |
| Updating the advertisement | In-place `AdvertisingSet` updates on API 26+, stop/start below. |
| Codec 2 build | GitHub Actions clones upstream Codec 2 (pinned to commit `310777b`), cross-compiles with the NDK for `arm64-v8a` and `armeabi-v7a`, and links it statically into `libcodec2jni.so`. Confirmed loaded and working on both test devices, including the 32-bit library on the Android 7 device. |
| Licence | Apache License 2.0 for this project's code; Codec 2 is LGPL 2.1 (see `THIRD_PARTY_NOTICES.md`). |

---

## 4. Current state

**Confirmed on devices** (built in CI and run): the walkie-talkie works and voice comes through on both ends; background listening; lock-to-talk; audio file broadcast; roger beep volume; embedded test bed; send quality selector; parallel sets (redundant and interleaved); reorder hold. Test devices: a **Sony I3113** (Xperia 10, Android 16), a **Sony G3311** (Android 7.0) and another device running **Android 12** (worked with the I3113; not otherwise characterised). The Android 7 device works for sending and receiving. Quality at 700C is legible but low, which is the codec, not a bug.

**Built, behind settings that default to off** (except the defaults noted below). Field testing continues after release:

1. **Mic clean-up** (`WalkieTx.kt` `MicReader`): the device's noise suppression and automatic gain control (only if present; the log says so) and a 120 Hz software high-pass. Read when a transmission starts.
2. **Smarter playback** (`WalkieRx.kt`, `TimeStretch.kt`): start delay choice "auto (adapts)" (grows 60 ms after a transmission that ran dry, shrinks 10 ms after a clean one, 100-400 ms; needs API 24+ to measure underruns) and a **smooth timing** checkbox (adds or removes one or two pitch periods per packet to hold the playback cushion near the start delay).
3. **Replay last transmission** (kept in memory, up to 2 minutes).
4. **File audio improvement** (`AudioImport.kt`): windowed-sinc low-pass and resampling, 120 Hz high-pass, level matching to about -21 dBFS RMS (gain -12..+22 dB) and a soft limiter. Music still sounds poor: Codec 2 is a speech codec.
5. **Channel busy light and talk lockout** (red while receiving, green clear, blue transmitting, grey when not listening). Lockout: hold-to-talk, lock talk and file broadcast refuse to start while someone is being received.
6. **Signal meter** (bar plus smoothed dBm, "nothing heard" after 3 s) and a per-transmission log line: packets, estimated missed, average and min/max dBm. Intended as range-test data.
7. **Audio focus** spinner: leave other audio alone / lower it / pause it while a transmission plays. How a given music app responds depends on that app.
8. **Hands-free (VOX)** (`Vox.kt`): starts off every launch; sensitivity low/medium/high; learns background noise for 0.5 s, triggers after 60 ms of clearly louder sound, sends 200 ms of pre-roll, ends after 1.2 s of quiet. Never arms while receiving, while the speaker is playing or while transmitting. By default it stops when the screen is left (the microphone is not available to a screen that is not showing); with "also run hands-free in the background" it keeps running under a microphone foreground service. The transmitter and the VOX controller live in `WalkieCore`, not the activity, so a hands-free transmission survives the screen being destroyed. Opening the test bed switches VOX off.
9. **A/B listening tool** (`VoiceLab.kt`, test bed): two clip slots recorded through the app's own `MicReader`; "B = A with high-pass" for a software-only comparison; "A then B via codec" plays both through the same codec, packet size and randomly dropped packets.
10. **Main screen:** rounded cards on a light grey page; the explanations live in a pop-up opened by a small ? button at the top of each card (sections per control), not on the cards; foldable groups (Listening, Sending, Microphone, Hands-free (VOX), Receiving and playback, Broadcast an audio file, Stats, Log, About and tools); an About screen (`AboutActivity`).
11. **Defaults:** send quality **1200 (160 ms)**, parallel sets **2 interleaved**, reorder hold **100 ms**.

**Not yet tested thoroughly:**

- Background running on by default, Quit, background hands-free (microphone service type, notification actions, reminder) and the playback-thread guard. One earlier report: after swiping the app away and restarting it while it ran in the background, the listener seemed to be duplicated and receiving slowed to a crawl. It happened once and hasn't been reproduced. The stats now show the process number and the number of live playback threads, to catch it if it recurs.
- The features above, by ear and at range. Most worth hearing: 1200 with 2 interleaved sets and a 100 ms hold at real range; mic clean-up with the A/B tool; auto start delay and smooth timing; VOX in quiet and noisy rooms; talk lockout with two devices; the signal log during a walk-away range test; "improve file audio" on and off with a spoken-word file.
- The newest build on the Android 7 device as sender and receiver.
- 700C (280 ms) with parallel or interleaved sets: the Big Test has no rows at 280 ms.
- Range has not been measured.

---

## 5. Key numbers (measured on real devices)

Test devices: **Sony I3113** (Android 16, arm64, LineageOS build) and **Sony G3311** (Android 7.0, API 24; believed to be an Xperia L1). Capabilities of both: multi-advertisement yes, offloaded filtering yes, extended advertising **no**, max advertising data 31 bytes, Coded PHY no, periodic no; LE 2M: I3113 yes, G3311 no. An Android 10 device (model not recorded) supports extended advertising; it is the only one.

- **Payload limit:** 27 bytes (28 is rejected with an exception; the lab app catches it).
- **Observed ceiling:** in the Big Test data a single advertising set delivered at most about 6 to 7 distinct packets per second to the receiver whatever the update rate (faster updates replace payloads before they are sent). More sets raised the delivered rate.
- **Packet loss by update interval, single set** (first session, G3311 sending, I3113 receiving): 100 ms 34-41%; 160 ms about 20%; 200 ms 11-20%; 300 ms 4.5-13%; 400 ms 4%; 500 ms 0%. Reverse direction at 200 ms about 26-32%. Later runs varied a lot run to run: the same 200 ms single-set step read anywhere from 4% to 34%. Compare steps within one run only.
- **Sets, I3113 sending to G3311 receiving, schedule v4 (loss %):**

| Packet rate | 1 set | 2 redundant | 3 redundant | 2 interleaved | 3 interleaved |
|---|---|---|---|---|---|
| 160 ms (1200 mode) | 27.2 | 8.0 | 3.2 | 8.8 | **0.0** |
| 120 ms (1600 mode) | 46.7 | 24.0 | 9.6 | 19.8 | 9.6 |
| 80 ms (2400 mode) | 60.8 | 40.0 | 20.8 | 28.8 | **11.6** |

  An earlier v3 run in the same direction gave, for 160 ms: 12.0 / 3.2 / 0.8 and for 80 ms: 49.6 / 37.6 / 16.7 for 1, 2, 3 redundant sets, and 0% at 200 ms with 2 or 3 sets. Caveat: Big Test counts a packet even if it arrives after a newer one; the app drops those unless the reorder hold is on, so real speech lost more than this table suggests for interleaved sets.
- **G3311 as the sender:** poor (25-60% loss at fast rates) and parallel sets did not help, because below Android 8 there are no in-place updates and the sets restart together.
- Hardware scan filter on versus off: filter off about 4 points worse (within noise). Keep it on.
- **Listening (Voice Lab, Codec 2 700C, first session):** 0% loss low quality but clear; 240 ms packets at 15% loss mostly clear; 280 ms at 5% loss very clear. Higher Codec 2 modes by ear over the air have not been judged systematically.
- **Big Test v5, I3113 sending to G3311 receiving, close range (average about -58 dBm), one run per step; treat differences of a few points as noise.** "Walkie loss" is the offline replay through the reorder logic, not audio.

| Setup | Loss % at hold 0 / 100 / 150 / 200 / 250 ms |
|---|---|
| 1200 (160 ms), 2 interleaved | 9.5 / **1.6** / 1.6 / 1.6 / 1.6 |
| 1200, 3 interleaved | 28.6 / 4.8 / 4.8 / 3.2 / 3.2 |
| 1200, 2 parallel / 3 parallel | 4.8 / 6.3 (hold has no effect) |
| 1200, single set | 42.9 |
| 1600 (120 ms), 3 interleaved | 11.9 / 7.1 / **1.2** / 1.2 / 1.2 |
| 1600, 2 interleaved | 15.5 / 10.7 / 10.7 / 10.7 / 10.7 |
| 1600, 2 / 3 parallel, single | 13.1 / 10.7, 59.5 |
| 2400 (80 ms), any setup | 36-60 on this pair (a later field test found 2400 working quite well) |
| Single set 240 / 300 / 400 / 500 ms | 2.4 / 11.8 / 0.0 / 5.0 |
| 3 parallel, 200 ms | 2.0 |
| "Legacy restart" 200 ms | 66 (avoid; in-place update is far better) |

  Reorder hold only helps interleaved sets. 700C packets are 280 ms and have no multi-set rows in this data. Extended advertising was unsupported on both devices (steps 27 and 28 received nothing).

---

## 6. Next steps

1. **Field results** for the features listed under "Not yet tested thoroughly", including a walk-away range test.
2. **Big Test schedule v7:** add 240 ms rows (single set, 2 and 3 parallel, 2 and 3 interleaved) so 700C gets the same comparison, and repeat the 1200 and 1600 rows at greater distance and in the other direction. One small file, `BigTest.kt`.
3. **Confirm the defaults by ear at range** (1200, 2 interleaved, hold 100 ms) against 700C, using the A/B tool.
4. **Quality ideas:** (a) pitch-repeat loss concealment (repeat the last pitch period with a fade over 100-200 ms as a third dropout-fill option; reuses `TimeStretch.kt`); (b) an optional noise gate before the codec (Codec 2 turns steady background noise into a warble; needs a short hang time; could reuse VOX's noise floor); (c) send-side compressor/auto level and a receive-side loudness leveller.
5. **Protocol:** field-test draft 2 against draft 1 (Big Test in both directions, listening at range), then lock the packet layer just before the first public release; later, the announce packet and the first non-voice application with its message layer (see `docs/BLOTA.md` section 9).
6. **Idea backlog:** hardware PTT (volume keys, headset button, quick-settings tile or notification action); speaker/earpiece routing; several channels with a priority channel; JVM unit tests for protocol/reorder/sequence logic in CI; release signing with a stable key; a build stamp (commit hash and protocol version) on screen; a share button for the Big Test report; a one-packet short text/alert message type (needs a header change).
7. **Modern mode (extended advertising), parked.** It needs a second device with extended advertising to test against. Plan if pursued: run Big Test with the Android 10 device as the sender (the sender report shows what it accepts: maximum packet size, 2M and Coded PHY); check any other device's capabilities line for `extAdv=true`; then add a separate, switchable mode (new packet type, up to 255 bytes, a better codec or Codec 2 3200) without touching the legacy path. Legacy remains the fallback for every device.
8. **Longer term:** periodic advertising, other transports, root-level options.

---

## 7. File map

| Path | Purpose |
|---|---|
| `.github/workflows/build.yml` | CI. Optional Codec 2 steps (`continue-on-error`), then `gradle assembleDebug`, uploads the APK artifact. |
| `scripts/build-codec2-android.sh` | Cross-compiles Codec 2, links `libcodec2jni.so` per ABI into `app/src/main/jniLibs`. |
| `app/src/main/cpp/codec2_jni.c` | JNI bridge (`Codec2Native`); each mode guarded by `#ifdef`. |
| `app/src/main/AndroidManifest.xml` | Permissions (Bluetooth, location up to API 30, microphone, foreground service including the microphone type, notifications, wake lock); `WalkieActivity` (launcher, `singleTop`), `MainActivity` (BLE Lab, not exported), `AboutActivity`, `ListenService` (type `connectedDevice|microphone`), `NotifActionReceiver`. |
| `WalkieActivity.kt` | Main UI in rounded cards and foldable groups, each with a ? button that opens a help pop-up (`Help`, `helpButton`, `showHelp`, `section`). |
| `AboutActivity.kt` | About screen: what the app does, how it works, licences and thanks. |
| `WalkieCore.kt` | Process-wide holder of the receiver (`WalkieRx`), the transmitter (`WalkieTx`) and the hands-free controller (`VoxController`), the transmit state machine (`beginTx`, `endTx`, VOX trigger), settings in SharedPreferences (defaults: quality 1200, sets 2 interleaved, hold 100 ms, background running on), the 30-minute hands-free reminder, service sync (`syncService`, `needsService`), `quit()`, shared log, the loaded audio file. |
| `ListenService.kt` | Foreground service (type `connectedDevice`, plus `microphone` while background hands-free is on) with a CPU wake lock; keeps the process alive. `refresh()` updates the notification and type in place; `instance` lets the app do that without starting the service again. |
| `Notifications.kt` | `Notifs` (the ongoing notification with Quit and Hands-free off actions, and the reminder notification) and `NotifActionReceiver` (the broadcast receiver behind the buttons). |
| `WalkieTx.kt` | `FrameSource`, `MicReader`, and the transmitter (capture thread, Codec 2 in the chosen mode, packets, advertising via one set, `MultiTx` or `InterleaveTx`, end flag and tail). |
| `WalkieRx.kt` | Receiver: scanner with channel filter, de-dupe window, reorder hold, gap fill (max 3 packets), one decoder per mode, playback thread with fixed or auto start delay, optional smooth timing, replay of the last transmission, roger beep, 1.5 s watchdog. |
| `Vox.kt` | Hands-free mode: `VoxController` (owns the mic, noise floor, trigger, pre-roll, hang time) and `VoxSource` (feeds the transmitter). |
| `TimeStretch.kt` | Pitch-period add/remove with cross-fade (used by smooth timing). |
| `Blota.kt` | The BLOTA packet layer: header build and parse, type registry constants, hardware scan filter helper. |
| `WalkieProtocol.kt` | The walkie-talkie's voice format: mode names and labels, voice types 16-19, voice packet build, voice scan filter. |
| `InterleaveTx.kt` | Sets that take turns carrying packets; the final packet goes on all sets. |
| `AudioImport.kt` | Decodes any Android-supported audio file to 8 kHz mono (box-filter downsampler, or with the improve option a windowed-sinc `SincSink` plus `polish`: high-pass, level match, soft limiter); `PcmFileSource` feeds it to the transmitter in real time. |
| `MainActivity.kt` | BLE Lab: capability report, manual TX/RX (`Tx`, `SetTx`, `RestartTx`, `MultiTx`), Big Test and Voice Lab controls. |
| `BigTest.kt` | Automatic test schedule (version 6, 30 steps of 10 s; packets carry a BLOTA header with experimental types 48 and 49 plus the test's own 8-bit sequence number), `MultiTx`, sender report carousel, reorder-hold replay in the receiver report. |
| `VoiceLab.kt` | Two-slot A/B recorder using `MicReader`, codec, simulated loss (same dropped packets for A and B), playback. |
| `Codecs.kt` | `SpeechCodec`, `BitPack`, test mu-law codec, `Codec2Native`, `Codec2Codec`. |

Internal constants: `MFR_ID = 0xFFFF`; Big Test `BT_VERSION = 6`; packet layout BLOTA draft 2 (both devices must run a build with the same header layout).

---

## 8. Gotchas and lessons

- Android's public API cannot advertise faster than every 100 ms. A "confirmed" payload update only means the controller accepted it, not that it was on air.
- `ScanSettings.setLegacy(false)` is required for a scanner to see extended advertisements at all.
- Below API 26 there is no `AdvertisingSet`; the only update method is stop/start, which restarts every set at the same instant. Parallel sets are therefore only meaningful on Android 8+.
- An oversize legacy payload makes `startAdvertisingSet` throw immediately; catch it.
- NDK 27 Clang rejects calls to undeclared functions; Codec 2's `ofdm.c` needs `<complex.h>` forced in. `CODEC2_MODE_450` is not in the pinned version.
- Codec 2 frame sizes: 700C 28 bits / 40 ms; 1200 48 bits / 40 ms; 1600 64 bits / 40 ms; 2400 48 bits / 20 ms; 3200 64 bits / 20 ms. A packet holds 200 bits of audio, so whole frames per packet are 7, 4, 3, 4 and 3.
- Android 14+ needs a declared foreground service type and its permission (`FOREGROUND_SERVICE_CONNECTED_DEVICE`); Android 13+ shows the notification only if `POST_NOTIFICATIONS` is granted (the service still runs).
- A Kotlin `by lazy` property that refers to itself inside its own initializer needs an explicit type (`private val tx: WalkieTx by lazy ...`), or the compiler reports "recursive problem".
- Big Test counts out-of-order packets as received; the app does not. The v5 reorder line in the receiver report is the figure to trust for speech.
- Packets of a finished transmission can still be on the air (especially with interleaved sets), so the receiver must ignore packets behind the ended sequence number for a short time.
- The test bed's `button()` helper in `MainActivity.kt` gives every button weight-1 layout params for use inside `row(...)`. A button added straight to the vertical layout gets zero width and stretches vertically into a big blank gap; always wrap it in `row(...)`.
- The microphone is not available to a screen that is not showing (Android 11+), so VOX stops in `onPause` unless background hands-free is on; then the microphone foreground service (started while the screen is showing) keeps it alive. Android 12+ also refuses to start a foreground service from the background, so code that runs in the background (the notification buttons, `onDestroy`) only refreshes or stops a running service and never starts one.
- State that has to outlive the activity (transmitter, hands-free controller, transmit mode) lives in `WalkieCore`; the activity talks to it through getters and `txListener`.
- Quit ends the process (`Process.killProcess`) after 0.8 s, once everything has been stopped; swiping the app away leaves the service running by design while background running is on.
- `AudioTrack.underrunCount` needs API 24; below that the auto start delay cannot adapt and stays at its starting value.
- Platform noise suppression and automatic gain control are applied inside the device while recording, so they cannot be A/B tested on one recording; only the software high-pass can.
- Stored settings (SharedPreferences) beat code defaults, so a changed default only reaches fresh installs.
- `0xFFFF` is a testing manufacturer ID, not one assigned to this project. Another app using it nearby could add noise; the scan filter also matches on the channel bits.
- The first CI run after a new piece of code often fails somewhere small; the failing step's `error:` lines show what.

---

## 9. Licensing

This project's code is under the **Apache License 2.0** (`LICENSE`, `NOTICE`). Codec 2 is LGPL 2.1 and is statically linked into the JNI library; its source is fetched from upstream at a pinned commit by the build script, and the licence text is in `licenses/LGPL-2.1.txt`. See `THIRD_PARTY_NOTICES.md`. This is not legal advice.
