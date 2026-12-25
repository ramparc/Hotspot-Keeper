package io.github.ramparc.hotspotkeeper;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.ScanResult;
import android.net.wifi.SupplicantState;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.io.File;
import java.io.FileOutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Keeps the car on the phone's hotspot (the same keeper as Ignite's Hotspot tab). Runs inside
 * KeeperService, so there is one service, one background helper and one notification.
 *
 * Until the car is on the hotspot it repeats every 5–15 s: turn Wi-Fi on if it's off, ask
 * Wi-Fi to search, and once the hotspot has been in range for 10 s send a "fresh" connect
 * request over the car's own debugging (delete the saved hotspot, re-save it, connect).
 * Once connected it only listens, plus a tiny keep-alive request every 30 s (iPhones drop
 * non-Apple devices after 90 s without traffic). After a drop it rejoins quickly: only a
 * sighting newer than the drop counts, and it asks the car to join every 30 s for 10 min.
 * It never switches Wi-Fi off (that disconnected CarPlay). Everything goes to hk.log.
 *
 * Runs whenever a hotspot is saved. All state lives on the main thread.
 */
final class Hotspot {
    private static final String ALERT_CHANNEL_ID = "hotspot_alerts";
    private static final int ALERT_ID = 2;
    /** File the background helper reads to know the hotspot's name (no password in it). */
    static final String SSID_FILE = "hk_ssid"; // read by hk_watchdog.sh

    private static final long BURST_INTERVAL_MS = 5_000;
    private static final long BURST_LENGTH_MS = 2 * 60_000;
    private static final long LOST_BURST_LENGTH_MS = 20 * 60_000;
    private static final long CONNECT_GRACE_MS = 60_000;
    private static final long SEEN_GRACE_MS = 20_000;
    private static final long MENU_CONNECT_AFTER_MS = 10_000;
    private static final long MENU_CONNECT_EVERY_MS = 30_000;
    private static final long SWITCH_WAIT_MS = 8_000;
    private static final long QUICK_REJOIN_MS = 10 * 60_000;
    private static final long QUICK_REJOIN_AFTER_MS = 20_000;
    private static final long NO_ADDRESS_MS = 30_000;

    private final Service svc;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private WifiManager wifi;
    private ConnectivityManager cm;

    private boolean running = false;
    private int netId = -1;
    private boolean checking = false;
    private String lastStatus = "";
    private long burstUntil = 0;
    private Boolean lastVisible = null;
    private long inRangeSince = 0, lastSeenAt = 0, lastMenuConnectAt = 0, lastConnectAt = 0;
    private int menuTries = 0;
    private boolean requestRunning = false;
    private SupplicantState lastSupState = null;
    private volatile boolean keepAliveFailing = false;
    private boolean warnedNoLocation = false, warnedLocationOff = false;
    /** The last "not possible" connect result and when it was logged (logged again after 10 min). */
    private String lastNotPossible = null;
    private long lastNotPossibleAt = 0;
    private long lastHeartbeatAt = 0, lastKickLogAt = 0;
    private boolean wasPaused = false;
    // Drops
    private boolean wasOnHotspot = false;
    private long onHotspotSince = 0, droppedAt = 0, lastWifiOnAt = 0, noAddressSince = 0;
    private boolean seenSinceDrop = false, rejoinLogged = false, beaconLogged = false, alertShown = false;
    private int rejoinTries = 0;
    /** The last drop came right after the hotspot lost its internet (the phone lost mobile data). */
    private boolean dropLostData = false;

    Hotspot(Service svc) {
        this.svc = svc;
    }

    // ================================================================ Lifecycle

    /** Starts keeping the car on the hotspot (if one is saved and the old app is gone). */
    void start(String why) {
        safe("start", () -> {
            if (running) return;
            if (!HsConfig.hasHotspot(svc)) {
                setStatus("No hotspot saved: add it on the Hotspot tab");
                writeSsidFile(null);
                return;
            }
            running = true;
            wifi = (WifiManager) svc.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            cm = (ConnectivityManager) svc.getSystemService(Context.CONNECTIVITY_SERVICE);
            HsLog.log(svc, "──────── Hotspot keeper started (" + why + "): hotspot \"" + HsConfig.ssid(svc)
                    + "\", " + (HsConfig.password(svc).isEmpty() ? "open, no password" : "password saved"));
            NotificationManager nm = svc.getSystemService(NotificationManager.class);
            NotificationChannel alerts = new NotificationChannel(ALERT_CHANNEL_ID, "Hotspot alerts",
                    NotificationManager.IMPORTANCE_HIGH);
            alerts.setDescription("Pops up when the phone's hotspot is on but not answering");
            alerts.setSound(null, null); // silent: never cuts into music or CarPlay audio
            alerts.enableVibration(false);
            nm.createNotificationChannel(alerts);

            IntentFilter f = new IntentFilter();
            f.addAction(Intent.ACTION_SCREEN_ON);
            f.addAction(Intent.ACTION_USER_PRESENT);
            f.addAction(WifiManager.WIFI_STATE_CHANGED_ACTION);
            f.addAction(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
            f.addAction(BluetoothDevice.ACTION_ACL_CONNECTED); // the phone joins over Bluetooth
            svc.registerReceiver(kick, f);
            cm.registerNetworkCallback(new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), wifiCallback);

            boolean fast = HsConfig.disableScanThrottle(svc);
            HsLog.log(svc, "Fast search (Android's search limit off): " + (fast ? "ON" : "OFF, tap Grant access on the System tab"));
            writeSsidFile(HsConfig.ssid(svc));
            try {
                if (wifi.isWifiEnabled()) ensureNetwork();
            } catch (Exception e) {
                HsLog.log(svc, "Could not save the hotspot network yet: " + e);
            }
            if (isOnHotspot()) onHotspotConnected();
            else startBurst(why, 1_000);
        });
    }

    /** Stops the keeper (e.g. the hotspot was removed, or the old app was installed again). */
    void stop(String why) {
        safe("stop", () -> {
            if (!running) return;
            running = false;
            HsLog.log(svc, "Hotspot keeper stopped (" + why + ")");
            handler.removeCallbacksAndMessages(null);
            try { svc.unregisterReceiver(kick); } catch (Exception ignored) {}
            try { cm.unregisterNetworkCallback(wifiCallback); } catch (Exception ignored) {}
            writeSsidFile(null);
            HsConfig.setConnectedSince(svc, 0);
            cancelAlert();
        });
    }

    /** The service is closing. */
    void destroy() {
        stop("the service closed");
        io.shutdownNow();
    }

    /** A new hotspot was saved on the Hotspot tab (or the old app was uninstalled). */
    void settingsChanged() {
        safe("settings", () -> {
            netId = -1;
            if (!HsConfig.keeperWanted(svc)) {
                stop("no hotspot saved");
                setStatus("No hotspot saved: add it on the Hotspot tab");
                return;
            }
            if (!running) {
                start("hotspot saved on the Hotspot tab");
                return;
            }
            HsLog.log(svc, "New hotspot saved on the Hotspot tab: \"" + HsConfig.ssid(svc) + "\"");
            writeSsidFile(HsConfig.ssid(svc));
            wasOnHotspot = false;
            droppedAt = 0;
            HsConfig.setConnectedSince(svc, 0);
            if (isOnHotspot()) onHotspotConnected();
            else startBurst("new hotspot saved", 500);
        });
    }

    /** From the background helper every 15 s while the car isn't on the hotspot. */
    void kick() {
        safe("kick", () -> {
            if (!running || isOnHotspot()) return;
            long now = SystemClock.elapsedRealtime();
            if (now - lastKickLogAt > 5 * 60_000) {
                lastKickLogAt = now;
                HsLog.log(svc, "Woken by the background helper (car not on the hotspot)");
            }
            startChecking(0);
        });
    }

    /** "Pause for 30 min" switched on or off on the Hotspot tab. */
    void pauseChanged() {
        safe("pause", () -> {
            HsLog.log(svc, HsConfig.isPaused(svc) ? "Paused by the driver for 30 minutes (Wi-Fi left alone)"
                    : "Pause ended by the driver");
            if (running && !HsConfig.isPaused(svc) && !isOnHotspot()) startBurst("pause ended", 0);
        });
    }

    /**
     * The Hotspot tab's Apply: join the saved hotspot now.
     * Returns a short line for the screen. Main thread.
     */
    String applyNow(String from) {
        if (!HsConfig.hasHotspot(svc)) return "No hotspot saved";
        if (!running) start(from);
        if (!running) return "Not running";
        try {
            if (isOnHotspot()) {
                HsLog.log(svc, from + ": already on " + HsConfig.ssid(svc));
                return "Connected to " + HsConfig.ssid(svc);
            }
            if (HsConfig.isPaused(svc)) {
                HsConfig.setPauseUntil(svc, 0);
                HsLog.log(svc, from + ": pause ended");
            }
            startBurst(from, 0);
            if (isHotspotVisible() && !requestRunning && AdbSetup.wasAllowed(svc)) menuConnect();
            return "Joining " + HsConfig.ssid(svc) + "…";
        } catch (Exception e) {
            HsLog.problem(svc, from + " failed: " + e);
            return "Couldn't start joining";
        }
    }

    boolean running() { return running; }

    /** True if the car is on the saved hotspot right now (any thread). */
    boolean connected() {
        try {
            return running && isOnHotspot();
        } catch (Exception e) {
            return false;
        }
    }

    // ================================================================ Loops

    private final Runnable loop = new Runnable() {
        @Override
        public void run() {
            safe("check", () -> {
                if (!running) return;
                if (isOnHotspot()) {
                    onHotspotConnected();
                    return;
                }
                check();
                boolean burst = SystemClock.elapsedRealtime() < burstUntil;
                handler.postDelayed(loop, burst ? BURST_INTERVAL_MS : HsConfig.CHECK_INTERVAL_MS);
            });
        }
    };

    /** Keeps the iPhone from dropping the car for being idle. */
    private final Runnable keepAlive = new Runnable() {
        @Override
        public void run() {
            safe("keep-alive", () -> {
                if (!running) return;
                if (!isOnHotspot()) {
                    noteDrop(); // safety net: never sit idle if the car quietly left the hotspot
                    if (!checking) startBurst("no longer on the hotspot", 0, LOST_BURST_LENGTH_MS);
                    return;
                }
                if (noAddressCheck()) {
                    handler.postDelayed(keepAlive, HsConfig.KEEPALIVE_INTERVAL_MS);
                    return;
                }
                final Network n = wifiNetwork();
                if (n != null) {
                    try {
                        io.execute(() -> ping(n));
                    } catch (java.util.concurrent.RejectedExecutionException ignored) {
                        // closing
                    }
                }
                handler.postDelayed(keepAlive, HsConfig.KEEPALIVE_INTERVAL_MS);
            });
        }
    };

    private final BroadcastReceiver kick = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            safe("event", () -> {
                if (!running) return;
                String action = intent.getAction();
                if (WifiManager.SCAN_RESULTS_AVAILABLE_ACTION.equals(action)) {
                    if (checking) connectIfHotspotVisible();
                    return;
                }
                if (isOnHotspot()) return;
                if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(action)) {
                    startBurst("Bluetooth device connected", 2_000);
                } else if (Intent.ACTION_SCREEN_ON.equals(action) || Intent.ACTION_USER_PRESENT.equals(action)) {
                    startBurst("car screen on", 1_000);
                } else {
                    startChecking(1_000);
                }
            });
        }
    };

    private final ConnectivityManager.NetworkCallback wifiCallback = new ConnectivityManager.NetworkCallback() {
        @Override
        public void onAvailable(Network network) {
            handler.postDelayed(() -> safe("wifi up", () -> {
                if (!running) return;
                if (isOnHotspot()) onHotspotConnected();
                else HsLog.log(svc, "Wi-Fi connected, but not to the hotspot");
            }), 1_000);
        }

        @Override
        public void onLost(Network network) {
            // A short delay, so a quick hand-over between networks isn't counted.
            handler.postDelayed(() -> safe("wifi lost", () -> {
                if (!running || isOnHotspot()) return;
                noteDrop();
                startBurst("Wi-Fi connection lost", 0, LOST_BURST_LENGTH_MS);
            }), 1_500);
        }
    };

    private void startBurst(String reason, long delayMs) { startBurst(reason, delayMs, BURST_LENGTH_MS); }

    private void startBurst(String reason, long delayMs, long lengthMs) {
        burstUntil = SystemClock.elapsedRealtime() + lengthMs;
        lastVisible = null;
        HsLog.log(svc, "Fast search for " + (lengthMs / 60_000) + " min (" + reason + ")");
        startChecking(delayMs);
    }

    private void startChecking(long delayMs) {
        checking = true;
        handler.removeCallbacks(keepAlive);
        handler.removeCallbacks(loop);
        handler.postDelayed(loop, delayMs);
    }

    /** On the hotspot: stop checking and just keep it alive. */
    private void onHotspotConnected() {
        long nowC = SystemClock.elapsedRealtime();
        if (droppedAt != 0) {
            long sec = (nowC - droppedAt) / 1000;
            HsLog.log(svc, "Back on " + HsConfig.ssid(svc) + " " + dur(nowC - droppedAt) + " after the drop"
                    + (rejoinTries > 0 ? " (" + rejoinTries + " rejoin request" + (rejoinTries == 1 ? "" : "s") + " sent)" : ""));
            HsConfig.setRejoin(svc, sec);
        }
        droppedAt = 0;
        resetRejoin();
        if (!wasOnHotspot) {
            onHotspotSince = nowC;
            HsConfig.setConnectedSince(svc, System.currentTimeMillis());
            keepAliveFailing = false;
            HsConfig.setInternetOk(svc, true); // until the first keep-alive says otherwise
        }
        wasOnHotspot = true;
        noAddressSince = 0;
        rememberHotspotBssid();
        checking = false;
        burstUntil = 0;
        lastConnectAt = 0;
        inRangeSince = 0;
        menuTries = 0;
        lastSupState = null;
        handler.removeCallbacks(loop);
        handler.removeCallbacks(keepAlive);
        handler.postDelayed(keepAlive, HsConfig.KEEPALIVE_INTERVAL_MS);
        setStatus("Connected to " + HsConfig.ssid(svc));
    }

    /** One round of the search loop. */
    private void check() {
        if (HsConfig.isPaused(svc)) {
            wasPaused = true;
            String until = new java.text.SimpleDateFormat("HH:mm", java.util.Locale.US)
                    .format(new java.util.Date(HsConfig.pauseUntil(svc)));
            setStatus("Paused until " + until + " (Wi-Fi left alone)");
            return;
        }
        if (wasPaused) {
            wasPaused = false;
            startBurst("pause ended", 0);
            return;
        }
        if (!locationOn()) {
            if (!warnedLocationOff) {
                warnedLocationOff = true;
                HsLog.problem(svc, "Location is off in the car's settings, so Android hides Wi-Fi networks from "
                        + "apps: Hotspot Keeper can't see the hotspot (turn Location on)");
            }
            setStatus("Location is off in the car's settings: turn it on");
        } else {
            warnedLocationOff = false;
        }
        if (!wifi.isWifiEnabled()) {
            boolean ok = wifi.setWifiEnabled(true);
            lastWifiOnAt = SystemClock.elapsedRealtime();
            setStatus("Turning Wi-Fi on (" + (ok ? "ok" : "refused") + ")");
            return; // continue on the next round, once Wi-Fi is up
        }
        int id = ensureNetwork();
        if (id == -1 && !AdbSetup.wasAllowed(svc)) {
            setStatus("Could not save " + HsConfig.ssid(svc) + ": tap Grant access on the System tab");
            return;
        }

        boolean scanStarted = wifi.startScan();
        boolean visible = isHotspotVisible();
        // Right after a drop the car's last search results still list the hotspot for a while:
        // only a sighting newer than the drop counts (else the quick rejoin would be skipped).
        if (droppedAt != 0 && !seenSinceDrop) visible = isHotspotVisibleSince(droppedAt);
        long nowMs = SystemClock.elapsedRealtime();
        if (nowMs - lastHeartbeatAt >= 60_000) {
            lastHeartbeatAt = nowMs;
            int seen = -1;
            try {
                List<ScanResult> rs = wifi.getScanResults();
                seen = rs == null ? 0 : rs.size();
            } catch (SecurityException ignored) {}
            HsLog.log(svc, "Heartbeat: searching (scan " + (scanStarted ? "ok" : "refused") + ", "
                    + seen + " networks seen, hotspot " + (visible ? "visible" : "not seen") + ")");
        }
        if (lastVisible == null || visible != lastVisible) {
            lastVisible = visible;
            HsLog.log(svc, visible ? HsConfig.ssid(svc) + " is in range"
                    : HsConfig.ssid(svc) + " not seen (scan " + (scanStarted ? "ok" : "refused") + ")");
        }
        if (!isWifiConnected()) {
            WifiInfo wi = wifi.getConnectionInfo();
            SupplicantState st = wi == null ? null : wi.getSupplicantState();
            if (st != lastSupState) {
                lastSupState = st;
                HsLog.log(svc, "Wi-Fi state: " + st);
            }
        }
        if (visible) {
            lastSeenAt = nowMs;
            if (inRangeSince == 0) inRangeSince = nowMs;
        } else if (nowMs - lastSeenAt > SEEN_GRACE_MS) {
            inRangeSince = 0; // only after it's been gone a while (it flickers)
        }
        boolean inRange = inRangeSince != 0;
        if (visible && droppedAt != 0 && !seenSinceDrop) {
            seenSinceDrop = true;
            HsLog.log(svc, rejoinTries > 0
                    ? "Found " + HsConfig.ssid(svc) + " during the quick rejoin, " + dur(nowMs - droppedAt) + " after the drop"
                    : HsConfig.ssid(svc) + " visible again " + dur(nowMs - droppedAt) + " after the drop");
        }
        // After a drop, while the hotspot hasn't shown up again: keep asking the car to join it.
        if (!isWifiConnected() && !inRange && quickRejoin(nowMs)) return;
        // Main way of joining: the fresh connect request.
        if (!isWifiConnected() && inRange && !requestRunning && AdbSetup.wasAllowed(svc)
                && nowMs - inRangeSince >= MENU_CONNECT_AFTER_MS
                && nowMs - lastMenuConnectAt >= MENU_CONNECT_EVERY_MS) {
            menuConnect();
            return;
        }
        if (isConnecting()) {
            setStatus("Connecting to " + HsConfig.ssid(svc) + "…");
            return;
        }
        if (!isWifiConnected()) {
            if (!AdbSetup.wasAllowed(svc)) {
                setStatus("Waiting for Android to join " + HsConfig.ssid(svc) + " (tap Grant access)");
            } else if (inRange) {
                setStatus("Hotspot in range, joining it");
            } else if (droppedAt != 0 && (beaconLogged || rejoinTries >= 2)) {
                setStatus(dropLostData
                        ? "Phone lost mobile data: switch its hotspot off and on"
                        : HsConfig.ssid(svc) + " not answering: switch the phone's hotspot off and on");
                showNotAnsweringAlert();
            } else {
                setStatus("Searching for " + HsConfig.ssid(svc));
            }
        } else if (!connectIfHotspotVisible()) {
            setStatus("On another Wi-Fi, waiting for " + HsConfig.ssid(svc));
        }
    }

    /** Car on ANOTHER Wi-Fi and the hotspot in range: switch to it with a fresh request. */
    private boolean connectIfHotspotVisible() {
        if (!running || HsConfig.isPaused(svc)) return false;
        if (!isWifiConnected() || isOnHotspot() || isConnecting()) return false;
        if (!isHotspotVisible()) return false;
        if (inRangeSince == 0 || SystemClock.elapsedRealtime() - inRangeSince < SWITCH_WAIT_MS) return false;
        if (requestRunning) return true;
        if (!AdbSetup.wasAllowed(svc)) {
            setStatus("On another Wi-Fi: tap Grant access so Hotspot Keeper can switch");
            return true;
        }
        lastConnectAt = SystemClock.elapsedRealtime();
        WifiInfo wi = wifi.getConnectionInfo();
        sendFreshRequest("Hotspot in range while on another network (" + (wi == null ? "?" : wi.getSSID())
                + "): switching to it", "Switching to " + HsConfig.ssid(svc) + "…", false);
        return true;
    }

    /** Car not on any Wi-Fi and the hotspot in range: the main way of joining. */
    private void menuConnect() {
        lastMenuConnectAt = SystemClock.elapsedRealtime();
        menuTries++;
        sendFreshRequest("Hotspot in range, car not on Wi-Fi: re-saving it fresh and sending the car's own "
                + "connect request (try " + menuTries + ")", "Joining " + HsConfig.ssid(svc) + "…", false);
    }

    private void sendFreshRequest(String logLine, String status, boolean hidden) {
        requestRunning = true;
        HsLog.log(svc, logLine);
        setStatus(status);
        final long sentAt = SystemClock.elapsedRealtime();
        AdbSetup.connectViaShell(svc, HsConfig.ssid(svc), HsConfig.password(svc), hidden,
                out -> handler.post(() -> safe("connect result", () -> {
                    requestRunning = false;
                    netId = -1; // the saved network now has a new id
                    String r = out.trim().replace("\n", " | ");
                    boolean problem = r.startsWith("not possible") || r.startsWith("failed")
                            || r.contains("Connection failed");
                    String line = "Connect request result (" + ((SystemClock.elapsedRealtime() - sentAt) / 1000)
                            + " s): " + r;
                    if (r.startsWith("not possible")) {
                        // e.g. car debugging off: say so once, not every 30 s
                        long now = SystemClock.elapsedRealtime();
                        if (r.equals(lastNotPossible) && now - lastNotPossibleAt < 10 * 60_000) return;
                        lastNotPossible = r;
                        lastNotPossibleAt = now;
                    } else {
                        lastNotPossible = null;
                    }
                    if (problem) HsLog.problem(svc, line);
                    else HsLog.log(svc, line);
                })));
    }

    // ================================================================ Drops

    /** The car left the hotspot. Counts as a drop only while driving (not at switch-off). */
    private void noteDrop() {
        if (!wasOnHotspot) return;
        wasOnHotspot = false;
        HsConfig.setConnectedSince(svc, 0);
        long now = SystemClock.elapsedRealtime();
        boolean justWoke = lastWifiOnAt != 0 && now - lastWifiOnAt < 60_000;
        if (justWoke || !wifi.isWifiEnabled() || now - onHotspotSince < 20_000) return;
        droppedAt = now;
        resetRejoin();
        dropLostData = keepAliveFailing;
        String cause = keepAliveFailing ? "Phone lost mobile data" : "Signal drop";
        HsConfig.addDrop(svc, System.currentTimeMillis(), cause);
        HsLog.log(svc, "Hotspot disappeared after " + dur(now - onHotspotSince) + " on it (" + cause.toLowerCase(java.util.Locale.US) + "?)");
    }

    private void resetRejoin() {
        seenSinceDrop = false;
        rejoinTries = 0;
        rejoinLogged = false;
        beaconLogged = false;
        cancelAlert();
    }

    /**
     * After a drop, while the hotspot isn't seen: ask the car to join it every 30 s for up to
     * 10 minutes (saved as hidden where the car allows that, so it calls out the name).
     * Returns true if a request was sent this round.
     */
    private boolean quickRejoin(long nowMs) {
        if (droppedAt == 0 || seenSinceDrop) return false;
        long since = nowMs - droppedAt;
        if (since > QUICK_REJOIN_MS + 5 * 60_000) { // the car slept in between: old news
            droppedAt = 0;
            resetRejoin();
            return false;
        }
        if (since > QUICK_REJOIN_MS) {
            HsLog.log(svc, "Quick rejoin ended after " + dur(QUICK_REJOIN_MS) + ": " + HsConfig.ssid(svc)
                    + " not found (the iPhone's hotspot is probably off)");
            droppedAt = 0;
            resetRejoin();
            return false;
        }
        logHiddenBeacon();
        if (since < QUICK_REJOIN_AFTER_MS || requestRunning || !AdbSetup.wasAllowed(svc)
                || nowMs - lastMenuConnectAt < MENU_CONNECT_EVERY_MS) {
            return false;
        }
        if (!rejoinLogged) {
            rejoinLogged = true;
            HsLog.log(svc, "Quick rejoin started: asking the car to join " + HsConfig.ssid(svc)
                    + " every 30 s for up to " + dur(QUICK_REJOIN_MS - since));
        }
        lastMenuConnectAt = nowMs;
        rejoinTries++;
        boolean hidden = !AdbSetup.hiddenUnsupported;
        sendFreshRequest("Hotspot not seen since the drop: asking the car to join it" + (hidden ? " (as hidden)" : "")
                + " (try " + rejoinTries + ")", "Rejoining " + HsConfig.ssid(svc) + "…", hidden);
        return true;
    }

    private void rememberHotspotBssid() {
        try {
            WifiInfo wi = wifi.getConnectionInfo();
            String b = wi == null ? null : wi.getBSSID();
            if (b != null && !b.startsWith("02:00:00") && !b.equals("00:00:00:00:00:00")) {
                svc.getSharedPreferences("config", Context.MODE_PRIVATE).edit().putString("bssid", b).apply();
            }
        } catch (Exception ignored) {}
    }

    /** Logs (once per drop) if the hotspot is on but hidden: its BSSID seen without a name. */
    private void logHiddenBeacon() {
        if (beaconLogged) return;
        String b = svc.getSharedPreferences("config", Context.MODE_PRIVATE).getString("bssid", null);
        if (b == null) return;
        try {
            List<ScanResult> rs = wifi.getScanResults();
            if (rs == null) return;
            for (ScanResult r : rs) {
                if (b.equalsIgnoreCase(r.BSSID) && (r.SSID == null || r.SSID.isEmpty())) {
                    beaconLogged = true;
                    HsLog.log(svc, "Hotspot on but hidden (seen without its name, signal " + r.level + " dBm)");
                    return;
                }
            }
        } catch (SecurityException ignored) {}
    }

    /** On the hotspot with no internet address for 30 s: re-save it and join again. */
    private boolean noAddressCheck() {
        WifiInfo wi = wifi.getConnectionInfo();
        long now = SystemClock.elapsedRealtime();
        if (wi == null || wi.getIpAddress() != 0) {
            noAddressSince = 0;
            return false;
        }
        if (noAddressSince == 0) {
            noAddressSince = now;
            return false;
        }
        if (now - noAddressSince < NO_ADDRESS_MS || requestRunning || !AdbSetup.wasAllowed(svc)
                || HsConfig.isPaused(svc)) {
            return false;
        }
        noAddressSince = 0;
        lastMenuConnectAt = now;
        sendFreshRequest("On " + HsConfig.ssid(svc) + " but no internet address for " + dur(NO_ADDRESS_MS)
                + ": re-saving it and joining again", "Rejoining " + HsConfig.ssid(svc) + " (no address)…", false);
        return true;
    }

    private void showNotAnsweringAlert() {
        if (alertShown) return;
        alertShown = true;
        try {
            Intent open = new Intent(svc, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    .putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_HOTSPOT);
            PendingIntent pi = PendingIntent.getActivity(svc, 2, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            String title = dropLostData ? "Phone lost mobile data" : HsConfig.ssid(svc) + " not answering";
            String text = dropLostData
                    ? "Its hotspot may stay hidden until it's switched off and on. Switch the phone's hotspot off and on."
                    : "Switch the phone's hotspot off and on.";
            Notification n = new Notification.Builder(svc, ALERT_CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setCategory(Notification.CATEGORY_STATUS)
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .setTimeoutAfter(5 * 60_000)
                    .build();
            svc.getSystemService(NotificationManager.class).notify(ALERT_ID, n);
            HsLog.log(svc, "Pop-up shown on the car screen: " + (dropLostData ? "phone lost mobile data" : "hotspot not answering"));
        } catch (Exception e) {
            HsLog.warn(svc, "couldn't show the pop-up: " + e);
        }
    }

    private void cancelAlert() {
        if (!alertShown) return;
        alertShown = false;
        try {
            svc.getSystemService(NotificationManager.class).cancel(ALERT_ID);
        } catch (Exception ignored) {}
    }

    // ================================================================ Wi-Fi helpers

    /** Adds (or finds) the hotspot network and returns its id, or -1. */
    private int ensureNetwork() {
        if (netId != -1) return netId;
        String ssid = HsConfig.ssid(svc);
        String pass = HsConfig.password(svc);
        WifiConfiguration c = new WifiConfiguration();
        c.SSID = quote(ssid);
        if (pass.isEmpty()) {
            c.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE);
        } else {
            c.preSharedKey = quote(pass);
            c.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_PSK);
        }
        String previous = HsConfig.addedSsid(svc);
        if (previous != null && !previous.equals(ssid)) {
            int oldId = findSaved(quote(previous));
            if (oldId != -1) {
                boolean removed = wifi.removeNetwork(oldId);
                HsLog.log(svc, "Hotspot changed: removed the old network \"" + previous + "\": " + removed);
            }
        }
        int id = wifi.addNetwork(c);
        if (id == -1) id = findSaved(quote(ssid)); // e.g. saved earlier by someone else
        if (id != -1) HsConfig.setAddedSsid(svc, ssid);
        netId = id;
        return id;
    }

    private int findSaved(String quotedSsid) {
        try {
            List<WifiConfiguration> list = wifi.getConfiguredNetworks();
            if (list != null) {
                for (WifiConfiguration w : list) {
                    if (quotedSsid.equals(w.SSID)) return w.networkId;
                }
            }
        } catch (SecurityException e) {
            warnNoLocation();
        }
        return -1;
    }

    private boolean isHotspotVisible() {
        return isHotspotVisibleSince(-1);
    }

    /** True if the hotspot is in search results found at or after sinceMs (elapsedRealtime; -1 = any). */
    private boolean isHotspotVisibleSince(long sinceMs) {
        try {
            List<ScanResult> results = wifi.getScanResults();
            if (results == null) return false;
            String ssid = HsConfig.ssid(svc);
            for (ScanResult r : results) {
                if (ssid.equals(r.SSID) && (sinceMs < 0 || r.timestamp / 1000 >= sinceMs)) return true;
            }
        } catch (SecurityException e) {
            warnNoLocation();
        }
        return false;
    }

    private Network wifiNetwork() {
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities nc = cm.getNetworkCapabilities(n);
            if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return n;
        }
        return null;
    }

    /** A tiny request over the hotspot (about 1 KB). Reaches the iPhone even without mobile data. */
    private void ping(Network n) {
        HttpURLConnection conn = null;
        String problem = null;
        try {
            conn = (HttpURLConnection) n.openConnection(new URL("http://connectivitycheck.gstatic.com/generate_204"));
            conn.setConnectTimeout(5_000);
            conn.setReadTimeout(5_000);
            conn.setUseCaches(false);
            conn.setInstanceFollowRedirects(false);
            int code = conn.getResponseCode();
            if (code != 204) problem = "unexpected answer " + code;
        } catch (Exception e) {
            problem = e.getClass().getSimpleName() + ": " + e.getMessage();
        } finally {
            if (conn != null) conn.disconnect();
        }
        if (problem != null && !keepAliveFailing) {
            keepAliveFailing = true;
            HsConfig.setInternetOk(svc, false);
            HsLog.log(svc, "Hotspot has no internet right now (keep-alive: " + problem + ")");
        } else if (problem == null && keepAliveFailing) {
            keepAliveFailing = false;
            HsConfig.setInternetOk(svc, true);
            HsLog.log(svc, "Hotspot internet is back");
        } else if (problem == null) {
            HsConfig.setInternetOk(svc, true);
        }
    }

    private void warnNoLocation() {
        if (warnedNoLocation) return;
        warnedNoLocation = true;
        HsLog.problem(svc, "no location permission, so Hotspot Keeper can't see Wi-Fi search results: "
                + "tap Grant access on the System tab");
    }

    /** Android only shows Wi-Fi search results to apps while Location is on. */
    private boolean locationOn() {
        try {
            android.location.LocationManager lm = (android.location.LocationManager)
                    svc.getSystemService(Context.LOCATION_SERVICE);
            return lm == null || lm.isLocationEnabled();
        } catch (Exception e) {
            return true;
        }
    }

    private boolean isWifiConnected() {
        return wifiNetwork() != null;
    }

    private boolean isOnHotspot() {
        if (wifi == null || cm == null || !isWifiConnected()) return false;
        WifiInfo info = wifi.getConnectionInfo();
        if (info == null) return false;
        if (netId != -1 && info.getNetworkId() == netId) return true;
        String current = info.getSSID(); // e.g. "\"My iPhone\""
        if (quote(HsConfig.ssid(svc)).equals(current)) return true;
        // Android hides the name when location is off: then treat it as the hotspot, so a
        // working connection is never dropped for nothing.
        return info.getNetworkId() == -1 && "<unknown ssid>".equals(current);
    }

    private boolean isConnecting() {
        if (lastConnectAt != 0 && SystemClock.elapsedRealtime() - lastConnectAt < CONNECT_GRACE_MS) return true;
        WifiInfo info = wifi.getConnectionInfo();
        if (info == null) return false;
        SupplicantState s = info.getSupplicantState();
        if (s == SupplicantState.COMPLETED && !isWifiConnected()) return true; // getting an address
        return s == SupplicantState.AUTHENTICATING || s == SupplicantState.ASSOCIATING
                || s == SupplicantState.ASSOCIATED || s == SupplicantState.FOUR_WAY_HANDSHAKE
                || s == SupplicantState.GROUP_HANDSHAKE;
    }

    // ================================================================ Small helpers

    private void setStatus(String status) {
        if (status.equals(lastStatus)) return;
        lastStatus = status;
        HsLog.log(svc, "Status: " + status);
        HsConfig.saveStatus(svc, status);
    }

    /** Writes (or removes, for null) the hotspot name for the background helper. */
    private void writeSsidFile(String ssid) {
        try {
            File dir = svc.getExternalFilesDir(null);
            if (dir == null) return;
            File f = new File(dir, SSID_FILE);
            if (ssid == null) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
                return;
            }
            try (FileOutputStream os = new FileOutputStream(f)) {
                os.write(ssid.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            //noinspection ResultOfMethodCallIgnored
            f.setReadable(true, false);
        } catch (Exception e) {
            HsLog.warn(svc, "couldn't write the hotspot name for the background helper: " + e);
        }
    }

    /** Runs keeper code so that a bug in it is logged and never takes the rest of the app down. */
    private void safe(String where, Runnable r) {
        try {
            r.run();
        } catch (Throwable e) {
            java.io.StringWriter sw = new java.io.StringWriter();
            e.printStackTrace(new java.io.PrintWriter(sw));
            String trace = sw.toString();
            if (trace.length() > 1_500) trace = trace.substring(0, 1_500);
            HsLog.problem(svc, "internal error (" + where + "): " + trace.replace("\n", " | "));
        }
    }

    private static String quote(String s) {
        return "\"" + s + "\"";
    }

    /** "45 s", "2 min 10 s", "1 h 5 min". */
    static String dur(long ms) {
        long s = Math.max(0, ms / 1000);
        if (s < 60) return s + " s";
        long m = s / 60;
        if (m < 60) return m + " min" + (s % 60 == 0 ? "" : " " + (s % 60) + " s");
        return (m / 60) + " h" + (m % 60 == 0 ? "" : " " + (m % 60) + " min");
    }
}
