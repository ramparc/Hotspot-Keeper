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
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Foreground service that keeps the car on the phone hotspot.
 *
 * Starts when the car boots (or is brought back by the background helper). Until the
 * car is connected to the hotspot it repeats every 5-15 s:
 *  1. turn Wi-Fi on if it is off
 *  2. ask Wi-Fi to search for networks
 *  3. once the hotspot has been in range for 10 s, send a "fresh" connect request over
 *     the car's own debugging: delete the saved hotspot, re-save it and connect (the
 *     same as re-entering the password in the car's Wi-Fi menu). Repeated every 30 s.
 *     Works whether the car is on no Wi-Fi or on another network.
 * The app never switches Wi-Fi off and on (that disconnected Apple CarPlay).
 * Once connected to the hotspot it stops checking and only listens, but sends a
 * tiny keep-alive request every 30 s: iPhones drop non-Apple devices after 90 s
 * without traffic (for example during a phone call). Checking
 * restarts the moment the hotspot connection drops, the screen turns on, a
 * Bluetooth device connects (your phone, which turns the hotspot on), or Wi-Fi
 * is switched on/off.
 */
public class KeeperService extends Service {
    static final String TAG = "HotspotKeeper";
    static final String EXTRA_RESET = "reset";
    /** Sent every 15 s by the background helper while the car isn't on any Wi-Fi. */
    static final String EXTRA_KICK = "kick";
    private long lastKickLogAt = 0;
    private long lastHeartbeatAt = 0;
    /** Sent by the app screen when the hotspot priority switch changes. */
    static final String EXTRA_PRIORITY_CHANGED = "priorityChanged";
    /** Sent by the app screen when pause is switched on or off. */
    static final String EXTRA_PAUSE_CHANGED = "pauseChanged";
    private boolean wasPaused = false;
    private static final String CHANNEL_ID = "keeper";
    private static final int NOTIF_ID = 1;
    /** Pop-up banner on the car screen (2.3): "hotspot not answering". */
    private static final String ALERT_CHANNEL_ID = "alerts";
    private static final int ALERT_ID = 2;

    private Handler handler;
    private WifiManager wifi;
    private ConnectivityManager cm;
    private int netId = -1;
    private boolean checking = false;
    private String lastStatus = "";
    private String helperWarning = null;   // shown under the status when not null
    /** Until this time (elapsedRealtime), search every BURST_INTERVAL_MS instead of 15 s. */
    private long burstUntil = 0;
    private static final long BURST_INTERVAL_MS = 5_000;
    private static final long BURST_LENGTH_MS = 2 * 60_000;
    private Boolean lastVisible = null;    // for logging changes only
    /**
     * After a switch request (car on another network), wait this long before asking
     * again, so a join that is under way can finish.
     */
    private static final long CONNECT_GRACE_MS = 60_000;
    private long inRangeSince = 0;
    /** The hotspot counts as "in range" if it was seen within this time (it flickers). */
    private static final long SEEN_GRACE_MS = 20_000;
    /**
     * When the car isn't on any Wi-Fi and the hotspot is in range, send the car's own
     * fresh connect request after this long, and repeat it every MENU_CONNECT_EVERY_MS
     * while still needed. On this car Android doesn't reliably join by itself, and after a
     * quick restart it hangs on the saved network; the fresh request gets past both.
     */
    private static final long MENU_CONNECT_AFTER_MS = 10_000;
    private static final long MENU_CONNECT_EVERY_MS = 30_000;
    private long lastSeenAt = 0;
    private long lastMenuConnectAt = 0;
    /** Connect requests sent since the car was last on the hotspot. */
    private int menuTries = 0;
    private long lastDebugCheckAt = 0;
    /**
     * When the car is on another network, wait this long after the hotspot first shows
     * up before switching, so a hotspot that has only just come on is ready.
     */
    private static final long SWITCH_WAIT_MS = 8_000;
    /** True while a connect request is running (it takes about 15 s incl. the log read). */
    private boolean requestRunning = false;
    private SupplicantState lastSupState = null;   // for logging changes only
    /** After a Wi-Fi drop (e.g. the hotspot went off during a call) search fast for longer. */
    private static final long LOST_BURST_LENGTH_MS = 20 * 60_000;
    /**
     * After the car loses the hotspot while driving (call, signal drop), search for it as a
     * hidden network for this long: an iPhone can switch its hotspot back on but stop
     * advertising it before the car sees it.
     */
    private static final long HIDDEN_SEARCH_MS = 10 * 60_000;
    /** Give the normal search this long after a drop before calling out the name. */
    private static final long HIDDEN_SEARCH_AFTER_MS = 20_000;
    /** On the hotspot but no internet address for this long: re-save it and join again. */
    private static final long NO_ADDRESS_MS = 30_000;
    private long lastConnectAt = 0;
    /** For logging keep-alive problems once, not every 30 s. */
    private volatile boolean keepAliveFailing = false;
    private boolean warnedNoLocation = false;
    private boolean warnedThisStart = false;
    private Boolean lastFastSearch = null;
    private boolean startedOnce = false;
    /** Drop tracking (2.3): when the car lost the hotspot while driving, else 0. */
    private boolean wasOnHotspot = false;
    private long onHotspotSince = 0;
    private long droppedAt = 0;
    private boolean seenSinceDrop = false;
    private int hiddenTries = 0;
    private boolean hiddenStartLogged = false;
    private boolean hiddenBeaconLogged = false;
    private boolean alertShown = false;
    private long lastWifiOnAt = 0;
    private long noAddressSince = 0;
    /** When the car was last seen on no Wi-Fi at all (0 while on Wi-Fi). */
    private long offWifiSince = 0;
    /** Priority OFF: how long the car must be on no Wi-Fi before the app joins the hotspot. */
    private static final long PRIORITY_OFF_JOIN_WAIT_MS = 30_000;

    /**
     * Every minute, all the time: if the helper isn't running (e.g. after a full restart),
     * check debugging and start it again (then retrying every 15 s until it runs).
     */
    private int helperFails = 0;
    private final Runnable helperMonitor = new Runnable() {
        @Override
        public void run() {
            if (HelperScript.isAlive(KeeperService.this)) {
                helperFails = 0;
                setHelperWarning(null);
                handler.postDelayed(this, 60_000);
                return; // running: check again in a minute
            }
            // Not running: retry every 15 s (debugging needs a few seconds to come up
            // after a full restart switched it off).
            handler.postDelayed(this, 15_000);
            if (helperFails == 0) {
                HkLog.log(KeeperService.this, "Background helper not running: starting it");
            }
            // After a full restart the car may have switched debugging off. Switch it
            // back on (same permission ADB Keeper uses), so the helper can be restarted.
            AdbSetup.ensureDebuggingOn(KeeperService.this);
            AdbSetup.startHelperQuietly(KeeperService.this,
                    result -> handler.post(() -> onHelperResult(result)));
        }
    };
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    /** Keeps the iPhone from dropping the car for being idle. */
    private final Runnable keepAlive = new Runnable() {
        @Override
        public void run() {
            if (!isOnHotspot()) {
                // Safety net: never sit idle if the car has quietly left the hotspot.
                noteDrop();
                if (!checking) startBurst("no longer on the hotspot", 0, LOST_BURST_LENGTH_MS);
                return;
            }
            // On the hotspot but no internet address (the iPhone didn't hand one out):
            // re-save it fresh and join again.
            if (noAddressCheck()) {
                handler.postDelayed(this, Config.KEEPALIVE_INTERVAL_MS);
                return;
            }
            final Network n = wifiNetwork();
            if (n != null) io.execute(() -> ping(KeeperService.this, n));
            // Keep the car's debugging on while connected too: the car switches wireless
            // debugging off after network changes and restarts (needed for atvTools and
            // for the app's own connect requests next time).
            long now = SystemClock.elapsedRealtime();
            if (now - lastDebugCheckAt >= 60_000) {
                lastDebugCheckAt = now;
                AdbSetup.ensureDebuggingOn(KeeperService.this);
            }
            handler.postDelayed(this, Config.KEEPALIVE_INTERVAL_MS);
        }
    };

    /** The 10-second loop. Runs only while the car is not on the hotspot. */
    private final Runnable loop = new Runnable() {
        @Override
        public void run() {
            if (isOnHotspot()) {
                onHotspotConnected();
                return;
            }
            check();
            boolean burst = SystemClock.elapsedRealtime() < burstUntil;
            handler.postDelayed(this, burst ? BURST_INTERVAL_MS : Config.CHECK_INTERVAL_MS);
        }
    };

    /** Events that should start checking straight away. */
    private final BroadcastReceiver kick = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            Log.d(TAG, "Event: " + action);
            if (WifiManager.SCAN_RESULTS_AVAILABLE_ACTION.equals(action)) {
                // Fresh search results: connect now if the hotspot just appeared.
                if (checking) connectIfHotspotVisible();
                return;
            }
            if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(action)) {
                // Your phone connecting again means a new drive: hotspot priority back on.
                if (Config.resetPriorityForNewDrive(context, "phone connected over Bluetooth: new drive")) {
                    if (!isOnHotspot()) startBurst("hotspot priority back on", 1_000);
                    return;
                }
            }
            if (isOnHotspot()) return;
            if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(action)) {
                // Your phone just connected: its hotspot is about to come on.
                startBurst("Bluetooth device connected", 2_000);
            } else if (Intent.ACTION_SCREEN_ON.equals(action)
                    || Intent.ACTION_USER_PRESENT.equals(action)) {
                startBurst("car screen on", 1_000);
            } else {
                startChecking(1_000);
            }
        }
    };

    /** Android tells us the moment a Wi-Fi network connects or drops. */
    private final ConnectivityManager.NetworkCallback wifiCallback =
            new ConnectivityManager.NetworkCallback() {
        @Override
        public void onAvailable(Network network) {
            handler.postDelayed(() -> {
                if (isOnHotspot()) onHotspotConnected();
                else HkLog.log(KeeperService.this, "Wi-Fi connected, but not to the hotspot");
            }, 1_000);
        }

        @Override
        public void onLost(Network network) {
            // Short delay so a quick hand-over between networks isn't counted.
            handler.postDelayed(() -> {
                if (!isOnHotspot()) {
                    noteDrop();
                    startBurst("Wi-Fi connection lost", 0, LOST_BURST_LENGTH_MS);
                }
            }, 1_500);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        installCrashLogger(getApplicationContext());
        handler = new Handler(Looper.getMainLooper());
        HkLog.log(this, "Service started: Hotspot Keeper " + appVersion()
                + " (hotspot \"" + Config.ssid(this) + "\", "
                + (Config.password(this).isEmpty() ? "no password" : "password saved") + ")");
        HelperScript.export(this); // keep the helper script up to date for atvTools/ADB
        wifi = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);

        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(
                CHANNEL_ID, "Hotspot Keeper", NotificationManager.IMPORTANCE_MIN));
        NotificationChannel alerts = new NotificationChannel(ALERT_CHANNEL_ID,
                "Hotspot alerts", NotificationManager.IMPORTANCE_HIGH);
        alerts.setDescription("Pops up when the iPhone's hotspot is on but not answering");
        alerts.setSound(null, null);      // silent: don't cut into music or CarPlay audio
        alerts.enableVibration(false);
        nm.createNotificationChannel(alerts);
        startForeground(NOTIF_ID, buildNotification("Starting"));

        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_USER_PRESENT);
        f.addAction(WifiManager.WIFI_STATE_CHANGED_ACTION);
        f.addAction(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
        f.addAction(BluetoothDevice.ACTION_ACL_CONNECTED); // phone joins over Bluetooth
        registerReceiver(kick, f);

        cm.registerNetworkCallback(new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build(), wifiCallback);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        HelperScript.writeSsid(this); // the helper reads it to know the hotspot's name
        // A wake-up from the helper only needs a quick check, unless it is what started the
        // service (then do the full start below, so the helper monitor etc. also run).
        if (startedOnce && intent != null && intent.getBooleanExtra(EXTRA_KICK, false)) {
            // Woken by the helper: just check right now (what opening the app used to do).
            if (!isOnHotspot()) {
                long now = SystemClock.elapsedRealtime();
                if (now - lastKickLogAt > 5 * 60_000) {
                    lastKickLogAt = now;
                    HkLog.log(this, "Woken by the background helper (car not on Wi-Fi)");
                }
                startChecking(0);
            }
            return START_STICKY;
        }
        startedOnce = true;
        if (intent != null && intent.getBooleanExtra(EXTRA_PRIORITY_CHANGED, false)) {
            HkLog.log(this, Config.priorityOn(this)
                    ? "Hotspot priority switched ON by the driver"
                    : "Hotspot priority switched OFF by the driver (until the next drive)");
        }
        if (intent != null && intent.getBooleanExtra(EXTRA_PAUSE_CHANGED, false)) {
            HkLog.log(this, Config.isPaused(this)
                    ? "Paused by the driver for 30 minutes" : "Pause ended by the driver");
        }
        if (intent != null && intent.getBooleanExtra(EXTRA_RESET, false)) {
            HkLog.log(this, "Settings saved in the app: hotspot \"" + Config.ssid(this) + "\"");
            netId = -1;
        }
        // Switch off Android's Wi-Fi search limit (needs the one-time ADB grant).
        boolean fast = Config.disableScanThrottle(this);
        if (lastFastSearch == null || lastFastSearch != fast) { // null-safe: first start
            lastFastSearch = fast;
            HkLog.log(this, "Fast search (Android's search limit off): " + (fast ? "ON" : "OFF, permission missing"));
        }

        // After a full system restart the helper is gone: check car debugging and bring
        // the helper back quietly (never shows a dialog). The hotspot part below works
        // either way.
        warnedThisStart = false;
        handler.removeCallbacks(helperMonitor);
        handler.post(helperMonitor);

        try {
            if (wifi.isWifiEnabled()) ensureNetwork();
        } catch (Exception e) {
            HkLog.log(this, "Could not save the hotspot network yet: " + e);
        }
        if (isOnHotspot()) {
            onHotspotConnected();
        } else {
            startBurst("app started", 1_000);
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        HkLog.log(this, "Service stopped");
        handler.removeCallbacksAndMessages(null);
        try { unregisterReceiver(kick); } catch (Exception ignored) {}
        try { cm.unregisterNetworkCallback(wifiCallback); } catch (Exception ignored) {}
        io.shutdownNow();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    /**
     * Searches every 5 s for the next 2 minutes. Used when the car starts, the screen
     * comes on, or your phone connects over Bluetooth: an iPhone only shows its hotspot
     * for about 90 s after it's switched on in the background, so the car has to catch it.
     */
    private void startBurst(String reason, long delayMs) {
        startBurst(reason, delayMs, BURST_LENGTH_MS);
    }

    private void startBurst(String reason, long delayMs, long lengthMs) {
        burstUntil = SystemClock.elapsedRealtime() + lengthMs;
        lastVisible = null;
        HkLog.log(this, "Fast search for " + (lengthMs / 60_000) + " min (" + reason + ")");
        startChecking(delayMs);
    }

    private void startChecking(long delayMs) {
        checking = true;
        handler.removeCallbacks(keepAlive);
        handler.removeCallbacks(loop);
        handler.postDelayed(loop, delayMs);
    }

    /** On the hotspot: stop checking and just wait. */
    private void onHotspotConnected() {
        long nowC = SystemClock.elapsedRealtime();
        if (droppedAt != 0) {
            HkLog.log(this, "Back on " + Config.ssid(this) + " " + dur(nowC - droppedAt)
                    + " after the drop" + (hiddenTries > 0 ? " (" + hiddenTries
                    + " hidden-search request" + (hiddenTries == 1 ? "" : "s") + " sent)" : ""));
        }
        droppedAt = 0;
        resetHiddenSearch();
        if (!wasOnHotspot) onHotspotSince = nowC;
        wasOnHotspot = true;
        noAddressSince = 0;
        rememberHotspotBssid();
        checking = false;
        burstUntil = 0;
        lastConnectAt = 0;
        inRangeSince = 0;
        menuTries = 0;
        lastSupState = null;
        // Joining a network can switch wireless debugging off; check again in ~10 s.
        lastDebugCheckAt = SystemClock.elapsedRealtime() - 50_000;
        handler.removeCallbacks(loop);
        handler.removeCallbacks(keepAlive);
        handler.postDelayed(keepAlive, Config.KEEPALIVE_INTERVAL_MS);
        setStatus("Connected to " + Config.ssid(this));
    }

    /** One round of the 10-second loop. */
    private void check() {
        // Paused from the app screen: leave Wi-Fi completely alone until the time is up.
        if (Config.isPaused(this)) {
            wasPaused = true;
            String until = new java.text.SimpleDateFormat("HH:mm", java.util.Locale.US)
                    .format(new java.util.Date(Config.pauseUntil(this)));
            setStatus("Paused until " + until + " (not switching networks)");
            return;
        }
        if (wasPaused) {
            wasPaused = false;
            startBurst("pause ended", 0);
            return;
        }
        try {
            if (!wifi.isWifiEnabled()) {
                boolean ok = wifi.setWifiEnabled(true);
                lastWifiOnAt = SystemClock.elapsedRealtime();
                setStatus("Turning Wi-Fi on (" + (ok ? "ok" : "refused") + ")");
                return; // continue on the next round, once Wi-Fi is up
            }

            // The fresh connect request saves the network itself; without the helper the
            // app saves it so Android's own auto-join can use it.
            int id = ensureNetwork();
            if (id == -1 && !AdbSetup.wasAllowed(this)) {
                setStatus("Could not save network " + Config.ssid(this));
                return;
            }

            // Ask Wi-Fi to search now. Android may limit how often this runs
            // (see README: "Wi-Fi scan throttling").
            boolean scanStarted = wifi.startScan();
            Log.d(TAG, "Scan requested: " + scanStarted);
            boolean visible = isHotspotVisible();
            // Right after a drop the car's last search results still list the hotspot for a
            // while. Only a sighting found after the drop counts, or the quick rejoin below
            // would be skipped (3.0 bug: 6-12 min to get back instead of under a minute).
            if (droppedAt != 0 && !seenSinceDrop) visible = isHotspotVisibleSince(droppedAt);
            // Heartbeat once a minute while not on the hotspot, to show searching is alive.
            long hbNow = SystemClock.elapsedRealtime();
            if (hbNow - lastHeartbeatAt >= 60_000) {
                lastHeartbeatAt = hbNow;
                int seen = -1;
                try {
                    List<ScanResult> rs = wifi.getScanResults();
                    seen = rs == null ? 0 : rs.size();
                } catch (SecurityException ignored) {}
                HkLog.log(this, "Heartbeat: searching (scan " + (scanStarted ? "ok" : "refused")
                        + ", " + seen + " networks seen, hotspot " + (visible ? "visible" : "not seen") + ")");
            }
            if (lastVisible == null || visible != lastVisible) {
                lastVisible = visible;
                HkLog.log(this, visible
                        ? Config.ssid(this) + " is in range"
                        : Config.ssid(this) + " not seen (scan " + (scanStarted ? "ok" : "refused") + ")");
            }

            long offNow = SystemClock.elapsedRealtime();
            if (isWifiConnected()) {
                offWifiSince = 0;
            } else if (offWifiSince == 0) {
                offWifiSince = offNow;
            }
            if (!isWifiConnected()) {
                // Record what Android's Wi-Fi is doing (changes only), for the log.
                WifiInfo wi = wifi.getConnectionInfo();
                SupplicantState st = wi == null ? null : wi.getSupplicantState();
                if (st != lastSupState) {
                    lastSupState = st;
                    HkLog.log(this, "Wi-Fi state: " + st);
                }
            }

            // How long has the hotspot been in range without the car being on it
            // (whether the car is on no network or on another one, e.g. a home Wi-Fi)?
            long nowMs = SystemClock.elapsedRealtime();
            if (visible) {
                lastSeenAt = nowMs;
                if (inRangeSince == 0) inRangeSince = nowMs;
            } else if (nowMs - lastSeenAt > SEEN_GRACE_MS) {
                inRangeSince = 0; // only after it's been gone for a while (it flickers)
            }
            boolean inRange = inRangeSince != 0;
            if (visible && droppedAt != 0 && !seenSinceDrop) {
                seenSinceDrop = true;
                HkLog.log(this, hiddenTries > 0
                        ? "Found " + Config.ssid(this) + " during the quick rejoin, "
                          + dur(nowMs - droppedAt) + " after the drop"
                        : Config.ssid(this) + " visible again " + dur(nowMs - droppedAt) + " after the drop");
            }

            // The connect requests need the car's debugging; keep it switched on.
            if (nowMs - lastDebugCheckAt >= 60_000) {
                lastDebugCheckAt = nowMs;
                AdbSetup.ensureDebuggingOn(this);
            }
            // With hotspot priority OFF, give a network you picked in the car's Wi-Fi menu
            // time to connect first, so the app doesn't grab the hotspot in between.
            boolean priority = Config.priorityOn(this);
            boolean mayJoin = priority
                    || (offWifiSince != 0 && nowMs - offWifiSince >= PRIORITY_OFF_JOIN_WAIT_MS
                        && !isConnecting());
            // After a drop, if the hotspot hasn't shown up again: call out its name.
            if (!isWifiConnected() && !inRange && mayJoin && hiddenSearch(nowMs)) {
                return;
            }
            // Main way of joining: the fresh connect request (needs the helper's setup).
            if (!isWifiConnected() && inRange && mayJoin && !requestRunning && AdbSetup.wasAllowed(this)
                    && nowMs - inRangeSince >= MENU_CONNECT_AFTER_MS
                    && nowMs - lastMenuConnectAt >= MENU_CONNECT_EVERY_MS) {
                menuConnect();
                return;
            }

            if (isConnecting()) {
                setStatus("Connecting to " + Config.ssid(this) + "…");
                return;
            }

            if (!isWifiConnected()) {
                // Not on any Wi-Fi: Android may join by itself; otherwise the fresh connect
                // request above does it once the hotspot has been in range for 10 s.
                if (!AdbSetup.wasAllowed(this)) {
                    setStatus("Waiting for Android to join " + Config.ssid(this)
                            + " (background helper not set up)");
                } else if (inRange) {
                    setStatus("Hotspot in range, joining it");
                } else if (droppedAt != 0 && (hiddenBeaconLogged || hiddenTries >= 2)) {
                    // iPhone shows its hotspot as on but isn't answering: the driver's
                    // off/on toggle wakes it up. Shown on the status card and notification.
                    setStatus(Config.ssid(this) + " not answering: switch the iPhone's "
                            + "hotspot off and on");
                    showNotAnsweringAlert();
                } else {
                    setStatus("Searching for " + Config.ssid(this)
                            + (droppedAt != 0 && hiddenStartLogged && !AdbSetup.hiddenUnsupported
                               ? " (hidden search on)" : ""));
                }
            } else if (!priority) {
                // Hotspot priority OFF: stay on the network the driver chose.
                WifiInfo cur = wifi.getConnectionInfo();
                setStatus("On " + (cur == null ? "another Wi-Fi" : cur.getSSID())
                        + " (hotspot priority off until the next drive)");
            } else {
                // On another network: switch only when the hotspot is actually in
                // range, so we don't drop a working connection for nothing.
                if (!connectIfHotspotVisible()) {
                    setStatus("On another Wi-Fi, waiting for " + Config.ssid(this));
                }
            }
        } catch (Exception e) {
            HkLog.log(this, "ERROR in the search loop: " + e);
            setStatus("Error: " + e.getMessage());
        }
    }

    /**
     * Car on ANOTHER Wi-Fi network and the hotspot is in range: switch to the hotspot with
     * a fresh connect request. (When the car isn't on any Wi-Fi, check() handles it.)
     */
    private boolean connectIfHotspotVisible() {
        if (Config.isPaused(this)) return false;
        if (!Config.priorityOn(this)) return false; // driver chose to stay on another Wi-Fi
        if (!isWifiConnected()) return false;
        if (isOnHotspot() || isConnecting()) return false;
        if (!isHotspotVisible()) return false;
        // Give a hotspot that has only just appeared a few seconds to get ready.
        if (inRangeSince == 0
                || SystemClock.elapsedRealtime() - inRangeSince < SWITCH_WAIT_MS) return false;
        if (requestRunning) return true;
        if (!AdbSetup.wasAllowed(this)) {
            setStatus("On another Wi-Fi; set up the background helper so the app can switch");
            return true;
        }
        lastConnectAt = SystemClock.elapsedRealtime();
        WifiInfo wi = wifi.getConnectionInfo();
        sendFreshRequest("Hotspot in range while on another network ("
                + (wi == null ? "?" : wi.getSSID()) + "): switching to it",
                "Switching to " + Config.ssid(this) + "…");
        return true;
    }

    /** Car not on any Wi-Fi and the hotspot in range: the main way of joining. */
    private void menuConnect() {
        lastMenuConnectAt = SystemClock.elapsedRealtime();
        menuTries++;
        sendFreshRequest("Hotspot in range, car not on Wi-Fi: re-saving it fresh and sending"
                + " the car's own connect request (try " + menuTries + ")",
                "Joining " + Config.ssid(this) + " (fresh request)…");
    }

    /**
     * Deletes the saved hotspot, re-saves it with the password from the app and connects,
     * all through the car's own debugging (like re-entering the password in the car's
     * Wi-Fi menu). After a quick restart the car hangs in one attempt on the saved
     * network and ignores every new request for it; a freshly saved network gets past that.
     */
    private void sendFreshRequest(String logLine, String status) {
        sendFreshRequest(logLine, status, false);
    }

    private void sendFreshRequest(String logLine, String status, boolean hidden) {
        requestRunning = true;
        HkLog.log(this, logLine);
        setStatus(status);
        final long sentAt = SystemClock.elapsedRealtime();
        AdbSetup.connectViaShell(this, Config.ssid(this), Config.password(this), hidden,
                out -> handler.post(() -> {
                    requestRunning = false;
                    netId = -1; // the saved network now has a new id
                    String r = out.trim().replace("\n", " | ");
                    boolean problem = r.startsWith("not possible") || r.startsWith("failed")
                            || r.contains("Connection failed");
                    HkLog.log(KeeperService.this, (problem ? "PROBLEM: " : "")
                            + "Connect request result (" + ((SystemClock.elapsedRealtime() - sentAt) / 1000)
                            + " s): " + r);
                }));
    }

    // ---------------------------------------------------------------- Drops (2.3)

    /**
     * The car has left the hotspot. Counts as a drop (call, signal loss) only if it had been
     * on it for a while and Wi-Fi wasn't just switched on: a car starting up or waking
     * from sleep isn't a drop.
     */
    private void noteDrop() {
        if (!wasOnHotspot) return;
        wasOnHotspot = false;
        long now = SystemClock.elapsedRealtime();
        boolean justWoke = lastWifiOnAt != 0 && now - lastWifiOnAt < 60_000;
        // Wi-Fi switched off = the car switching off, not a drop.
        if (justWoke || !wifi.isWifiEnabled() || now - onHotspotSince < 20_000) return;
        droppedAt = now;
        resetHiddenSearch();
        HkLog.log(this, "Hotspot disappeared after " + dur(now - onHotspotSince)
                + " on it (call or signal drop?)");
    }

    private void resetHiddenSearch() {
        seenSinceDrop = false;
        hiddenTries = 0;
        hiddenStartLogged = false;
        hiddenBeaconLogged = false;
        if (alertShown) {
            alertShown = false;
            getSystemService(NotificationManager.class).cancel(ALERT_ID);
        }
    }

    /**
     * After a drop, while the hotspot isn't visible: save it as a hidden network and send a
     * fresh request every 30 s for HIDDEN_SEARCH_MS, so the car calls out its name. Returns
     * true if it sent a request this round.
     */
    private boolean hiddenSearch(long nowMs) {
        if (droppedAt == 0 || seenSinceDrop) return false;
        long since = nowMs - droppedAt;
        if (since > HIDDEN_SEARCH_MS + 5 * 60_000) {
            // The car was asleep in between: this drop is old news, forget it quietly.
            droppedAt = 0;
            resetHiddenSearch();
            return false;
        }
        if (since > HIDDEN_SEARCH_MS) {
            HkLog.log(this, "Hidden search ended after " + dur(HIDDEN_SEARCH_MS) + ": "
                    + Config.ssid(this) + " not found (the iPhone's hotspot is probably off)");
            droppedAt = 0;
            resetHiddenSearch();
            return false;
        }
        logHiddenBeacon();
        if (since < HIDDEN_SEARCH_AFTER_MS || requestRunning || !AdbSetup.wasAllowed(this)
                || nowMs - lastMenuConnectAt < MENU_CONNECT_EVERY_MS) {
            return false;
        }
        if (AdbSetup.hiddenUnsupported) {
            // This car can't save the hotspot as hidden. Keep sending a normal fresh
            // request every 30 s instead (3.0 stopped trying here and just waited).
            if (!hiddenStartLogged) {
                hiddenStartLogged = true;
                HkLog.log(this, "Quick rejoin started: asking the car to join "
                        + Config.ssid(this) + " every 30 s for up to "
                        + dur(HIDDEN_SEARCH_MS - since) + " (hidden saving not possible on this car)");
            }
            lastMenuConnectAt = nowMs;
            hiddenTries++;
            sendFreshRequest("Hotspot not seen since the drop: asking the car to join it (try "
                    + hiddenTries + ")", "Rejoining " + Config.ssid(this) + "…");
            return true;
        }
        if (!hiddenStartLogged) {
            hiddenStartLogged = true;
            HkLog.log(this, "Hidden search started: calling out " + Config.ssid(this)
                    + " by name for up to " + dur(HIDDEN_SEARCH_MS - since));
        }
        lastMenuConnectAt = nowMs;
        hiddenTries++;
        sendFreshRequest("Hotspot not seen since the drop: re-saving it as hidden and calling out "
                + "its name (try " + hiddenTries + ")",
                "Looking for " + Config.ssid(this) + " (hidden search)…", true);
        return true;
    }

    /** Remembers the hotspot's network ID (BSSID) to recognise it later without its name. */
    private void rememberHotspotBssid() {
        try {
            WifiInfo wi = wifi.getConnectionInfo();
            String b = wi == null ? null : wi.getBSSID();
            if (b != null && !b.startsWith("02:00:00") && !b.equals("00:00:00:00:00:00")) {
                getSharedPreferences("hk_drop", MODE_PRIVATE).edit().putString("bssid", b).apply();
            }
        } catch (Exception ignored) {}
    }

    /** Logs (once per drop) if the hotspot is on but hidden: its BSSID seen with no name. */
    private void logHiddenBeacon() {
        if (hiddenBeaconLogged) return;
        String b = getSharedPreferences("hk_drop", MODE_PRIVATE).getString("bssid", null);
        if (b == null) return;
        try {
            List<ScanResult> rs = wifi.getScanResults();
            if (rs == null) return;
            for (ScanResult r : rs) {
                if (b.equalsIgnoreCase(r.BSSID) && (r.SSID == null || r.SSID.isEmpty())) {
                    hiddenBeaconLogged = true;
                    HkLog.log(this, "Hotspot on but hidden (seen without its name, signal "
                            + r.level + " dBm)");
                    return;
                }
            }
        } catch (SecurityException ignored) {}
    }

    /**
     * On the hotspot with no internet address for NO_ADDRESS_MS: re-save it fresh and join
     * again. Returns true if it sent a request. (No internet on the iPhone itself isn't
     * treated as a problem here: reconnecting wouldn't help then.)
     */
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
        if (now - noAddressSince < NO_ADDRESS_MS || requestRunning || !AdbSetup.wasAllowed(this)
                || Config.isPaused(this)) {
            return false;
        }
        noAddressSince = 0;
        lastMenuConnectAt = now;
        sendFreshRequest("On " + Config.ssid(this) + " but no internet address for "
                + dur(NO_ADDRESS_MS) + ": re-saving it fresh and joining again",
                "Rejoining " + Config.ssid(this) + " (no address)…");
        return true;
    }

    /** Pops up a banner on the car screen, once per drop. Removed once back on the hotspot. */
    private void showNotAnsweringAlert() {
        if (alertShown) return;
        alertShown = true;
        try {
            Intent open = new Intent(this, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(this, 2, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            String text = "Switch Personal Hotspot off and on on the iPhone "
                    + "(or say \"Hey Siri, Restart Hotspot\").";
            Notification n = new Notification.Builder(this, ALERT_CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(Config.ssid(this) + " not answering")
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setCategory(Notification.CATEGORY_STATUS)
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .setTimeoutAfter(5 * 60_000)
                    .build();
            getSystemService(NotificationManager.class).notify(ALERT_ID, n);
            HkLog.log(this, "Pop-up shown on the car screen: hotspot not answering");
        } catch (Exception e) {
            HkLog.log(this, "Couldn't show the pop-up: " + e);
        }
    }

    /** "45 s", "2 min 10 s", "1 h 5 min". */
    private static String dur(long ms) {
        long s = Math.max(0, ms / 1000);
        if (s < 60) return s + " s";
        long m = s / 60;
        if (m < 60) return m + " min" + (s % 60 == 0 ? "" : " " + (s % 60) + " s");
        return (m / 60) + " h" + (m % 60 == 0 ? "" : " " + (m % 60) + " min");
    }

    /** Adds (or updates) the hotspot network and returns its id, or -1. */
    private int ensureNetwork() {
        if (netId != -1) return netId;

        String ssid = quote(Config.ssid(this));
        String pass = Config.password(this);

        WifiConfiguration c = new WifiConfiguration();
        c.SSID = ssid;
        if (pass.isEmpty()) {
            c.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE);
        } else {
            c.preSharedKey = quote(pass);
            c.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_PSK);
        }

        // If the hotspot name was changed, remove the old network this app saved.
        String previous = Config.addedSsid(this);
        if (previous != null && !previous.equals(Config.ssid(this))) {
            int oldId = findSaved(quote(previous));
            if (oldId != -1) {
                boolean removed = wifi.removeNetwork(oldId);
                HkLog.log(this, "Hotspot name changed: removed old network \"" + previous
                        + "\": " + removed);
            }
        }

        int id = wifi.addNetwork(c);
        if (id == -1) id = findSaved(ssid); // e.g. saved earlier by someone else
        Log.i(TAG, "Network " + ssid + " id=" + id);
        if (id != -1) Config.setAddedSsid(this, Config.ssid(this));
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

    /** True if the hotspot shows up in the latest Wi-Fi search results. */
    private boolean isHotspotVisible() {
        try {
            List<ScanResult> results = wifi.getScanResults();
            if (results == null) return false;
            String ssid = Config.ssid(this);
            for (ScanResult r : results) {
                if (ssid.equals(r.SSID)) return true;
            }
        } catch (SecurityException e) {
            warnNoLocation();
        }
        return false;
    }

    /**
     * True if the hotspot shows up in search results found at or after {@code sinceMs}
     * (elapsedRealtime). ScanResult.timestamp is in microseconds since boot.
     */
    private boolean isHotspotVisibleSince(long sinceMs) {
        try {
            List<ScanResult> results = wifi.getScanResults();
            if (results == null) return false;
            String ssid = Config.ssid(this);
            for (ScanResult r : results) {
                if (ssid.equals(r.SSID) && r.timestamp / 1000 >= sinceMs) return true;
            }
        } catch (SecurityException e) {
            warnNoLocation();
        }
        return false;
    }

    /** The car's current Wi-Fi network, or null. */
    private Network wifiNetwork() {
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities nc = cm.getNetworkCapabilities(n);
            if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return n;
        }
        return null;
    }

    /**
     * Sends a tiny request (about 1 KB, plain HTTP to keep it small) over the hotspot. Even if the phone
     * has no mobile data during a call, the packets still reach the iPhone, which
     * counts as traffic and stops it dropping the car.
     */
    private void ping(Context c, Network n) {
        HttpURLConnection conn = null;
        String problem = null;
        try {
            conn = (HttpURLConnection) n.openConnection(
                    new URL("http://connectivitycheck.gstatic.com/generate_204"));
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
        // The packets still reach the iPhone either way; log only changes, so the log
        // shows when the hotspot had no internet (e.g. during a call) without filling up.
        if (problem != null && !keepAliveFailing) {
            keepAliveFailing = true;
            HkLog.log(c, "Hotspot has no internet right now (keep-alive: " + problem + ")");
        } else if (problem == null && keepAliveFailing) {
            keepAliveFailing = false;
            HkLog.log(c, "Hotspot internet is back");
        }
    }

    /** Writes any crash to the app's own log before the app closes. */
    private static void installCrashLogger(final Context app) {
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        if (previous instanceof CrashLogger) return;
        Thread.setDefaultUncaughtExceptionHandler(new CrashLogger(app, previous));
    }

    private static final class CrashLogger implements Thread.UncaughtExceptionHandler {
        private final Context app;
        private final Thread.UncaughtExceptionHandler previous;

        CrashLogger(Context app, Thread.UncaughtExceptionHandler previous) {
            this.app = app;
            this.previous = previous;
        }

        @Override
        public void uncaughtException(Thread t, Throwable e) {
            try {
                java.io.StringWriter sw = new java.io.StringWriter();
                e.printStackTrace(new java.io.PrintWriter(sw));
                String trace = sw.toString();
                if (trace.length() > 2_000) trace = trace.substring(0, 2_000);
                HkLog.log(app, "CRASH in " + t.getName() + ": " + trace.replace("\n", " | "));
            } catch (Throwable ignored) {}
            if (previous != null) previous.uncaughtException(t, e);
        }
    }

    private String appVersion() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    private void warnNoLocation() {
        if (warnedNoLocation) return;
        warnedNoLocation = true;
        HkLog.log(this, "PROBLEM: no location permission, so the app can't see Wi-Fi search"
                + " results. Open Hotspot Keeper and allow location.");
    }

    /** True if the car is connected to any Wi-Fi network. */
    private boolean isWifiConnected() {
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities nc = cm.getNetworkCapabilities(n);
            if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                return true;
            }
        }
        return false;
    }

    /** True if the car is connected to the phone hotspot specifically. */
    private boolean isOnHotspot() {
        if (!isWifiConnected()) return false;
        WifiInfo info = wifi.getConnectionInfo();
        if (info == null) return false;
        if (netId != -1 && info.getNetworkId() == netId) return true;
        String current = info.getSSID(); // e.g. "\"MyHotspot\""
        if (quote(Config.ssid(this)).equals(current)) return true;
        // Android hides the network name when Location is off. Then we can't
        // tell which network it is, so treat it as the hotspot to avoid
        // disconnecting a working connection.
        return info.getNetworkId() == -1 && "<unknown ssid>".equals(current);
    }

    /**
     * True while a connection is under way, including the last step (password accepted,
     * waiting for an address) and the first 20 s after the app asked to connect.
     */
    private boolean isConnecting() {
        if (lastConnectAt != 0
                && SystemClock.elapsedRealtime() - lastConnectAt < CONNECT_GRACE_MS) {
            return true;
        }
        WifiInfo info = wifi.getConnectionInfo();
        if (info == null) return false;
        SupplicantState s = info.getSupplicantState();
        if (s == SupplicantState.COMPLETED && !isWifiConnected()) {
            return true; // joined, still getting an IP address from the phone
        }
        return s == SupplicantState.AUTHENTICATING
                || s == SupplicantState.ASSOCIATING
                || s == SupplicantState.ASSOCIATED
                || s == SupplicantState.FOUR_WAY_HANDSHAKE
                || s == SupplicantState.GROUP_HANDSHAKE;
    }

    private static String quote(String s) {
        return "\"" + s + "\"";
    }

    private void setStatus(String status) {
        if (status.equals(lastStatus)) return;
        lastStatus = status;
        HkLog.log(this, "Status: " + status);
        Config.saveStatus(this, status);
        getSystemService(NotificationManager.class).notify(NOTIF_ID, buildNotification(status));
    }

    private void onHelperResult(AdbSetup.HelperResult result) {
        switch (result) {
            case STARTED:
                helperFails = 0;
                setHelperWarning(null);
                Config.setHelperSeen(this, System.currentTimeMillis()); // show RUNNING now
                HkLog.log(this, "Background helper started");
                break;
            case ADB_OFF:
                setHelperWarning("Background helper off: car debugging is off");
                if (helperFails == 0) {
                    HkLog.log(this, "Background helper can't start yet: car debugging not reachable");
                }
                // Normal for a few seconds after a full restart: only warn if it lasts.
                if (++helperFails < 4) break;
                warnOnScreen("Hotspot Keeper: car debugging is off, so the background helper "
                        + "can't start. The hotspot still works now, but after the car "
                        + "switches off the app may not come back. Turn debugging on; "
                        + "the app keeps retrying.");
                break;
            case NOT_ALLOWED:
                setHelperWarning("Background helper off: open the app and tap Set up");
                HkLog.log(this, "PROBLEM: the car no longer allows the app's debugging access");
                warnOnScreen("Hotspot Keeper: the car no longer allows the app's debugging "
                        + "access. Open Hotspot Keeper and tap Set up background helper.");
                break;
            case NOT_SET_UP:
                setHelperWarning("Background helper not set up: open the app and tap Set up");
                HkLog.log(this, "PROBLEM: background helper was never set up (tap Set up in the app)");
                handler.removeCallbacks(helperMonitor); // nothing to retry until set up
                break;
            case FAILED:
                if (++helperFails == 1) HkLog.log(this, "Background helper start failed, retrying");
                break;
            default:
                break; // SKIPPED: just retry on the next round
        }
    }

    /** One long toast per car start, so it doesn't repeat every minute. */
    private void warnOnScreen(String msg) {
        if (warnedThisStart) return;
        HkLog.log(this, "WARNING shown on screen: " + msg);
        warnedThisStart = true;
        android.widget.Toast.makeText(getApplicationContext(), msg,
                android.widget.Toast.LENGTH_LONG).show();
    }

    private void setHelperWarning(String warning) {
        if (warning == null ? helperWarning == null : warning.equals(helperWarning)) return;
        helperWarning = warning;
        getSystemService(NotificationManager.class).notify(NOTIF_ID, buildNotification(lastStatus));
    }

    private Notification buildNotification(String text) {
        String full = helperWarning == null ? text : text + "\n" + helperWarning;
        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Hotspot Keeper")
                .setContentText(helperWarning == null ? text : text + " · " + helperWarning)
                .setStyle(new Notification.BigTextStyle().bigText(full))
                .setOngoing(true)
                .build();
    }
}
