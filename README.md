# BT Walkie-Talkie

A push-to-talk walkie-talkie for Android that sends live compressed speech as **connectionless Bluetooth Low Energy advertisements**. No pairing, no Wi-Fi, no cellular, no server. One phone talks; every phone in range listening on the same channel hears it, like a shared analogue radio channel.

The repository contains two apps in one APK:

- **BT Walkie-Talkie**: the real app. Hold a button to talk, release to end.
- **BLE Lab**: a measurement and listening toolkit used to find out what real phones can do with advertising-based audio. It produced the numbers the design is built on.

> **Status.** The BLE Lab, Big Test, Voice Lab and the Codec 2 cross-compile all build in CI and have been run on real phones. The walkie-talkie screen (`WalkieActivity` and friends) has been written and delivered but, at the time of writing, has **not yet been reported as built or tested on two phones**. See `docs/PROJECT_STATUS.md` for the detailed hand-off notes.

---

## Contents

1. [Using the walkie-talkie](#using-the-walkie-talkie)
2. [Design principles and decisions](#design-principles-and-decisions)
3. [Packet format (protocol v1)](#packet-format-protocol-v1)
4. [What we measured](#what-we-measured)
5. [Repository layout](#repository-layout)
6. [Workflow and building](#workflow-and-building)
7. [BLE Lab](#ble-lab)
8. [Test procedures](#test-procedures)
9. [Troubleshooting](#troubleshooting)
10. [Known limitations](#known-limitations)
11. [Open decisions and ideas](#open-decisions-and-ideas)
12. [Licensing notes](#licensing-notes)

---

## Using the walkie-talkie

Install the same APK on two or more phones. The app adds two launcher icons: **BT Walkie-Talkie** and **BLE Lab**.

1. Open **BT Walkie-Talkie** and grant the permissions (Nearby devices on Android 12+, Location on Android 6-11, and the microphone). On Android 6-11, Location services must also be switched on for scanning to work.
2. Make sure all phones are on the same **channel** (0-127, `-` and `+` buttons).
3. **Hold HOLD TO TALK** and speak. Release to finish; listeners hear a short roger beep.
4. While not talking, the phone listens. A button starts and stops listening.

Settings on the screen:

| Setting | Meaning |
|---|---|
| Start delay (0-400 ms, default 200) | How long the first packet of a transmission is held before playback starts, so the next packet can arrive. Higher is smoother, lower is quicker. |
| Fill dropouts with the previous audio | When a packet is missed, play a quieter repeat of the previous one instead of silence. |

The screen also shows packets sent and received, an estimate of missed packets, repeats dropped, and the last signal strength.

How it behaves:

- **Transmit:** the microphone is read in 40 ms frames and encoded with **Codec 2 700C**. Seven frames make one 280 ms packet. Audio capture paces the packets. On release the last partial packet is padded with silence, flagged as the end, and kept on air about 350 ms so listeners get several chances to hear it.
- **Receive:** packets are filtered on the channel in the Bluetooth chip, repeats are dropped by sequence number, each packet is decoded to 280 ms of audio and queued for playback. A gap in the sequence numbers becomes silence (or a quieter repeat) for the missing 280 ms, so speech timing stays natural. If the end packet is lost, 1.5 s of quiet ends the transmission.
- Incoming audio is muted while you are talking.
- The screen must stay on and the app open to listen (no background service yet).

---

## Design principles and decisions

Decided with the project owner. Treat these as constraints unless explicitly revisited.

| Decision | Meaning |
|---|---|
| **Maximum compatibility** | Prefer a design that works on as many Android phones as possible, including old ones without BLE 5 extended advertising. |
| **Legacy advertising** | Every phone tested so far lacks extended advertising, so the real app uses 31-byte legacy advertisements (27 bytes of manufacturer data). |
| **No sender ID** | Packets do not say who is talking. Two people talking at once garble each other, as on a real shared channel. |
| **No redundancy or FEC** | A lost packet is a dropout. The only protection is that an advertisement is transmitted several times before the next one replaces it. |
| **No authentication or encryption** | Raw radio semantics. Anyone on the channel can hear and transmit. |
| **Sideloaded** | App store policy is not a constraint. |
| **Root ignored for now** | A rooted phone is available, but root-level tricks (for example shorter advertising intervals) are deliberately postponed. |
| **Measure, then decide** | Packet length, codec mode and other numbers come from lab data and listening tests on real phones. |
| **Codec 2 700C, 280 ms packets** | Chosen after listening tests (see below): 7 frames per packet, 25 bytes of audio, 2-byte header. |

The original design document (PDF in the Claude project) was exploratory and is not binding. Differences from it: legacy advertising instead of BLE 5 extended; no encryption; no sender ID; scanner must set `setLegacy(false)` to receive extended advertisements at all; Codec 2 3200 uses 20 ms frames; the phased roadmap is not followed.

---

## Packet format (protocol v1)

Manufacturer Specific Data with manufacturer ID `0xFFFF` (a value reserved for testing, fine for a private sideloaded app; it also enables hardware scan filtering).

A legacy advertisement is 31 bytes. Manufacturer data costs 4 bytes of overhead (length, type, 2-byte ID), leaving **27 bytes**. Android adds no flags field for these non-connectable advertisements (27 bytes was accepted, 28 rejected).

| Byte | Content |
|---|---|
| 0 | bits 7..1: channel (0-127); bit 0: end-of-transmission flag |
| 1 | sequence number (0-255, wraps) |
| 2-26 | audio: 7 consecutive Codec 2 700C frames, 7 x 28 bits = 196 bits, bit-packed and padded with zero bits to 25 bytes |

One packet is 7 x 40 ms = **280 ms** of speech. The codec mode is implied (700C); both ends must be the same build.

---

## What we measured

Test phones: **Sony I3113** (Android 16, arm64, believed to be an Xperia 10) and **Sony G3311** (Android 7.0, believed to be an Xperia L1). Neither supports extended advertising; both support multi-advertisement and hardware (offloaded) filtering.

**Capabilities reported by the BLE Lab**

| | I3113 | G3311 |
|---|---|---|
| Android | 16 (API 36) | 7.0 (API 24) |
| Extended advertising | no | no |
| Max advertising data | 31 bytes | 31 bytes |
| LE 2M PHY | yes | no |
| LE Coded PHY | no | no |
| Periodic advertising | no | no |

**Packet loss by update interval** (how often the payload is replaced; each payload is on air several times because the advertising interval is 100 ms, the Android API minimum). Roughly 100 packets per row except where noted.

| Interval | G3311 sends, I3113 receives | I3113 sends, G3311 receives |
|---|---|---|
| 100 ms | 34-41% | 64% |
| 120 ms | about 25% | (unreliable) |
| 160 ms | about 20% | (unreliable) |
| 200 ms | 11-20% | about 26-32% |
| 240 ms | 19% (84 packets) | not measured |
| 300 ms | 4.5-13% | 11.9% |
| 400 ms | 4% | not measured |
| 500 ms | 0% | not measured |

Observations:

- Loss falls steadily as packets get longer, because each payload is transmitted more times before it is replaced.
- The **old phone as receiver is the weak point**: it hears roughly 45% of individual advertisements, regardless of distance at this range.
- Receiver hardware filter off looked about 4 points worse on average, within noise. Keep it on.
- In-place updates (Android 8+) versus stop/start (Android 7) showed no clear difference in loss.
- Parallel advertising sets on the G3311 sender gave no real gain (2 sets at 100 ms 44.5%, at 200 ms 21%; 3 sets at 100 ms 37%, at 200 ms 14%), but that was not a fair test: stop/start restarts every set at the same instant, so the stagger is lost. A fair test needs an in-place sender (the I3113); still to do.
- Controller-confirmed updates succeeded down to 60 ms, but "confirmed" is not "on air": the advertising interval floor is 100 ms.
- The old phone's timer lateness reaches 100-200 ms at fast update rates.

**Listening tests (Voice Lab, Codec 2 700C)**

- 0% loss: low quality but clear.
- 240 ms packets at 15% loss: mostly clear with a few hard-to-hear bits.
- 7 frames (280 ms, shown as "300 ms" in the Voice Lab) at 5% loss: very clear.

This led to the 280 ms packet decision. Expect roughly 5-12% loss at 280 ms depending on direction and phone pair.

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
│       ├── AndroidManifest.xml      two launcher activities: WalkieActivity and MainActivity (BLE Lab)
│       ├── cpp/codec2_jni.c         JNI bridge to the Codec 2 C library
│       └── java/com/example/blelab/
│           ├── WalkieActivity.kt    walkie-talkie screen
│           ├── WalkieTx.kt          transmit engine (microphone, Codec 2, packets, advertising)
│           ├── WalkieRx.kt          receive engine (scanner, de-dupe, decode, jitter, playback)
│           ├── WalkieProtocol.kt    packet format constants and helpers
│           ├── MainActivity.kt      BLE Lab screen (manual TX/RX, Big Test controls, Voice Lab UI)
│           ├── BigTest.kt           automatic test sequence and sender-report carousel
│           ├── VoiceLab.kt          record, codec, simulated packet loss, playback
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
5. Results (CI logs, BLE Lab reports) are pasted back to Claude, which iterates.

Delivery convention: when more than two source files change, they are sent as a zip containing only the changed files in their directories; otherwise individually. After saving a file, check its first line matches its type (a C file once overwrote a shell script by accident).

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

## BLE Lab

Open the **BLE Lab** icon. It reports the phone's Bluetooth capabilities and runs transport tests between two phones. **Copy report** and **Copy big report** put results on the clipboard for pasting back to Claude.

### Manual TX / RX

- **interval ms / payload bytes:** how often the payload is replaced and its size (blank picks 27 for legacy, 100 for extended).
- **TX extended set / TX legacy set / TX legacy restart:** extended advertising (API 26+ and hardware support), legacy advertising updated in place (API 26+), or legacy advertising stopped and restarted on each update (any API).
- **Coded PHY** checkbox for extended transmit.
- **RX start/stop** with a hardware-filter checkbox; statistics include unique packets, repeats, estimated loss, rates, arrival intervals and a histogram.

### Big Test (automatic, two phones)

Start **Big Test - Receive** on one phone and **Big Test - Send** on the other (same build on both; there is a schedule-version check). Optional note field (for example "1 m" or "in pocket") travels in the report. The run takes roughly 6 minutes. Each step lasts 20 s:

| # | Step |
|---|---|
| 0 | legacy set, 200 ms |
| 1 | legacy set, 100 ms |
| 2 | legacy set, 240 ms |
| 3 | legacy set, 300 ms |
| 4 | legacy set, 400 ms |
| 5 | legacy set, 500 ms |
| 6 | legacy stop/start, 200 ms |
| 7 | probe: 28-byte payload (sender only; should be rejected) |
| 8-11 | 2 and 3 parallel legacy sets at 100 and 200 ms |
| 12-13 | extended set 200 ms, and with Coded PHY (skipped if unsupported) |
| 14 | legacy set 200 ms again, to show run-to-run variation |

Every test packet carries a run id and step number, so the receiver sorts packets into steps without any clock sync. After the last step the sender broadcasts its own results as a small chunked "report carousel" for 30 s; the receiver assembles it and prints one combined report with exact loss figures. Senders on Android below 8 run the legacy-set steps as stop/start and the report says so.

### Voice Lab (no Bluetooth)

Record 5 s, pick a codec and packet length, set a simulated packet-loss rate (0-50%), optionally fill lost packets with the previous audio, and play the result. The status line shows bytes per packet and whether they fit the 24-byte legacy audio budget (the walkie-talkie uses a 2-byte header and 25 bytes). The packet length options are rounded down to whole codec frames (the "300 ms" setting is 7 frames, 280 ms). Codec options: a test mu-law codec (64 kbps, too big for BLE) and, when the native library is present, Codec 2 700C, 1200, 1300, 1600 and 3200. Capabilities show "Codec 2 native library loaded".

---

## Test procedures

**Walkie-talkie check (two phones)**

1. Install the same APK on both; open BT Walkie-Talkie; grant permissions; same channel.
2. Talk on one, listen on the other, then swap. Try a short tap, a long sentence, and re-pressing quickly.
3. Try the start delay (0, 200, 400 ms) and the dropout-fill checkbox.
4. Note clarity, clipped starts, stuck "receiving" states, anything odd on the old phone, and paste the log lines and stats if something goes wrong.

**Fair test of parallel advertising sets:** run Big Test with the I3113 sending and the G3311 receiving (an in-place sender keeps the stagger), and compare steps 8-11 with steps 0-1 and 3.

**Distance and obstacles:** repeat the Big Test at about 5 m, through a wall, and with a phone in a pocket, using the note field.

---

## Troubleshooting

| Symptom | Try |
|---|---|
| Nothing received | Bluetooth on; permissions granted; Location services on (Android 6-11); same channel and same build; try the Lab with the hardware filter unticked. |
| "Codec 2 is not in this build" | The native library was not built. Open the **Build Codec 2 for Android** step in the Actions log and paste any `error:` lines. |
| Lab says extended not supported | Expected on both test phones; use legacy modes. |
| `TOO_MANY_ADVERTISERS` | Stop transmitting, wait, retry or toggle Bluetooth. |
| Scan stops working after toggling listening repeatedly | Android limits scan starts (about five per 30 s); wait. |
| Walkie-talkie stays on "receiving" | The end packet was lost; it should clear itself after 1.5 s of quiet. |
| CI fails in Gradle | Paste the failing task's log lines. |

---

## Known limitations

- No foreground service: the screen must stay on and the app open to listen or talk.
- One transmitter per channel at a time; simultaneous talkers garble each other.
- Fixed to Codec 2 700C; sender and receiver must be the same build.
- Results come from two phone models only; other hardware may differ a lot.
- The extended-advertising tier, periodic advertising and Coded PHY are untested because no available phone supports them.
- The old phone as a receiver hears only about half of the advertisements; longer packets help but add delay.
- Mouth-to-ear delay is roughly 0.6-0.7 s (280 ms capture, up to 100 ms advertising delay, start delay).

---

## Open decisions and ideas

Not decided; raise with the owner before building.

1. Silence versus previous-audio fill for dropouts (which sounds better in real use), and the default start delay.
2. A foreground service for listening with the screen off.
3. Whether the transmitter should send parallel advertising sets on phones that can stagger them (pending the fair test).
4. A second tier using BLE 5 extended advertising and higher Codec 2 modes, if a phone that supports it becomes available.
5. Periodic advertising as an alternative transport.
6. Root-level options (shorter advertising intervals); deliberately postponed.
7. Other transports (Wi-Fi Aware, Wi-Fi multicast) behind the same interface.
8. App identity: final package name and app name; a Gradle wrapper; updating GitHub Actions to current major versions (the log warns that `setup-java@v4` and Node 20 are deprecated).
9. Repository licence.

---

## Licensing notes

- **Codec 2** is, to the best of current knowledge, licensed under the **LGPL 2.1**. It is statically linked into `libcodec2jni.so`. Keeping the source and build scripts available covers the relinking requirement, but check the exact terms before sharing the APK. This is not legal advice.
- No licence has been chosen for this repository's own code yet.