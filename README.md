# BLOTA Walkie-Talkie

A push-to-talk walkie-talkie for Android that works over plain Bluetooth. No pairing, no Wi-Fi, no mobile signal, no account and no server.

Open the app, pick a channel, hold the big button and talk. Every device in range that is listening on the same channel hears you, live, a moment later, like a shared radio channel. Let go and they hear a short beep so they know you've finished.

Your voice is squeezed down with the open-source Codec 2 speech compressor and sent as Bluetooth Low Energy advertisements: the tiny "I am here" broadcasts that earbuds and fitness trackers send out all day. Nothing is paired with anything, there is no limit on how many devices can listen, and it runs on old devices too (tested down to Android 7).

The voice sounds a bit like a robot on a radio, and it crackles or drops out when packets go missing, much like a real radio at the edge of its range. That's the price of fitting speech into 27 bytes at a time.

The repository holds one app (one APK, one launcher icon):

- **BLOTA Walkie-Talkie** is the real app. Hold a button to talk, release to end.
- **BLE Lab** (the "test bed") is a measurement and listening toolkit, opened from the walkie-talkie screen. It's what I used to find out what real devices can do with advertising-based audio, and it produced the numbers the design is built on.

> **Status:** Early working version (0.8). The walkie-talkie works between real devices, and voice comes through on both ends, including with the Android 7 device. The packet layout is called **BLOTA draft 2** and isn't locked. It's being tested on the `standard` branch against the old layout (draft 1) to check nothing got worse, and builds with different layouts can't hear each other. **Use the same version on every device.** Defaults are now 1200 quality, 2 interleaved parallel sets and a 100 ms reorder hold, chosen from the v5 Big Test. A large set of optional extras (mic clean-up, smarter playback, replay, busy light and talk lockout, signal meter, audio focus, hands-free VOX, improved file audio, an A/B listening tool and a tidier screen) is built and builds in CI, but hasn't been properly listened to on the devices yet. The newest changes, untested until CI and the devices have seen them, are background running on by default, hands-free that can run with the screen off, and a Quit button. Range hasn't been measured. Please report bugs, and test results are very welcome. Draft 2 itself (a 3-byte header with an application type, a talker tag and a 6-bit sequence number, and a 24-byte payload) is also untested on devices. See `docs/PROJECT_STATUS.md` for the developer notes, `docs/BLOTA.md` for the packet standard and `docs/WALKIE_TALKIE.md` for the voice format.

## What it does

### Hold to talk, no pairing

Install the same build on two or more devices, open the app, and make sure they're all on the same **channel**. **Hold HOLD TO TALK** and speak. Let go to finish, and everyone listening hears a short roger beep. The big button is blue when idle, red while you're transmitting, and grey and marked **CHANNEL BUSY** if you've turned on talk lockout and someone else is talking.

**Lock talk on** keeps you transmitting without holding anything. Press it again (or press the big button) to stop.

While you're talking, the receiving side is muted, so your device never hears and re-sends its own voice.

There's no sender name and no reply, only a short random "talker N" number so receivers can tell two talkers apart. If two people talk at once, listeners follow whoever started first and don't hear the other, and nobody confirms they heard you. Channels are for tidiness, not privacy: there's no encryption and no password, so anyone with the app, on your channel and in range, hears you.

### Channels

Channels run from **0 to 31**, with `-` and `+` buttons. Everyone on the same number hears each other. The app starts on channel 1 each time it's opened (the channel isn't remembered).

### Listening

The app starts listening by itself when you open it, as soon as it has the permissions it needs. A button starts and stops listening. The screen is kept on while the app is showing.

**Keep running in the background** is on by default, so if you leave the app (Home, Back, or swiping it away) it carries on listening, with a notification, until you press **Quit**. If you untick it, listening stops when you leave the app. Opening the test bed pauses listening, and it resumes when you come back. See below for background running and Quit.

### Send quality

Pick **700C**, **1200**, **1600** or **2400**. Only the sender chooses: the quality travels in every packet, so listeners follow automatically.

- **700C** is the lowest quality and the most reliable. It's legible but low quality, which is the codec, not a bug.
- **1200** is the default.
- **1600** sounds better again, but needs more packets a second.
- **2400** is experimental. It was poor in the first lab runs, but a later field test found it works quite well.

Better quality means more packets every second, and the Bluetooth radio can only send so many, so better quality drops out sooner when you're far away or there's interference. That trade-off is the central problem of the whole app. There's a proper explanation under How it works.

### Parallel sets

A device can run several Bluetooth advertisements at once. This is the single biggest thing that makes the faster quality settings usable. Choose how the packets are spread across them (sender only):

- **1** set (normal).
- **2 or 3 redundant** sets, where every set sends every packet. If a listener misses one, it may catch another copy.
- **2 or 3 interleaved** sets, where the sets take turns, so more different packets get on the air every second. **2 interleaved is the default.** Packets can arrive jumbled, and the receiver's reorder hold puts them right.

Needs Android 8 or newer and multi-advertisement support. Anything else uses 1 set, and the log says so (`parallel sets not supported on this device, using 1`). Each set uses one of the device's advertisers, so 3 sets can run into `TOO_MANY_ADVERTISERS` on some hardware.

### Start delay and reorder hold

**Start delay** is how long the first packet of a transmission is held before playback begins, so a late packet doesn't leave a hole. Longer is smoother but adds lag. Choose auto, or 0, 100, 200, 300 or 400 ms (**200 ms fixed** is the default). **Auto** grows by 60 ms after a transmission that ran dry, and shrinks by 10 ms after a clean one, between 100 and 400 ms. It needs Android 7 or newer to measure the dry spells, and only shrinks after a transmission of at least 4 packets.

**Reorder hold** (off, 100, 150, 200 or 250 ms, **default 100**) is how long a packet that arrives ahead of a missing one waits for it, so out-of-order packets are played in order. If the missing packet never turns up, the receiver gives up on it, fills the gap and plays on. In-order packets are never delayed.

### Fill dropouts, smooth timing

**Fill dropouts with the previous audio:** when a packet is missed, play a quieter repeat of the previous one instead of silence. The app covers up to three missing packets in a row. Off by default.

**Smooth timing:** stretches a packet by a pitch period or two when little audio is buffered, and squeezes it when a lot is, so late packets cause fewer gaps. It adds or removes whole pitch cycles, so the pitch doesn't change and it's hard to hear. Off by default.

### Replay

**Replay last transmission** plays the last thing you heard again. It's kept in memory, up to 2 minutes, and only if it was at least half a second long. The button shows the length, and you can't replay while you're talking or someone is being received.

### Channel busy light and talk lockout

At the top of the screen a bar shows what the radio is doing: **red** while someone is being received, **green** when the channel is clear, **blue** while you're transmitting, and **grey** when you're not listening (so busy or clear isn't known).

### Who is talking

Each time someone starts talking, their device picks a random **talker tag** from 0 to 15 and sends it with every packet. The screen shows it as "talker N", in the busy bar and in the status line, and it shows your own tag while you're transmitting. Your device follows one talker at a time, like a real radio, and ignores anyone else who talks at the same moment; the busy bar says when a second talker is being ignored, and the stats count the ignored packets. If the talker being followed goes quiet for 0.6 s (say their last packet was lost), a new talker can take over.

The tag is **not a name**. It's different every time the same person talks (a quick re-press gets a new one), only 16 exist, and now and then two people pick the same one, in which case they garble each other as before. A sender avoids tags it has heard or used in the last 30 seconds, so that's rare. A later version may show names. The help pop-up on the status card explains this on the screen too.

**Talk lockout** refuses to start talking (hold-to-talk, lock talk, file broadcast) while someone else is being received. Off by default.

### Signal meter

A bar and a smoothed reading in dBm, with a word for it: strong (-60 or better), good (-75 or better), weak (-85 or better) and very weak. Closer to zero is stronger. It says "nothing heard" after 3 seconds of quiet.

After each received transmission the log gives a line like `radio: 31 packets, ~2 missed (6%), signal avg -64 (-71..-58) dBm`. That's the useful bit for range tests.

### Microphone clean-up

Three checkboxes, **all off by default**. Try one at a time and ask a friend which sounds best:

- **Noise suppression** from the device itself (only if the device has it; the log says whether it did).
- **Automatic gain control** from the device itself (same).
- **High-pass filter** that cuts rumble below 120 Hz.

They're read when a transmission starts, and they apply to hands-free mode too.

### Hands-free (VOX)

Talk without pressing anything. The device listens, learns the background noise for half a second, and starts sending when you speak. It keeps 200 ms of sound from just before you spoke so your first word isn't cut off, and stops after 1.2 seconds of quiet. Sensitivity is low (loud voice, for noisy places), medium or high (quiet voice or a quiet room).

It always starts off each time you open the app. It never arms while you're receiving, while the speaker is playing, or while you're transmitting, so it can't hear and re-send what comes out of its own speaker.

Android doesn't let an app use the microphone when its screen isn't showing, so by default VOX only works while the app is on screen: it pauses when you leave and picks up again when you come back, if the box is still ticked.

**Also run hands-free in the background** (its own tickbox, off by default) lets VOX carry on with the screen off. It runs in a microphone foreground service, so the microphone stays open all the time, Android shows a notification and its microphone indicator, and anything it hears on your channel is broadcast to everyone listening, with no encryption. So it's a deliberate opt-in, separate from background listening, and VOX itself still starts off every time the app is opened. While it runs in the background:

- the notification says hands-free is on and has a **Hands-free off** button and a **Quit** button,
- a **reminder notification** appears every 30 minutes with the same buttons (the tickbox **remind me every 30 minutes while hands-free runs in the background** is on by default; untick it if you don't want them), and it goes away when you come back to the app,
- opening the test bed switches VOX off, because the test bed needs the microphone and the radio.

On Android 11 and newer, Android only lets a service take the microphone if it was started while the app was on screen, which is always the case here because you switch hands-free on from the screen. This hasn't been tested on the devices yet.

### Other audio

**Leave alone, lower while receiving, or pause while receiving.** What happens to music or other apps' audio while a transmission plays, and it comes back afterwards. How well it works depends on the other app.

### Keep running in the background

**Keep running in the background** is on by default. The app runs as a foreground service, which is Android's way of letting an app keep working with the screen off. That needs a notification ("Listening on channel N", with a **Quit** button), and while it runs the app also holds a CPU wake lock so the device's processor doesn't sleep. That's more reliable but uses some battery. There's one setting for both, because the wake lock is pointless without the service. On Android 13 and newer the app asks for notification permission once, the first time you open it with the other permissions granted, and again when you tick background hands-free. Listening still works if you say no, you just don't see the notification.

If you untick it, the app only listens while you can see it, and it stops when you leave.

### Quit

**Quit BLOTA completely** (a button in the Listening card, and on the notification) stops everything: listening, hands-free, any transmission and the background service. It removes the notifications, closes the app and ends its process, so nothing is left running. Use it when you've finished. Swiping the app away from the recent apps list doesn't quit it while background running is on, because keeping going is the point of that setting.

### Roger beep

The beep when someone finishes talking is made by the receiving device, not sent over the air: the last packet carries an end flag and the receiver plays a short two-tone beep (1400 Hz then 1000 Hz, 140 ms). The volume slider goes from 0 to 100% (default 45) and plays a sample when you let go of it. If the end packet is lost, 1.5 seconds of quiet ends the transmission instead (without a beep).

### Broadcast an audio file

Send an audio file over the channel instead of your voice, like a little radio station. **Choose audio file...** takes any format Android can decode, up to 20 minutes. Then **Broadcast file** / **Stop broadcast**, with a **Loop ON/OFF** toggle. The file is converted to 8 kHz mono and sent through the same codec in real time. Receivers get the roger beep when a non-looping file ends.

Speech works well. Music sounds poor, because Codec 2 is a speech codec and only knows how to describe a human voice.

**Improve file audio** (off by default) makes a cleaner conversion: proper low-pass filtering before the sample rate is cut, a 120 Hz high-pass, level matching to normal speech loudness and a soft limiter against clipping. Changing it re-decodes the file you've loaded. It helps speech; it doesn't turn music into something you'd want to listen to.

### Stats and log

The screen is grouped into cards, and you can fold a card by tapping its heading. To keep the screen tidy, the explanations aren't on the cards themselves: every card has a small **?** button at the top, and tapping it opens a pop-up with the plain-language explanation of everything on that card, in sections. The stats card shows packets sent and received, missed packets (an estimate), the talker heard and the tag you're using, packets ignored from other talkers, repeats dropped, **reordered (saved)** (a late packet turned up in time), **too late (lost)** (it turned up after the receiver had played on), last signal strength, the VOX state, the mode being received, the start delay in use, underruns, how many packets smooth timing stretched or squeezed, and an **engine** line with the process number and how many playback threads are running (1 while listening, otherwise 0; if it ever shows 2, please report it). The log shows the last 12 lines, and each transmission logs a line such as `sending: 1200, 2 set(s), interleaved`.

### BLE Lab (test bed)

**Open test bed (BLE Lab)** opens a set of lab screens: a capability report, manual transmit and receive, the automatic Big Test between two devices, and Voice Lab, an A/B listening tool that needs no Bluetooth. Listening and talking pause while it's open. Full details under How it works.

### Remembered settings

Most settings are remembered between launches. The ones that aren't:

- the channel (back to 1),
- a fixed start delay other than 200 ms (back to 200 ms; the **auto** choice *is* remembered),
- fill dropouts with the previous audio,
- the Loop toggle,
- the audio file you loaded,
- hands-free (VOX), which always starts off in a new process (the tickboxes for running it in the background and for the reminder *are* remembered).

Stored settings beat the defaults, so a changed default only reaches a fresh install.

### All the settings

| Setting | Default | Choices |
|---|---|---|
| Channel | 1 | 0 to 31 |
| Send quality | 1200 | 700C, 1200, 1600, 2400 (experimental) |
| Parallel sets | 2 interleaved | 1; 2 or 3 redundant; 2 or 3 interleaved |
| Start delay | 200 ms fixed | auto, 0, 100, 200, 300, 400 ms |
| Reorder hold | 100 ms | off, 100, 150, 200, 250 ms |
| Fill dropouts with the previous audio | off | on / off |
| Smooth timing | off | on / off |
| Talk lockout | off | on / off |
| Mic: noise suppression, automatic gain control, high-pass | all off | each on / off |
| Hands-free (VOX) | off (every launch) | on / off |
| VOX sensitivity | medium | low, medium, high |
| Also run hands-free in the background | off | on / off |
| Remind me every 30 minutes while hands-free runs in the background | on | on / off |
| Other audio | leave alone | leave alone, lower, pause |
| Keep running in the background (includes the CPU wake lock) | on | on / off |
| Roger beep volume | 45% | 0 to 100% |
| Loop (file broadcast) | off | on / off |
| Improve file audio | off | on / off |

### Permissions

- **Android 12 and newer:** Nearby devices (Bluetooth scan, advertise and connect) and the microphone.
- **Android 6 to 11:** Location (Android requires it for any Bluetooth scanning) and the microphone. **Location services must also be switched on** for scanning to work.
- **Android 5:** nothing to grant.
- The app doesn't read your location, and it has **no internet permission** at all. Nothing leaves the device.

It also declares foreground service (including the microphone type, for background hands-free), notification and wake lock permissions for background running. Android 13 and newer asks you for notification permission. App data is left out of Android backups.

### Works on old devices

Android 5.0 and newer, with Bluetooth Low Energy (the app declares it as required). It's tested on devices from Android 7 up. Old devices work well as receivers. As senders they're weaker, because below Android 8 the advertisement has to be stopped and started again for every packet instead of being updated in place, and parallel sets don't work. Codec 2 is built for `arm64-v8a` and `armeabi-v7a` only, so there's no Codec 2 on an x86 emulator.

<details>
  <summary><b>Screenshot</b></summary>

(Screenshot to come.)

</details>

## Troubleshooting

| Symptom | Try |
|---|---|
| Nothing received | Bluetooth on; permissions granted; Location services on (Android 6 to 11); same channel and same build (BLOTA draft 2); try the Lab with the hardware filter unticked. |
| "Codec 2 is not in this build" | The native library wasn't built. Open the **Build Codec 2 for Android** step in the Actions log and look for any `error:` lines. |
| Lab says extended not supported | Expected on the Sony test devices; use legacy modes. |
| `TOO_MANY_ADVERTISERS` | Stop transmitting, wait, retry or toggle Bluetooth. Using 3 sets uses 3 advertisers. |
| Parallel sets say "not supported on this device, using 1" | The device is below Android 8 or lacks multi-advertisement. |
| Scan stops working after toggling listening repeatedly | Android limits scan starts (about five per 30 s). Wait a bit. |
| Walkie-talkie stays on "receiving" | The end packet was lost. It should clear itself after 1.5 s of quiet. |
| No notification while running in the background | On Android 13 and newer, allow notifications for the app. It still runs without it. |
| The app seems to be still running after you swiped it away | That's what "keep running in the background" does. Press **Quit** (in the app or on the notification) to stop everything. |
| Choppy audio at the faster modes | Try more parallel sets, a longer reorder hold, or a slower mode. |
| VOX won't start, or stops when the screen goes off | Without "also run hands-free in the background" it only works while the app is on screen. It also won't arm while you're receiving or the speaker is playing. Check the VOX line in the stats card. |
| CI fails in Gradle | Paste the failing task's log lines into an issue. |

<details>
  <summary><b>How it works</b></summary>

The app turns your voice into small packets, broadcasts them as Bluetooth Low Energy advertisements, and rebuilds the voice on every device that's listening.

**Sending:** microphone → 8,000 samples a second → optional clean-up → Codec 2 compression → 27-byte packets → Bluetooth advertising.

**Receiving:** Bluetooth scanner → channel check → duplicates removed → put back in order → short start delay → Codec 2 decoding → speaker.

### Design principles and decisions

These are the decisions the design rests on. Treat them as constraints unless explicitly revisited.

| Decision | Meaning |
|---|---|
| **Maximum compatibility** | Prefer a design that works on as many Android devices as possible, including old ones without BLE 5 extended advertising. |
| **Legacy advertising** | Every device tested for sending and receiving lacks extended advertising, so the real app uses 31-byte legacy advertisements (27 bytes of manufacturer data). |
| **Extended advertising parked** | A "Modern" mode using extended advertising (bigger packets, better audio) is possible later. Only one device available (an Android 10 device) supports it, so it can't be tested yet. It would be a separate switchable mode, and legacy stays as the fallback for every device. |
| **Talker tag, not an identity** | Packets carry a short random talker tag (0-15) chosen each time someone starts talking, so a receiver can follow one talker and ignore another. It isn't a name or a device ID and changes every time. Names are meant to travel separately, in a reserved announce packet that isn't defined yet. |
| **No FEC, no encryption, no authentication** | Raw radio semantics. A lost packet is a dropout. Protection comes only from repeats on air, optional parallel sets and the reorder hold. |
| **Distributed as an APK** | App store policy isn't a constraint. |
| **Root ignored for now** | A rooted device is available, but root-level tricks are postponed. |
| **Measure, then decide** | Packet length, codec mode and other numbers come from lab data and listening tests on real devices. |
| **Settings, not replacements** | New behaviours (quality modes, parallel sets, reorder hold, background running) are selectable so they can be compared. |

The project began from an exploratory design that assumed BLE 5 extended advertising and optional encryption. The app differs from it: legacy advertising instead of BLE 5 extended, no encryption, and only a short random talker tag instead of a sender ID. (A scanner has to set `setLegacy(false)` to receive extended advertisements at all.)

### Why Bluetooth advertising?

Bluetooth was never designed for this. The only part of Bluetooth that can send to many devices at once, without pairing, is advertising. An advertisement isn't addressed to anyone and nothing replies to it, so any device that's scanning can read it. That's exactly the behaviour of a radio channel, which is why it was chosen.

Each legacy advertisement can carry only 27 bytes of the app's own data, which is less than one line of a text message. Speech normally needs thousands of bytes every second. So the app squeezes your voice down to somewhere between about 90 and 300 bytes a second, chops it into small pieces, sends several pieces every second, and the other devices catch the pieces, put them back in order and turn them into sound again. Making that work on everyday devices, with no special hardware and no pairing, using a feature that was meant for something else, is the hard part.

### The packet (BLOTA draft 2)

**BLOTA** stands for BLuetooth On The Air. It's a standard way to send small pieces of data to everyone in range inside Bluetooth advertisements, meant for any kind of data, not just voice. The walkie-talkie is its first application, so the Codec 2 speech format is the walkie-talkie's own business and lives in `docs/WALKIE_TALKIE.md`; the packet layer is in `docs/BLOTA.md`. It's **draft 2**: not locked yet. It replaces draft 1, which had a 2-byte header made for voice only, and the two can't hear each other.

The packets use Manufacturer Specific Data with manufacturer ID `0xFFFF`. That's a value reserved for testing, used because this is an experiment, and another app using the same ID on the air could add noise. Having a fixed ID also lets the receiving device's Bluetooth chip throw away everything else in the air before the app ever sees it.

A legacy advertisement is 31 bytes. Manufacturer data costs 4 bytes of overhead, leaving **27 bytes** (27 accepted, 28 rejected): a 3-byte header and a 24-byte payload.

| Byte | Bits | Field |
|---|---|---|
| 0 | 7..3 | channel (0-31) |
| 0 | 2..1 | version (this draft sends 1; receivers drop any other) |
| 0 | 0 | end flag (last packet of a stream) |
| 1 | 7..2 | application type (0-63) |
| 1 | 1..0 and 2 bits 7..6 | talker tag (0-15) |
| 2 | 5..0 | sequence number (0-63, wraps) |
| 3-26 | | payload, 24 bytes, defined by the application type |

Application types: 0 is reserved, 1 is reserved for an "announce" packet (a name for a talker tag), 2-15 are for future standard types, **16-31 are audio streams** (16 to 19 are voice: Codec 2 700C, 1200, 1600 and 2400), 32-47 are registered applications, 48-62 are for experiments (the Big Test uses 48 and 49) and 63 is an escape to extended types.

Channel and version are in byte 0 and the type is in byte 1, so the receiving device's hardware filter can match all three before the app sees a packet (talker, sequence and end flag are ignored by it). The sequence number is only 6 bits because there's a talker tag in the header now and the receiver only needs to remember a short window of recent packets. `docs/BLOTA.md` has the full standard with examples, and where the code and those documents disagree, the code is right.

### Squeezing speech: Codec 2

Codec 2 is an open-source speech compressor written for amateur radio. Instead of storing the sound wave, it measures how the voice is made: how high the pitch is, how loud it is, and the shape of the throat and mouth. It sends only those numbers, in tiny chunks of 20 or 40 thousandths of a second called frames, and the listening device rebuilds a voice from them. That's why the result sounds a little robotic, and why music sounds poor.

A packet's payload is fixed at 24 bytes (192 bits) of audio, so better quality means less speech per packet and therefore more packets per second:

| Mode | Bits per frame | Frame | Frames per packet | Speech per packet | Packets per second |
|---|---|---|---|---|---|
| 700C | 28 | 40 ms | 6 | 240 ms | about 4.2 |
| 1200 | 48 | 40 ms | 4 | 160 ms | about 6.3 |
| 1600 | 64 | 40 ms | 3 | 120 ms | about 8.3 |
| 2400 | 48 | 20 ms | 4 | 80 ms | 12.5 |

The 24-byte payload is what the 3-byte header leaves. 1200, 1600 and 2400 fit it exactly (4 times 48, 3 times 64, 4 times 48 bits), and 700C uses 168 of the 192 bits. In draft 1 the payload was 25 bytes and 700C carried 7 frames (280 ms), so 700C now needs about 17% more packets a second.

### Sending

While you hold the button, a capture thread reads the microphone in 20 or 40 ms frames (recording at 8 kHz where it can, otherwise at 16 or 48 kHz and averaging down), compresses them with Codec 2 in the chosen mode, gathers enough frames for one packet and hands it to Bluetooth. Audio capture paces the packets. The advertisement is updated for every new packet: in place on Android 8 and newer, and stopped and restarted below that, which is slower and one reason older devices make weaker senders.

Each transmission starts by picking a talker tag at random, avoiding tags heard on the channel or used by this device in the last 30 seconds. On release the last partial packet is padded with silence, flagged as the end, and kept on air for about 350 ms so listeners get several chances to hear it. A quick re-press keeps the advertisement running (with a new tag).

Android can't advertise faster than about every 100 ms per advertising set, so fast packet rates lose packets. Two ways to get more through:

- **Parallel sets, redundant (`MultiTx`):** 2 or 3 advertising sets send the same newest packet, started a fraction of the 100 ms interval apart. Each packet is on the air two or three times as often.
- **Parallel sets, interleaved (`InterleaveTx`):** 2 or 3 sets take turns, each carrying every second or third packet, so each set updates less often and each payload stays on the air long enough to be sent. The last packet of a transmission goes on the next set at once and on the others 150 ms later.

Interleaving can make packets arrive out of order. The reorder hold handles that. A packet that arrives after the receiver has given up is dropped ("too late").

### Receiving

The scanner runs in its fastest mode and asks the device's Bluetooth chip to pass up only packets that carry the app's ID and your current channel. Everything else is dropped in hardware, which saves battery. Then each packet goes through a short pipeline:

1. **One talker.** The first talker heard is followed; packets with another talker tag are ignored while they're being received (a new talker can take over once the one being followed has been quiet for 0.6 s). Late packets from a talker who has just finished are ignored for 2 s.
2. **Duplicates.** A listener often hears the same packet twice, so the app remembers the last 32 sequence numbers and throws away repeats.
3. **Reorder hold.** A packet that arrives ahead of a missing earlier one waits up to the hold time for it. If it turns up, both play in order. If not, the receiver gives up, fills the gap and plays on.
4. **Gap fill.** A missing packet becomes silence (or a quieter repeat of the previous one, if you choose), the length of the last packet, so speech timing stays natural. At most 3 packets in a row are covered.
5. **Start delay.** Playback of a new transmission is held back a little (fixed or auto).
6. **Decode.** Each packet is decoded with the decoder for the mode that its type names and queued for playback.
7. **Smooth timing** (optional). When the cushion of buffered audio drops below half the start delay, the next packet is stretched by one or two pitch periods (two if it's below a quarter). When it's more than 350 ms over the start delay, a packet is squeezed (two periods if it's over 700 ms). Each operation changes the length by about 4 to 18 ms.

A packet with the end flag ends the transmission with the roger beep. If it's lost, 1.5 s of quiet ends the transmission instead. Incoming audio is muted while you're talking.

### Hands-free (VOX) in detail

The hands-free engine, like the receiver, lives in a process-wide holder (`WalkieCore`) and not in the screen, so it can carry on when the screen is gone. VOX keeps the microphone open and measures the level every 20 ms. It learns the background noise for 0.5 s before it arms (the estimate falls quickly and rises slowly, and ignores anything above the trigger). The trigger level is a multiple of the noise: **low** is 5 times the noise (and never below 700), **medium** 3.5 times (never below 400), **high** 2.5 times (never below 250), measured on the raw 16-bit level. It starts a transmission after 3 frames (60 ms) over the trigger, with the 10 frames (200 ms) before it as pre-roll. It stays on while the level is above 70% of the trigger, ends after 1.2 s without that (and never before 0.8 s), then waits 0.8 s before it can arm again.

### Audio file broadcast in detail

The file is decoded in memory (a few seconds of work on a long file) with Android's own decoders and mixed down to mono. The plain conversion averages the source samples down to 8 kHz. With **improve file audio** it instead uses a windowed-sinc low-pass at 3.6 kHz (6 zero crossings, Hann window) and resamples in one step, so high frequencies don't fold back as hiss. Then it applies a 120 Hz high-pass, levels the sound to about -21 dBFS RMS (the gain is limited to between a quarter and 12 times, about -12 to +22 dB), and a soft limiter that rolls off above about -2.7 dBFS. The audio goes out in real time, one frame per frame period, and it doesn't rush to catch up if the device falls behind.

### Background running in detail

The receiver, the transmitter and the hands-free mode live in a process-wide holder (`WalkieCore`), not in the screen, so they carry on after the screen is closed. The foreground service (`ListenService`) only holds the foreground state and a CPU wake lock. It runs whenever the app is listening with background running on, or hands-free is on with background hands-free allowed. Its foreground type is `connectedDevice`, with `microphone` added while background hands-free is on; on Android 14 and newer both types and their permissions are declared. The microphone type has to be taken while the app is on screen, which is why it's added when you switch hands-free on. The service is never restarted automatically if Android kills it. The notification buttons (Quit, Hands-free off) go to a small broadcast receiver rather than the service, so they work whatever state the app is in. When the service is already running the app refreshes its notification and type in place instead of starting it again, because Android 12 and newer won't let an app in the background start one.

**Quit** switches hands-free off, stops any transmission, the receiver and the service, cancels the notifications, closes the screen and removes it from recent apps, then ends the process 0.8 s later, so the transmitter's last packet has time to go out.

**Playback guard.** Each playback thread checks that it's still the current one, so a quick stop and start of listening can never leave two threads sharing the queue. The engine line in the stats counts live playback threads, to catch it if one ever slips through.

### What we measured

All the measurements below were taken with draft 1 (the 2-byte header, 25-byte payload and 8-bit sequence number), before the header changed. The loss figures for 1200, 1600 and 2400 should carry over because those packets are the same size and rate; 700C packets were 280 ms then and are 240 ms now. They'll be repeated on draft 2.

Test devices: **Sony I3113** (Android 16, arm64, an Xperia 10) and **Sony G3311** (Android 7.0, believed to be an Xperia L1). Neither supports extended advertising; both support multi-advertisement and hardware filtering. A device running Android 12 was also used for listening tests with the Xperia 10, and an Android 10 device supports extended advertising (not yet characterised). The Android 7 device works for sending and receiving, and the 32-bit Codec 2 library loads on it.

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

**Big Test v5, I3113 sending to G3311 receiving, close range (average about -58 dBm), one run per step.** Treat differences of a few points as noise. "Walkie loss" is the offline replay through the reorder logic, not audio, and it's the figure to trust for speech.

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

The reorder hold only helps interleaved sets. 700C packets are 280 ms and have no multi-set rows in this data yet. Extended advertising was unsupported on both devices (steps 27 and 28 received nothing). The defaults (1200, 2 interleaved, 100 ms hold) come from this table.

Observations:

- **The G3311 as sender is poor** (25-60% loss at fast rates) and parallel sets didn't help, because below Android 8 there are no in-place updates and every set is restarted together. The old device as a receiver is weaker than the I3113 as a receiver (it hears only about half of the advertisements).
- **Redundant and interleaved sets both help a lot** when the sender can update sets in place. 3 interleaved sets were best or tied at every rate and put less load on the device (one update per packet instead of one per set).
- A single advertising set delivered at most about 6 to 7 distinct packets per second to the receiver, whatever the update rate.
- **Late packets:** before the reorder hold existed, the walkie-talkie dropped out-of-order packets, so interleaved sets sounded choppier in practice than the lab table suggests. The v5 Big Test report replays each step through the reorder logic to show the real figure.
- Receiver hardware filter off looked about 4 points worse on average, within noise. Keep it on.
- In-place updates (Android 8 and newer) versus stop/start (Android 7) showed no clear difference when sending single sets.
- Controller-confirmed updates succeeded down to 60 ms, but "confirmed" isn't "on air".

**Listening tests (Voice Lab, Codec 2 700C)**

- 0% loss: low quality but clear.
- 240 ms packets at 15% loss: mostly clear with a few hard-to-hear bits.
- 280 ms at 5% loss: very clear.

Over-the-air listening notes so far: 700C is legible but low quality; the higher modes have been built but their sound hasn't been properly judged; interleaved sets sounded choppier than other modes before the reorder hold. Mouth-to-ear delay is roughly 0.6-0.7 s at 700C (240 ms capture on draft 2, 280 ms on draft 1, up to 100 ms advertising delay, start delay) and varies with the mode and the reorder hold.

</details>

<details>
  <summary><b>BLE Lab (test bed)</b></summary>

Open it from the walkie-talkie screen with **Open test bed (BLE Lab)**. It reports the device's Bluetooth capabilities and runs transport tests between two devices. **Refresh caps** and **Copy report** put the capability report on the clipboard, and **Copy big report** does the same for the Big Test, ready to paste into a bug report or notes. The test bed uses the same radio channel as the walkie-talkie, which is why listening and talking pause while it's open.

### Manual TX / RX

- **interval ms / payload bytes:** how often the payload is replaced and its size (blank picks 27 for legacy, 100 for extended).
- **TX extended set / TX legacy set / TX legacy restart:** extended advertising (API 26+ and hardware support), legacy advertising updated in place (API 26+), or legacy advertising stopped and restarted on each update (any API).
- **Coded PHY** checkbox for extended transmit.
- **RX start/stop** with a hardware-filter checkbox. Statistics include unique packets, repeats, estimated loss, rates, arrival intervals and a histogram, and **Reset RX stats** clears them.

### Big Test (automatic, two devices)

Start **Big Test - Receive** on one device and **Big Test - Send** on the other (same build on both; there's a schedule-version check, currently version 6). Optional note field (for example "1 m" or "in pocket") travels in the report. The run takes roughly 6 to 7 minutes. Each step lasts 10 s with a short pause between steps:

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

Test packets have a BLOTA draft 2 header (channel 0, experimental types 48 and 49) followed by the test's own fields. Every test packet carries a run id and step number, so the receiver sorts packets into steps without any clock sync. After the last step the sender broadcasts its own results as a small chunked "report carousel" for 20 s. The receiver assembles it and prints one combined report with exact loss figures. Senders on Android below 8 run the legacy-set steps as stop/start and the report says so. **Stop Big Test** ends a run early.

For each step the receiver report has the plain loss figure plus a line **"walkie loss, reorder hold 0/100/150/200/250 ms (0 = off)"**. The arrivals are replayed through the same reorder logic as the walkie-talkie, so it shows what speech would really lose (late packets count as lost when the hold is off) and how much each hold time wins back.

### Voice Lab (no Bluetooth)

Two clip slots, **A** and **B**, make this an A/B listening tool. Record each (5 s) with its own microphone clean-up choices (noise suppression, automatic gain control, high-pass; the status line shows which the device actually had), or make B from A with **B = A with high-pass** for a fair comparison on one recording. (The device's own noise suppression and gain control are applied inside the device while recording, so they can't be compared on one recording. Only the software high-pass can.)

**A then B via codec** plays both through the same codec, packet length and the same dropped packets. Pick a codec and a packet length (120, 160, 200, 240, 280, 300 or 400 ms), set a simulated packet-loss rate (0-50%, default 15%), optionally fill lost packets with the previous audio, and play the result. **A then B, no loss** plays them with no dropped packets. The status line shows bytes per packet and whether they fit the legacy audio budget. The packet length options are rounded down to whole codec frames. Codec options: a test mu-law codec (64 kbps, too big for BLE) and, when the native library is present, Codec 2 700C, 1200, 1300, 1600 and 3200.

### Test procedures

**Walkie-talkie check (two devices)**

1. Install the same build on both; open BLOTA Walkie-Talkie; grant permissions; same channel.
2. Talk on one, listen on the other, then swap. Try a short tap, a long sentence, re-pressing quickly, and the lock button.
3. Try the quality modes with different parallel-set choices (the sender chooses). Suggested starting point: 1200 with 3 interleaved sets sent from the I3113.
4. On the receiver, compare reorder hold off, 100 and 150 ms and watch "reordered (saved)", "too late (lost)" and "missed".
5. Try background running (screen off), Quit from the app and from the notification, swiping the app away and opening it again (the stats should show the same process number and one playback thread), hands-free in the background with its reminder and Hands-free off buttons, the roger beep volume, and broadcasting an audio file with loop on.

**Big Test in both directions:** run it with each device as the sender, since the Android 7 device as a sender behaves very differently.

**Distance and obstacles:** repeat at about 5 m, through a wall, and with a device in a pocket, using the note field.

**Range:** the signal log line after each transmission (average and min/max dBm, packets and estimated missed) is meant for a walk-away test. Range hasn't been measured yet. Expect tens of metres in the open and less indoors. Walls, bodies and busy 2.4 GHz airwaves (Wi-Fi, microwave ovens) all reduce it.

</details>

<details>
  <summary><b>Build</b></summary>

Android Studio isn't required: GitHub Actions builds the APK. To build your own copy, fork the repository, push, and run the **Build APK** workflow (it also runs on every push). The APK is attached to the run as an artifact named **`blota-walkie-talkie-debug-apk`**, and the file inside is `blota-walkie-talkie-<hash>.apk`. Install it with `adb install -r blota-walkie-talkie-<hash>.apk`, or copy the APK over and open it. There's no Gradle wrapper; CI installs a pinned Gradle.

Bug reports and test results are welcome as GitHub issues. The **Copy report** buttons in the test bed produce text suitable for pasting into one, and the issue template says what's useful. If a CI build fails, include the failing step's `error:` lines.

### CI

The **Build APK** workflow runs on every push, pull request, and manually. Steps:

1. Fetch the Codec 2 source (pinned to commit `310777b`) into `third_party/codec2`.
2. Run `scripts/build-codec2-android.sh`: cross-compile Codec 2 as a static library for `arm64-v8a` and `armeabi-v7a`, then link it with `codec2_jni.c` into `libcodec2jni.so` under `app/src/main/jniLibs/<abi>/`.
3. Print whether the native library was included (a warning if not).
4. Build the debug APK with Gradle 8.7 and upload it.

The two Codec 2 steps are allowed to fail: the APK is still built (without Codec 2), and the walkie-talkie then says Codec 2 is missing. On failure a `codec2-build-logs` or `build-reports` artifact is uploaded. `app/src/main/jniLibs/` and `third_party/` are generated in CI and git-ignored.

Codec 2 build notes (learned from CI):

- Codec 2's own CMake builds its code generator natively when cross-compiling, so no separate host build is needed.
- NDK 27's Clang treats calls to undeclared functions as errors. `ofdm.c` uses complex-number functions without including `<complex.h>`, so the script passes `-include complex.h -Wno-error=implicit-function-declaration`.
- `-k` makes the build report every failing file in one run.
- `CODEC2_MODE_450` doesn't exist in the pinned version, and the JNI bridge guards each mode with `#ifdef`.
- The libraries are linked with a 16 KB page-size flag for newer Android versions.

### Toolchain

| Component | Version |
|---|---|
| Gradle (installed by the workflow) | 8.7 |
| Android Gradle Plugin | 8.5.2 |
| Kotlin | 1.9.24 |
| JDK | 17 |
| NDK | whichever the runner image provides (27.x when this was written) |
| compileSdk / targetSdk / minSdk | 34 / 34 / 21 |
| App version | 0.8 (versionCode 8) |
| Package / application ID | `io.github.jpeg91.blota` |

The app has no dependencies other than Codec 2.

### Repository layout

```
.
├── .github/
│   ├── workflows/build.yml          CI: builds Codec 2 (optional), then the debug APK
│   └── ISSUE_TEMPLATE/              bug report / test result template
├── scripts/build-codec2-android.sh  cross-compiles Codec 2 and wraps it in libcodec2jni.so
├── docs/
│   ├── PROJECT_STATUS.md            project status, decisions, measurements, next steps
│   ├── BLOTA.md                     the BLOTA standard (packet layer, type registry)
│   └── WALKIE_TALKIE.md             the walkie-talkie's voice format
├── licenses/LGPL-2.1.txt            licence text for Codec 2
├── app/
│   ├── build.gradle.kts
│   └── src/main/
│       ├── AndroidManifest.xml      WalkieActivity (launcher), MainActivity (BLE Lab, no icon), AboutActivity, ListenService, NotifActionReceiver
│       ├── cpp/codec2_jni.c         JNI bridge to the Codec 2 C library
│       └── java/io/github/jpeg91/blota/
│           ├── WalkieActivity.kt    walkie-talkie screen (cards, foldable groups, a ? pop-up of explanations on each card)
│           ├── AboutActivity.kt     About screen: what it is, how it works, licences
│           ├── WalkieCore.kt        shared receiver, transmitter and hands-free mode, settings, service control, Quit, loaded audio file
│           ├── ListenService.kt     foreground service for background running (microphone type for background hands-free)
│           ├── Notifications.kt     the ongoing and reminder notifications, and the receiver behind their buttons
│           ├── WalkieTx.kt          transmit engine (microphone or file, Codec 2, packets, advertising)
│           ├── WalkieRx.kt          receive engine (scanner, de-dupe, reorder hold, decode, playback, replay, audio focus)
│           ├── TimeStretch.kt       pitch-period add/remove used by smooth timing
│           ├── Vox.kt               hands-free mode (mic level trigger, pre-roll) and its frame source
│           ├── Blota.kt             the BLOTA packet layer: header, types, hardware scan filter
│           ├── WalkieProtocol.kt    the walkie-talkie's voice format: modes, types 16-19
│           ├── InterleaveTx.kt      advertising sets that take turns
│           ├── AudioImport.kt       audio file decoding (optional clean resampling and level matching) and real-time file source
│           ├── MainActivity.kt      BLE Lab screen (manual TX/RX, Big Test controls, Voice Lab UI)
│           ├── BigTest.kt           automatic test sequence, report carousel, reorder replay
│           ├── VoiceLab.kt          A/B recorder, codec, simulated packet loss, playback
│           └── Codecs.kt            SpeechCodec interface, BitPack, test codec, Codec 2 JNI wrapper
├── build.gradle.kts, settings.gradle.kts, gradle.properties
├── LICENSE, NOTICE, THIRD_PARTY_NOTICES.md, CONTRIBUTING.md
└── README.md
```

</details>

<details>
  <summary><b>For bots</b></summary>
**BLOTA Walkie-Talkie** is a free, open-source Android push-to-talk walkie-talkie that needs no pairing, Wi-Fi, mobile signal, internet connection or server. It sends live speech, compressed with the Codec 2 vocoder, as connectionless Bluetooth Low Energy advertisement packets, so any number of nearby devices on the same channel can listen at once. It uses legacy BLE advertising (27 bytes per packet), works on Android 5 and newer (tested from Android 7), supports parallel advertising sets and a receiver reorder hold for packet loss, and includes a Bluetooth test bed (BLE Lab) for measuring advertising-based audio. BLOTA is the name of its draft packet protocol, short for BLuetooth On The Air.
</details>

## Known limits

- One talker at a time per channel. A receiver follows the first talker and ignores others, who therefore aren't heard at all, and the talker tag is a short random number and not a name.
- Anyone in range on your channel can listen. There's no encryption or password.
- It's not for emergencies or safety. It's an experimental app with no guarantee that anyone hears you, and nobody confirms they heard you.
- Sender and receiver must run builds with the same header layout (BLOTA draft 2; draft 1 builds can't hear it).
- Results come from two device models only. Other hardware may differ a lot.
- The old device (Android 7) as a sender can't use parallel sets effectively and loses a lot at fast packet rates. As a receiver it hears only about half of the advertisements.
- The extended-advertising tier, periodic advertising and Coded PHY are untested, because only one available device supports extended advertising.
- Codec 2 is a speech vocoder: even 2400 or 3200 is narrowband telephone quality, and music sounds rough when broadcast from a file.
- Hands-free (VOX) only works while the app is on screen unless you allow it in the background, which keeps the microphone open and broadcasts anything it hears on the channel.
- Quit ends the app's process. Swiping the app away doesn't quit it while background running is on.
- Range is modest and hasn't been measured.
- Codec 2 is built for `arm64-v8a` and `armeabi-v7a` only, so there's no Codec 2 on an x86 emulator.
- Android limits scan starts (about five per 30 s), so toggling listening repeatedly can make the scanner stop working for a while.
- Debug signed .apk. For now, each build is signed with a different key, which can make direct updates over an existing install fail. Uninstall the previous version first if an update won't install.
- The newest features haven't been field tested on all the devices yet (see Status).

## Features still to add

*Not necessarily in order, and none of it is decided yet.*
- Confirm the new defaults (1200, 2 interleaved, 100 ms hold) by ear and at range, against 700C, using the A/B tool
- Big Test schedule v7: add 240 ms rows so 700C gets the same comparison as the other modes (single set, 2 and 3 parallel, 2 and 3 interleaved), and repeat the draft 1 tables on draft 2
- Field results for the newest extras, including a walk-away range test
- Better loss concealment (repeat the last pitch period with a fade), an optional noise gate before the codec, send-side and receive-side level evening; silence versus previous-audio fill, and the default start delay
- A "Modern" mode using BLE 5 extended advertising (up to 255 bytes per packet, better audio), once a second device that supports it is available to test against
- Lock the BLOTA packet layer just before the first public release, once draft 2 has been field-tested against draft 1
- The BLOTA announce packet (a name for a talker tag), so the screen can show names, and the first non-voice application with its message layer
- A registered manufacturer ID instead of the testing ID `0xFFFF`
- Periodic advertising as an alternative transport
- Other transports (Wi-Fi Aware, Wi-Fi multicast) behind the same interface
- Root-level options (shorter advertising intervals), deliberately postponed
- Hardware PTT (volume keys, headset button, quick-settings tile)
- Speaker/earpiece routing
- Several channels with a priority channel
- Field-test background hands-free, the reminder and Quit (new, untested)
- A short text/alert packet (needs a header change)
- JVM unit tests in CI
- A stable signing key
- A build stamp (commit and protocol version) on screen
- A share button for the Big Test report
- A Gradle wrapper (not added; CI uses a pinned Gradle version)

## Licensing

- This project's own code is licensed under the **Apache License 2.0** (see `LICENSE` and `NOTICE`). Third-party notices are in `THIRD_PARTY_NOTICES.md`.
- **Codec 2** is, to the best of current knowledge, licensed under the **LGPL 2.1** (full text in `licenses/LGPL-2.1.txt`). It's statically linked into `libcodec2jni.so`. The source is fetched from upstream at a pinned commit by the build script, so keeping the source and build scripts available covers the relinking requirement, but check the exact terms before sharing the APK. This is not legal advice.
- **Trademarks.** Bluetooth is a registered trademark of Bluetooth SIG, Inc.; Android is a trademark of Google LLC; Sony and Xperia are trademarks of Sony Group Corporation. This project is not affiliated with or endorsed by any of them. Device names are used only to say what was tested.
