# Project status and hand-off notes

**Read this first when starting a new chat on this project.** It is written for Claude picking the project up cold, and for the project owner as a quick reminder. Last updated at the end of the second long working session (7 December 2026).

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

- Everything up to and including the interleaved parallel-sets build (Big Test schedule v4): the walkie-talkie works, voice comes through on both ends, background listening, PTT lock, audio file broadcast, roger beep volume, embedded test bed, send quality selector, parallel sets (redundant and interleaved).
- Phones used: the **Sony I3113** (the owner calls it the Xperia 10; Android 16), the **Sony G3311** (Android 7.0), and another phone running **Android 12** (worked well with the Xperia 10; not otherwise characterised). The Android 7 phone works for sending and receiving. Quality at the default 700C is legible but low ("very low quality"), which is the codec, not a bug.
- Big Test results for both directions with schedule v3 and v4 are recorded in the README. Headline: the I3113 as sender is far better than the G3311 as sender (Android 7 cannot update sets in place, so it falls back to restarting), and **3 interleaved sets** gave the best results at the fast packet rates.

**Delivered but not yet reported built or tested (start the next session by asking about these):**

1. **Reorder hold** (`WalkieRx.kt`, `WalkieCore.kt`, `WalkieActivity.kt`; zip `reorder-hold.zip`): the owner noticed interleaved sets sounded choppier than other modes even though they won the lab tests. The likely cause is late packets being dropped as stale. The new receiver setting waits up to 100 ms (default) for a missing packet. New stats lines: "reordered (saved)" and "too late (lost)". Also fixes a bug where older packets still on the air after the end packet could start a phantom transmission (packets behind the ended sequence number are ignored for 2 s).
2. **Big Test schedule v5** (`BigTest.kt`, single file): steps are now 10 s instead of 20 s (numbers settled by halfway), the pause between steps is 1.5 s, the report carousel is 20 s; a full run is about 7 minutes. The receiver report has a new line per step: **"walkie loss, reorder hold 0/100/150/200/250 ms (0 = off)"**, computed by replaying every arrival through the same reorder logic as `WalkieRx`. No new test steps were needed.
3. **Audio quality set** (`TimeStretch.kt` new; `WalkieRx.kt`, `WalkieTx.kt`, `WalkieCore.kt`, `WalkieActivity.kt`; part of `walkie-all-updates.zip`), all behind settings that default to off, so default behaviour is unchanged: (a) **mic clean-up** checkboxes (platform noise suppression, automatic gain control, 120 Hz high-pass in software); (b) **smarter playback**: start delay choice "auto (adapts)" (grows 60 ms after a transmission with an audio underrun, shrinks 10 ms after a clean one, range 100-400 ms; needs API 24+ to measure underruns) and a **smooth timing** checkbox that adds or removes one or two pitch periods per packet to keep the playback cushion near the start delay; (c) **replay last transmission** button (last heard transmission kept in memory, max 2 min). New stats lines: start delay now, underruns, stretched/squeezed. Not compiled or run by Claude.
4. **File audio improvement** (`AudioImport.kt`, `WalkieCore.kt`, `WalkieActivity.kt`; part of `walkie-all-updates.zip`): checkbox "improve file audio" (default off). Replaces the box-filter downsampler (which folds high frequencies back into the speech band) with a windowed-sinc low-pass plus resampling, then high-pass 120 Hz, level matching to a speech-like loudness (RMS about -21 dBFS, gain limited to -12..+22 dB) and a soft limiter. Toggling re-decodes the loaded file. Resampler maths checked in Python (6 kHz tone rejected to 0.1%), the Kotlin is not compiled or run. Music will still sound poor: Codec 2 is a speech codec.
5. **Radio-use set** (`Vox.kt` new; `WalkieRx.kt`, `WalkieCore.kt`, `WalkieActivity.kt`; part of `walkie-all-updates.zip`), all off by default: (a) **channel busy light** (red while receiving, green when clear, blue while transmitting) and **talk lockout** checkbox (PTT, lock talk and file broadcast refuse to start while someone is being received; haptic buzz and a log line); (b) **signal meter** (bar and smoothed dBm, "nothing heard" after 3 s) and a per-transmission log line and stats line: packets, missed, average and min/max dBm (range-test data); (c) **audio focus** spinner: leave alone / lower / pause other apps' audio while a transmission plays, released about 0.4 s after it drains; (d) **hands-free (VOX)**: checkbox that always starts off, sensitivity spinner, adaptive background-noise level, 200 ms pre-roll, ends after 1.2 s of quiet; it never arms while receiving, while the speaker is playing, or while transmitting (so it cannot re-send its own speaker), and it switches the microphone off when the screen is left (no background microphone service). Not compiled or run by Claude.
6. **A/B listening tool** (`VoiceLab.kt`, `MainActivity.kt`; part of `walkie-all-updates.zip`): the test bed's Voice Lab now has two clip slots, A and B. Each is recorded through the walkie-talkie's own `MicReader` with its own noise suppression / auto gain / high-pass choice (the label shows which effects the phone actually had); "B = A with high-pass" makes a fair software-only comparison from one recording; "A then B via codec" plays both through the same codec, packet size and the same randomly dropped packets (one seed per press). Not compiled or run by Claude.
7. **Main screen tidy** (`WalkieActivity.kt` only; part of `walkie-all-updates.zip`): same controls as before, nothing removed, regrouped into rounded cards on a light grey page. Top card: status, busy light, signal meter. Channel card: channel selector, big hold-to-talk button (blue idle, red transmitting, grey when locked out by a busy channel), lock talk and replay side by side. Then foldable groups (tap the heading; all start open): Listening, Sending, Microphone, Hands-free (VOX), Receiving and playback, Broadcast an audio file, Stats, Log, Tools. Layout only, no behaviour change. Not compiled or run by Claude.
8. The owner said he would put the first two in and hoped for no issues. **Ask for the CI result first.** If it fails, ask for the failing step's `error:` lines.

**Not yet tested at all:**

- The newest build on the Android 7 phone as a receiver.
- Interleaved or redundant sets sounding good by ear at 1200/1600/2400 (the lab numbers are encouraging; the listening impression is "interleaved sounds choppier", which the reorder hold is meant to fix).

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

---

## 6. Suggested next steps (in order)

1. **Get CI green** for the reorder hold and Big Test v5 (ask for the log if not).
2. **Test the reorder hold by ear and by numbers:** I3113 sending at 1200 with 3 interleaved sets, receiver hold off versus 100 versus 150 ms; read "reordered (saved)" and "too late (lost)" on the receiver. Run Big Test v5 and read the new "walkie loss" line to see which hold time wins for each setup.
3. **Choose defaults** from the results (candidate: 1200 with 3 interleaved sets, hold 100-150 ms). The owner has asked to hear it first; do not change the defaults without asking.
4. **Test the Android 7 phone** on the new build as a receiver (and as a sender, where it can only use 1 set).
5. **Optional experiments:** judging 1600 and 2400 by ear over the air; playback start delay and dropout fill choices.
6. **Modern mode (extended advertising), parked.** It needs a second phone with extended advertising to test against. Plan if/when asked: run Big Test with the Android 10 device as the sender (the sender report shows what it accepts: maximum packet size, 2M and Coded PHY); check any borrowed phone's capabilities line for `extAdv=true`; then add a separate, switchable mode (new packet type, up to 255 bytes, a better codec or Codec 2 3200) without touching the legacy path. Legacy remains the fallback for every phone.
7. **Housekeeping (small, can proceed):** update GitHub Actions to current major versions (the log warns that `setup-java@v4` and Node 20 are deprecated), add a Gradle wrapper, choose a final package name and app name, choose a repository licence.
8. **Longer term, only with the owner's say-so:** periodic advertising, other transports, root-level options.

---

## 7. Open questions for the owner

- Did the reorder hold and Big Test v5 builds pass, and how does interleaved audio sound with the hold at 100 / 150 ms?
- Which quality/sets/hold combination should become the default?
- How does the newest build behave on the Android 7 phone?
- Does the owner want to pursue Modern mode now, and does he have, or plan to get, a second phone with extended advertising?

---

## 8. File map

| Path | Purpose |
|---|---|
| `.github/workflows/build.yml` | CI. Optional Codec 2 steps (`continue-on-error`), then `gradle assembleDebug`, uploads the APK artifact. |
| `scripts/build-codec2-android.sh` | Cross-compiles Codec 2, links `libcodec2jni.so` per ABI into `app/src/main/jniLibs`. |
| `app/src/main/cpp/codec2_jni.c` | JNI bridge (`Codec2Native`); each mode guarded by `#ifdef`. |
| `app/src/main/AndroidManifest.xml` | Permissions (Bluetooth, location up to API 30, microphone, foreground service, notifications, wake lock); `WalkieActivity` (launcher, `singleTop`), `MainActivity` (BLE Lab, not exported), `ListenService`. |
| `WalkieActivity.kt` | Walkie-talkie UI: channel (0-31), hold-to-talk, lock talk, send quality, parallel sets, start delay, reorder hold, dropout fill, background and wake-lock checkboxes, roger beep volume, audio file broadcast with loop, test bed button, stats, log. |
| `WalkieCore.kt` | Process-wide holder of the receiver (`WalkieRx`), settings in SharedPreferences, shared log, service start/stop, the loaded audio file. |
| `ListenService.kt` | Foreground service (type `connectedDevice`) with notification and optional CPU wake lock; keeps the process alive while listening in the background. |
| `WalkieTx.kt` | `FrameSource`, `MicReader`, and the transmitter (capture thread, Codec 2 in the chosen mode, packets, advertising via one set, `MultiTx` or `InterleaveTx`, end flag and tail). |
| `WalkieRx.kt` | Receiver: scanner with channel filter, de-dupe window, reorder hold, gap fill (max 3 packets), one decoder per mode, playback thread with fixed or auto start delay, optional smooth timing, replay of the last transmission, roger beep, 1.5 s watchdog. |
| `Vox.kt` | Hands-free mode: `VoxController` (owns the mic, noise floor, trigger, pre-roll, hang time) and `VoxSource` (feeds the transmitter). |
| `TimeStretch.kt` | Pitch-period add/remove with cross-fade (used by smooth timing). |
| `WalkieProtocol.kt` | Packet format v2 constants and helpers; mode names and labels. |
| `InterleaveTx.kt` | Sets that take turns carrying packets; final packet goes on all sets. |
| `AudioImport.kt` | Decodes any Android-supported audio file to 8 kHz mono; `PcmFileSource` feeds it to the transmitter in real time. |
| `MainActivity.kt` | BLE Lab: capability report, manual TX/RX (`Tx`, `SetTx`, `RestartTx`, `MultiTx`), Big Test and Voice Lab controls. |
| `BigTest.kt` | Automatic test schedule (version 5, 30 steps of 10 s), `MultiTx`, sender report carousel, reorder-hold replay in the receiver report. |
| `VoiceLab.kt` | Record, codec, simulated loss, playback. |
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
- The first CI run for each new piece usually fails somewhere small; ask for logs rather than guessing.

---

## 10. Licensing

Codec 2 is, to the best of current knowledge, LGPL 2.1 and is statically linked into the JNI library. Keeping the source and build scripts available covers relinking, but check the exact terms before the APK is shared with anyone else. Not legal advice. No licence has been chosen for the project's own code.