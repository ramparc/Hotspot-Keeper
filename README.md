<p align="center">
  <img src="docs/design/HotspotKeeper_icon_C_512.png" width="128" alt="Hotspot Keeper app icon">
</p>

<h1 align="center">Hotspot Keeper</h1>

<p align="center">
  <a href="../../releases/latest"><img src="https://img.shields.io/github/v/release/ramparc/Hotspot-Keeper?label=download&color=3B82F6" alt="Latest release"></a>
  <img src="https://img.shields.io/badge/Android-11-22C55E" alt="Android 11">
  <img src="https://img.shields.io/badge/tested%20on-BYD%20Sealion%207-6B7280" alt="Tested on BYD Sealion 7">
  <a href="LICENSE"><img src="https://img.shields.io/github/license/ramparc/Hotspot-Keeper?color=6B7280" alt="MIT license"></a>
</p>

**Keeps an Android car head unit connected to your iPhone's Personal Hotspot: every
time the car starts, after calls, and after signal drops.**

Built for and tested on the **BYD Sealion 7** (DiLink head unit, **Android 11**,
1920×1080 screen). It may work on other Android 11 head units that allow wireless
debugging, but only the Sealion 7 has been tested.

![Hotspot Keeper on the car screen](docs/design/screen_connected.png)

> Not affiliated with, endorsed by, or supported by BYD or Apple. Use at your own risk,
> and set it up while parked.

---

## What it does

- **Starts by itself** every time the car turns on (after a full restart and after the
  quick "sleep" restart), and keeps running in the background.
- **Joins your hotspot** a few seconds after it appears, the same way the car's own Wi-Fi
  menu does.
- **Reconnects after calls and signal drops.** If the hotspot doesn't come back by
  itself, it calls out the hotspot's name for up to 10 minutes (for iPhones that switch
  the hotspot back on but stop advertising it).
- **Tells you when the iPhone stops answering:** a silent pop-up on the car screen asks
  you to switch the hotspot off and on (or say "Hey Siri, Restart Hotspot").
- **Keeps the connection alive:** iPhones disconnect idle non-Apple devices, so the app
  sends a tiny request every 30 s while connected (about 100–150 KB an hour).
- **Never switches the car's Wi-Fi off and on** (that disconnects Apple CarPlay).
- **Hotspot priority switch:** on (default) = always move to your hotspot when it's in
  range; off = stay on another Wi-Fi you chose, for this drive only.
- **Pause for 30 minutes:** leaves Wi-Fi completely alone, then resumes by itself.
- **Keeps the car's wireless debugging on**, which the app needs (see [Security](#security-and-privacy)).

## Requirements

- An Android 11 head unit; tested on a BYD Sealion 7.
- **Wireless debugging (ADB on port 5555) switched on in the car's developer settings.**
  This is the same setting tools like atvTools use. The app uses it to set itself up and
  to send the car's own Wi-Fi connect request.
- A phone that shares its internet: an iPhone with Personal Hotspot, or an Android phone's
  hotspot (see [Using an Android phone's hotspot](#using-an-android-phones-hotspot)). The app
  itself runs only on the car.

## Install on the car

1. Download **HotspotKeeper-x.y.apk** from [Releases](../../releases/latest).
2. Install it on the head unit with an APK installer app, or with
   `adb install HotspotKeeper-x.y.apk`.
3. Open **Hotspot Keeper** from the app list and allow **location**. Android only shows
   nearby Wi-Fi networks to apps that have it, and the car's Location must be on.
4. Tap **Search for networks**, pick your hotspot, enter its password and tap
   **Save & Exit**. Allow the **battery / run in background** prompt.
5. Open the app again and tap **Set up background helper**. The car asks
   **"Allow USB debugging?"**: tick **Always allow** and tap **Allow**.
6. Check that **Fast search**, **Background helper** and **Car debugging** all show green.

That's it. Turn the car off and on to test. Updates from Releases install over the
previous version and keep your settings.

![Choosing your hotspot](docs/design/screen_network_list.png)

## iPhone setup

### Personal Hotspot settings

- **Settings → Personal Hotspot → Allow Others to Join:** on.
- **Wi-Fi Password:** the same one you enter in the app.
- **Maximize Compatibility:** try **on**. It uses the 2.4 GHz band, which some cars keep
  hold of more reliably. It's a little slower, but fine for a car.
- The hotspot's name is your iPhone's name (**Settings → General → About → Name**).
  Enter it exactly in the app.
- **Dual SIM:** **Settings → Mobile Data → Allow Mobile Data Switching** (called
  *Cellular Data* in some regions) can keep data working during calls on the other SIM.

### Automation 1: hotspot on when you get in the car

The iPhone only shows its hotspot for about 90 seconds after it's switched on in the
background, unless something joins. Switching it on when the car's Bluetooth connects
gives Hotspot Keeper that window.

1. **Shortcuts → Automation → + → Bluetooth.**
2. Choose your car's Bluetooth (for example *BYD-xxxx*) and **Is Connected**.
3. Choose **Run Immediately** (on newer iOS: turn **Confirm Before Run** off) and turn off
   **Notify When Run**.
4. **New Blank Automation → Add Action → Set Personal Hotspot → Turn On.**

<img src="docs/design/iphone_automation_car_bluetooth.png" width="360" alt="Shortcuts automation: when the car's Bluetooth is connected, turn Personal Hotspot on">

### Shortcut 2: "Restart Hotspot" (hands-free, works with CarPlay)

When the iPhone shows its hotspot as on but the car can't see it (Hotspot Keeper shows
**"… not answering"**), switching it off and on wakes it up.

1. **Shortcuts → + (new shortcut)**, name it **Restart Hotspot**.
2. **Set Personal Hotspot → Turn Off.**
3. **Wait → 2 seconds.** Use 5 if the car is slow to rejoin.
4. **Set Personal Hotspot → Turn On.**
5. While driving: **"Hey Siri, Restart Hotspot."**

<img src="docs/design/iphone_shortcut_restart_hotspot.png" width="360" alt="Restart Hotspot shortcut: turn Personal Hotspot off, wait 2 seconds, turn it on">

Good to know: on some carriers and dual-SIM setups the iPhone stops the hotspot during
calls. The app reconnects when it comes back. Shortcuts has no "call ended" trigger, so
Shortcut 2 is the manual backup.

## Using an Android phone's hotspot

Hotspot Keeper doesn't care which phone shares the internet, only about the hotspot's name
and password. This hasn't been tested with an Android phone yet, so please report how it goes.

- **Security:** choose **WPA2** or **WPA2/WPA3** (not WPA3 only), because the app joins as WPA2.
- **Band:** 2.4 GHz or 5 GHz. Most head units can't use 6 GHz.
- **Turn off "Turn off hotspot automatically"** (or "Timeout"), so the phone doesn't stop
  the hotspot while the car is starting up.
- **Hotspot on when you get in the car:** Samsung's **Modes and Routines** can turn the
  hotspot on when the car's Bluetooth connects. On other phones, apps such as Tasker or
  MacroDroid can do the same.
- The iPhone-only workarounds (90-second hiding, "Restart Hotspot") usually aren't needed:
  Android hotspots keep advertising their name.

## Using the app

The **status card** shows what the app is doing:

- green: connected
- amber: joining, or the hotspot isn't answering
- blue: searching
- grey: paused, or hotspot priority off
- red: needs attention

**Controls:**

- **Hotspot priority:** off = stay on the Wi-Fi you picked in the car's menu. The app
  still joins your hotspot if the car is on no Wi-Fi. It turns back on by itself when your
  phone connects over Bluetooth, after a full restart, or after 12 hours.
- **Pause for 30 minutes:** the app leaves Wi-Fi alone, then resumes.

**System:**

- **Fast search:** Android's Wi-Fi search limit is turned off, so the car finds the
  hotspot quickly.
- **Background helper:** BYD stops all third-party apps when the car switches off. A
  small helper script brings the app back within about 5 s.
- **Car debugging:** wireless debugging, kept on by the app.

## How it works

1. **Starting:** three routes:
   - Android's start-up signal (full restart, app update);
   - the background helper, a shell script running as the ADB shell user, which BYD
     doesn't stop;
   - notification access: Android reconnects the app after a full restart. The app never
     reads your notifications.
2. **Searching:** every 5 s for 2 minutes after the car starts or Wi-Fi drops, then every
   15 s. The helper also asks the car to rescan every 15 s.
3. **Joining:** once the hotspot has been in range for 10 s, the app deletes the car's
   saved copy, saves it again fresh with your password, and sends the car's own connect
   request, over the car's local debugging connection (127.0.0.1). This repeats every
   30 s if needed. Re-saving it fresh gets past an Android 11 state where Wi-Fi ignores
   repeated requests after a quick restart.
4. **After a drop while driving:**
   - fast search for 20 minutes;
   - if the hotspot doesn't reappear within 20 s, a hidden search: every 30 s, for up to
     10 minutes, it's saved as a hidden network so the car calls out its name;
   - if the car is on the hotspot but has no internet address for 30 s, it rejoins.
5. **While connected:** a keep-alive every 30 s. Every minute it checks that debugging
   and the helper are still running.

## Reading the log

The app keeps its own log on the car (BYD hides system logs):

```
tail -60 /sdcard/Android/data/io.github.ramparc.hotspotkeeper/files/hk.log
```

To find problems: `grep -E "PROBLEM|ERROR|CRASH|WARNING" …/hk.log`. Lines to know:

| Line | Meaning |
|---|---|
| `Started by: …` | What started the app (system start-up, notification access, app update) |
| `… sending the car's own connect request (try N)` / `Connect request result` | A join attempt and its result |
| `Hotspot disappeared after …` | A drop while driving |
| `Hotspot on but hidden (seen without its name …)` | The iPhone's hotspot is on but not advertising itself |
| `Hidden search started …` / `Quick rejoin started …` | After a drop: calling the hotspot by name, or (on cars that can't save hidden networks) asking the car to join it every 30 s |
| `Found … during the quick rejoin …` | Found the hotspot again that way |
| `… visible again … after the drop` / `Back on … after the drop` | Recovered |
| `Hidden search ended after 10 min: … not found` | The hotspot was probably off |
| `Pop-up shown on the car screen …` | The "not answering" alert was shown |
| `Hotspot has no internet right now` / `… internet is back` | The iPhone's own data dropped (e.g. during a call) |
| `Setup: …` | What Set up did |

The password is never written to the log.

## Security and privacy

- **No accounts, ads, analytics or trackers.** The app's only internet request is the
  keep-alive to `http://connectivitycheck.gstatic.com/generate_204`, the address Android
  itself uses to check connectivity. Nothing about you is sent.
- **Your hotspot password stays on the car,** in the app's private storage (backups
  disabled). It's only used in the Wi-Fi command the app gives the car's own system.
- **Wireless debugging stays on.** The app needs it, and keeps it on. Any device on the
  same network as the car could *try* to connect to it, but the car asks **"Allow USB
  debugging?"** for every new device. **Never tap Allow for a device you don't
  recognise.** On your own iPhone hotspot, only your devices share the network. To remove
  every approved device: car **Developer options → Revoke USB debugging authorisations**.
- **The background helper** is the script in
  [`app/src/main/assets/hk_watchdog.sh`](app/src/main/assets/hk_watchdog.sh):
  - restarts the app;
  - asks the car to rescan Wi-Fi;
  - nothing else.

  Stop it with `touch /data/local/tmp/hk_watchdog.disabled`; it also exits by itself
  when the app is uninstalled.
- **Why targetSdk 28:** on Android 11, only apps targeting API 28 may switch Wi-Fi on and
  manage saved networks directly. This is also why the app isn't on Google Play.
- **Verified builds:** every APK in Releases is built by GitHub Actions from the source in
  this repository and signed with a key kept in encrypted repository Secrets, never in the
  code. Each release lists the APK's SHA-256 and the signing certificate, and carries a
  build attestation:

  ```
  gh attestation verify HotspotKeeper-x.y.apk -R ramparc/Hotspot-Keeper
  ```

Found a security problem? See [SECURITY.md](SECURITY.md).

## Uninstall

1. Stop the helper: `touch /data/local/tmp/hk_watchdog.disabled`. It also exits within
   a minute of uninstalling.
2. Uninstall Hotspot Keeper from the car's app settings, or with
   `adb uninstall io.github.ramparc.hotspotkeeper`.
3. Optional: turn wireless debugging off and revoke USB debugging authorisations.

## Building

**Official releases (GitHub Actions):** upload a new `HotspotKeeper-source.zip` (the project
folder, zipped) to the repository. [`.github/workflows/build.yml`](.github/workflows/build.yml)
then:

1. unpacks it into the repository;
2. builds a signed release APK;
3. publishes it under Releases with its checksum and attestation.

**Run workflow** on the Actions tab rebuilds from the current source.

**Your own build:**

- **In a fork:** create your own signing key and add these repository Secrets:
  - `HK_KEYSTORE_BASE64` (the keystore, base64)
  - `HK_KEYSTORE_PASSWORD`
  - `HK_KEY_ALIAS`
  - `HK_KEY_PASSWORD`
- **On your computer:** open the folder in Android Studio and build. Without those
  variables, the release build is signed with your local debug key. That's fine for your
  own car, but it can't update an official build (uninstall first).

Toolchain:

- Gradle 8.9 with Android Gradle Plugin 8.7.3
- JDK 17
- compileSdk 35, targetSdk 28, minSdk 26
- no third-party libraries

## Version history

See [CHANGELOG.md](CHANGELOG.md).

## License

[MIT](LICENSE)
