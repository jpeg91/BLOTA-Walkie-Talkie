# BLOTA protocol (draft 1)

**BLOTA** (BLuetooth On The Air) is a way of sending small pieces of data from one device to every device in range using connectionless Bluetooth Low Energy advertisements: no pairing, no connection, no acknowledgements. BLOTA Walkie-Talkie uses it to carry compressed speech.

**Status: draft.** This describes what the app does today. It is not locked: the layout may change, and builds that use different drafts will not understand each other. Nothing in the packet identifies the draft, so a future incompatible version will use a different tag (for example a different manufacturer-data ID) so the two can never be confused.

This document describes the code in `WalkieProtocol.kt`, `WalkieTx.kt`, `InterleaveTx.kt` and `WalkieRx.kt`; where they disagree with this file, the code is right.

---

## 1. Layers

| Layer | What it does | Where it is today |
|---|---|---|
| Transport | Carries 27-byte packets in BLE advertisements; channel (group) selection; sequence numbers; end-of-transmission flag; duplicate, reorder and loss handling | The header (bytes 0 and 1) and the receiver pipeline |
| Application (this app) | Codec 2 speech: which mode, how frames are packed into the 25 payload bytes | The 2 "mode" bits in byte 0 and the 25-byte payload |

The two layers are not fully separated yet: the mode bits are Codec 2 specific. A future draft could split a generic transport header from an application payload so other kinds of data can use the same transport.

---

## 2. Radio

- **Advertisement type:** legacy (non-extended) BLE advertising, not connectable, not scannable. Every Bluetooth Low Energy device can send it; extended advertising is not needed.
- **Carrier field:** Manufacturer Specific Data with company ID `0xFFFF`. This is a value normally used for testing and is not assigned to this project; other software using it nearby would be received as noise (the scanner also filters on the channel bits, below).
- **Size:** a legacy advertisement is 31 bytes. After the field's length and type bytes and the 2-byte company ID, **27 bytes** remain. A 28-byte payload is rejected by Android.
- **Timing:** Android does not advertise faster than about every 100 ms. In measurements one advertising set delivered at most about 6 to 7 distinct packets per second to a receiver, however fast the payload was updated, because a newer payload can replace an older one before it is sent.
- **Parallel sets (Android 8+):** a sender can run 2 or 3 advertising sets at once, either **redundant** (every set carries every packet) or **interleaved** (the sets take turns, so more different packets are on the air per second). The final packet of a transmission is sent on every set.
- **Updating:** on Android 8+ (API 26) the payload of a running set is replaced in place; below that the advertisement has to be stopped and started again, which is slower.
- **Hardware filter:** the receiver asks the Bluetooth controller to pass only advertisements with company ID `0xFFFF` and a first payload byte whose channel bits match the selected channel.

---

## 3. Packet layout (27 bytes)

| Byte | Bits | Field |
|---|---|---|
| 0 | 7..3 | **Channel**, 0 to 31. Receivers ignore other channels. |
| 0 | 2..1 | **Mode**, an index into the Codec 2 mode list below. |
| 0 | 0 | **End of transmission** flag; set on the last packet. |
| 1 | 7..0 | **Sequence number**, 0 to 255, increasing by one per packet and wrapping. |
| 2 to 26 | | **Payload**: 25 bytes (200 bits) of audio, padded with zero bits. |

Mode values and what one packet carries (200 bits of audio per packet):

| Mode value | Codec 2 mode | Frame | Frames per packet | Speech per packet |
|---|---|---|---|---|
| 0 | 700C | 28 bits / 40 ms | 7 | 280 ms |
| 1 | 1200 | 48 bits / 40 ms | 4 | 160 ms |
| 2 | 1600 | 64 bits / 40 ms | 3 | 120 ms |
| 3 | 2400 | 48 bits / 20 ms | 4 | 80 ms (experimental) |

Frames are bit-packed back to back, whole frames only, with the remaining bits left as zero. Audio is 8,000 samples per second, mono, 16-bit before encoding. The mode is carried in every packet, so a listener follows whatever the sender chose.

There is deliberately **no sender ID, no error correction, no acknowledgement, no authentication and no encryption**. Anyone in range on the same channel can listen, and anyone can transmit.

---

## 4. Sender behaviour

1. Read the microphone (or a file) in frame-sized pieces and encode each with the chosen Codec 2 mode.
2. When a packet's worth of frames is ready, build the 27-byte packet with the next sequence number and hand it to the advertiser. One packet is produced every 80 to 280 ms depending on the mode.
3. When transmission ends, send the final packet with the end flag set (on all sets), and keep advertising for a short tail so listeners are sure to catch it.

---

## 5. Receiver behaviour

1. **Scan** with the hardware filter above, in low-latency mode.
2. **Duplicates:** the same packet is often received more than once, so recent sequence numbers (a window of 128) are remembered and repeats are dropped.
3. **Reorder hold:** if a packet arrives ahead of a missing one, wait up to a configurable time (default 100 ms) for the missing one, then play in order; if it never arrives, give up on it.
4. **Gap fill:** a missing packet is replaced by silence or a quieter repeat of the previous audio; at most 3 packets in a row are covered.
5. **Start delay:** playback of a new transmission is delayed a little (fixed or adaptive) so late packets do not leave holes.
6. **Decode** each packet with the mode named in its header, and play it.
7. **End:** the end flag, or no packet for 1.5 seconds, ends the transmission. Packets from a finished transmission may still be on the air, so packets behind the ended sequence number are ignored for a short time.

---

## 6. Open questions for a locked version

- Add a version marker. There is no spare bit today; the likeliest approach is a distinct tag per incompatible version.
- Split a generic transport header from an application payload, so the Codec 2 mode bits are not part of the transport.
- Whether 32 channels are enough, and whether a channel should instead be a longer group ID.
- A sender ID or a short message type (both need header space).
- Optional encryption with a shared key (would cost payload bytes).
- A registered manufacturer ID instead of the testing ID.
- A larger packet using extended advertising (up to 255 bytes) as a separate, optional mode.
