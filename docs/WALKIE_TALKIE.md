# BLOTA Walkie-Talkie voice format

How the walkie-talkie uses the BLOTA packet layer (`BLOTA.md`) to carry speech. Nothing here is part of the standard: another application could use the same packets for something else.

This document describes the code in `WalkieProtocol.kt`, `WalkieTx.kt`, `InterleaveTx.kt` and `WalkieRx.kt`; where they disagree with this file, the code is right.

---

## 1. Application types

Voice uses application types 16 to 19, one per Codec 2 mode, so the type tells the receiver which decoder to use:

| Type | Codec 2 mode | Frame | Frames per packet | Bits used of 192 | Speech per packet | Packets per second |
|---|---|---|---|---|---|---|
| 16 | 700C | 28 bits / 40 ms | 6 | 168 | 240 ms | about 4.2 |
| 17 | 1200 (default) | 48 bits / 40 ms | 4 | 192 | 160 ms | about 6.3 |
| 18 | 1600 | 64 bits / 40 ms | 3 | 192 | 120 ms | about 8.3 |
| 19 | 2400 | 48 bits / 20 ms | 4 | 192 | 80 ms (experimental) | 12.5 |

The 24-byte payload is 192 bits. Frames are bit-packed back to back, whole frames only, and the remaining bits are zero. Audio is 8,000 samples per second, mono, 16-bit before encoding. Better modes need more bits per second and a packet cannot grow, so they carry less speech per packet and need more packets per second.

There is deliberately no redundancy, error correction or encryption: it behaves like a shared analogue radio channel.

---

## 2. Header fields for voice

- **Channel:** the walkie-talkie channel, 0 to 31.
- **End flag:** set on the last packet of a transmission.
- **Talker tag:** a random number from 0 to 15, chosen each time a transmission starts (every press of the talk button, every hands-free burst, every file broadcast). The sender avoids tags it has heard on the channel, or used itself, in the last 30 seconds. A quick re-press by the same person gets a new tag.
- **Sequence:** 0 to 63, counting on across transmissions.

---

## 3. Sender behaviour

1. Pick a talker tag. Read the microphone (or a file) in frame-sized pieces and encode each with the chosen mode.
2. When a packet's worth of frames is ready, build the packet with the next sequence number and hand it to the advertiser. One packet is produced every 80 to 240 ms depending on the mode.
3. When the transmission ends, pad the last packet with silence, send it with the end flag set (on all parallel sets), and keep advertising for a short tail (about 350 ms) so listeners are sure to catch it.

---

## 4. Receiver behaviour

1. **Scan** with the hardware filter for this channel and the voice types (`BLOTA.md` section 6), in low-latency mode.
2. **One talker at a time.** The first talker heard is followed. While they are being received, packets with another tag are ignored (counted, and shown as "also talking"). If the talker being followed has been quiet for 600 ms, a packet from a new tag takes over. After a transmission ends, packets with its tag are ignored for 2 seconds, so late packets cannot start a phantom transmission.
3. **Duplicates:** the same packet is often received more than once, so the last 32 sequence numbers are remembered and repeats are dropped.
4. **Reorder hold:** if a packet arrives ahead of a missing one, wait up to a configurable time (default 100 ms) for the missing one, then play in order; if it never arrives, give up on it.
5. **Gap fill:** a missing packet is replaced by silence or a quieter repeat of the previous audio; at most 3 packets in a row are covered.
6. **Start delay:** playback of a new transmission is delayed a little (fixed or adaptive) so late packets do not leave holes.
7. **Decode** each packet with the mode that its type names, and play it.
8. **End:** the end flag (which also plays the roger beep), or no packet for 1.5 seconds (no beep), ends the transmission.

The settings in steps 4 to 6 and the roger beep belong to the app and are not part of the format.

---

## 5. What the screen shows

The main screen shows who is talking as "talker N", with N the tag, and shows it for your own transmissions too. If a second talker is heard while one is being followed, it says so. The number is a short-lived tag and not a name: it can differ every time the same person talks, and now and then two people pick the same one. A later version may show names, using the announce type in the registry.

---

## 6. Test packets

The Big Test uses experimental types 48 (test packets) and 49 (report chunks), with channel 0 and talker tag 0. After the 3-byte header it carries its own fields (its own 8-bit sequence number, run id, step and schedule version), because one test step sends more packets than the header's 6-bit sequence number can count. The report replays the arrivals through the receiver's reorder logic using the low 6 bits, to show what speech would lose. The BLE Lab's manual transmit and receive use their own raw packets and are not BLOTA.
