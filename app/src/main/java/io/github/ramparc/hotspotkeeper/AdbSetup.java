package io.github.ramparc.hotspotkeeper;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.ConnectException;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;

/**
 * The background helper part (writing and starting the watchdog over the car's own ADB)
 * Based on Nag Killer by jasoisjaso (https://github.com/jasoisjaso/byd-nag-killer),
 * MIT licence, Copyright (c) 2026 jasoisjaso. See THIRD_PARTY_NOTICES.md.
 *
 * Runs the one-time setup over the car's own ADB, so nothing has to be typed in atvTools:
 * permissions, the second safety net, fast search, and the background helper.
 */
final class AdbSetup {
    static final int PORT = 5555;
    private static final String TAG = KeeperService.TAG;
    private static final long QUIET_RETRY_MS = 14_000;
    private static long lastQuietTry = 0;
    private static String lastHelperError = null;

    /** Result of a quiet helper start, reported back to the service. */
    enum HelperResult { STARTED, NOT_SET_UP, ADB_OFF, NOT_ALLOWED, FAILED, SKIPPED }

    interface HelperCallback {
        void done(HelperResult result);
    }

    interface Progress {
        void update(String message);
    }

    private AdbSetup() {}

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("adb", Context.MODE_PRIVATE);
    }

    static boolean wasAllowed(Context c) {
        return prefs(c).getBoolean("allowed", false);
    }

    private static KeyPair key(Context c) throws Exception {
        String s = prefs(c).getString("key", null);
        if (s != null) return AdbLocal.keyFromString(s);
        KeyPair k = AdbLocal.newKey();
        prefs(c).edit().putString("key", AdbLocal.keyToString(k)).apply();
        return k;
    }

    /** Full setup from the button. May show "Allow USB debugging?" on the car. Call off the UI thread. */
    static boolean runFull(Context c, Progress shown) {
        // Everything the setup shows on screen also goes to the app's own log.
        Progress p = msg -> {
            HkLog.log(c, "Setup: " + msg.replace("\n", " "));
            shown.update(msg);
        };
        p.update("Connecting to the car's debugging…");
        try (AdbLocal adb = AdbLocal.connect("127.0.0.1", PORT, key(c),
                () -> p.update("The car is asking \"Allow USB debugging?\".\n"
                        + "Tick \"Always allow from this computer\" and tap Allow."),
                60_000)) {
            prefs(c).edit().putBoolean("allowed", true).apply();

            p.update("Setting permissions…");
            for (String cmd : SetupCommands.grants()) {
                String out = adb.shell(cmd, 20_000);
                HkLog.log(c, "Setup: " + cmd + " -> " + (out.trim().isEmpty() ? "ok" : out.trim()));
            }

            p.update("Starting the background helper…");
            boolean ok = startHelper(c, adb);
            if (!ok) {
                p.update("Permissions are set, but the background helper didn't start. Tap Grant access again.");
                return false;
            }
            HsConfig.setHelperSeen(c, System.currentTimeMillis());
            p.update("All set. Background helper is running.\n"
                    + "Keep car debugging on: the app needs it after a full restart, and switches "
                    + "it back on by itself if the car turns it off.");
            return true;
        } catch (ConnectException e) {
            p.update("Couldn't reach the car's debugging (port " + PORT + ").\n"
                    + "Turn on debugging the same way you did for atvTools, then tap Set up again.");
        } catch (AdbLocal.TlsOnlyException e) {
            p.update("This car only offers encrypted Wireless debugging, which the app can't use.\n"
                    + "Use the atvTools commands from the README instead.");
        } catch (AdbLocal.NotAllowedException e) {
            p.update("The car didn't allow the app. Tap Grant access again and choose Allow on the car.");
        } catch (Exception e) {
            p.update("Setup failed: " + e + "\nTap Grant access again.");
        }
        return false;
    }

    /**
     * True if the car's debugging is on AND its ADB port really accepts connections.
     * Opens a network connection: call off the main thread.
     */
    static boolean isAdbReady(Context c) {
        try {
            if (android.provider.Settings.Global.getInt(
                    c.getContentResolver(), "adb_enabled", 0) != 1) return false;
        } catch (Exception e) {
            return false;
        }
        try (java.net.Socket s = new java.net.Socket()) {
            s.connect(new java.net.InetSocketAddress("127.0.0.1", PORT), 1_500);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Restarts the helper without ever showing a dialog (used after a full system restart).
     * Checks first that debugging is really up, and reports what happened (on a background
     * thread). Tries at most once a minute.
     */
    static void startHelperQuietly(Context c, HelperCallback cb) {
        if (!wasAllowed(c)) {
            cb.done(HelperResult.NOT_SET_UP);
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastQuietTry < QUIET_RETRY_MS) {
            cb.done(HelperResult.SKIPPED);
            return;
        }
        lastQuietTry = now;
        new Thread(() -> {
            if (!isAdbReady(c)) {
                Log.i(TAG, "Quiet helper start: car debugging is off or not reachable");
                cb.done(HelperResult.ADB_OFF);
                return;
            }
            try (AdbLocal adb = AdbLocal.connect("127.0.0.1", PORT, key(c), null, 5_000)) {
                if (startHelper(c, adb)) {
                    HsConfig.setHelperSeen(c, System.currentTimeMillis());
                    Log.i(TAG, "Background helper restarted quietly");
                    cb.done(HelperResult.STARTED);
                } else {
                    cb.done(HelperResult.FAILED);
                }
            } catch (AdbLocal.NotAllowedException e) {
                Log.i(TAG, "Quiet helper start: app not allowed for debugging any more");
                cb.done(HelperResult.NOT_ALLOWED);
            } catch (Exception e) {
                String m = "Background helper start failed: " + e;
                if (!m.equals(lastHelperError)) { // log each different error once
                    lastHelperError = m;
                    HkLog.log(c, m);
                }
                cb.done(HelperResult.FAILED);
            }
        }, "hk-helper-start").start();
    }

    /**
     * Switches the car's debugging back on if it was switched off (e.g. by a full
     * restart). Uses WRITE_SECURE_SETTINGS, granted during setup. Safe to call often.
     */
    static void ensureDebuggingOn(Context c) {
        android.content.ContentResolver cr = c.getContentResolver();
        for (String key : new String[]{"adb_enabled", "adb_wifi_enabled"}) {
            try {
                int now = android.provider.Settings.Global.getInt(cr, key, -1);
                if (now == 0) {
                    boolean ok = android.provider.Settings.Global.putInt(cr, key, 1);
                    HkLog.log(c, "Car debugging (" + key + ") was off, switched it on: " + ok);
                }
            } catch (SecurityException e) {
                HkLog.log(c, "Can't switch car debugging on (" + key + "): permission missing");
            } catch (Exception ignored) {
                // setting not present on this car
            }
        }
    }

    /**
     * Runs shell commands over the car's own ADB, quietly (never shows a dialog). Returns
     * null if debugging isn't set up or reachable. Call off the main thread.
     */
    static AdbLocal open(Context c) {
        if (!wasAllowed(c) || !isAdbReady(c)) return null;
        try {
            return AdbLocal.connect("127.0.0.1", PORT, key(c), null, 5_000);
        } catch (Exception e) {
            HkLog.warn(c, "car debugging connection failed: " + e);
            return null;
        }
    }

    interface ShellResult {
        void done(String output);
    }

    /** Puts a value in single quotes for the shell. */
    static String sq(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    /**
     * The "fresh" connect request: deletes the saved hotspot, then asks the car's system to
     * connect with "cmd wifi connect-network" (the same kind of request the car's own Wi-Fi
     * menu makes), which re-saves it under a new id. After a quick car restart Android hangs
     * in one attempt on the old id and ignores every new request for it; the new id gets
     * past that. Then reads Android's last connection results for the log.
     * Quiet (never shows a dialog), on a background thread.
     */
    static void connectViaShell(Context c, String ssid, String password, ShellResult cb) {
        connectViaShell(c, ssid, password, false, cb);
    }

    /** True once the car's system has rejected the "-h" (hidden network) option. */
    static volatile boolean hiddenUnsupported = false;

    /**
     * hidden = save the hotspot as a hidden network ("-h"), so the car's searches call out
     * its name instead of waiting to see it advertised (used after a drop, when an iPhone
     * may switch its hotspot back on but stop advertising it). If the car's system doesn't
     * know "-h", the request is sent again as a normal one and hidden saving is switched off.
     */
    static void connectViaShell(Context c, String ssid, String password, boolean hidden,
                                ShellResult cb) {
        new Thread(() -> {
            if (!wasAllowed(c)) {
                cb.done("not possible: background helper not set up");
                return;
            }
            if (!isAdbReady(c)) {
                cb.done("not possible: car debugging is off");
                return;
            }
            try (AdbLocal adb = AdbLocal.connect("127.0.0.1", PORT, key(c), null, 5_000)) {
                String security = password.isEmpty() ? "open" : "wpa2";
                String cmd = "cmd wifi connect-network " + sq(ssid) + " " + security
                        + (password.isEmpty() ? "" : " " + sq(password));
                String forgot = forgetSaved(adb, ssid);
                String sent;
                if (hidden && !hiddenUnsupported) {
                    String r = adb.shell(cmd + " -h", 20_000).trim();
                    String low = r.toLowerCase(java.util.Locale.US);
                    if (low.contains("connection initiated")) {
                        // The car ignored "-h" but already started the connection: one
                        // request is enough (3.0 sent a second one straight after).
                        if (low.contains("unknown") || low.contains("invalid")) hiddenUnsupported = true;
                        sent = (hiddenUnsupported ? "hidden option not supported, sent as normal: "
                                : "saved as hidden: ") + r.replace("\n", " ");
                    } else if (low.contains("unknown") || low.contains("invalid")
                            || low.contains("usage") || low.contains("error")) {
                        hiddenUnsupported = true;
                        sent = "hidden option not supported (" + r.replace("\n", " ")
                                + "), sent as normal: " + adb.shell(cmd, 20_000).trim();
                    } else {
                        sent = "saved as hidden: " + r;
                    }
                } else {
                    sent = adb.shell(cmd, 20_000).trim();
                }
                String out = forgot + " | " + sent;
                // Give it time, then read Android's own record of recent attempts.
                Thread.sleep(8_000);
                String hist = adb.shell("dumpsys wifi | grep startTime | grep -F "
                        + sq("SSID=\"" + ssid + "\"") + " | tail -2"
                        + " | sed 's/.*startTime=\\([^,]*\\).*connectionResult=\\([0-9]\\).*level2FailureCode=\\([A-Z_]*\\).*/\\1 result=\\2 \\3/'",
                        20_000);
                cb.done(out + " || recent attempts: " + hist.trim());
            } catch (Exception e) {
                cb.done("failed: " + e);
            }
        }, "hk-system-connect").start();
    }

    /** Deletes every saved network with this name; returns what was done, for the log. */
    private static String forgetSaved(AdbLocal adb, String ssid) throws Exception {
        String list = adb.shell("cmd wifi list-networks", 15_000);
        StringBuilder done = new StringBuilder();
        java.util.regex.Pattern row = java.util.regex.Pattern.compile("^(\\d+)\\s+(.*?)\\s+(\\S+)$");
        for (String line : list.split("\n")) {
            java.util.regex.Matcher m = row.matcher(line.trim());
            if (!m.matches() || !m.group(2).equals(ssid)) continue;
            String r = adb.shell("cmd wifi forget-network " + m.group(1), 15_000).trim();
            done.append(done.length() == 0 ? "" : ", ")
                    .append("forgot id ").append(m.group(1)).append(" (").append(r).append(")");
        }
        return done.length() == 0 ? "nothing to forget" : done.toString();
    }

    private static boolean startHelper(Context c, AdbLocal adb) throws Exception {
        String script = readAsset(c, HelperScript.NAME);
        String last = "";
        for (String cmd : SetupCommands.writeScript(script)) last = adb.shell(cmd, 20_000);
        if (!last.contains(SetupCommands.WRITTEN)) {
            HkLog.log(c, "PROBLEM: helper script not written: " + last.trim());
            return false;
        }
        String out = adb.shell(SetupCommands.startHelper(), 20_000);
        return out.contains(SetupCommands.STARTED);
    }

    private static String readAsset(Context c, String name) throws Exception {
        try (InputStream in = c.getAssets().open(name)) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            return new String(b.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
