# BLE Walkie-Talkie (working title)

A push-to-talk walkie-talkie for Android that sends live compressed voice as **connectionless Bluetooth Low Energy advertisements**. No pairing, no Wi-Fi, no cellular, no server. One phone transmits, every phone in range that is listening on the same channel hears it, like a simple analogue radio.

> **Status: very early.** The repository currently contains only the **BLE Lab**, a measurement app used to find out what real phones can actually do with advertising-based transport. The walkie-talkie itself (audio capture, Codec 2, PTT UI) has not been started. Nothing in this repo has yet been verified on hardware; see [Status and honesty notes](#status-and-honesty-notes).

---

## Table of contents

1. [Goals](#goals)
2. [Design principles](#design-principles)
3. [How it is intended to work](#how-it-is-intended-to-work)
4. [Transport tiers and the byte budget](#transport-tiers-and-the-byte-budget)
5. [Packet format](#packet-format)
6. [Receiver behaviour](#receiver-behaviour)
7. [Android compatibility notes](#android-compatibility-notes)
8. [Root: optional extras](#root-optional-extras)
9. [Repository layout](#repository-layout)
10. [Development workflow](#development-workflow)
11. [Building](#building)
12. [BLE Lab: what it is and how to use it](#ble-lab-what-it-is-and-how-to-use-it)
13. [Test procedure](#test-procedure)
14. [Reading the results](#reading-the-results)
15. [Troubleshooting](#troubleshooting)
16. [Known limitations](#known-limitations)
17. [Open decisions](#open-decisions)
18. [Where this diverges from the original design doc](#where-this-diverges-from-the-original-design-doc)
19. [Licensing notes](#licensing-notes)

---

## Goals

- **Local, off-grid push-to-talk voice** between Android phones, with nothing in between.
- **One-to-many broadcast.** A talker does not know or care how many people are listening.
- **Maximum device compatibility.** Work on as many Android phones as possible, including older ones without Bluetooth 5, with the best quality the hardware allows.
- **Sideloaded, not store-distributed.** App store policy is not a design constraint. Rooted devices are an expected, but optional, target.
- **Behave like a simple radio.** Occasional dropouts are acceptable; complexity added to prevent them is not.

## Design principles

These were decided deliberately and should be treated as constraints unless explicitly revisited:

| Decision | Meaning |
|---|---|
| **No sender ID** | Packets do not identify who is talking. Like a real shared channel, if two people talk at once they garble each other. |
| **No redundancy / no FEC** | A lost packet is a small dropout, as on analogue radio. Packets do not repeat earlier audio. |
| **No authentication or encryption** | Raw radio semantics. Anyone on the channel can hear and can transmit. |
| **Maximum compatibility over peak quality** | Prefer a design that degrades gracefully on older phones over one that only shines on the newest. |
| **Sideloaded + rooted OK** | Root-only features are allowed but must never be a hard dependency. |
| **Measure, then decide** | Bitrates, batching and update rates are chosen from lab measurements on real phones, not from the specification. |

## How it is intended to work

**Transmit (button held):**

```
Mic (8 kHz, 16-bit mono PCM)
  -> batch of N ms
  -> Codec 2 encode
  -> 3-byte header + compressed frames
  -> BLE advertisement payload (Manufacturer Specific Data, ID 0xFFFF)
  -> payload updated every N ms
```

**Receive (listening):**

```
BLE scan (filtered on manufacturer data + channel byte)
  -> drop duplicate sequence numbers
  -> small jitter buffer
  -> Codec 2 decode
  -> AudioTrack (8 kHz PCM)
```

Audio uses **Codec 2**, an open-source speech codec built for very low bitrates, which makes it possible to fit speech into advertising payloads at all.

## Transport tiers and the byte budget

The big compatibility question is that **BLE 5 extended advertising is not available on every phone**, but legacy advertising is available on essentially every phone with BLE peripheral support. So the transport is planned as **tiers selected at runtime** from detected capabilities:

| Tier | Needs | Max advertisement size | Intended use |
|---|---|---|---|
| **Legacy** | Android 5.0+ (API 21+) and a phone that supports advertising | 31 bytes total | Low bitrate voice that every capable phone can send and receive |
| **Extended** | Android 8.0+ (API 26+) and Bluetooth 5 extended advertising in the chipset | Up to 255 bytes in a single PDU (more when chained; the lab reports the phone's real maximum) | Higher bitrate voice |

A BLE 5 phone could in principle also run a second legacy advertising set so older receivers can hear it. Whether this is worth it depends on lab results (support for multiple advertising sets varies). It has **not** been decided; see [Open decisions](#open-decisions).

### Legacy byte budget

A legacy advertisement is 31 bytes. Manufacturer Specific Data costs 4 bytes of overhead (length, type, 2-byte manufacturer ID), leaving **27 bytes**. With the 3-byte header, that leaves **24 bytes for audio**, *if* Android adds nothing else. If Android inserts a 3-byte flags field, the budget drops by 3. The lab app's payload-size sweep is designed to reveal exactly this.

### What fits in 24 bytes

Codec 2 payload size is simply bitrate x duration. Indicative figures (to be confirmed by lab results and by the actual codec framing):

| Codec 2 mode | Frame length | 120 ms batch | 200 ms batch |
|---|---|---|---|
| 700C (700 bps) | 40 ms | 11 bytes | 18 bytes |
| 1200 (1,200 bps) | 40 ms | 18 bytes | 30 bytes |
| 1300 (1,300 bps) | 40 ms | 20 bytes | 33 bytes |
| 1600 (1,600 bps) | 40 ms | 24 bytes | 40 bytes |
| 3200 (3,200 bps) | 20 ms | 48 bytes | 80 bytes |

Reading this against a 24-byte legacy budget: 700C fits 200 ms batches, 1200 fits up to about 160 ms, and 1600 fits 120 ms exactly. Extended advertising has room for all of them at 200 ms and beyond.

### Update rate limits

The shortest advertising interval available through the public Android API is **100 ms**, and the phone repeats each advertisement at that interval. The payload is replaced on a timer (for example every 120-200 ms). Because each update may be sent more than once, receivers will see duplicate packets and must discard repeats by sequence number.

Whether a given phone can **replace the payload several times per second reliably** is the single biggest unknown in this design. It is the first thing the lab measures.

## Packet format

Manufacturer Specific Data with manufacturer ID `0xFFFF` (a value reserved for testing, acceptable for a private sideloaded app; it also enables hardware scan filtering).

| Byte | Field | Purpose |
|---|---|---|
| 0 | Channel | Virtual channel 0-255. Receivers ignore other channels. |
| 1 | Sequence | Rolling counter 0-255 used to drop duplicates and spot gaps. |
| 2 | Mode / flags | Codec 2 mode and control bits (for example end-of-transmission for a roger beep). *Not finalised.* |
| 3... | Audio | Consecutive Codec 2 frames. |

There is deliberately **no sender ID, no checksum beyond what BLE already provides, and no encryption.** The lab app uses the same first three bytes (channel = 1, sequence, flags = 0) followed by filler bytes `0x55`.

## Receiver behaviour

Planned, not yet implemented:

- **Duplicate suppression:** drop a packet whose sequence number equals the last one processed.
- **Gap handling:** if the sequence skips, insert silence (or comfort noise) for the missing duration instead of playing late audio early. This keeps speech timing natural.
- **Small jitter buffer:** hold the first packet briefly before starting playback to absorb scheduling jitter. Depth to be chosen from lab data.
- **Single stream assumption:** with no sender ID, the receiver treats the channel as one stream.

## Android compatibility notes

| Feature | Minimum | Notes |
|---|---|---|
| BLE advertising and scanning | API 21 | The app's minSdk. Phones must also support peripheral mode. |
| Scan callback type, match mode | API 23 | Used when available. |
| Runtime location permission for scanning | API 23-30 | Location **services** must also be on for scan results on Android 6-11. |
| Extended advertising, `AdvertisingSet`, PHY APIs | API 26 | Needs chipset support as well; query `isLeExtendedAdvertisingSupported`. |
| New Bluetooth permissions (`BLUETOOTH_SCAN`, `_ADVERTISE`, `_CONNECT`) | API 31 | Replace location for BLE on Android 12+. |

Important details already built into the lab:

- **To receive extended advertisements at all**, the scanner must call `ScanSettings.Builder.setLegacy(false)`. The default is legacy-only and would silently show nothing. The lab does this on API 26+.
- **Below API 26 there is no `AdvertisingSet`.** The only way to change an advertisement's data is to stop and start advertising. The lab includes a "legacy restart" mode specifically to measure how slow or unreliable that is on older phones such as an Android 7 Xperia.
- Android 7+ limits how often an app may start scans (roughly five starts per 30 seconds). Avoid rapidly toggling RX.

## Root: optional extras

Root is **not required**. Possible uses, to be explored only after the standard Android API path works:

- Skipping permission prompts and battery optimisation, keeping the service alive with the screen off.
- On some devices, lower-level controller access that could allow shorter advertising intervals than the public API's 100 ms floor. This is device-specific and fragile, so it would live behind an interface with the standard Android API as the default.

## Repository layout

```
.
├── .github/workflows/build.yml     CI: builds the debug APK with GitHub Actions
├── app/
│   ├── build.gradle.kts
│   └── src/main/
│       ├── AndroidManifest.xml
│       └── java/com/example/blelab/MainActivity.kt   the BLE Lab app
├── build.gradle.kts
├── gradle.properties
├── settings.gradle.kts
└── README.md
```

There is no Gradle wrapper in the repo; CI installs Gradle itself. The package name `com.example.blelab` is a placeholder.

## Development workflow

Android Studio is **not** used. The loop is:

1. **Claude** writes or edits the code.
2. The changes are committed and pushed to **GitHub**.
3. **GitHub Actions** builds the APK (`.github/workflows/build.yml`).
4. The APK is **tested on real phones**.
5. Results (build logs, the BLE Lab "Copy report" text) are fed **back to Claude**, which iterates.

Conventions for deliveries from Claude: if more than two source files change, they arrive as a zip containing only the changed files in their directory structure; otherwise individually. Major decisions are discussed before being made.

## Building

### In CI (normal path)

Push to GitHub. The **Build APK** workflow runs on every push and pull request and can be started manually from the Actions tab. When it finishes:

- Open the run and download the artifact **`ble-lab-debug-apk`**. The APK is named with the short commit hash (for example `ble-lab-1a2b3c4.apk`).
- On failure, a **`build-reports`** artifact with the Gradle reports is uploaded, and the run log has the full error. Paste the log back for a fix.

### Toolchain

| Component | Version |
|---|---|
| Gradle (installed by the workflow) | 8.7 |
| Android Gradle Plugin | 8.5.2 |
| Kotlin | 1.9.24 |
| JDK | 17 |
| compileSdk / targetSdk / minSdk | 34 / 34 / 21 |

### Installing on a phone

```
adb install -r ble-lab-<hash>.apk
```

Or copy the APK to the phone and open it (sideloading must be allowed). The build is signed with the standard debug key; that is fine for private testing.

## BLE Lab: what it is and how to use it

The lab answers the questions the design depends on, using two phones: one transmits test advertisements, the other measures what arrives.

### Setup

1. Install on two phones.
2. Grant the permission prompt (Nearby devices on Android 12+, Location on Android 6-11).
3. Turn Bluetooth on. On Android 6-11, also turn **Location** on, or scanning returns nothing.
4. Tap **Refresh caps** to see what the phone supports.

### Capability report

Shows device model, Android version and API level, whether multi-advertisement and offloaded filtering are supported, and on API 26+: extended advertising support, the maximum advertising data length, LE 2M PHY, LE Coded PHY and periodic advertising.

### Transmit controls

| Control | What it does |
|---|---|
| **interval ms** | How often the payload is replaced. Default 200. Minimum 20. |
| **payload bytes** | Size of the manufacturer data, including the 3-byte header. Blank selects 27 for legacy modes and 100 for extended. |
| **TX extended set** | Extended advertising using an `AdvertisingSet`, updated in place (API 26+). |
| **TX legacy set** | Legacy-size advertising using an `AdvertisingSet`, updated in place (API 26+). |
| **TX legacy restart** | Legacy advertising updated by stopping and starting on every tick. Works on any API level. |
| **Coded PHY checkbox** | For extended mode only: use the LE Coded PHY (long range). Refused if unsupported. |
| **Stop TX** | Stops transmitting. |

TX statistics: number of ticks sent, current sequence, the **worst tick lateness** (how late Android's timer ran), and mode-specific information: for set modes, how many updates the controller confirmed or failed; for restart mode, how long each start took to be confirmed.

### Receive controls

| Control | What it does |
|---|---|
| **hardware scan filter** | When ticked, the scan filters on manufacturer ID `0xFFFF` and channel 1 in the Bluetooth controller. Untick to filter in software only, useful when a phone misbehaves with hardware filters. |
| **RX start / stop** | Starts or stops scanning. Starting resets the statistics. |
| **Reset RX stats** | Zeroes the counters without stopping. |

RX statistics:

| Metric | Meaning |
|---|---|
| callbacks | Every matching advertisement the OS reported, repeats included. |
| unique | Packets with a new sequence number. |
| dup | Repeats of the previous sequence number. |
| missed seq / loss % | Sequence numbers that never arrived, as a share of those expected. |
| unique/sec, callbacks/sec | Rates. At a 200 ms tick you want unique near 5/s. Callbacks/sec above that shows the radio repeating packets. |
| interval min / avg / max | Time between consecutive unique packets, from OS scan timestamps. |
| gaps > 1.5x interval | Count of unusually long gaps. |
| interval histogram | Counts of gaps in buckets: <50, 50-150, 150-250, 250-350, >350 ms. |
| last | Size of the last packet, RSSI, and whether the OS flagged it as a legacy advertisement. |

### Copy report

Copies capabilities, settings, statistics and the log to the clipboard as one block of text. Paste it back to Claude after each run.

## Test procedure

Use two phones, close together first (about 1 m), then repeat at range. Run one transmitter at a time. Note which phone is TX and which is RX; swap roles for each pair.

| Run | TX mode | Interval | Payload | Question answered |
|---|---|---|---|---|
| A | Extended set | 200 ms | 100 B | Can the phone replace extended payloads about 5 times a second with low loss? |
| B | Legacy set | 200 ms | 27 B | Same question for legacy, the compatibility baseline. |
| C | Legacy set | 200 ms | 27, 28, 30 B | Does Android add a flags field, and what is the real maximum legacy payload? |
| D | Legacy restart | 200 ms | 27 B | How well does stop/start work on API < 26 phones (for example the Android 7 Xperia)? |
| E | Extended set | 100 ms, 120 ms, 160 ms | 100 B | How fast can updates go before loss rises? |
| F | Extended set, Coded PHY | 200 ms | 100 B | Range benefit and whether both phones support it. |
| G | Any | 200 ms | any | Repeat with the RX hardware filter on and off. |

For every run, record: TX phone and Android version, RX phone and Android version, distance, and the copied report.

## Reading the results

- **Healthy:** unique/sec close to 1000 / interval, loss under a few percent, max interval not far above the interval, histogram concentrated in the bucket containing the interval.
- **Controller confirmed updates fail (TX line):** the phone cannot sustain that update rate. Lower the rate or choose another mode.
- **High tick lateness:** Android's timer is the bottleneck; the real app should use a more robust scheduling approach.
- **Callbacks/sec much higher than unique/sec:** normal. The radio repeats packets and the receiver must dedupe, as designed.
- **Callbacks/sec roughly equal to unique/sec with a long histogram tail:** the phone may be deduplicating in hardware or throttling scan reports; try turning the hardware filter off.
- **Nothing received:** see Troubleshooting.

These numbers decide the codec mode, batch length and transport tiers; nothing in the real app is final until they are in.

## Troubleshooting

| Symptom | Things to try |
|---|---|
| RX shows nothing | Bluetooth on? Permission granted? On Android 6-11, Location services on? Untick the hardware filter and retry. Make sure the TX phone says "set started" (or restart succeeded) in the log. |
| TX says extended not supported | The phone's chipset or firmware lacks it. Use the legacy modes. |
| `set start FAILED: DATA_TOO_LARGE` | Payload too big for that mode. Reduce the payload size. |
| `TOO_MANY_ADVERTISERS` | The phone has run out of advertising slots. Stop TX, wait, retry, or restart Bluetooth. |
| Extended packets never arrive but legacy do | The receiver phone may not support receiving extended advertisements. Check its capability report. |
| Many failures right after repeated RX start/stop | Android's scan start throttling. Wait about 30 seconds. |
| Build fails in CI | Download the log or the `build-reports` artifact and send it back. |

## Known limitations

- **Nothing here has been compiled or run on hardware yet.** The first CI run may reveal build errors.
- One transmitter at a time. With no sender ID, the lab cannot separate two simultaneous transmitters.
- The missed-packet count assumes ordered arrival; reordering or a transmitter restart can inflate it temporarily.
- Statistics are kept on the main thread and reset when RX starts.
- The lab does not play or record audio. It tests transport only.
- Results are specific to each phone model and Android version; there is no guarantee that two phones of the same brand behave alike.
- 8-bit sequence numbers wrap every 256 packets (about 51 seconds at 200 ms), which is fine for duplicate detection but not for long-term ordering.

## Open decisions

Nothing below has been decided. Each should be settled with the lab data in hand.

1. **Codec 2 mode and batch length** for each tier, based on update-rate reliability and loss.
2. **Whether to dual-transmit** (extended plus a legacy copy) so older receivers can hear newer transmitters, given multi-advertisement support varies.
3. **Periodic advertising** as an alternative transport (regular timing and lower power, but receivers must synchronise first).
4. **Receiver jitter buffer depth** and how silence is inserted on gaps.
5. **How channels are chosen and presented** in the UI.
6. **Flag bits** in header byte 2 (mode, end-of-transmission, anything else).
7. **Foreground service design** for screen-off listening and transmitting.
8. **Root backend:** whether to build it at all, and for which devices.
9. **Other transports** (Wi-Fi Aware, Wi-Fi multicast) behind the same interface, if BLE proves too weak on some phones.
10. **App identity:** final package name and app name; adding a Gradle wrapper.

## Where this diverges from the original design doc

The original design document was exploratory and is not binding. Differences so far:

- **Compatibility first.** The original assumed BLE 5 extended advertising only. This project plans tiers, with legacy advertising as the baseline.
- **Scanner must opt in to extended advertisements** with `setLegacy(false)`, which the original omitted.
- **Codec 2 3200 mode** uses 20 ms frames (ten per 200 ms), not five.
- **No encryption.** The original proposed optional AES-CTR; this project explicitly drops encryption and authentication.
- **No sender ID and no redundancy,** by decision; the original left sender handling unspecified.
- **Measurement before commitment.** Latency, range and update-rate figures in the original are targets, not facts; they are to be measured.
- **The original phased roadmap is not followed.** Development order is driven by the lab results.

## Licensing notes

- Codec 2 is, to the best of current knowledge, licensed under the **LGPL 2.1**. Before it is bundled into the app, confirm the exact licence terms and what they require when the library is linked into an Android native library. This is not legal advice.
- No licence has been chosen for this repository's own code yet.