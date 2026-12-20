# Chronix companion

Companion app for the Titan Crest (TouchGUI platform, Realtek-based chip),
on stock firmware. v1 goal: time sync, phone notifications on the watch, and
custom watch faces. Nothing more.

## State: skeleton
What works now:
- Scan for the watch, connect, and keep a background connection that reconnects
  when it drops (foreground service).
- Read the standard device-info strings, and log the watch's own notification
  frames from the TouchGUI channel (0x27F0 / 0x2760).

What it does NOT do yet: send any command to the watch. Time sync, notifications
and face upload need the exact command bytes, which are decoded from a Bluetooth
log of the official app. `TitanGatt.COMMANDS_ENABLED` stays `false` and
`sendCommand()` refuses until then, so the app never writes to the watch by
accident. Firmware (the Realtek DFU service, 0xFFD0) is never touched.

## Build / release
Debug APK builds in CI on each push. Release with Actions → Release → Run
workflow (app: companion, version), which tags `companion-v<version>`.
