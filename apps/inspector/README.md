# Titan Watch Inspector (read-only)

First piece of the custom companion app for the Titan Crest (model 90197).

What it does today:
- Scans for Bluetooth LE devices for 15 seconds and stars anything named "Titan".
- Tap a device: it connects, lists every service and characteristic, and reads
  only battery level and the standard Device Information strings.
- Guesses the watch SDK and chip family from the UUIDs (IDO, Realtek, FitCloud,
  JieLi, Moyoung, Nordic DFU), with the evidence for each guess.
- Share dump: sends the text report anywhere (paste it back to Claude).

What it never does: write a characteristic or descriptor, turn on
notifications, bond, or send any command. The CI build fails if such a call
appears in `app/src`. Time sync and phone notifications come next, once the
Titan Smart World app has been decompiled and the command format is known.

It can run while Titan Smart World is connected; Android shares the link.

## Build
No Android SDK here, so it is untested. Push to GitHub and the `build`
workflow produces a debug APK artifact, or open the folder in Android Studio.

## Release
Tag `inspector-vX.Y.Z` to build a signed release APK (needs the repo's
KEYSTORE_BASE64 / KEYSTORE_PASSWORD / KEY_ALIAS / KEY_PASSWORD secrets).
