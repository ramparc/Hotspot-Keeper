package io.github.ramparc.hotspotkeeper;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Copies the background helper script out of the app to
 * /sdcard/Android/data/io.github.ramparc.hotspotkeeper/files/hk_watchdog.sh,
 * where the ADB shell (atvTools) can copy it to /data/local/tmp and start it.
 */
final class HelperScript {
    static final String NAME = "hk_watchdog.sh";

    /** Command to paste into atvTools' Shell (or after "adb shell"). */
    static final String START_COMMAND =
            "cp /sdcard/Android/data/io.github.ramparc.hotspotkeeper/files/hk_watchdog.sh /data/local/tmp/"
            + " && setsid sh /data/local/tmp/hk_watchdog.sh >/dev/null 2>&1 </dev/null &";

    /** The helper pings about once a minute; older than this means it isn't running. */
    static final long ALIVE_WINDOW_MS = 3 * 60_000;

    private HelperScript() {}

    static void export(Context c) {
        try {
            File dir = c.getExternalFilesDir(null);
            if (dir == null) return;
            File out = new File(dir, NAME);
            try (InputStream in = c.getAssets().open(NAME);
                 OutputStream os = new FileOutputStream(out)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
            }
            //noinspection ResultOfMethodCallIgnored
            out.setReadable(true, false);
        } catch (Exception e) {
            Log.w(KeeperService.TAG, "Could not write helper script", e);
        }
    }

    /** Writes the hotspot name for the helper script (it can't read the app's settings). */
    static void writeSsid(Context c) {
        try {
            File dir = c.getExternalFilesDir(null);
            if (dir == null) return;
            try (OutputStream os = new FileOutputStream(new File(dir, "hk_ssid"))) {
                os.write(HsConfig.ssid(c).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        } catch (Exception e) {
            Log.w(KeeperService.TAG, "Could not write hotspot name for the helper", e);
        }
    }

    static boolean isAlive(Context c) {
        long seen = HsConfig.helperSeen(c);
        long now = System.currentTimeMillis();
        // A full restart kills the helper. A ping from before this boot doesn't count,
        // even if it was less than ALIVE_WINDOW_MS ago.
        long bootedAt = now - android.os.SystemClock.elapsedRealtime();
        return seen > bootedAt && now - seen < ALIVE_WINDOW_MS;
    }
}
