# Project status and hand-off notes

**Read this first when starting a new chat on this project.** It is written for Claude picking the project up cold, and for the project owner as a quick reminder. Last updated at the end of the first long working session (early December 2026).

Repo: `jpeg91/BT-Walkie-Talkie` on GitHub. See `README.md` for the full description, tables and troubleshooting.

---

## 1. What this project is

An Android push-to-talk walkie-talkie that sends live compressed speech as connectionless BLE advertisements (no pairing, no server). One APK, two launcher icons:

- **BT Walkie-Talkie** (`WalkieActivity`): the real app.
- **BLE Lab** (`MainActivity`): capability report, manual TX/RX, Big Test, Voice Lab.

The original design PDF in the Claude project is exploratory and partly out of date (it assumed BLE 5 extended advertising and optional encryption). This file and the README supersede it. The owner said the PDF is "not gospel"; improve on it freely.

---

## 2. Working agreements (follow these)

- **Workflow:** Claude writes code, the owner pushes it to GitHub, GitHub Actions builds the APK, the owner tests on phones and pastes results (CI logs, BLE Lab reports, listening impressions) back.
- **No Android Studio.** Everything must build from the repo with Gradle in CI.
- **Delivering code:** if more than two source files changed, send a **zip containing only the changed files in their directory structure**; otherwise send files individually. State each file's destination path. Files with similar names have been mixed up before (a C file ended up in the shell script's place), so tell the owner each file's expected first line.
- **Stop and ask before major decisions.** Present options and a recommendation, then wait. Small safe improvements can just be made.
- **Claude cannot compile or run anything.** The sandbox has no network and no Android toolchain. All code is untested until CI and the phones say otherwise; say so, and ask for logs. When a CI step fails, ask for the failing step's `error:` lines.
- **Claude cannot read GitHub.** If unsure the owner's repo copy of a file matches Claude's last version (the owner may have edited it), ask for a fresh upload before sending an updated version.
- Files in the Claude project's knowledge area (`/mnt/project`) are read-only copies; changes there are not saved back. Hand-off docs must be re-uploaded by the owner.

---

## 3. Decisions already made (do not reopen without asking)

| Area | Decision |
|---|---|
| Compatibility | Maximum compatibility is the priority; old phones must work. |
| Transport | Legacy BLE advertising (31-byte PDU, 27 bytes of manufacturer data, ID `0xFFFF`). Extended advertising stays a possible future tier but cannot be tested (no available phone supports it). |
| Protocol | No sender ID, no redundancy/FEC, no authentication or encryption (raw analogue-radio behaviour). |
| Distribution | Sideloaded; app store policy is irrelevant. |
| Root | A rooted phone exists, but root-level options are **postponed**. |
| Codec and packet | **Option A:** Codec 2 700C, 7 frames = 280 ms per packet, 25 bytes of audio, 2-byte header: byte 0 = (channel 0-127 << 1) | end-of-transmission bit; byte 1 = sequence number. |
| Updating the advertisement | In-place `AdvertisingSet` updates on API 26+, stop/start advertising below. |
| Codec 2 build | GitHub Actions clones upstream Codec 2 (pinned to commit `310777b`), cross-compiles with the NDK for `arm64-v8a` and `armeabi-v7a`, links it statically into `libcodec2jni.so`. Confirmed working and loaded in the app. |

---

## 4. Current state

**Confirmed working (CI log and phone reports):**

- The Gradle build passes with all lab code (BLE Lab, Big Test schedule v2, Voice Lab, Codec wrappers).
- The Codec 2 cross-compile worked for arm64 (and the owner later confirmed Codec 2 loads in the app and the Voice Lab offered the Codec 2 modes). Whether the 32-bit `armeabi-v7a` library loads on the Android 7 phone was **not confirmed**; ask the owner to check "Refresh caps" there.
- Big Test runs end to end between two phones, including the sender-report carousel.
- Voice Lab with Codec 2 works; owner listening impressions are recorded below.

**Delivered but not yet reported built or tested:**

- The walkie-talkie: `WalkieActivity.kt`, `WalkieTx.kt`, `WalkieRx.kt`, `WalkieProtocol.kt`, plus the manifest change adding it as a second launcher activity (zip `ble-walkie-update.zip`). The owner has not yet said whether it compiled or how it sounds on two phones. **The next session should start by asking for the CI result and the two-phone test.**
- The updated `README.md` and this file (delivered in the last turn of the session).

---

## 5. Key numbers (from real phones)

Test phones: **Sony I3113** (Android 16, arm64; the owner's main phone on a recent LineageOS; believed to be an Xperia 10) and **Sony G3311** (Android 7.0, API 24; believed to be an Xperia L1). Capabilities of both: multi-advertisement yes, offloaded filtering yes, extended advertising **no**, max advertising data 31 bytes, Coded PHY no, periodic no; LE 2M: I3113 yes, G3311 no.

- **Payload limit:** 27 bytes (28 rejected with an exception; the lab app now catches it).
- **Packet loss by update interval**, G3311 sending, I3113 receiving: 100 ms 34-41%; 120 ms about 25%; 160 ms about 20%; 200 ms 11-20%; 240 ms 19%; 300 ms 4.5-13%; 400 ms 4%; 500 ms 0%.
- **Reverse direction**, I3113 sending, G3311 receiving: about 26-32% at 200 ms; 11.9% at 300 ms; 64% at 100 ms. The old phone as a receiver hears roughly 45% of individual advertisements; it is the weak point.
- Rough model: loss is about (1 - p)^n where p is about 0.45-0.5 per advertisement and n is how many times a payload is on air (update interval / 100 ms advertising interval).
- Hardware scan filter on versus off: filter off about 4 points worse (within noise). Keep it on.
- In-place updates versus stop/start: no clear difference.
- **Parallel advertising sets:** no gain when tested on the G3311 sender, but that test was unfair (stop/start restarts every set at once, so no stagger). The fair test (I3113 as sender) is still pending.
- Old phone timer lateness reaches 100-200 ms at 100 ms updates.
- **Listening (Voice Lab, Codec 2 700C):** 0% loss low quality but clear; 240 ms packets at 15% loss mostly clear with a few hard bits; 7 frames (280 ms) at 5% loss very clear.

---

## 6. Suggested next steps (in order)

1. **Get the walkie-talkie building and tested.** Ask for the CI result. If it fails, ask for the failing Kotlin/Gradle lines and fix. Then have the owner test with two phones (see README, "Walkie-talkie check") and report: clarity, clipped starts, stuck "receiving", behaviour on the old phone, and the stats/log lines.
2. **Run the fair parallel-sets test:** Big Test with the I3113 sending and the G3311 receiving; compare steps 8-11 with steps 0, 1 and 3. If staggered sets clearly help, discuss adding them to the transmitter (needs an owner decision).
3. **Tune from real use:** silence versus previous-audio fill (ask which sounds better), the playback start delay (default 200 ms), roger beep style, whether a noise gate or squelch is wanted. These are small, but ask which behaviour the owner prefers.
4. **Background operation:** a foreground service so the phone can listen with the screen off (needs an owner decision on behaviour and notification).
5. **Housekeeping (small, can proceed):** update GitHub Actions to current major versions (the log warns `setup-java@v4` and Node 20 are deprecated), add a Gradle wrapper, choose a final package name and app name, choose a repository licence (see licensing note).
6. **Longer term, only with the owner's say-so:** extended-advertising tier and higher Codec 2 modes if a capable phone appears; periodic advertising; other transports; root-level options.

---

## 7. Open questions for the owner

- Did the walkie-talkie build, and how did it sound and behave on two phones?
- Does the `armeabi-v7a` Codec 2 library load on the Android 7 phone ("Refresh caps" shows "Codec 2 native library loaded")?
- Which dropout handling sounds better, silence or previous audio?
- Is a roughly 0.6-0.7 s mouth-to-ear delay acceptable in real use?
- Is background listening wanted, and should it keep a notification?

---

## 8. File map

| Path | Purpose |
|---|---|
| `.github/workflows/build.yml` | CI. Optional Codec 2 steps (`continue-on-error`), then `gradle assembleDebug`, uploads the APK artifact. |
| `scripts/build-codec2-android.sh` | Cross-compiles Codec 2, links `libcodec2jni.so` per ABI into `app/src/main/jniLibs`. Flags: `-include complex.h -Wno-error=implicit-function-declaration`, `-k`. |
| `app/src/main/cpp/codec2_jni.c` | JNI bridge (`Codec2Native`); each mode guarded by `#ifdef`. |
| `app/src/main/AndroidManifest.xml` | Permissions (Bluetooth, location up to API 30, microphone); two launcher activities. |
| `WalkieActivity.kt` | Walkie-talkie UI: channel, hold-to-talk, listening toggle, start delay, dropout fill, stats, log. |
| `WalkieTx.kt` | `MicReader` plus the transmitter (capture thread, Codec 2 700C, packets, advertising, end flag and tail). |
| `WalkieRx.kt` | Receiver: scanner with channel filter, de-dupe, gap fill (max 3 packets), decoder, playback thread with start delay, roger beep, 1.5 s watchdog. |
| `WalkieProtocol.kt` | Packet format helpers. |
| `MainActivity.kt` | BLE Lab: capability report, manual TX/RX (`Tx`, `SetTx`, `RestartTx`), Big Test and Voice Lab controls. |
| `BigTest.kt` | Automatic test schedule (version 2, 15 steps), `MultiTx` for parallel sets, sender report carousel. |
| `VoiceLab.kt` | Record, codec, simulated loss, playback. |
| `Codecs.kt` | `SpeechCodec`, `BitPack`, test mu-law codec, `Codec2Native`, `Codec2Codec`. |

Internal constants: `MFR_ID = 0xFFFF`; Big Test `BT_VERSION = 2`; walkie protocol version 1 (implicit; both phones must run the same build).

---

## 9. Gotchas and lessons

- Android's public API cannot advertise faster than every 100 ms. A "confirmed" payload update only means the controller accepted it, not that it was on air.
- `ScanSettings.setLegacy(false)` is required for a scanner to see extended advertisements at all (irrelevant to legacy packets but easy to forget).
- Below API 26 there is no `AdvertisingSet`; the only update method is stop/start, which restarts every set at the same instant.
- An oversize legacy payload makes `startAdvertisingSet` throw immediately (it does not report through the callback); catch it.
- NDK 27 Clang rejects calls to undeclared functions; Codec 2's `ofdm.c` needs `<complex.h>` forced in. Codec 2's `CODEC2_MODE_450` is not in the pinned version.
- Codec 2 700C frames are 40 ms and 28 bits; 7 frames are 196 bits (25 bytes). The Voice Lab packet length options round down to whole frames ("300 ms" is really 280 ms).
- The first CI run for each new piece usually fails somewhere small; ask for logs rather than guessing.
- Several earlier replies were cut off before files were presented, so the owner sometimes had to ask to continue. Present files in the same turn as they are created.

---

## 10. Licensing

Codec 2 is, to the best of current knowledge, LGPL 2.1 and is statically linked into the JNI library. Keeping the source and build scripts available covers relinking, but check the exact terms before the APK is shared with anyone else. Not legal advice. No licence has been chosen for the project's own code.