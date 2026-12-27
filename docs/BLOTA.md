# BLOTA standard (draft 2)

**BLOTA** (BLuetooth On The Air) is a way of sending small pieces of data from one device to every device in range using connectionless Bluetooth Low Energy advertisements: no pairing, no connection, no acknowledgements, no server. It is meant to be "on the air": any device in range can pick the data up, and any kind of application can use it. BLOTA Walkie-Talkie is the first application; its voice format is in `WALKIE_TALKIE.md`.

**Status: draft 2.** This is the packet layer only. It is not locked. Draft 2 replaces draft 1 (a 2-byte header made for voice only) and is not compatible with it. The plan for locking it is in section 9. Where this document disagrees with `Blota.kt`, the code is right.

---

## 1. Scope

| Layer | Defined here? | What it is |
|---|---|---|
| Radio | yes (section 2) | Legacy BLE advertising, manufacturer data ID `0xFFFF` |
| Packet | yes (sections 3 to 7) | A 3-byte header and a 24-byte payload: channel, version, application type, talker tag, sequence number, end flag |
| Application formats | no | What a payload means for each application type. Voice is in `WALKIE_TALKIE.md` |
| Message layer | no, not yet | Splitting data larger than one packet into fragments, putting it back together, integrity checks and repetition. Needed by text, drawing, file and sync applications. It will be defined when the first application needs it, as an addition that does not change the packet layer |

---

## 2. Radio

- **Advertisement type:** legacy (non-extended) BLE advertising, not connectable, not scannable. Every Bluetooth Low Energy device can send it.
- **Carrier field:** Manufacturer Specific Data with company ID `0xFFFF`. This is a value normally used for testing and is not assigned to this project, so other software using it nearby would be received as noise. The hardware filter (section 6) removes most of that. A registered ID is a possible later change.
- **Size:** a legacy advertisement is 31 bytes. After the field's length and type bytes and the 2-byte company ID, **27 bytes** remain. A 28-byte payload is rejected by Android.
- **Timing:** Android does not advertise faster than about every 100 ms per advertising set. In measurements one set delivered at most about 6 to 7 distinct packets per second to a receiver, however fast the payload was updated, because a newer payload can replace an older one before it is sent. With a 3-byte header that is roughly 150 bytes a second of payload per set, about 9 KB a minute, before loss.
- **Parallel sets (Android 8+):** a sender can run 2 or 3 advertising sets at once, either **redundant** (every set carries every packet) or **interleaved** (the sets take turns, so more different packets are on the air per second). The final packet of a stream is sent on every set. This is sender behaviour and needs nothing in the packet.
- **Updating:** on Android 8+ (API 26) the payload of a running set is replaced in place; below that the advertisement has to be stopped and started again, which is slower.

---

## 3. Packet layout (27 bytes)

| Byte | Bits | Field |
|---|---|---|
| 0 | 7..3 | **Channel**, 0 to 31. Receivers ignore other channels. |
| 0 | 2..1 | **Version**. This draft sends 1. Receivers drop packets with any other value. |
| 0 | 0 | **End flag**. Set on the last packet of a stream or message. |
| 1 | 7..2 | **Application type**, 0 to 63 (registry in section 4). |
| 1 | 1..0 | **Talker tag**, high 2 bits. |
| 2 | 7..6 | **Talker tag**, low 2 bits. |
| 2 | 5..0 | **Sequence number**, 0 to 63, increasing by one per packet and wrapping. |
| 3 to 26 | | **Payload**: 24 bytes, defined by the application type. Unused bytes are zero. |

Channel, version and type sit in the first two bytes so the Bluetooth chip can filter on them before the app sees anything (section 6).

Examples (header bytes only, hex and binary):

| Packet | Bytes | Binary |
|---|---|---|
| Voice 1200 (type 17), channel 5, tag 9, sequence 17 | `2A 46 51` | `00101010 01000110 01010001` |
| The same stream, sequence 18, end flag set | `2B 46 52` | `00101011 01000110 01010010` |
| Voice 700C (type 16), channel 0, tag 0, sequence 0 | `02 40 00` | `00000010 01000000 00000000` |
| Voice 2400 (type 19), channel 31, tag 15, sequence 63 | `FA 4F FF` | `11111010 01001111 11111111` |
| Big Test packet (type 48), channel 0, tag 0, sequence 8 | `02 C0 08` | `00000010 11000000 00001000` |

---

## 4. Application type registry

| Type | Use |
|---|---|
| 0 | Reserved. Never used. |
| 1 | **Announce** (reserved, not defined yet): binds a name or handle to a talker tag |
| 2 to 15 | Reserved for future standard types |
| 16 to 31 | **Audio streams**. 16 to 19 are used now: Codec 2 700C, 1200, 1600 and 2400 (see `WALKIE_TALKIE.md`) |
| 32 to 47 | Registered applications |
| 48 to 62 | Experimental and test use. The Big Test uses 48 (test packets) and 49 (report chunks) |
| 63 | Escape: the first payload byte carries an extended type, for when 63 types are not enough |

A receiver ignores types it does not understand.

---

## 5. Talker tag and sequence number

**Talker tag.** A short random number (0 to 15) that a sender chooses each time it starts a stream (for example each time a person presses talk) and puts in every packet of that stream. It lets receivers tell simultaneous senders apart, so each can be followed or ignored on its own, and it separates a new stream from late packets of the one before. It is **not an identity**: only 16 values exist, it changes every time, and two senders can pick the same one. A sender picks a tag that it has not heard on the channel, and has not used itself, in the last 30 seconds, so a collision needs two senders to start at almost the same moment. Names are meant to travel separately (the announce type). A random tag also means nothing in the air identifies a particular device.

**Sequence number.** 6 bits, so it wraps after 64 packets (about 5 seconds at the fastest voice mode). Receivers use it, per talker, to drop duplicates and to put packets back in order. They treat a packet up to 31 ahead as ahead of the one they are waiting for, and anything 32 or more behind as old; a window of 32 packets is plenty because a repeat of a packet can only arrive while it is still on the air, which is a fraction of a second. Applications that repeat data slowly, such as a carousel, use their own counters inside the payload and not this one.

---

## 6. Hardware filtering

Android can pass a scan filter to the Bluetooth controller so the app is only woken for matching packets. A filter has a data value and a mask, compared from byte 0 of the manufacturer data. For a channel and a block of types it is:

- byte 0 data: `channel << 3 | version << 1`, mask `0xFE` (the end flag is ignored);
- byte 1 data: the first type `<< 2`, mask: the type bits that must match, `<< 2` (the talker tag bits are ignored).

Types are matched in aligned blocks of a power of two. Examples: channel 5, voice types 16 to 19: data `2A 40`, mask `FE F0`. Channel 0, test types 48 and 49: data `02 C0`, mask `FE F8`.

---

## 7. Versions and compatibility

The version field is 2 bits and this draft sends 1. A receiver drops anything else. An incompatible change gets a new version value; if the version field ever runs out, or the header has to change shape, the next generation uses a different manufacturer-data ID, so generations can never be confused. Draft 1 packets (a 2-byte header, the mode in byte 0) use no version field and will not be understood; while draft 2 is being tested both drafts use the same ID, so every device in a test must run the same build.

---

## 8. Not in this version

- **Encryption, authentication and addressing.** Anyone in range on the channel can read and send. There is no "to" field; an application that needs a recipient puts one in its payload.
- **A message layer** (section 1).
- **Extended advertising** (up to 255 bytes per packet) as a separate, optional mode, once a second device that supports it is available to test with.
- **A registered manufacturer ID.**

---

## 9. Locking plan

1. Draft 2 is built and tested on a branch, with the walkie-talkie as its first application.
2. Field results (and the Big Test) must show nothing has got worse than draft 1.
3. The packet layer is locked just before the first public release. After that, any incompatible change gets a new version.
4. New application types and the message layer are added afterwards. They are additions and do not touch a locked packet layer.
