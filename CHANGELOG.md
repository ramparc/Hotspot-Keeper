# Changelog

## 3.0

First public release. Everything below, under a new app ID and signing key.

- **New app ID** `io.github.ramparc.hotspotkeeper` and a new release key. If you used an
  earlier private build (`com.example.hotspotkeeper`), uninstall it first. Then enter your
  hotspot again and tap **Set up background helper** once.
- **Better recovery after calls and signal drops:**
  - fast search for 20 minutes after a drop (was 10);
  - if the hotspot hasn't reappeared after 20 s, a hidden search: the hotspot is saved as
    a hidden network every 30 s, so the car calls out its name. This runs for up to 10
    minutes. It switches itself off if the car's system doesn't accept hidden networks.
- **"Not answering" alert:** when the iPhone shows its hotspot as on but doesn't respond,
  the status card turns amber. A silent pop-up on the car screen also suggests switching
  the hotspot off and on, once per drop.
- **No internet address:** if the car is on the hotspot without an internet address for
  30 s, it rejoins.
- **Clearer log lines:**
  - `Hotspot disappeared after …`
  - `Hotspot on but hidden …`
  - `Found … during the hidden search …`
  - `Back on … after the drop`
  - `Hidden search ended …`
- Releases are built by GitHub Actions and signed with a key kept in Secrets. Each comes
  with a checksum and a build attestation.

## 2.2

- New dark two-column screen designed for the car's wide display:
  - status card, Controls, System, and Your hotspot sections;
  - the network list scrolls inside its own box.
- **Pause for 30 minutes** is now a switch.
- New app and notification icons.

## 2.1

- **Hotspot priority** switch. When off, the car stays on a Wi-Fi you chose. It turns back
  on when your phone connects over Bluetooth, after a full restart, or after 12 hours.

## 2.0 / 2.0.1

- **Wi-Fi is no longer switched off and on** to recover (it disconnected Apple CarPlay).
- Clean-up: removed unused settings and older recovery methods.
- The app keeps its own log, with `Started by:` lines and crash reports.
- 2.0.1 fixes a crash at start-up in 2.0.

## 1.16 – 1.20

- **Joins with the car's own connect request** (what its Wi-Fi menu sends), every 30 s
  until connected.
- Every request first re-saves the hotspot fresh. This gets past an Android 11 state where
  Wi-Fi ignores repeated requests after a quick restart.
- Car debugging is kept on.
- The helper restarts reliably after a full restart.

## 1.0 – 1.15

- Start at boot, foreground service, Wi-Fi search, and network picker.
- The background helper restarts the app after BYD stops third-party apps at switch-off.
- One-tap Set up over the car's local debugging connection.
- Keep-alive for iPhone hotspots.
