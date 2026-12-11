# Third-party notices

BLOTA Walkie-Talkie's own code is licensed under the Apache License 2.0 (see `LICENSE` and `NOTICE`). It uses the following third-party software.

## Codec 2

- **What it is:** an open-source speech codec for low bit-rate voice, by David Rowe and the Codec 2 contributors.
- **Source:** https://github.com/drowe67/codec2
- **Licence:** GNU Lesser General Public License, version 2.1 (LGPL 2.1). The full text is in `licenses/LGPL-2.1.txt`.
- **How it is used:** the build script (`scripts/build-codec2-android.sh`, run by `.github/workflows/build.yml`) downloads Codec 2 at a fixed commit (`310777b`), compiles it with the Android NDK, and links it statically into `libcodec2jni.so` together with this project's JNI bridge (`app/src/main/cpp/codec2_jni.c`).
- **Your rights under the LGPL:** you may modify Codec 2 and rebuild the app with your version. Everything needed is in this repository: the pinned commit, the build script, the JNI bridge and the application source. You may also reverse engineer the app for the purpose of debugging such modifications.

This is a plain summary, not legal advice.

## Tools and platform (not distributed in the APK)

- **Android Open Source Project** (the Android framework and SDK): Apache License 2.0.
- **Kotlin** (JetBrains): Apache License 2.0.
- **Gradle** and the **Android Gradle Plugin**: Apache License 2.0.
- **Android NDK**: used to compile Codec 2 for Android.
- **GitHub and GitHub Actions**: used to build the app.

Apart from Codec 2, the app contains no third-party code libraries, analytics or advertising.

## Trademarks

Bluetooth is a registered trademark of Bluetooth SIG, Inc.; Android is a trademark of Google LLC; Sony and Xperia are trademarks of Sony Group Corporation. This project is not affiliated with or endorsed by any of them. Device names are used only to say what was tested.
