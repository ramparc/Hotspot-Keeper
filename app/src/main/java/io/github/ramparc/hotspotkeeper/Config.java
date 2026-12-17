package io.github.ramparc.hotspotkeeper;

import android.content.Context;
import android.content.SharedPreferences;

/** Hotspot name/password. Set over ADB (see README) or change the defaults here. */
final class Config {
    static final String DEFAULT_SSID = "MyPhoneHotspot";
    static final String DEFAULT_PASSWORD = "MyHotspotPassword";

    /** How often the service checks the connection. */
    static final long CHECK_INTERVAL_MS = 15_000;

    /**
     * While on the hotspot, send a tiny request this often. iPhones disconnect
     * non-Apple devices after 90 s without traffic (e.g. during a phone call).
     */
    static final long KEEPALIVE_INTERVAL_MS = 30_000;

    private static final String PREFS = "config";

    /** Android's "Wi-Fi scan throttling" setting (limits apps to 4 searches per 2 min). */
    static final String SCAN_THROTTLE_SETTING = "wifi_scan_throttle_enabled";

    private Config() {}

    /**
     * Turns Android's search limit off so the app can search every 15 s.
     * Works only after this one-time ADB command:
     *   adb shell pm grant io.github.ramparc.hotspotkeeper android.permission.WRITE_SECURE_SETTINGS
     * Returns true if the limit is off (already, or switched off now).
     */
    static boolean disableScanThrottle(Context c) {
        android.content.ContentResolver cr = c.getContentResolver();
        try {
            if (android.provider.Settings.Global.getInt(cr, SCAN_THROTTLE_SETTING, 1) == 0) {
                return true;
            }
        } catch (Exception ignored) {}
        try {
            return android.provider.Settings.Global.putInt(cr, SCAN_THROTTLE_SETTING, 0);
        } catch (SecurityException e) {
            return false; // permission not granted yet
        }
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static String ssid(Context c) {
        return prefs(c).getString("ssid", DEFAULT_SSID);
    }

    /** True once a hotspot has been entered in the app (or over ADB). */
    static boolean hasHotspot(Context c) {
        return prefs(c).contains("ssid");
    }

    static String password(Context c) {
        return prefs(c).getString("password", DEFAULT_PASSWORD);
    }

    /** The SSID the service last saved as a Wi-Fi network (to clean it up on change). */
    static String addedSsid(Context c) {
        return prefs(c).getString("addedSsid", null);
    }

    static void setAddedSsid(Context c, String ssid) {
        prefs(c).edit().putString("addedSsid", ssid).apply();
    }

    /** When the background helper script last said it's alive (ms), or 0. */
    static long helperSeen(Context c) {
        return prefs(c).getLong("helperSeen", 0);
    }

    static void setHelperSeen(Context c, long when) {
        prefs(c).edit().putLong("helperSeen", when).apply();
    }

    /** Last status from the service, shown on the app screen (BYD hides notifications). */
    static void saveStatus(Context c, String status) {
        prefs(c).edit().putString("status", status)
                .putLong("statusAt", System.currentTimeMillis()).apply();
    }

    static String status(Context c) {
        return prefs(c).getString("status", "");
    }

    static long statusAt(Context c) {
        return prefs(c).getLong("statusAt", 0);
    }

    /** Until this time (ms), the app leaves Wi-Fi alone (e.g. to use another network). */
    static long pauseUntil(Context c) {
        return prefs(c).getLong("pauseUntil", 0);
    }

    static void setPauseUntil(Context c, long when) {
        prefs(c).edit().putLong("pauseUntil", when).apply();
    }

    static boolean isPaused(Context c) {
        return System.currentTimeMillis() < pauseUntil(c);
    }

    /**
     * Hotspot priority switch on the app screen. ON (default): the app pulls the car onto
     * the hotspot whenever it is in range. OFF: the app never pulls the car away from
     * another Wi-Fi (it still joins the hotspot when the car isn't on any Wi-Fi). OFF lasts
     * for the current drive only: it turns back ON when the phone connects over Bluetooth
     * again, after a full restart, or after PRIORITY_OFF_MAX_MS as a safety net.
     */
    static final long PRIORITY_OFF_MAX_MS = 12 * 60 * 60_000L;

    static boolean priorityOn(Context c) {
        long offAt = prefs(c).getLong("priorityOffAt", 0);
        if (offAt == 0) return true;
        long now = System.currentTimeMillis();
        if (now - offAt > PRIORITY_OFF_MAX_MS || now < offAt) {
            setPriorityOn(c, true); // safety net (also if the clock jumped back)
            HkLog.log(c, "Hotspot priority back ON (switched off more than 12 hours ago)");
            return true;
        }
        return false;
    }

    static void setPriorityOn(Context c, boolean on) {
        prefs(c).edit().putLong("priorityOffAt", on ? 0 : System.currentTimeMillis()).apply();
    }

    /** Turns priority back on for a new drive; returns true if it was off. */
    static boolean resetPriorityForNewDrive(Context c, String why) {
        if (prefs(c).getLong("priorityOffAt", 0) == 0) return false;
        setPriorityOn(c, true);
        HkLog.log(c, "Hotspot priority back ON (" + why + ")");
        return true;
    }

    static void save(Context c, String ssid, String password) {
        SharedPreferences.Editor e = prefs(c).edit();
        if (ssid != null) e.putString("ssid", ssid);
        if (password != null) e.putString("password", password);
        e.apply();
    }
}
