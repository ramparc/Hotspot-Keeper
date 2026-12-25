# Security policy

Please report security problems privately: open the repository's **Security** tab and
choose **Report a vulnerability**. Don't open a public issue for them.

Things worth knowing when you assess the app:

- It keeps the head unit's wireless debugging (ADB, port 5555) switched on. New devices
  still need to be approved on the car screen ("Allow USB debugging?").
- It holds `WRITE_SECURE_SETTINGS` (granted over ADB during Grant access), used only to keep
  debugging on and to turn off Android's Wi-Fi search limit.
- The background helper (`app/src/main/assets/hk_watchdog.sh`) runs as the ADB shell user.
- The hotspot password is stored in the app's private storage and never logged.

Only the latest release is supported.
