# Chronix companion

Companion app for the Titan Crest (TouchGUI platform, Realtek-based chip),
on stock firmware. v1 goal: time sync, phone notifications on the watch, and
custom watch faces. Nothing more.

## State
What works now:
- Scan for the watch, or pick it from the list even when it is already connected
  (a connected BLE watch stops advertising), and keep a background connection
  that reconnects when it drops (foreground service).
- Read the standard device-info strings, and log the watch's own frames from the
  TouchGUI channel (0x27F0 / 0x2760).
- **Time sync** — tap "Sync time to watch" to set its clock. Confirmed on the watch.
- **Notifications** — a test notification, and forwarding of chosen phone
  notifications (a NotificationListenerService with an app picker, off by default).

- **Watch faces** — "Upload a face" picks a `.watch` file and sends it (start,
  data blocks, then a byte-sum and MD5 the watch checks). The transfer is decoded
  and the bytes verified, but it is gated off (`FACE_UPLOAD_ENABLED`) until Aman
  says yes to the first real upload.

Each kind of send is gated in `TitanGatt` (`TIME_SYNC_ENABLED`,
`NOTIFICATIONS_ENABLED`, `FACE_UPLOAD_ENABLED`) and only turned on once its bytes
are confirmed and Aman has approved it. Building a face from scratch (the inner
image format) is still to come. Firmware (the Realtek DFU service, 0xFFD0) is
never touched.

## Build / release
Debug APK builds in CI on each push. Release with Actions → Release → Run
workflow (app: companion, version), which tags `companion-v<version>`.
