# BT Walkie-Talkie

A push-to-talk walkie-talkie for Android that sends live compressed speech as **connectionless Bluetooth Low Energy advertisements**. No pairing, no Wi-Fi, no cellular, no server. One phone talks; every phone in range listening on the same channel hears it, like a shared analogue radio channel.

The repository contains one app (one APK, one launcher icon):

- **BT Walkie-Talkie**: the real app. Hold a button to talk, release to end.
- **BLE Lab** (the "test bed"): a measurement and listening toolkit, opened from the walkie-talkie screen, used to find out what real phones can do with advertising-based audio. It produced the numbers the design is built on.

> **Status.** The walkie-talkie works between real phones (voice comes through on both ends, also with the Android 7 phone). Defaults are now 1200 quality, 2 interleaved parallel sets and a 100 ms receiver reorder hold, chosen from the v5 Big Test. A large set of optional extras (mic clean-up, smarter playback, replay, busy light and talk lockout, signal meter, audio focus, hands-free VOX, improved file audio, an A/B listening tool and a tidier screen) is built and in CI but has not yet been listened to on the phones. See `docs/PROJECT_STATUS.md` for the current state and next steps.

---

## Contents

1. [Using the walkie-talkie](#using-the-walkie-talkie)
2. [Design principles and decisions](#design-principles-and-decisions)
3. [Packet format (protocol v2)](#packet-format-protocol-v2)
4. [Quality modes, parallel sets and reordering](#quality-modes-parallel-sets-and-reordering)
5. [What we measured](#what-we-measured)
6. [Repository layout](#repository-layout)
7. [Workflow and building](#workflow-and-building)
8. [BLE Lab (test bed)](#ble-lab-test-bed)
9. [Test procedures](#test-procedures)
10. [Troubleshooting](#troubleshooting)
11. [Known limitations](#known-limitations)
12. [Open decisions and ideas](#open-decisions-and-ideas)
13. [Licensing notes](#licensing-notes)

---

## Using the walkie-talkie

Install the same build on two or more phones (the packet format changed in protocol v2, so old and new builds cannot hear each other).

1. Open **BT Walkie-Talkie** and grant the permissions (Nearby devices on Android 12+, Location on Android 6-11, and the microphone). On Android 6-11, Location services must also be switched on for scanning to work.
2. Make sure all phones are on the same **channel** (0-31, `-` and `+` buttons).
3. **Hold HOLD TO TALK** and speak. Release to finish; listeners hear a short roger beep. Or press **Lock talk on** to keep transmitting without holding, and press it (or the big button) again to stop.
4. While not talking, the phone listens. A button starts and stops listening.

Settings on the screen:

| Setting | Meaning |
|---|---|
| Send quality | 700C (most reliable), 1200 (default), 1600, or 2400 (experimental). Only the sender chooses; listeners follow the mode in each packet. |
| Parallel sets | 1; 2 or 3 sets that each send every packet (redundant); 2 or 3 sets that take turns (interleaved; 2 interleaved is the default). Sender only. Needs Android 8+ and multi-advertisement support; other phones use 1 set (the log says so). |
| Start delay (auto, or 0, 100, 200, 300, 400 ms; default 200 ms fixed) | How long the first packet of a transmission is held before playback starts. **Auto** grows by 60 ms after a transmission that ran dry and shrinks by 10 ms after a clean one (100-400 ms; Android 7+). |
| Reorder hold (off, 100, 150, 200, 250 ms; default 100) | How long a packet that arrives ahead of a missing one waits for it, so out-of-order packets are played in order. |
| Fill dropouts with the previous audio | When a packet is missed, play a quieter repeat of the previous one instead of silence. |
| Smooth timing | Stretches a packet by a pitch period or two when little audio is buffered, and squeezes it when a lot is, so late packets cause fewer gaps. Off by default. |
| Talk lockout | Refuses to start talking (hold-to-talk, lock talk, file broadcast) while someone else is being received. Off by default. |
| Microphone clean-up | Three checkboxes, all off by default: the phone's noise suppression and automatic gain control (only if the phone has them), and a 120 Hz high-pass filter. |
| Hands-free (VOX) | Talks when you speak. Always starts off; works only while the screen is showing; learns the background noise, sends 200 ms of pre-roll and ends after 1.2 s of quiet. Sensitivity low / medium / high. It never arms while receiving or while the speaker is playing. |
| Other audio | Leave alone, lower, or pause other apps' audio while a transmission plays (audio focus; how an app reacts is up to the app). |
| Replay last transmission | Plays the last heard transmission again (up to 2 minutes, kept in memory). |
| Keep listening in the background | Starts a foreground service (with a notification) so the phone keeps listening with the screen off or the app closed. Off by default. On Android 13+ the app asks for notification permission when you tick it. |
| Hold a CPU wake lock | While listening in the background, keeps the CPU awake (more reliable, uses more battery). On by default. |
| Roger beep volume (0-100%, default 45) | Level of the end-of-transmission beep on the receiving phone; plays a sample when you release the slider. |
| Broadcast an audio file | **Choose audio file...** (any format Android can decode, up to 20 minutes), then **Broadcast file** / **Stop broadcast**, with a **Loop ON/OFF** toggle. The file is converted to 8 kHz mono and sent through the same codec in real time. Receivers get the roger beep when a non-looping file ends. |
| Improve file audio | For audio file broadcast: clean low-pass resampling, 120 Hz high-pass, level matching and a soft limiter. Off by default; changing it re-decodes the loaded file. |
| Open test bed (BLE Lab) | Opens the lab screens. Listening and talking pause while it is open and listening resumes when you come back. |

The top of the screen has a **channel busy light** (red while receiving, green when clear, blue while transmitting) and a **signal-strength meter**; after each received transmission the log gives packets, estimated missed and the average and range of signal strength in dBm (useful for range tests). The screen is grouped into cards and foldable sections (tap a heading to fold it). It also shows packets sent and received, missed packets (estimate), repeats dropped, **reordered (saved)** (a late packet turned up in time), **too late (lost)** (it turned up after we had played on), last signal strength, and the mode being received. Each transmission logs a line such as `sending: 1200, 2 set(s), interleaved`.

How it behaves:

- **Transmit:** the microphone (or an audio file) is read in 20 or 40 ms frames and encoded with Codec 2 in the chosen mode. Several frames make one packet (see below). Audio capture paces the packets. On release the last partial packet is padded with silence, flagged as the end, and kept on air about 350 ms so listeners get several chances to hear it.
- **Receive:** packets are filtered on the channel in the Bluetooth chip; repeats are dropped; a packet that arrives early waits (reorder hold) for a missing earlier one; each packet is decoded with the decoder for its mode and queued for playback. A gap becomes silence (or a quieter repeat) for the missing audio, so speech timing stays natural. If the end packet is lost, 1.5 s of quiet ends the transmission. Packets of a transmission that has just ended (still on the air, or repeats) are ignored for 2 s so they cannot start a phantom transmission.
- Incoming audio is muted while you are talking.
- Without "keep listening in the background", the app must stay open to listen.

---

## Design principles and decisions

Decided with the project owner. Treat these as constraints unless explicitly revisited.

| Decision | Meaning |
|---|---|
| **Maximum compatibility** | Prefer a design that works on as many Android phones as possible, including old ones without BLE 5 extended advertising. |
| **Legacy advertising** | Every phone tested for sending and receiving lacks extended advertising, so the real app uses 31-byte legacy advertisements (27 bytes of manufacturer data). |
| **Extended advertising parked** | A "Modern" mode using extended advertising (bigger packets, better audio) is possible later. Only one device available (an Android 10 phone) supports it, so it cannot be tested yet. It would be a separate switchable mode. |
| **No sender ID** | Packets do not say who is talking. Two people talking at once garble each other, as on a real shared channel. |
| **No FEC, no encryption, no authentication** | Raw radio semantics. A lost packet is a dropout. Protection comes only from repeats on air, optional parallel sets and the reorder hold. |
| **Sideloaded** | App store policy is not a constraint. |
| **Root ignored for now** | A rooted phone is available, but root-level tricks are postponed. |
| **Measure, then decide** | Packet length, codec mode and other numbers come from lab data and listening tests on real phones. |
| **Settings, not replacements** | New behaviours (quality modes, parallel sets, reorder hold, background listening) are selectable so they can be compared. |

The original design document (PDF in the Claude project) was exploratory and is not binding. Differences from it: legacy advertising instead of BLE 5 extended; no encryption; no sender ID; the scanner must set `setLegacy(false)` to receive extended advertisements at all; the phased roadmap is not followed.

---

## Packet format (protocol v2)

Manufacturer Specific Data with manufacturer ID `0xFFFF` (a value reserved for testing, fine for a private sideloaded app; it also enables hardware scan filtering).

A legacy advertisement is 31 bytes. Manufacturer data costs 4 bytes of overhead, leaving **27 bytes** (27 accepted, 28 rejected).

| Byte | Content |
|---|---|
| 0 | bits 7..3: channel (0-31); bits 2..1: audio mode (0 = 700C, 1 = 1200, 2 = 1600, 3 = 2400); bit 0: end-of-transmission flag |
| 1 | sequence number (0-255, wraps; keeps counting across transmissions) |
| 2-26 | audio: as many whole Codec 2 frames as fit in 200 bits, bit-packed and padded with zero bits to 25 bytes |

The receiver's hardware filter matches the channel bits only (mask `0xF8`), so the mode and end flag do not affect filtering. Version 1 (one fixed mode, 7-bit channel) is gone; builds with different header layouts cannot talk to each other.

---

## Quality modes, parallel sets and reordering

A packet is fixed at 25 bytes of audio, so better quality means less speech per packet and therefore more packets per second:

| Mode | Bits per frame | Frame | Frames per packet | Speech per packet | Packets per second |
|---|---|---|---|---|---|
| 700C | 28 | 40 ms | 7 | 280 ms | about 3.6 |
| 1200 | 48 | 40 ms | 4 | 160 ms | about 6 |
| 1600 | 64 | 40 ms | 3 | 120 ms | about 8 |
| 2400 | 48 | 20 ms | 4 | 80 ms | about 12 |

Android cannot advertise faster than every 100 ms per advertising set, so fast packet rates lose packets. Two ways to get more through:

- **Parallel sets, redundant (`MultiTx`):** 2 or 3 advertising sets send the same newest packet, started a fraction of the 100 ms interval apart. Each packet is on the air two or three times as often.
- **Parallel sets, interleaved (`InterleaveTx`):** 2 or 3 sets take turns, each carrying every second or third packet, so each set updates less often and each payload stays on the air long enough to be sent. The last packet of a transmission goes on the next set at once and on the others 150 ms later.

Interleaving can make packets arrive out of order. The receiver's **reorder hold** handles that: a packet that arrives ahead of a missing one waits up to the hold time; if the missing one arrives, both play in order; if not, the receiver gives up, fills the gap and plays on. In-order packets are never delayed. A packet that arrives after the receiver has given up is dropped ("too late").

---

## What we measured

Test phones: **Sony I3113** (Android 16, arm64, the owner calls it the Xperia 10) and **Sony G3311** (Android 7.0, believed to be an Xperia L1). Neither supports extended advertising; both support multi-advertisement and hardware filtering. A phone running Android 12 was also used for listening tests with the Xperia 10, and an Android 10 phone supports extended advertising (not yet characterised). The Android 7 phone works for sending and receiving, and the 32-bit Codec 2 library loads on it.

**Capabilities reported by the BLE Lab**

| | I3113 | G3311 |
|---|---|---|
| Android | 16 (API 36) | 7.0 (API 24) |
| Extended advertising | no | no |
| Max advertising data | 31 bytes | 31 bytes |
| LE 2M PHY | yes | no |
| LE Coded PHY | no | no |
| Periodic advertising | no | no |

**Packet loss by update interval, single set** (first session; each payload is on air several times because the advertising interval is 100 ms). Roughly 100 packets per row except where noted.

| Interval | G3311 sends, I3113 receives | I3113 sends, G3311 receives |
|---|---|---|
| 100 ms | 34-41% | 34-64% |
| 120 ms | about 25% | 47% (later run) |
| 160 ms | about 20% | 12-27% (later runs) |
| 200 ms | 11-20% | 4-32% |
| 240 ms | 19% (84 packets) | 2-16% |
| 300 ms | 4.5-13% | 0-12% |
| 400 ms | 4% | 0-2% |
| 500 ms | 0% | 0% |

Run-to-run variation is large (the same 200 ms single-set step has read anywhere from 4% to 34% across runs), so compare steps within one run.

**Parallel sets, I3113 sending to G3311 receiving, loss %** (schedule v4; Big Test counts late packets as received):

| Packet rate | 1 set | 2 redundant | 3 redundant | 2 interleaved | 3 interleaved |
|---|---|---|---|---|---|
| 160 ms (1200 mode) | 27.2 | 8.0 | 3.2 | 8.8 | **0.0** |
| 120 ms (1600 mode) | 46.7 | 24.0 | 9.6 | 19.8 | 9.6 |
| 80 ms (2400 mode) | 60.8 | 40.0 | 20.8 | 28.8 | **11.6** |

An earlier run (v3) in the same direction gave, for 1, 2 and 3 redundant sets: 160 ms 12.0 / 3.2 / 0.8 %, 100 ms 34 / 24 / 16 %, 80 ms 49.6 / 37.6 / 16.7 %, and 0% at 200 ms with 2 or 3 sets.

Observations:

- **The G3311 as sender is poor** (25-60% loss at fast rates) and parallel sets did not help, because below Android 8 there are no in-place updates and every set is restarted together. The old phone as a receiver is weaker than the I3113 as a receiver.
- **Redundant and interleaved sets both help a lot** when the sender can update sets in place. 3 interleaved sets were best or tied at every rate and put less load on the phone (one update per packet instead of one per set).
- A single advertising set delivered at most about 6 to 7 distinct packets per second to the receiver, whatever the update rate.
- **Late packets:** the walkie-talkie drops out-of-order packets (before the reorder hold existed), so interleaved sets sounded choppier in practice than the lab table suggests. The v5 Big Test report replays each step through the reorder logic to show the real figure.
- Receiver hardware filter off looked about 4 points worse on average, within noise. Keep it on.
- In-place updates (Android 8+) versus stop/start (Android 7) showed no clear difference when sending single sets.
- Controller-confirmed updates succeeded down to 60 ms, but "confirmed" is not "on air".

**Listening tests (Voice Lab, Codec 2 700C)**

- 0% loss: low quality but clear.
- 240 ms packets at 15% loss: mostly clear with a few hard-to-hear bits.
- 280 ms at 5% loss: very clear.

Over-the-air listening notes so far: 700C is legible but low quality; the higher modes have been built but their sound has not yet been judged; interleaved sets sounded choppier than other modes before the reorder hold.

---

## Repository layout

```
.
├── .github/workflows/build.yml      CI: builds Codec 2 (optional), then the debug APK
├── scripts/build-codec2-android.sh  cross-compiles Codec 2 and wraps it in libcodec2jni.so
├── docs/PROJECT_STATUS.md           hand-off notes: state, decisions, next steps
├── app/
│   ├── build.gradle.kts
│   └── src/main/
│       ├── AndroidManifest.xml      WalkieActivity (launcher), MainActivity (BLE Lab, no icon), ListenService
│       ├── cpp/codec2_jni.c         JNI bridge to the Codec 2 C library
│       └── java/com/example/blelab/
│           ├── WalkieActivity.kt    walkie-talkie screen (cards, foldable groups)
│           ├── WalkieCore.kt        shared receiver, settings, service control, loaded audio file
│           ├── ListenService.kt     foreground service for background listening
│           ├── WalkieTx.kt          transmit engine (microphone or file, Codec 2, packets, advertising)
│           ├── WalkieRx.kt          receive engine (scanner, de-dupe, reorder hold, decode, playback, replay, audio focus)
│           ├── TimeStretch.kt       pitch-period add/remove used by smooth timing
│           ├── Vox.kt               hands-free mode (mic level trigger, pre-roll) and its frame source
│           ├── WalkieProtocol.kt    packet format v2 constants and helpers
│           ├── InterleaveTx.kt      advertising sets that take turns
│           ├── AudioImport.kt       audio file decoding (optional clean resampling and level matching) and real-time file source
│           ├── MainActivity.kt      BLE Lab screen (manual TX/RX, Big Test controls, Voice Lab UI)
│           ├── BigTest.kt           automatic test sequence, report carousel, reorder replay
│           ├── VoiceLab.kt          A/B recorder, codec, simulated packet loss, playback
│           └── Codecs.kt            SpeechCodec interface, BitPack, test codec, Codec 2 JNI wrapper
├── build.gradle.kts, settings.gradle.kts, gradle.properties
└── README.md
```

`app/src/main/jniLibs/` and `third_party/` are generated in CI and git-ignored. There is no Gradle wrapper; CI installs Gradle. The package name `com.example.blelab` is a placeholder.

---

## Workflow and building

Android Studio is not used. The loop is:

1. Claude writes or edits the code.
2. Changes are committed and pushed to GitHub (`jpeg91/BT-Walkie-Talkie`).
3. **GitHub Actions** builds the APK.
4. The APK is tested on real phones.
5. Results (CI logs, Big Test reports, impressions) are pasted back to Claude, which iterates.

Delivery convention: when more than two source files change, they are sent as a zip containing only the changed files in their directories; otherwise individually. Claude cannot compile or run the code, so the first CI run of anything new may fail on a small error; paste the failing step's `error:` lines.

### CI

The **Build APK** workflow runs on every push, pull request, and manually. Steps:

1. Fetch the Codec 2 source (pinned to commit `310777b`) into `third_party/codec2`.
2. Run `scripts/build-codec2-android.sh`: cross-compile Codec 2 as a static library for `arm64-v8a` and `armeabi-v7a`, then link it with `codec2_jni.c` into `libcodec2jni.so` under `app/src/main/jniLibs/<abi>/`.
3. Print whether the native library was included (a warning if not).
4. Build the debug APK with Gradle 8.7 and upload it as artifact **`ble-lab-debug-apk`** (named with the short commit hash).

The two Codec 2 steps are allowed to fail: the APK is still built (without Codec 2) and the walkie-talkie then says Codec 2 is missing. On failure a `codec2-build-logs` or `build-reports` artifact is uploaded.

Codec 2 build notes (learned from CI):

- Codec 2's own CMake builds its code generator natively when cross-compiling; no separate host build is needed.
- NDK 27's Clang treats calls to undeclared functions as errors. `ofdm.c` uses complex-number functions without including `<complex.h>`, so the script passes `-include complex.h -Wno-error=implicit-function-declaration`.
- `-k` makes the build report every failing file in one run.
- `CODEC2_MODE_450` does not exist in the pinned version; the JNI bridge guards each mode with `#ifdef`.
- The libraries are linked with a 16 KB page-size flag for newer Android versions.

### Toolchain

| Component | Version |
|---|---|
| Gradle (installed by the workflow) | 8.7 |
| Android Gradle Plugin | 8.5.2 |
| Kotlin | 1.9.24 |
| JDK | 17 |
| NDK (runner image) | 27.3.13750724 |
| compileSdk / targetSdk / minSdk | 34 / 34 / 21 |

Install on a phone with `adb install -r ble-lab-<hash>.apk` or copy the APK over and open it.

---

## BLE Lab (test bed)

Open it from the walkie-talkie screen with **Open test bed (BLE Lab)**. It reports the phone's Bluetooth capabilities and runs transport tests between two phones. **Copy report** and **Copy big report** put results on the clipboard for pasting back to Claude.

### Manual TX / RX

- **interval ms / payload bytes:** how often the payload is replaced and its size (blank picks 27 for legacy, 100 for extended).
- **TX extended set / TX legacy set / TX legacy restart:** extended advertising (API 26+ and hardware support), legacy advertising updated in place (API 26+), or legacy advertising stopped and restarted on each update (any API).
- **Coded PHY** checkbox for extended transmit.
- **RX start/stop** with a hardware-filter checkbox; statistics include unique packets, repeats, estimated loss, rates, arrival intervals and a histogram.

### Big Test (automatic, two phones)

Start **Big Test - Receive** on one phone and **Big Test - Send** on the other (same build on both; there is a schedule-version check, currently version 5). Optional note field (for example "1 m" or "in pocket") travels in the report. The run takes roughly 7 minutes. Each step lasts 10 s with a short pause between steps:

| # | Step |
|---|---|
| 0-5 | legacy set at 200, 100, 240, 300, 400, 500 ms |
| 6 | legacy stop/start, 200 ms |
| 7 | probe: 28-byte payload (sender only; should be rejected) |
| 8-11 | 2 and 3 parallel (redundant) legacy sets at 100 and 200 ms |
| 12-17 | the 1200 and 2400 packet rates (160 and 80 ms): 1 set, then 2 and 3 redundant sets |
| 18-21 | 2 and 3 interleaved sets at 160 and 80 ms |
| 22-26 | the 1600 rate (120 ms): 1 set, 2 and 3 redundant sets, 2 and 3 interleaved sets |
| 27-28 | extended set 200 ms, and with Coded PHY (skipped if unsupported) |
| 29 | legacy set 200 ms again, to show run-to-run variation |

Every test packet carries a run id and step number, so the receiver sorts packets into steps without any clock sync. After the last step the sender broadcasts its own results as a small chunked "report carousel" for 20 s; the receiver assembles it and prints one combined report with exact loss figures. Senders on Android below 8 run the legacy-set steps as stop/start and the report says so.

For each step the receiver report has the plain loss figure plus a line **"walkie loss, reorder hold 0/100/150/200/250 ms (0 = off)"**: the arrivals are replayed through the same reorder logic as the walkie-talkie, so it shows what speech would really lose (late packets count as lost when the hold is off) and how much each hold time wins back.

### Voice Lab (no Bluetooth)

Two clip slots, **A** and **B**, make this an A/B listening tool. Record each (5 s) with its own microphone clean-up choices (noise suppression, automatic gain control, high-pass; the status line shows which the phone actually had), or make B from A with **B = A with high-pass** for a fair comparison on one recording. **A then B via codec** plays both through the same codec, packet length and the same dropped packets. Pick a codec and packet length, set a simulated packet-loss rate (0-50%), optionally fill lost packets with the previous audio, and play the result. The status line shows bytes per packet and whether they fit the legacy audio budget. The packet length options are rounded down to whole codec frames. Codec options: a test mu-law codec (64 kbps, too big for BLE) and, when the native library is present, Codec 2 700C, 1200, 1300, 1600 and 3200.

---

## Test procedures

**Walkie-talkie check (two phones)**

1. Install the same build on both; open BT Walkie-Talkie; grant permissions; same channel.
2. Talk on one, listen on the other, then swap. Try a short tap, a long sentence, re-pressing quickly, and the lock button.
3. Try the quality modes with different parallel-set choices (the sender chooses). Suggested starting point: 1200 with 3 interleaved sets sent from the I3113.
4. On the receiver, compare reorder hold off, 100 and 150 ms and watch "reordered (saved)", "too late (lost)" and "missed".
5. Try background listening (screen off) with and without the wake lock, the roger beep volume, and broadcasting an audio file with loop on.

**Big Test in both directions:** run it with each phone as the sender, since the Android 7 phone as a sender behaves very differently.

**Distance and obstacles:** repeat at about 5 m, through a wall, and with a phone in a pocket, using the note field.

---

## Troubleshooting

| Symptom | Try |
|---|---|
| Nothing received | Bluetooth on; permissions granted; Location services on (Android 6-11); same channel and same build (protocol v2); try the Lab with the hardware filter unticked. |
| "Codec 2 is not in this build" | The native library was not built. Open the **Build Codec 2 for Android** step in the Actions log and paste any `error:` lines. |
| Lab says extended not supported | Expected on the Sony test phones; use legacy modes. |
| `TOO_MANY_ADVERTISERS` | Stop transmitting, wait, retry or toggle Bluetooth. Using 3 sets uses 3 advertisers. |
| Parallel sets say "not supported on this phone, using 1" | The phone is below Android 8 or lacks multi-advertisement. |
| Scan stops working after toggling listening repeatedly | Android limits scan starts (about five per 30 s); wait. |
| Walkie-talkie stays on "receiving" | The end packet was lost; it should clear itself after 1.5 s of quiet. |
| No notification while listening in the background | On Android 13+ allow notifications for the app; listening still works without it. |
| Choppy audio at the faster modes | Try more parallel sets, a longer reorder hold, or a slower mode. |
| CI fails in Gradle | Paste the failing task's log lines. |

---

## Known limitations

- One transmitter per channel at a time; simultaneous talkers garble each other.
- Sender and receiver must run builds with the same header layout (protocol v2).
- Results come from two phone models only; other hardware may differ a lot.
- The old phone (Android 7) as a sender cannot use parallel sets effectively and loses a lot at fast packet rates; as a receiver it hears only about half of the advertisements.
- The extended-advertising tier, periodic advertising and Coded PHY are untested because only one available phone supports extended advertising.
- Codec 2 is a speech vocoder: even 2400 or 3200 is narrowband telephone quality, and music sounds rough when broadcast from a file.
- Mouth-to-ear delay is roughly 0.6-0.7 s at 700C (280 ms capture, up to 100 ms advertising delay, start delay) and varies with the mode and the reorder hold.

---

## Open decisions and ideas

Not decided; raise with the owner before building.

1. Whether the new defaults (1200, 2 interleaved, hold 100 ms) hold up by ear and at range; 700C (280 ms) has no multi-set rows in the Big Test yet (schedule v6 offered).
2. A Modern mode using BLE 5 extended advertising (up to 255 bytes per packet, better audio), once a second phone that supports it is available to test against.
3. Better loss concealment (repeat the last pitch period with a fade), an optional noise gate before the codec, send-side and receive-side level evening; silence versus previous-audio fill, and the default start delay.
4. Periodic advertising as an alternative transport.
5. Root-level options (shorter advertising intervals); deliberately postponed.
6. Other transports (Wi-Fi Aware, Wi-Fi multicast) behind the same interface.
7. App identity: final package name and app name; a Gradle wrapper; updating GitHub Actions to current major versions (the log warns that `setup-java@v4` and Node 20 are deprecated).
8. Repository licence.
9. Backlog of smaller ideas: hardware PTT (volume keys, headset button, quick-settings tile), speaker/earpiece routing, several channels with a priority channel, JVM unit tests in CI, a stable signing key, a build stamp on screen, a share button for the Big Test report, a short text/alert packet (needs a header change), and VOX with the screen off (needs a microphone foreground service).

---

## Licensing notes

- **Codec 2** is, to the best of current knowledge, licensed under the **LGPL 2.1**. It is statically linked into `libcodec2jni.so`. Keeping the source and build scripts available covers the relinking requirement, but check the exact terms before sharing the APK. This is not legal advice.
- No licence has been chosen for this repository's own code yet.