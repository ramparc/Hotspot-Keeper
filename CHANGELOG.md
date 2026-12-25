# Changelog

## 4.0.1

- **Credits:** Hotspot Keeper's background helper and the car's debugging connection are
  based on code from jasoisjaso's [Nag Killer](https://github.com/jasoisjaso/byd-nag-killer),
  used under the MIT licence.
  Its notice is now in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) and in the helper's
  files, and the README thanks him. Nothing else changed.

## 4.0

A new look and the hotspot keeper from Ignite. Your saved hotspot carries over.

- **New look, the same as Ignite:** a status line at the top, then two tabs.
  - **Hotspot:** status, signal and internet; today's drops with their cause and rejoin
    time; Pause for 30 min; your hotspot, locked, with **Add new hotspot** and **Apply**.
  - **System:** background helper, wireless debugging and keeper status, **Grant access**
    (the old Set up), **Updates** and the **Log**.
- **The keeper from Ignite:** quick rejoin after every drop (every 30 s for up to
  10 minutes, counting only sightings from after the drop), and a record of each drop.
- **Says why the hotspot dropped:** when the phone loses its mobile data (an iPhone then
  hides its hotspot until it's switched off and on), the pop-up now says **"Phone lost
  mobile data"**; otherwise **"… not answering"**. Both ask you to switch the phone's
  hotspot off and on, for iPhone and Android phones alike.
- **Updates from the app:** the System tab checks this repository's releases and installs
  a new version in one tap, after checking its SHA-256.
- **Removed: the Hotspot priority switch.** Use **Pause for 30 min** to stay on another Wi-Fi.
- One log file, `hk.log`, as before.
- Thanks to jasoisjaso's Nag Killer, whose background helper this app's is based on.

## 3.1

Faster recovery after a drop. Nothing changes while the car is on the hotspot.

- **Fixed: slow rejoin after a drop (6–12 minutes).** Right after a drop, the car's last
  search results still listed the hotspot. 3.0 took that as "the hotspot is still there"
  and skipped its quick rejoin. Now only a sighting found after the drop counts.
- **Quick rejoin on cars that can't save hidden networks** (including BYD DiLink on
  Android 11): the app now asks the car to join the hotspot every 30 s for up to 10
  minutes after a drop. 3.0 stopped trying there and just waited.
- **Fixed: double connect request.** When the car ignored the hidden option but had
  already started connecting, 3.0 sent the same request a second time.
- Log: `Quick rejoin started …` and `Found … during the quick rejoin …`.
- **Hotspot boxes:**
  - The name and password boxes now start empty, with faded "Hotspot name" and
    "Password" hints. A line above shows what's saved, for example
    "Saved: My iPhone · password saved".
  - Leave a box empty to keep what's saved. Changing only the password? Type just the
    password.
  - The password is no longer shown in the box when you open the app.
  - The car's keyboard no longer covers the box you're typing in. The box scrolls up
    above the keyboard.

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
