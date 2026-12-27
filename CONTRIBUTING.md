# Contributing

Thanks for your interest in BLOTA Walkie-Talkie. This is an early working version (0.8), so things may still change, including the protocol (see `docs/BLOTA.md`).

## Reporting a problem or sharing test results

Open a GitHub issue and fill in the template. The most useful details are:

- the device model and Android version of **both** the sender and the receiver,
- the app version (shown on the About screen) and the settings you used (channel, send quality, parallel sets),
- what you expected and what happened, and roughly how far apart the devices were,
- a test report: in the app, open **Open test bed (BLE Lab)**, run the test, and use **Copy report** or **Copy big report**, then paste it into the issue.

If the build fails in GitHub Actions, include the lines starting with `error:` from the failing step.

## Suggesting a change or sending a pull request

- For anything bigger than a small fix, please open an issue first so we can agree on the approach.
- The project builds with Gradle in GitHub Actions; Android Studio is not required. Please make sure the **Build APK** workflow passes on your fork before opening a pull request.
- Keep changes focused, and say how you tested them and on which devices. Untested changes are welcome but should be marked as such.
- Packet-format changes affect compatibility between builds, so they need a discussion first (see `docs/BLOTA.md` and `docs/WALKIE_TALKIE.md`).
- New behaviour usually goes in as a setting rather than replacing what works.

## Licence of contributions

By submitting a contribution you agree that it is licensed under the Apache License 2.0, the same as the rest of the project (see section 5 of the licence).
