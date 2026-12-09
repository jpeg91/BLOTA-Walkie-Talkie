# Project status and hand-off notes

**Read this first when starting a new chat on this project.** It is written for Claude picking the project up cold, and for the project owner as a quick reminder. Last updated at the end of the third long working session (8 December 2026).

Repo: `jpeg91/BT-Walkie-Talkie` on GitHub. See `README.md` for the full description, tables and troubleshooting.

---

## 1. What this project is

An Android push-to-talk walkie-talkie that sends live compressed speech as connectionless BLE advertisements (no pairing, no server). **One APK, one launcher icon:**

- **BT Walkie-Talkie** (`WalkieActivity`): the real app.
- **BLE Lab** (`MainActivity`): capability report, manual TX/RX, Big Test, Voice Lab. It is **not** a separate icon any more; it is a screen opened from the walkie-talkie with the **Open test bed (BLE Lab)** button (listening and talking pause while it is open and listening resumes on return).

The original design PDF in the Claude project is exploratory and partly out of date (it assumed BLE 5 extended advertising and optional encryption). This file and the README supersede it. The owner said the PDF is "not gospel"; improve on it freely.

---

## 2. Working agreements (follow these)

- **Workflow:** Claude writes code, the owner pushes it to GitHub, GitHub Actions builds the APK, the owner tests on phones and pastes results (CI logs, BLE Lab / Big Test reports, listening impressions) back.
- **No Android Studio.** Everything must build from the repo with Gradle in CI.
- **Delivering code:** if more than two source files changed, send a **zip containing only the changed files in their directory structure**; otherwise send files individually. State each file's destination path. Files with similar names have been mixed up before, so tell the owner each file's expected first line when it matters. Present files in the same turn they are created.
- **Stop and ask before major decisions.** Present options and a recommendation, then wait. Small safe improvements can just be made. The owner likes to experiment: new behaviour usually goes in as a **setting** rather than replacing what works.
- **Claude cannot compile or run anything.** The sandbox has no network and no Android toolchain. All code is untested until CI and the phones say otherwise; say so, and ask for logs. When a CI step fails, ask for the failing step's `error:` lines. (Two compile errors slipped through this way in this session: a removed property still referenced, and a lazy property whose type Kotlin could not infer. Both were fixed from the CI log.)
- **Claude cannot read GitHub.** The owner has edited files himself before (a code collision once needed manual fixes). Before sending an updated version of a source file, ask for a fresh upload of the repo (zip) if unsure the copy matches.
- Files in the Claude project's knowledge area (`/mnt/project`) are read-only copies; changes there are not saved back. Hand-off docs must be re-uploaded by the owner.
- Update the README and this file when the owner asks (he asked for an update at the end of each long session).

---

## 3. Decisions already made (do not reopen without asking)

| Area | Decision |
|---|---|
| Compatibility | Maximum compatibility is the priority; old phones must work. |
| Transport | Legacy BLE advertising (31-byte PDU, 27 bytes of manufacturer data, ID `0xFFFF`). A "Modern" mode using extended advertising was discussed and **parked**: only one device the owner has (an Android 10 phone) supports extended advertising, so it cannot be tested end to end. The owner may ask for it later; see section 6. |
| Protocol | No sender ID, no FEC, no authentication or encryption (raw analogue-radio behaviour). |
| Distribution | Sideloaded; app store policy is irrelevant. |
| Root | A rooted phone exists, but root-level options are **postponed**. |
| Packet | **Protocol v2:** 2-byte header (byte 0 = channel 0-31 in bits 7..3, audio mode in bits 2..1, end-of-transmission in bit 0; byte 1 = sequence number) plus 25 bytes of audio. The mode travels in every packet, so listeners follow the sender automatically. |
| Codec modes | Codec 2 **700C** (7 frames = 280 ms per packet), **1200** (default since the owner's choice after the v5 Big Test; 4 frames = 160 ms), **1600** (3 frames = 120 ms), **2400** (4 x 20 ms frames = 80 ms, experimental). The sender picks the quality; better modes need more packets per second. |
| Parallel sets | Selectable on the sender: 1 set, 2 or 3 sets each sending every packet ("redundant"), or 2 or 3 sets taking turns ("interleaved"). **Default: 2 interleaved** (with 1200 and a 100 ms reorder hold it lost 1.6% in the v5 test). Defaults only apply on a fresh install; phones that already ran the app keep their stored choice. Needs Android 8+ and multi-advertisement; Android 7 falls back to 1 set. |
| Receiver reorder hold | Off / 100 / 150 / 200 / 250 ms, default **100 ms**: a packet that arrives ahead of a missing one waits that long for it. |
| Background listening | Opt-in checkbox with a foreground service and notification. A CPU wake lock is a second, separate option (default on). |
| Test bed | Embedded as a screen in the walkie-talkie app; the separate launcher icon is gone. |
| Updating the advertisement | In-place `AdvertisingSet` updates on API 26+, stop/start below. |
| Codec 2 build | GitHub Actions clones upstream Codec 2 (pinned to commit `310777b`), cross-compiles with the NDK for `arm64-v8a` and `armeabi-v7a`, links it statically into `libcodec2jni.so`. Confirmed loaded and working on both test phones, including the 32-bit library on the Android 7 phone. |

---

## 4. Current state

**Confirmed by the owner (built in CI and run on phones):**

- Everything up to and including the interleaved parallel-sets build (Big Test schedule v4), and the reorder hold and Big Test v5 (run 98, results in section 5): the walkie-talkie works, voice comes through on both ends, background listening, PTT lock, audio file broadcast, roger beep volume, embedded test bed, send quality selector, parallel sets (redundant and interleaved).
- Phones used: the **Sony I3113** (the owner calls it the Xperia 10; Android 16), the **Sony G3311** (Android 7.0), and another phone running **Android 12** (worked well with the Xperia 10; not otherwise characterised). The Android 7 phone works for sending and receiving. Quality at 700C is legible but low (\"very low quality\"), which is the codec, not a bug.
- **Session 3 build:** everything listed below went through CI (one compile error was fixed from the log: a lazy property referring to itself needed an explicit type) and the owner has installed it. He has **not yet reported how the new features behave**. One layout bug was found from his screenshot and fixed: in the test bed's Voice Lab a single button had been added without a row around it, so it stretched into a large blank gap (see section 9).

**Added in session 3 (all in the repo after the owner's last push). All are behind settings that default to off, except the three defaults at the end.** None of it has been listened to or range-tested yet.

1. **Mic clean-up** (`WalkieTx.kt` `MicReader`): checkboxes for the phone's noise suppression, automatic gain control (both only if the phone has them; the log says so) and a 120 Hz software high-pass. Read when a transmission starts.
2. **Smarter playback** (`WalkieRx.kt`, `TimeStretch.kt`): start delay choice \"auto (adapts)\" (grows 60 ms after a transmission that ran dry, shrinks 10 ms after a clean one, 100-400 ms; needs API 24+ to measure underruns) and a **smooth timing** checkbox (adds or removes one or two pitch periods per packet to hold the playback cushion near the start delay).
3. **Replay last transmission** button (last heard transmission kept in memory, up to 2 minutes).
4. **File audio improvement** (`AudioImport.kt`): checkbox \"improve file audio\". Windowed-sinc low-pass and resampling instead of the box filter (which folded high frequencies back into the speech band), 120 Hz high-pass, level matching to RMS about -21 dBFS (gain -12..+22 dB) and a soft limiter. Toggling re-decodes the loaded file. Resampler checked in Python (6 kHz tone rejected to 0.1%). Music still sounds poor: Codec 2 is a speech codec.
5. **Channel busy light and talk lockout** (red while receiving, green clear, blue transmitting, grey when not listening). Lockout checkbox: hold-to-talk, lock talk and file broadcast refuse to start while someone is being received (haptic buzz and a log line); a held button does not start by itself when the channel frees.
6. **Signal meter** (bar plus smoothed dBm, \"nothing heard\" after 3 s) and a per-transmission log line and stats line: packets, estimated missed, average and min/max dBm. Intended as range-test data.
7. **Audio focus** spinner: leave other audio alone / lower it / pause it while a transmission plays, released about 0.4 s after it drains. Whether a music app really ducks or pauses depends on that app.
8. **Hands-free (VOX)** (`Vox.kt`): checkbox that always starts off, sensitivity spinner (low/medium/high), learns the background noise for 0.5 s, triggers after 60 ms of clearly louder sound, sends 200 ms of pre-roll, ends after 1.2 s of quiet. Never arms while receiving, while the speaker is playing or while transmitting (so it cannot re-send its own speaker). It stops when the screen is left, because the microphone is not available to a screen that is not showing; there is no background microphone service (see next steps, an owner decision).
9. **A/B listening tool** (`VoiceLab.kt`, `MainActivity.kt`, in the test bed): two clip slots, A and B, each recorded through the walkie-talkie's own `MicReader` with its own clean-up choices (the label shows which effects the phone actually had); \"B = A with high-pass\" for a fair software-only comparison on one recording; \"A then B via codec\" plays both through the same codec, packet size and the same randomly dropped packets (one seed per press).
10. **Main screen tidy** (`WalkieActivity.kt`): nothing removed; rounded cards on a light grey page. Top card: status, busy light, signal meter. Channel card: channel selector, big hold-to-talk button (blue idle, red transmitting, grey when locked out), lock talk and replay side by side. Foldable groups (tap the heading, all start open): Listening, Sending, Microphone, Hands-free (VOX), Receiving and playback, Broadcast an audio file, Stats, Log, Tools.
11. **New defaults chosen by the owner** after the v5 Big Test: send quality **1200 (160 ms)**, parallel sets **2 interleaved**, reorder hold **100 ms** (already the default). These apply on a fresh install only; phones that already ran the app keep their stored choices until the spinners are set again or app data is cleared.

**Not yet tested at all:**

- All the session 3 features above, by ear and on the phones. The things most worth hearing: 1200 with 2 interleaved sets and a 100 ms hold at real range; mic clean-up options with the A/B tool; auto start delay and smooth timing; VOX trigger levels in a quiet and a noisy room; talk lockout with two phones; the signal log during a walk-away range test; \"improve file audio\" on and off with a spoken-word file.
- The newest build on the Android 7 phone as a receiver and sender.
- 700C (280 ms) with parallel or interleaved sets: the Big Test has no rows at 280 ms (see next steps).

---

## 5. Key numbers (from real phones)

Test phones: **Sony I3113** (Android 16, arm64; LineageOS; the owner calls it the Xperia 10) and **Sony G3311** (Android 7.0, API 24; believed to be an Xperia L1). Capabilities of both: multi-advertisement yes, offloaded filtering yes, extended advertising **no**, max advertising data 31 bytes, Coded PHY no, periodic no; LE 2M: I3113 yes, G3311 no. An Android 10 device (model not recorded) supports extended advertising; it is the only one.

- **Payload limit:** 27 bytes (28 rejected with an exception; the lab app catches it).
- **Observed ceiling:** in the Big Test data a single advertising set delivered at most about 6 to 7 distinct packets per second to the receiver whatever the update rate (faster updates replace payloads before they are sent). More sets raised the delivered rate.
- **Packet loss by update interval, single set** (first session, G3311 sending, I3113 receiving): 100 ms 34-41%; 160 ms about 20%; 200 ms 11-20%; 300 ms 4.5-13%; 400 ms 4%; 500 ms 0%. Reverse direction at 200 ms about 26-32%. (Later runs with the G3311 receiving from the I3113 varied a lot run to run: the same 200 ms single-set step read anywhere from 4% to 34%. Compare steps within one run only.)
- **Sets, I3113 sending to G3311 receiving, schedule v4 (loss %):**

| Packet rate | 1 set | 2 redundant | 3 redundant | 2 interleaved | 3 interleaved |
|---|---|---|---|---|---|
| 160 ms (1200 mode) | 27.2 | 8.0 | 3.2 | 8.8 | **0.0** |
| 120 ms (1600 mode) | 46.7 | 24.0 | 9.6 | 19.8 | 9.6 |
| 80 ms (2400 mode) | 60.8 | 40.0 | 20.8 | 28.8 | **11.6** |

  (An earlier v3 run, same direction, gave for 160 ms: 12.0 / 3.2 / 0.8 and for 80 ms: 49.6 / 37.6 / 16.7 for 1, 2, 3 redundant sets, and 0% at 200 ms with 2 or 3 sets.) Caveat: Big Test counts a packet even if it arrives after a newer one; the walkie-talkie dropped those until the reorder hold was added, so real speech lost more than the table suggests for interleaved sets.
- **G3311 as the sender:** poor (25-60% loss at fast rates) and parallel sets did not help, because below Android 8 there are no in-place updates and the sets restart together.
- Hardware scan filter on versus off: filter off about 4 points worse (within noise). Keep it on.
- **Listening (Voice Lab, Codec 2 700C, first session):** 0% loss low quality but clear; 240 ms packets at 15% loss mostly clear; 280 ms at 5% loss very clear. Higher Codec 2 modes by ear over the air have **not** been judged yet.
- Roger beep: the original was too loud; now adjustable (default 45%).

- **Big Test v5 (run 98), I3113 sending to G3311 receiving, close range (average about -58 dBm), one run per step, treat differences of a few points as noise** (the repeated first step read 16% then 14%). \"Walkie loss\" is the offline replay through the reorder logic, not audio.

| Setup | Loss % at hold 0 / 100 / 150 / 200 / 250 ms |
|---|---|
| 1200 (160 ms), 2 interleaved | 9.5 / **1.6** / 1.6 / 1.6 / 1.6 |
| 1200, 3 interleaved | 28.6 / 4.8 / 4.8 / 3.2 / 3.2 |
| 1200, 2 parallel / 3 parallel | 4.8 / 6.3 (hold has no effect) |
| 1200, single set | 42.9 |
| 1600 (120 ms), 3 interleaved | 11.9 / 7.1 / **1.2** / 1.2 / 1.2 |
| 1600, 2 interleaved | 15.5 / 10.7 / 10.7 / 10.7 / 10.7 |
| 1600, 2 / 3 parallel, single | 13.1 / 10.7, 59.5 |
| 2400 (80 ms), any setup | 36-60 (unusable on this pair) |
| Single set 240 / 300 / 400 / 500 ms | 2.4 / 11.8 / 0.0 / 5.0 |
| 3 parallel, 200 ms | 2.0 |
| \"Legacy restart\" 200 ms | 66 (avoid; in-place update is far better) |

  Reorder hold only helps interleaved sets. 700C packets are 280 ms and have **no** multi-set rows in this data. Extended advertising was unsupported on both phones (steps 27 and 28 received nothing).

---

## 6. Suggested next steps (in order)

1. **Ask for the owner's results** on the session 3 features (list under \"Not yet tested\"). If CI fails, ask for the failing step's `error:` lines.
2. **Big Test schedule v6 (offered, not yet built):** add 280 ms rows (single set, 2 and 3 parallel, 2 and 3 interleaved) so 700C gets the same comparison, and repeat the 1200 and 1600 rows at greater distance and in the other direction (the G3311 as sender can only use 1 set). One small file, `BigTest.kt`.
3. **Confirm the new defaults by ear at range** (1200, 2 interleaved, hold 100 ms) against 700C, using the A/B tool. Revisit if the field results disagree with the close-range lab numbers.
4. **Quality ideas the owner shortlisted but chose not to build yet** (offer again, one at a time, ask before starting): (a) **pitch-repeat loss concealment**: repeat the last pitch period with a fade over 100-200 ms as a third dropout-fill option (reuses `TimeStretch.kt`); (b) **optional noise gate before the codec** (Codec 2 turns steady background noise into a warble; needs a short hang time; could reuse VOX's noise floor); (c) **send-side compressor/auto level** and a **receive-side loudness leveller**.
5. **Idea backlog the owner asked to be remembered** (not started): hardware PTT (volume keys, headset button, quick-settings tile or notification action); speaker/earpiece routing; monitoring several channels with a priority channel; JVM unit tests for protocol/reorder/sequence logic run in CI; stable signing key via a repo secret (so installs do not need an uninstall first); build stamp (commit hash and protocol version) on screen; share button for the Big Test report; a one-packet short text/alert message type (needs a header change, so an owner decision). **Owner decision pending:** VOX that keeps working with the screen off needs a microphone foreground service (new permission and service type, persistent notification).
6. **Modern mode (extended advertising), parked.** It needs a second phone with extended advertising to test against. Plan if/when asked: run Big Test with the Android 10 device as the sender (the sender report shows what it accepts: maximum packet size, 2M and Coded PHY); check any borrowed phone's capabilities line for `extAdv=true`; then add a separate, switchable mode (new packet type, up to 255 bytes, a better codec or Codec 2 3200) without touching the legacy path. Legacy remains the fallback for every phone.
7. **Housekeeping (small, can proceed):** update GitHub Actions to current major versions (the log warns that `setup-java@v4` and Node 20 are deprecated), add a Gradle wrapper, choose a final package name and app name, choose a repository licence.
8. **Longer term, only with the owner's say-so:** periodic advertising, other transports, root-level options.

---

## 7. Open questions for the owner

- How do the session 3 features behave on the phones (mic clean-up, auto delay and smooth timing, replay, VOX, lockout, signal meter, audio focus, improve file audio)?
- Do 1200 with 2 interleaved sets and a 100 ms hold hold up by ear and at range? Does he want a one-time reset of stored settings so existing installs pick up the new defaults?
- Which quality idea next: pitch-repeat concealment, noise gate, or level evening? And Big Test v6 with 280 ms rows?
- Does he want VOX to work with the screen off (needs a microphone foreground service)?
- Does the owner want to pursue Modern mode now, and does he have, or plan to get, a second phone with extended advertising?

---

## 8. File map

| Path | Purpose |
|---|---|
| `.github/workflows/build.yml` | CI. Optional Codec 2 steps (`continue-on-error`), then `gradle assembleDebug`, uploads the APK artifact. |
| `scripts/build-codec2-android.sh` | Cross-compiles Codec 2, links `libcodec2jni.so` per ABI into `app/src/main/jniLibs`. |
| `app/src/main/cpp/codec2_jni.c` | JNI bridge (`Codec2Native`); each mode guarded by `#ifdef`. |
| `app/src/main/AndroidManifest.xml` | Permissions (Bluetooth, location up to API 30, microphone, foreground service, notifications, wake lock); `WalkieActivity` (launcher, `singleTop`), `MainActivity` (BLE Lab, not exported), `ListenService`. |
| `WalkieActivity.kt` | Walkie-talkie UI in rounded cards and foldable groups: status, busy light, signal meter, channel (0-31), hold-to-talk, lock talk, replay, send quality, parallel sets, talk lockout, mic clean-up, VOX and sensitivity, start delay (fixed or auto), reorder hold, dropout fill, smooth timing, audio focus, background and wake-lock checkboxes, roger beep volume, audio file broadcast with loop and improve-file-audio, test bed button, stats, log. |
| `WalkieCore.kt` | Process-wide holder of the receiver (`WalkieRx`), settings in SharedPreferences (defaults: quality 1200, sets 2 interleaved, hold 100 ms), shared log, service start/stop, the loaded audio file. |
| `ListenService.kt` | Foreground service (type `connectedDevice`) with notification and optional CPU wake lock; keeps the process alive while listening in the background. |
| `WalkieTx.kt` | `FrameSource`, `MicReader`, and the transmitter (capture thread, Codec 2 in the chosen mode, packets, advertising via one set, `MultiTx` or `InterleaveTx`, end flag and tail). |
| `WalkieRx.kt` | Receiver: scanner with channel filter, de-dupe window, reorder hold, gap fill (max 3 packets), one decoder per mode, playback thread with fixed or auto start delay, optional smooth timing, replay of the last transmission, roger beep, 1.5 s watchdog. |
| `Vox.kt` | Hands-free mode: `VoxController` (owns the mic, noise floor, trigger, pre-roll, hang time) and `VoxSource` (feeds the transmitter). |
| `TimeStretch.kt` | Pitch-period add/remove with cross-fade (used by smooth timing). |
| `WalkieProtocol.kt` | Packet format v2 constants and helpers; mode names and labels. |
| `InterleaveTx.kt` | Sets that take turns carrying packets; final packet goes on all sets. |
| `AudioImport.kt` | Decodes any Android-supported audio file to 8 kHz mono (box-filter downsampler, or with the improve option a windowed-sinc `SincSink` plus `polish`: high-pass, level match, soft limiter); `PcmFileSource` feeds it to the transmitter in real time. |
| `MainActivity.kt` | BLE Lab: capability report, manual TX/RX (`Tx`, `SetTx`, `RestartTx`, `MultiTx`), Big Test and Voice Lab controls. |
| `BigTest.kt` | Automatic test schedule (version 5, 30 steps of 10 s), `MultiTx`, sender report carousel, reorder-hold replay in the receiver report. |
| `VoiceLab.kt` | Two-slot A/B recorder using `MicReader`, codec, simulated loss (same dropped packets for A and B), playback. |
| `Codecs.kt` | `SpeechCodec`, `BitPack`, test mu-law codec, `Codec2Native`, `Codec2Codec`. |

Internal constants: `MFR_ID = 0xFFFF`; Big Test `BT_VERSION = 5`; walkie protocol version 2 (implicit; both phones must run a build with the same header layout).

---

## 9. Gotchas and lessons

- Android's public API cannot advertise faster than every 100 ms. A "confirmed" payload update only means the controller accepted it, not that it was on air.
- `ScanSettings.setLegacy(false)` is required for a scanner to see extended advertisements at all.
- Below API 26 there is no `AdvertisingSet`; the only update method is stop/start, which restarts every set at the same instant. Parallel sets are therefore only meaningful on Android 8+.
- An oversize legacy payload makes `startAdvertisingSet` throw immediately; catch it.
- NDK 27 Clang rejects calls to undeclared functions; Codec 2's `ofdm.c` needs `<complex.h>` forced in. `CODEC2_MODE_450` is not in the pinned version.
- Codec 2 frame sizes: 700C 28 bits / 40 ms; 1200 48 bits / 40 ms; 1600 64 bits / 40 ms; 2400 48 bits / 20 ms; 3200 64 bits / 20 ms. A packet holds 200 bits of audio, so whole frames per packet are 7, 4, 3, 4 and 3.
- Android 14+ needs a declared foreground service type and its permission (`FOREGROUND_SERVICE_CONNECTED_DEVICE`); Android 13+ shows the notification only if `POST_NOTIFICATIONS` is granted (the service still runs).
- A Kotlin `by lazy` property that refers to itself inside its own initializer needs an explicit type (`private val tx: WalkieTx by lazy ...`), or the compiler reports "recursive problem".
- Big Test counts out-of-order packets as received; the walkie-talkie does not. The v5 reorder line in the receiver report is the figure to trust for speech.
- Packets of a finished transmission can still be on the air (especially with interleaved sets), so the receiver must ignore packets behind the ended sequence number for a short time.
- The test bed's `button()` helper in `MainActivity.kt` gives every button weight-1 layout params for use inside `row(...)`. A button added straight to the vertical layout gets zero width and stretches vertically into a big blank gap; always wrap it in `row(...)`.
- The microphone is not available to a screen that is not showing (Android 11+), so VOX stops in `onPause`. Keeping it alive needs a microphone foreground service.
- `AudioTrack.underrunCount` needs API 24; below that the auto start delay cannot adapt and stays at its starting value.
- Platform noise suppression and automatic gain control are applied inside the phone while recording, so they cannot be A/B tested on one recording; only the software high-pass can.
- Stored settings (SharedPreferences) beat code defaults, so a changed default only reaches fresh installs.
- The first CI run for each new piece usually fails somewhere small; ask for logs rather than guessing.

---

## 10. Licensing

Codec 2 is, to the best of current knowledge, LGPL 2.1 and is statically linked into the JNI library. Keeping the source and build scripts available covers relinking, but check the exact terms before the APK is shared with anyone else. Not legal advice. No licence has been chosen for the project's own code.