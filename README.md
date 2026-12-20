# Chronix

Monorepo for the Titan Crest (model 90197) project: a custom companion app,
custom watch faces, and the reverse-engineering notes behind them.

The Crest runs on the TouchGUI platform. Nothing in this repo writes to or
flashes a watch; the firmware/ folder is research only.

## Layout
- `apps/inspector/` — read-only Bluetooth inspector (first app to ship).
- `apps/companion/` — companion app (time sync, phone notifications, custom faces). Skeleton in place.
- `watchfaces/` — DialCustom watch-face packer and faces.
- `protocol/` — BLE protocol notes and a shared Kotlin library.
- `firmware/` — firmware research only. No flashing tooling runs.

## Releases
Each app is tagged with its own prefix, e.g. `inspector-v0.1.0`, so the private
app store can tell them apart in one repo.
