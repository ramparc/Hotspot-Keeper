#!/system/bin/sh
# Hotspot Keeper background helper (watchdog).
# Based on the watchdog in Nag Killer by jasoisjaso (https://github.com/jasoisjaso/byd-nag-killer),
# MIT licence, Copyright (c) 2026 jasoisjaso. See THIRD_PARTY_NOTICES.md. Thank you!
#
# BYD's power service force-stops every third-party app when the car switches off,
# and Android won't let a force-stopped app start itself again. This script runs as
# the ADB shell user, which BYD doesn't stop, and starts Hotspot Keeper again
# whenever it isn't running (checked every 5 seconds).
#
# Start it once (from atvTools' Shell, or "adb shell"):
#   cp /sdcard/Android/data/io.github.ramparc.hotspotkeeper/files/hk_watchdog.sh /data/local/tmp/ && setsid sh /data/local/tmp/hk_watchdog.sh >/dev/null 2>&1 </dev/null &
#
# It keeps running until the car's system fully reboots; then start it again.
# Stop it:  touch /data/local/tmp/hk_watchdog.disabled
# Log:      cat /data/local/tmp/hk_watchdog.log

PKG=io.github.ramparc.hotspotkeeper
DIR=/data/local/tmp
PIDFILE=$DIR/hk_watchdog.pid
OFF=$DIR/hk_watchdog.disabled
LOG=$DIR/hk_watchdog.log
SSIDFILE=/sdcard/Android/data/$PKG/files/hk_ssid   # hotspot name, written by the app

log() { echo "[$(date '+%m-%d %H:%M:%S')] $*" >> "$LOG"; }

# The pid file survives a reboot, so only trust a pid that is really this script.
is_watchdog() {
  [ -n "$1" ] && [ "$1" != "$$" ] && kill -0 "$1" 2>/dev/null \
    && grep -q hk_watchdog "/proc/$1/cmdline" 2>/dev/null
}

if is_watchdog "$(cat "$PIDFILE" 2>/dev/null)"; then
  exit 0   # already running
fi

rm -f "$OFF"            # starting it by hand means it's wanted again
echo $$ > "$PIDFILE"
log "helper started (pid $$)"

# Tell the app the helper is alive (shown on its screen). 0x20 = include stopped apps.
ping_app()  { am broadcast -n "$PKG/.HelperPing" -f 0x20 >/dev/null 2>&1; }
start_app() { am start-foreground-service -n "$PKG/.KeeperService" >/dev/null 2>&1; }

ping_app
TICK=0
while true; do
  if [ -f "$OFF" ]; then
    log "stop marker found, exiting"
    rm -f "$PIDFILE"
    exit 0
  fi

  if ! pidof "$PKG" >/dev/null 2>&1; then
    start_app
    log "app was not running (car switched off?) -> started it"
    sleep 2
    ping_app
  fi

  TICK=$((TICK + 1))

  # Every 15 s while the car isn't on the hotspot (on no Wi-Fi, or on another network):
  # ask Android to search (so its own auto-join sees the hotspot straight away) and
  # wake the app's service. The car's system can slow the app down in the background;
  # this shell user is never slowed.
  if [ $((TICK % 3)) -eq 0 ]; then
    HS=$(cat "$SSIDFILE" 2>/dev/null)
    if [ -n "$HS" ]; then WANT="is connected to \"$HS\""; else WANT="is connected to"; fi
    if cmd wifi status 2>/dev/null | grep -qF "$WANT"; then ON_HOTSPOT=1; else ON_HOTSPOT=0; fi
  else
    ON_HOTSPOT=1
  fi
  if [ "$ON_HOTSPOT" = 0 ]; then
    cmd wifi start-scan >/dev/null 2>&1
    am start-foreground-service -n "$PKG/.KeeperService" --ez kick true >/dev/null 2>&1
  fi

  if [ $((TICK % 12)) -eq 0 ]; then          # about once a minute
    ping_app
    if ! pm path "$PKG" >/dev/null 2>&1; then
      log "app uninstalled, exiting"
      rm -f "$PIDFILE"
      exit 0
    fi
    if [ "$(wc -c < "$LOG" 2>/dev/null)" -gt 32768 ] 2>/dev/null; then
      tail -n 100 "$LOG" > "$LOG.tmp" && mv "$LOG.tmp" "$LOG"
    fi
  fi

  sleep 5
done
