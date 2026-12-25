package io.github.ramparc.hotspotkeeper;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Hotspot Keeper's settings and live state (the Hotspot tab reads these).
 * The password stays in the app's private settings only: it is never logged or exported.
 */
final class HsConfig {
    /** How often the keeper checks while not on the hotspot (5 s in a burst). */
    static final long CHECK_INTERVAL_MS = 15_000;
    /** While on the hotspot, send a tiny request this often (iPhones drop idle cars after 90 s). */
    static final long KEEPALIVE_INTERVAL_MS = 30_000;
    /** Android's "Wi-Fi scan throttling" setting (limits apps to 4 searches per 2 min). */
    static final String SCAN_THROTTLE_SETTING = "wifi_scan_throttle_enabled";

    private HsConfig() {}

    private static SharedPreferences p(Context c) {
        return c.getSharedPreferences("config", Context.MODE_PRIVATE); // the file Hotspot Keeper 3.x used
    }

    // ---- The hotspot
    static boolean hasHotspot(Context c) { return !ssid(c).isEmpty(); }
    static String ssid(Context c) { return p(c).getString("ssid", ""); }
    static String password(Context c) { return p(c).getString("password", ""); }

    /** Saves a new hotspot (name and password together; the password may be empty = open). */
    static void save(Context c, String ssid, String password) {
        p(c).edit().putString("ssid", ssid).putString("password", password).apply();
    }

    /** The name the keeper last saved as a Wi-Fi network (to remove it when the name changes). */
    static String addedSsid(Context c) { return p(c).getString("addedSsid", null); }
    static void setAddedSsid(Context c, String s) { p(c).edit().putString("addedSsid", s).apply(); }

    /** The keeper runs whenever a hotspot is saved. */
    static boolean keeperWanted(Context c) {
        return hasHotspot(c);
    }

    /** Kept for the shared hotspot code: in Hotspot Keeper itself there is no other app to wait for. */
    static boolean oldAppInstalled(Context c) {
        return false;
    }

    // ---- The background helper
    /** When the background helper last said it's alive (ms), or 0. */
    static long helperSeen(Context c) { return p(c).getLong("helperSeen", 0); }
    static void setHelperSeen(Context c, long when) { p(c).edit().putLong("helperSeen", when).apply(); }

    // ---- Pause ("Pause for 30 min": leaves Wi-Fi alone, e.g. to use another network)
    static long pauseUntil(Context c) { return p(c).getLong("pauseUntil", 0); }
    static void setPauseUntil(Context c, long when) { p(c).edit().putLong("pauseUntil", when).apply(); }
    static boolean isPaused(Context c) { return System.currentTimeMillis() < pauseUntil(c); }

    // ---- Live state for the screen
    static String status(Context c) { return p(c).getString("status", ""); }
    static void saveStatus(Context c, String s) { p(c).edit().putString("status", s).apply(); }

    /** Wall time the car joined the hotspot (0 = not on it). */
    static long connectedSince(Context c) { return p(c).getLong("connected_since", 0); }
    static void setConnectedSince(Context c, long t) { p(c).edit().putLong("connected_since", t).apply(); }

    /** Result of the last keep-alive: true = the hotspot had internet. */
    static boolean internetOk(Context c) { return p(c).getBoolean("internet_ok", true); }
    static void setInternetOk(Context c, boolean ok) { p(c).edit().putBoolean("internet_ok", ok).apply(); }

    // ---- Today's drops: "wallMs|cause|rejoinSeconds" separated by ';' (rejoin -1 = not back yet)
    static java.util.List<long[]> dropsToday(Context c, java.util.List<String> causes) {
        java.util.List<long[]> out = new java.util.ArrayList<>();
        String s = p(c).getString("drops", "");
        long dayStart = startOfToday();
        for (String item : s.split(";")) {
            String[] f = item.split("\\|");
            if (f.length != 3) continue;
            try {
                long at = Long.parseLong(f[0]);
                if (at < dayStart) continue;
                out.add(new long[]{at, Long.parseLong(f[2])});
                if (causes != null) causes.add(f[1]);
            } catch (NumberFormatException ignored) {
                // skip a damaged entry
            }
        }
        return out;
    }

    /** Records a drop (newest last). Keeps today's entries only, at most 40. */
    static synchronized void addDrop(Context c, long at, String cause) {
        java.util.List<String> causes = new java.util.ArrayList<>();
        java.util.List<long[]> d = dropsToday(c, causes);
        d.add(new long[]{at, -1});
        causes.add(cause.replace("|", "/").replace(";", ","));
        saveDrops(c, d, causes);
    }

    /** Sets the rejoin time of the newest drop still waiting for one. */
    static synchronized void setRejoin(Context c, long seconds) {
        java.util.List<String> causes = new java.util.ArrayList<>();
        java.util.List<long[]> d = dropsToday(c, causes);
        for (int i = d.size() - 1; i >= 0; i--) {
            if (d.get(i)[1] < 0) {
                d.get(i)[1] = seconds;
                saveDrops(c, d, causes);
                return;
            }
        }
    }

    private static void saveDrops(Context c, java.util.List<long[]> d, java.util.List<String> causes) {
        while (d.size() > 40) {
            d.remove(0);
            causes.remove(0);
        }
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < d.size(); i++) {
            if (b.length() > 0) b.append(';');
            b.append(d.get(i)[0]).append('|').append(causes.get(i)).append('|').append(d.get(i)[1]);
        }
        p(c).edit().putString("drops", b.toString()).apply();
    }

    private static long startOfToday() {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0);
        cal.set(java.util.Calendar.MINUTE, 0);
        cal.set(java.util.Calendar.SECOND, 0);
        cal.set(java.util.Calendar.MILLISECOND, 0);
        return cal.getTimeInMillis();
    }

    /**
     * Turns Android's search limit off so the keeper can search every 5–15 s. Needs
     * WRITE_SECURE_SETTINGS (granted by Grant access). True if the limit is off.
     */
    static boolean disableScanThrottle(Context c) {
        android.content.ContentResolver cr = c.getContentResolver();
        try {
            if (android.provider.Settings.Global.getInt(cr, SCAN_THROTTLE_SETTING, 1) == 0) return true;
        } catch (Exception ignored) {
            // not readable: try to write it
        }
        try {
            return android.provider.Settings.Global.putInt(cr, SCAN_THROTTLE_SETTING, 0);
        } catch (SecurityException e) {
            return false; // Grant access not done yet
        }
    }
}
