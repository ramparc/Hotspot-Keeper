package io.github.ramparc.hotspotkeeper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * The shell commands the app runs over the car's own ADB (plain Java, testable off the car).
 * These are exactly the commands from the README that used to be typed in atvTools.
 */
final class SetupCommands {
    static final String PKG = "io.github.ramparc.hotspotkeeper";
    static final String DIR = "/data/local/tmp";
    static final String SCRIPT = DIR + "/hk_watchdog.sh";
    static final String STARTED = "HK_STARTED";
    static final String WRITTEN = "HK_WRITTEN";

    private SetupCommands() {}

    /** One-time permissions and settings (each is harmless to repeat). */
    static List<String> grants() {
        List<String> c = new ArrayList<>();
        c.add("pm grant " + PKG + " android.permission.WRITE_SECURE_SETTINGS");
        c.add("pm grant " + PKG + " android.permission.ACCESS_FINE_LOCATION");
        c.add("dumpsys deviceidle whitelist +" + PKG);
        c.add("cmd appops set " + PKG + " RUN_ANY_IN_BACKGROUND allow");
        c.add("cmd notification allow_listener " + PKG + "/" + PKG + ".ReviveListener");
        c.add("settings put global wifi_scan_throttle_enabled 0");
        return c;
    }

    /**
     * Writes the helper script to /data/local/tmp in small pieces (base64, so no quoting
     * problems), then prints WRITTEN. The last command falls back to copying the file the
     * app exported to its own folder on the shared storage.
     */
    static List<String> writeScript(String scriptText) {
        String b64 = Base64.getEncoder().encodeToString(scriptText.getBytes(StandardCharsets.UTF_8));
        String tmp = DIR + "/hk_watchdog.b64";
        List<String> c = new ArrayList<>();
        c.add("rm -f " + tmp);
        for (int i = 0; i < b64.length(); i += 1500) {
            c.add("echo -n '" + b64.substring(i, Math.min(b64.length(), i + 1500)) + "' >> " + tmp);
        }
        c.add("{ base64 -d " + tmp + " > " + SCRIPT + " || cp /sdcard/Android/data/" + PKG
                + "/files/hk_watchdog.sh " + SCRIPT + "; } 2>/dev/null; rm -f " + tmp
                + "; [ -s " + SCRIPT + " ] && chmod 755 " + SCRIPT + " && echo " + WRITTEN);
        return c;
    }

    /** Starts the helper in its own session so it outlives this connection. */
    static String startHelper() {
        // Stop an older helper first, so a newer script version takes over.
        return "kill $(cat " + DIR + "/hk_watchdog.pid 2>/dev/null) 2>/dev/null; sleep 1; "
                + "setsid sh " + SCRIPT + " >/dev/null 2>&1 </dev/null & sleep 1; "
                + "kill -0 $(cat " + DIR + "/hk_watchdog.pid 2>/dev/null) 2>/dev/null && echo " + STARTED;
    }
}
