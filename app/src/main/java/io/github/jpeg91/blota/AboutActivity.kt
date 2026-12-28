package io.github.jpeg91.blota

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.util.Linkify
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * The About screen: what the app does and why it matters (plain language), then a detailed
 * "How it works", then licences and thanks, then the dedication.
 * It is text only and needs no permissions.
 */
class AboutActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(32))
        }

        // ---- top bar
        val back = Button(this).apply {
            text = "Back"
            isAllCaps = false
            setTextColor(ACCENT)
            background = rounded(TONAL, 10)
            setOnClickListener { finish() }
        }
        val title = TextView(this).apply {
            text = "About BLOTA Walkie-Talkie"
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(INK)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), 0, 0, 0)
        }
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(back)
            addView(title)
        })
        root.addView(muted("Version " + versionName()).also {
            (it.layoutParams as LinearLayout.LayoutParams).topMargin = dp(6)
        })

        // ---- part 1: plain language
        root.addView(card("What it does") {
            p("BLOTA Walkie-Talkie turns devices into walkie-talkies.")
            p("Pick a channel number, hold the big button and speak. Everyone nearby who is " +
                "listening on the same channel hears you, live, a moment later. When you let go " +
                "they hear a short beep, so they know you have finished.")
            p("You do not need a mobile signal, Wi-Fi, pairing, an account or an internet connection. " +
                "It works in a field, on a campsite, in a basement, or anywhere your devices can " +
                "reach each other by Bluetooth.")
        })

        root.addView(card("What it does differently") {
            bullet("No pairing. ", "Normal Bluetooth audio needs two devices to be paired " +
                "one-to-one first. Here nobody pairs with anybody. Open the app, choose the " +
                "same channel as your friends, and talk.")
            bullet("One to many. ", "One person talking reaches every listener in range at " +
                "the same time, just like a real radio channel. The app does not set a limit " +
                "on how many can listen.")
            bullet("No server, no internet. ", "Your voice goes straight from device to device " +
                "over the air. Nothing is sent to a company, a cloud or anyone's computer. " +
                "The app does not even ask for internet permission.")
            bullet("Nothing to set up. ", "No accounts, no names, no friend lists. Like a " +
                "real radio: a channel, a button, and whoever is listening.")
            bullet("Happy on older devices. ", "It was built to work on as many devices as " +
                "possible, and has been tested on devices running Android as old as version 7.")
        })

        root.addView(card("Why?") {
            p("Bluetooth was never designed for this.")
            p("The only part of Bluetooth that can send 'On The Air' to many devices at once, without " +
                "pairing, is BT advertising. These are the tiny \"I am here\" " +
                "announcements that earbuds, fitness trackers and other devices send out all " +
                "day. Each announcement can carry only 27 bytes of our own data. That is less " +
                "than one line of a text message.")
            p("Speech normally needs thousands of bytes every second. So the app squeezes your " +
                "voice with a speech compressor called Codec 2, down to somewhere " +
                "between about 90 and 300 bytes a second, chops it into small pieces, and " +
                "sends several pieces every second, each one inside a Bluetooth announcement. " +
                "Other devices catch the pieces, put them back in order and turn them into " +
                "sound again.")
            p("Making that work on everyday devices, with no special hardware and no pairing, " +
                "using a feature that was meant for something else, is the hard part.")
            p("The price is honest: the voice sounds a bit like a robot on a radio, and it " +
                "crackles or drops out when packets go missing, much like a real radio at the " +
                "edge of its range.")
        })

        // ---- part 2: how it works
        root.addView(heading("How it works"))
        root.addView(muted("The detailed version. Skip it if you just want to talk."))

        root.addView(card("The big picture") {
            sub("Sending")
            code("microphone\n  -> 8,000 samples a second\n  -> optional clean-up\n" +
                "  -> Codec 2 compression\n  -> 27-byte packets\n  -> Bluetooth advertising")
            sub("Receiving")
            code("Bluetooth scanner\n  -> channel check\n  -> follow one talker\n  -> duplicates removed\n" +
                "  -> put back in order\n  -> short start delay\n  -> Codec 2 decoding\n  -> speaker")
            p("The same device does both jobs. While you are talking, the receiving side is " +
                "muted, so the device never hears and re-sends its own voice.")
        })

        root.addView(card("Bluetooth advertising") {
            p("A Bluetooth Low Energy advertisement is a short broadcast message. It is not " +
                "addressed to anyone and nothing replies to it. Any device that is scanning " +
                "can read it. That is exactly the behaviour of a radio channel, which is why " +
                "it was chosen.")
            p("The message goes in a field called Manufacturer Specific Data, tagged with the " +
                "ID 0xFFFF, a value normally used for testing that no company owns. Tagging " +
                "it lets the receiving device's Bluetooth chip throw away everything else in " +
                "the air before the app ever sees it.")
            p("A classic (\"legacy\") advertisement is 31 bytes in total. After the labels " +
                "that say what the data is, 27 bytes are left for the app. Newer devices can " +
                "send much bigger \"extended\" advertisements, but many devices cannot, " +
                "including both of the test devices this was developed on. Working on as many " +
                "devices as possible came first, so the app uses the older kind that every " +
                "Bluetooth Low Energy device can send. A future mode could use the bigger kind " +
                "for better sound on devices that support it.")
        })

        root.addView(card("Squeezing speech: Codec 2") {
            p("The microphone is read 8,000 times a second, which is telephone quality and " +
                "plenty for speech.")
            p("Codec 2 is an open-source speech compressor written for amateur radio. Instead " +
                "of storing the sound wave, it measures how the voice is made: how high the " +
                "pitch is, how loud it is, and the shape of the throat and mouth. It sends " +
                "only those numbers, in tiny chunks of 20 or 40 thousandths of a second called " +
                "frames. The listening device rebuilds a voice from the numbers. That is why " +
                "the result sounds a little robotic, and why music sounds poor: the codec " +
                "only knows how to describe a human voice.")
            p("There are four quality settings. Each packet has room for 192 bits of audio, " +
                "so a better setting, which needs more bits for each moment of speech, fits " +
                "less speech into a packet. That means more packets a second:")
            code("700C   6 frames   240 ms of speech per packet\n" +
                "1200   4 frames   160 ms\n" +
                "1600   3 frames   120 ms\n" +
                "2400   4 frames    80 ms   (experimental)")
            p("Better sound therefore costs more packets a second, and the Bluetooth radio " +
                "can only send so many. That is the central trade-off of the whole app.")
        })

        root.addView(card("The packet") {
            p("Every packet is exactly 27 bytes:")
            code("byte 1      channel (5 bits, 0 to 31)\n" +
                "            version (2 bits)\n" +
                "            end-of-talk flag (1 bit)\n" +
                "byte 2      type of data (6 bits)\n" +
                "            talker number, first 2 of 4 bits\n" +
                "byte 3      talker number, last 2 bits\n" +
                "            sequence number, 0 to 63,\n" +
                "            counting round and round\n" +
                "bytes 4-27  24 bytes of compressed audio")
            p("The channel lets listeners ignore other channels. The type says what the data " +
                "is, and for speech it also says which quality was used, so a listener " +
                "automatically follows whatever the sender chose. The sequence number is how " +
                "the receiver spots repeats, missing packets and packets that arrived in the " +
                "wrong order. The end-of-talk flag is what triggers the beep.")
            p("The talker number is a random number from 0 to 15 that a device picks each " +
                "time someone starts talking. It lets a listener follow one talker and ignore " +
                "anyone else who talks at the same moment, and it is shown on the main screen " +
                "as \"talker N\". It is not a name: it changes every time, and now and then " +
                "two people pick the same one.")
            p("There is deliberately no sender name, no acknowledgement, no error correction " +
                "and no encryption. It behaves like a shared analogue radio channel.")
        })

        root.addView(card("BLOTA") {
            p("BLOTA stands for BLuetooth On The Air. It is the name of the way this app " +
                "lays out its packets so they can travel inside Bluetooth announcements. The " +
                "protocol itself is just about sending small pieces of data to everyone in " +
                "range, whatever the data is; the Codec 2 speech is this walkie-talkie's own " +
                "use of it.")
            p("This is draft 2. It is an early version and may still change. If it does, " +
                "builds that use different drafts will not be able to hear each other.")
        })

        root.addView(card("Sending") {
            p("While you hold the button, a background thread reads the microphone in small " +
                "pieces, compresses them with Codec 2, gathers enough frames for one packet " +
                "and hands it to Bluetooth. The advertisement is updated for every new " +
                "packet. On Android 8 and newer this is done in place. On older versions the " +
                "advertisement has to be stopped and started again, which is slower and one " +
                "reason older devices make weaker senders. They still work well as receivers.")
            p("Android will not send an advertisement more often than about every 100 " +
                "milliseconds, and in our measurements one advertisement delivered at most " +
                "about 6 or 7 different packets a second to a listener. That is too slow for " +
                "the better quality settings, and any lost packet is simply gone.")
            p("The fix is parallel sets. Android 8 and newer can run several advertisements " +
                "at once. The app can use them in two ways:")
            bullet("Redundant: ", "every set sends every packet. If a listener misses one, " +
                "it may catch another copy.")
            bullet("Interleaved: ", "the sets take turns, so more different packets get on " +
                "the air each second. This allows faster, better-sounding settings, but " +
                "packets can arrive in a jumbled order, which the receiver puts right.")
            p("When you let go, the last packet is marked as the end of the transmission and " +
                "is sent on every set, and the advertisement is kept going for a moment so " +
                "listeners are sure to catch it.")
        })

        root.addView(card("Receiving") {
            p("The scanner runs in its fastest mode and asks the device's Bluetooth chip to pass " +
                "up only packets that carry the app's ID, this version of the packet layout, " +
                "your current channel and a type of data the app understands (speech). Everything " +
                "else is dropped in hardware, which saves battery.")
            p("Radio is messy, so each packet then goes through a short pipeline:")
            bullet("One talker. ", "The app follows the first talker it hears and ignores " +
                "anyone else who talks at the same moment, like a radio. If the talker being " +
                "followed goes quiet for a moment, a new talker can take over.")
            bullet("Duplicates. ", "A listener often hears the same packet twice, so the " +
                "app remembers the last 32 sequence numbers and throws away repeats.")
            bullet("Reorder hold. ", "If packet 7 arrives before packet 6, the app waits a " +
                "short time (100 milliseconds by default) for 6 to turn up, then plays them " +
                "in the right order. If 6 never comes, it gives up on it.")
            bullet("Filling gaps. ", "A missing packet is covered with silence, or if you " +
                "choose, a quieter repeat of the previous sound. The app covers up to three " +
                "missing packets in a row.")
            bullet("Start delay. ", "When someone starts talking, playback is held back a " +
                "little so a late packet does not cause a hole. A longer delay is smoother " +
                "but adds lag. In auto mode the delay grows after a transmission that ran " +
                "dry and shrinks after a clean one.")
            bullet("Smooth timing. ", "An optional trick: if the stored sound is running " +
                "low, the app stretches the speech very slightly, and if too much builds " +
                "up it squeezes it, by adding or removing one or two pitch cycles at a " +
                "time, which is hard to hear.")
            p("The audio is then decoded in whatever quality the packets say and played " +
                "through the speaker. If nothing has been heard for one and a half seconds, " +
                "the app decides the talker has finished, in case the final packet was lost. " +
                "When a transmission ends, the receiving device plays the roger beep itself; " +
                "the beep is not sent over the air.")
        })

        root.addView(card("The extras") {
            bullet("Channel busy light. ", "Red while someone is being received, green when " +
                "the channel is clear. Optionally it also stops you talking over them.")
            bullet("Who is talking. ", "The main screen shows the talker number of whoever " +
                "is being received (\"talker 7\"), and your own number while you transmit. " +
                "It is a random number that changes every time, not a name.")
            bullet("Signal meter. ", "Shows how strong the sender's signal is, in dBm. Closer " +
                "to zero is stronger; -60 is strong and -85 is weak.")
            bullet("Hands-free (VOX). ", "Listens to the microphone, learns the background " +
                "noise for half a second, and starts sending when you speak. It keeps 200 " +
                "milliseconds of sound from just before you spoke so your first word is not " +
                "cut off, and stops after 1.2 seconds of quiet. It starts off every time " +
                "the app is opened. Android does not let an app use the microphone when its " +
                "screen is not showing, so by default it only works while the app is on " +
                "screen. You can allow it to run in the background too, which keeps the " +
                "microphone open with the screen off (Android shows a notification and a " +
                "microphone indicator). Anything it hears on your channel is then sent to " +
                "everyone listening, so there is a reminder notification every 30 minutes, " +
                "which you can switch off, and a Hands-free off button on the notifications.")
            bullet("Microphone clean-up. ", "Optional noise suppression and automatic volume " +
                "from the device itself (if it has them), plus a filter that removes " +
                "rumble below 120 Hz.")
            bullet("Other audio. ", "Can lower or pause music while someone is talking, and " +
                "bring it back afterwards.")
            bullet("Running in the background. ", "On by default. Runs as a Foreground Service, " +
                "which is Android's way of letting an app keep working with the screen off. " +
                "That requires a notification. While it runs it also keeps the device's " +
                "processor awake, which is more reliable but uses some battery. Untick " +
                "\"keep running in the background\" if you would rather the app only listened " +
                "while you can see it.")
            bullet("Quit. ", "The Quit button on the main screen, and on the notification, stops " +
                "everything (listening, hands-free, any transmission and the background " +
                "service), removes the notifications and closes the app completely.")
            bullet("Broadcast an audio file. ", "Reads any audio file Android can play, " +
                "converts it to 8,000 samples a second, and sends it through the same " +
                "codec in real time, optionally on a loop. Speech works well; music will " +
                "not.")
            bullet("Replay. ", "Keeps the last transmission you heard, up to two minutes, " +
                "so you can hear it again.")
        })

        root.addView(card("Things to know") {
            bullet("Anyone can listen. ", "There is no encryption and no password. Anyone " +
                "with this app, on your channel and in range, hears you. Channels are " +
                "for tidiness, not privacy.")
            bullet("Only one talker is heard at a time. ", "Whoever starts first is followed " +
                "and the other talker is ignored. The screen shows a random talker number, " +
                "not a name, and it changes every time. Now and then two people pick the " +
                "same number, and then they garble each other as on any radio.")
            bullet("Nobody confirms they heard you. ", "There is no reply from the " +
                "listeners, so you cannot know who received what.")
            bullet("Range is modest. ", "Bluetooth is a short-range radio. Expect tens of " +
                "metres in the open and less indoors. Walls, bodies and busy 2.4 GHz " +
                "airwaves (Wi-Fi, microwave ovens) all reduce it.")
            bullet("Do not rely on it for emergencies or safety. ", "It is an experimental " +
                "app with no guarantee that anyone hears you.")
            bullet("Early version. ", "This is an early working version. The packet layout " +
                "(BLOTA draft 2) and the settings may change, and when the layout changes, " +
                "old and new builds cannot hear each other. Use the same version on every " +
                "device.")
            bullet("Permissions. ", "Nearby devices (or on Android 6 to 11, Location, which " +
                "Android requires for any Bluetooth scanning) and the microphone. The app " +
                "does not read your location and has no internet permission.")
        })

        // ---- part 3: licences and thanks
        root.addView(heading("Licences and thanks"))
        root.addView(card("Codec 2") {
            p("The voice compression is Codec 2, by David Rowe and the Codec 2 contributors. " +
                "It is free software under the GNU Lesser General Public License, version 2.1 " +
                "(LGPL 2.1).")
            link("https://github.com/drowe67/codec2")
            p("The app is built with a fixed, recorded version of the Codec 2 source and the " +
                "result is linked into the app. The LGPL lets anyone use and share Codec 2, " +
                "and gives you the right to its source code and to swap in a different " +
                "version. The exact version used is recorded in the app's build script. " +
                "(This is a plain summary, not legal advice.)")
        })
        root.addView(card("Android and the tools") {
            bullet("Android Open Source Project. ", "The system this app runs on and the " +
                "Bluetooth, audio and screen features it uses. Apache License 2.0.")
            bullet("Kotlin. ", "The language the app is written in, by JetBrains. " +
                "Apache License 2.0.")
            bullet("Gradle. ", "The build system. Apache License 2.0.")
            bullet("Android NDK. ", "The toolkit used to compile Codec 2 for Android devices.")
            bullet("GitHub and GitHub Actions. ", "Where the code lives and where every " +
                "version of the app is built.")
            p("Apart from Codec 2, the app contains no third-party code libraries, " +
                "analytics or advertising.")
        })
        root.addView(card("This app") {
            p("BLOTA Walkie-Talkie is open source, copyright 2026 jpeg91, and is licensed " +
                "under the Apache License, Version 2.0. You may use, change and share it " +
                "under the terms of that licence, which also includes a patent licence from " +
                "the contributors. The full text is the LICENSE file in the source " +
                "repository, with the notices for the software above in " +
                "THIRD_PARTY_NOTICES.md.")
            p("The source code is on GitHub, where bug reports and test results are welcome " +
                "as issues:")
            link("https://github.com/jpeg91/BLOTA-Walkie-Talkie")
        })

        // ---- dedication
        root.addView(dedication())

        setContentView(ScrollView(this).apply {
            setBackgroundColor(PAGE)
            addView(root)
        })
    }

    // ------------------------------------------------------------ building blocks

    private fun heading(text: String) = TextView(this).apply {
        this.text = text
        textSize = 22f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(INK)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(22) }
    }

    private fun muted(text: String) = TextView(this).apply {
        this.text = text
        textSize = 13f
        setTextColor(MUTED)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(2) }
    }

    /** A white rounded panel with a heading; [build] adds the contents. */
    private fun card(title: String, build: LinearLayout.() -> Unit): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.WHITE, 16)
            elevation = dp(2).toFloat()
            setPadding(dp(16), dp(14), dp(16), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        box.addView(TextView(this).apply {
            text = title
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ACCENT)
        })
        box.build()
        return box
    }

    private fun LinearLayout.add(v: View, topDp: Int = 8) {
        addView(v, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(topDp) })
    }

    private fun LinearLayout.p(text: String) {
        add(TextView(context).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(INK)
            setLineSpacing(0f, 1.15f)
        })
    }

    private fun LinearLayout.sub(text: String) {
        add(TextView(context).apply {
            this.text = text
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(INK)
        }, 10)
    }

    /** "Lead. rest of the sentence", with a bullet dot and the lead in bold. */
    private fun LinearLayout.bullet(lead: String, rest: String) {
        val s = android.text.SpannableString("\u2022  " + lead + rest)
        s.setSpan(
            android.text.style.StyleSpan(Typeface.BOLD),
            3, 3 + lead.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        add(TextView(context).apply {
            text = s
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(INK)
            setLineSpacing(0f, 1.15f)
        })
    }

    private fun LinearLayout.code(text: String) {
        add(TextView(context).apply {
            this.text = text
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextColor(INK)
            background = rounded(PAGE, 8)
            setPadding(dp(10), dp(8), dp(10), dp(8))
        })
    }

    private fun LinearLayout.link(url: String) {
        add(TextView(context).apply {
            text = url
            textSize = 14f
            setLinkTextColor(ACCENT)
            Linkify.addLinks(this, Linkify.WEB_URLS)
        })
    }

    /** Centred dedication in a card like the others, with the England flag on its own line at the bottom. */
    private fun dedication(): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = rounded(Color.WHITE, 16)
            elevation = dp(2).toFloat()
            setPadding(dp(16), dp(14), dp(16), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        fun line(text: String) = TextView(this).apply {
            this.text = text
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(INK)
            setPadding(0, dp(4), 0, dp(4))
        }
        box.addView(line("With great thanks to my darling wife Lauren"))
        box.addView(line("Made in England"))
        if (flagEmojiWorks()) {
            box.addView(TextView(this).apply {
                text = ENGLAND_FLAG
                textSize = 40f
                gravity = Gravity.CENTER
            })
        } else {
            // older devices cannot draw the England flag emoji; draw St George's cross instead
            box.addView(CrossFlag(this), LinearLayout.LayoutParams(dp(60), dp(40)).apply {
                topMargin = dp(6)
            })
        }
        return box
    }

    private fun flagEmojiWorks(): Boolean =
        Build.VERSION.SDK_INT >= 23 && Paint().hasGlyph(ENGLAND_FLAG)

    /** A white flag with a red cross, drawn by hand for devices whose fonts lack the emoji. */
    private class CrossFlag(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            paint.style = Paint.Style.FILL
            paint.color = Color.WHITE
            c.drawRect(0f, 0f, w, h, paint)
            paint.color = Color.rgb(206, 17, 36)
            val bar = h / 5f
            c.drawRect(0f, (h - bar) / 2f, w, (h + bar) / 2f, paint)
            c.drawRect((w - bar) / 2f, 0f, (w + bar) / 2f, h, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f
            paint.color = Color.rgb(160, 165, 172)
            c.drawRect(1f, 1f, w - 1f, h - 1f, paint)
        }
    }

    private fun versionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
    } catch (e: Exception) {
        "?"
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun rounded(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    private companion object {
        val ACCENT = Color.rgb(27, 95, 196)
        val TONAL = Color.rgb(231, 238, 250)
        val PAGE = Color.rgb(241, 243, 246)
        val INK = Color.rgb(31, 41, 51)
        val MUTED = Color.rgb(107, 114, 128)

        // black flag + tag letters g b e n g + cancel tag: the England flag emoji
        const val ENGLAND_FLAG =
            "\uD83C\uDFF4\uDB40\uDC67\uDB40\uDC62\uDB40\uDC65\uDB40\uDC6E\uDB40\uDC67\uDB40\uDC7F"
    }
}
