package io.github.ramparc.hotspotkeeper;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * Updates from GitHub. Each build that GitHub Actions finishes is published as a release with the
 * APK and its SHA-256; Hotspot Keeper looks at the newest release, and when it is newer than this one it
 * downloads the APK, checks the SHA-256 and installs it over the car's own ADB ("pm install -r").
 * Android only accepts it if it is signed with the same key as the Hotspot Keeper already installed.
 *
 * Releases come from the public Hotspot-Keeper repository.
 * No token is used or stored.
 */
final class Updater {
    static final String[] REPOS = {"ramparc/Hotspot-Keeper"};
    private static final long AUTO_EVERY_MS = 6 * 3600_000L;
    private static final Object LOCK = new Object();
    private static volatile boolean busy, checking;
    /**
     * Update checks get their own lane: with no internet a check can take up to a minute, and
     * it mustn't hold up the car's buttons, the hotspot keeper or the screen.
     */
    private static final java.util.concurrent.ExecutorService NET =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "hk-update-check");
                t.setDaemon(true);
                return t;
            });

    interface Progress {
        void update(String line);
    }

    static final class Release {
        String version = "", notes = "", apkUrl = "", shaUrl = "", repo = "";
        long size;
    }

    private static SharedPreferences p(Context c) {
        return c.getSharedPreferences("update", Context.MODE_PRIVATE);
    }

    // ---------------------------------------------------------------- what the screen reads

    static String installedVersion(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return pi.versionName == null ? "?" : pi.versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    /** The newer version found on GitHub, or "" if this car already has the newest. */
    static String available(Context c) {
        String v = p(c).getString("version", "");
        return !v.isEmpty() && newer(v, installedVersion(c)) ? v : "";
    }

    static String notes(Context c) { return p(c).getString("notes", ""); }

    static long lastCheck(Context c) { return p(c).getLong("checked", 0); }

    /** Why the last check failed, or "" if it worked. */
    static String lastError(Context c) { return p(c).getString("error", ""); }

    static boolean isBusy() { return busy; }

    // ---------------------------------------------------------------- checking

    /** Checks if the last check is older than six hours (car start, every few hours). */
    static void checkIfDue(Context c) {
        if (System.currentTimeMillis() - lastCheck(c) < AUTO_EVERY_MS) return;
        checkAsync(c, null);
    }

    /**
     * Checks on the update lane, then runs `after` (on that lane; may be null). A check already
     * running isn't queued again.
     */
    static void checkAsync(Context c, Runnable after) {
        if (checking) return;
        checking = true;
        final Context app = c.getApplicationContext();
        try {
            NET.execute(() -> {
                try {
                    check(app);
                } finally {
                    checking = false;
                }
                if (after != null) after.run();
            });
        } catch (java.util.concurrent.RejectedExecutionException e) {
            checking = false;
        }
    }

    static boolean isChecking() { return checking; }

    /** Asks GitHub for the newest release and remembers it. Call off the main thread. */
    static boolean check(Context c) {
        synchronized (LOCK) {
            String before = available(c);
            String error = "";
            Release found = null;
            for (String repo : REPOS) {
                try {
                    found = latest(repo);
                    if (found != null) break;
                } catch (IOException e) {
                    error = e.getMessage() == null ? e.toString() : e.getMessage();
                } catch (Exception e) {
                    error = "unreadable answer from GitHub (" + e.getClass().getSimpleName() + ")";
                }
            }
            SharedPreferences.Editor e = p(c).edit().putLong("checked", System.currentTimeMillis());
            if (found == null) {
                if (error.isEmpty()) error = "no release with an APK on GitHub yet";
                e.putString("error", error).apply();
                HkLog.warn(c, "Update: couldn't check GitHub: " + error);
                return false;
            }
            e.putString("error", "").putString("version", found.version).putString("notes", found.notes)
                    .putString("apk", found.apkUrl).putString("sha", found.shaUrl)
                    .putString("repo", found.repo).putLong("size", found.size).apply();
            String now = available(c);
            if (!now.isEmpty() && !now.equals(before)) {
                HkLog.log(c, "Update: Hotspot Keeper " + now + " is ready on GitHub (this car has " + installedVersion(c) + ")");
            }
            return true;
        }
    }

    /** The newest release of a repository that has a Hotspot Keeper APK, or null (404: private or none). */
    private static Release latest(String repo) throws Exception {
        HttpURLConnection h = open("https://api.github.com/repos/" + repo + "/releases/latest");
        h.setRequestProperty("Accept", "application/vnd.github+json");
        int code = h.getResponseCode();
        if (code == 404) {
            h.disconnect();
            return null;
        }
        if (code != 200) {
            h.disconnect();
            throw new IOException("GitHub answered " + code + (code == 403 ? " (too many checks, try later)" : ""));
        }
        String body;
        try (InputStream in = h.getInputStream()) {
            body = new String(readAll(in), "UTF-8");
        } finally {
            h.disconnect();
        }
        JSONObject j = new JSONObject(body);
        Release r = new Release();
        r.repo = repo;
        JSONArray assets = j.optJSONArray("assets");
        if (assets == null) return null;
        for (int i = 0; i < assets.length(); i++) {
            JSONObject a = assets.getJSONObject(i);
            String name = a.optString("name");
            String url = a.optString("browser_download_url");
            if (name.matches("HotspotKeeper-.+\\.apk")) {
                r.apkUrl = url;
                r.size = a.optLong("size");
                r.version = name.substring("HotspotKeeper-".length(), name.length() - ".apk".length());
            } else if (name.matches("HotspotKeeper-.+\\.apk\\.sha256")) {
                r.shaUrl = url;
            }
        }
        if (r.apkUrl.isEmpty() || r.version.isEmpty()) return null;
        r.notes = j.isNull("body") ? "" : shortNotes(j.optString("body"));
        return r;
    }

    /** The release's own changes (the CHANGELOG part), without the install and verify sections. */
    private static String shortNotes(String body) {
        if (body == null) return "";
        int cut = body.indexOf("### Install");
        String s = (cut >= 0 ? body.substring(0, cut) : body).replace("**", "").replace("\r", "").trim();
        return s.length() > 600 ? s.substring(0, 600).trim() + " …" : s;
    }

    // ---------------------------------------------------------------- installing

    /**
     * Downloads the newer APK, checks its SHA-256 and installs it over the car's ADB. Hotspot Keeper is
     * closed by Android while it installs and comes back by itself afterwards. Call off the main
     * thread; returns a problem to show, or null when the install has started.
     */
    static String install(Context c, Progress shown) {
        if (busy) return "An update is already being installed";
        busy = true;
        try {
            String version = available(c);
            if (version.isEmpty()) return "Hotspot Keeper " + installedVersion(c) + " is already the newest";
            SharedPreferences s = p(c);
            String apkUrl = s.getString("apk", ""), shaUrl = s.getString("sha", "");
            long size = s.getLong("size", 0);
            if (!AdbSetup.wasAllowed(c) || !AdbSetup.isAdbReady(c)) {
                return "Installing needs wireless debugging (System tab: Grant access). You can also install "
                        + "HotspotKeeper-" + version + ".apk from GitHub by hand.";
            }

            File dir = new File(c.getExternalFilesDir(null), "update");
            if (!dir.isDirectory() && !dir.mkdirs()) return "Couldn't make the download folder";
            File[] old = dir.listFiles();
            if (old != null) for (File f : old) //noinspection ResultOfMethodCallIgnored
                f.delete();
            File apk = new File(dir, "HotspotKeeper-" + version + ".apk");

            shown.update("Downloading Hotspot Keeper " + version + " …");
            String sum = download(apkUrl, apk, size, shown, version);
            if (!shaUrl.isEmpty()) {
                String want = fetchText(shaUrl).trim().split("\\s+")[0].toLowerCase(Locale.US);
                if (!want.equals(sum)) {
                    //noinspection ResultOfMethodCallIgnored
                    apk.delete();
                    HkLog.problem(c, "Update: the downloaded APK doesn't match its SHA-256, not installed");
                    return "The download doesn't match GitHub's checksum: not installed. Try again.";
                }
            }

            shown.update("Installing Hotspot Keeper " + version + " · Hotspot Keeper closes and comes back by itself …");
            HkLog.log(c, "Update: installing Hotspot Keeper " + version + " (from " + installedVersion(c) + ", SHA-256 checked)");
            String tmp = "/data/local/tmp/hotspotkeeper-update.apk";
            String cmd = "cp " + AdbSetup.sq(apk.getAbsolutePath()) + " " + tmp
                    + " && pm install -r " + tmp + " 2>&1; rm -f " + tmp;
            String out;
            try (AdbLocal adb = AdbSetup.open(c)) {
                if (adb == null) return "Couldn't reach the car's ADB to install";
                out = adb.shell(cmd, 120_000);
            } catch (Exception e) {
                // Android stops Hotspot Keeper while it replaces it, which can cut this connection: fine.
                return null;
            }
            if (out != null && out.contains("Success")) return null;
            String why = out == null ? "no answer" : out.trim();
            if (why.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE")) {
                why = "the APK is signed with a different key than the Hotspot Keeper on this car";
            }
            HkLog.problem(c, "Update: install failed: " + why);
            return "Install failed: " + why;
        } catch (Exception e) {
            HkLog.problem(c, "Update: " + e);
            return "Update failed: " + (e.getMessage() == null ? e.toString() : e.getMessage());
        } finally {
            busy = false;
        }
    }

    /** Downloads to a file and returns its SHA-256 (hex). */
    private static String download(String url, File to, long size, Progress shown, String version) throws Exception {
        HttpURLConnection h = open(url);
        h.setReadTimeout(30_000);
        int code = h.getResponseCode();
        if (code != 200) {
            h.disconnect();
            throw new IOException("download answered " + code);
        }
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        long total = size > 0 ? size : h.getContentLength();
        long got = 0;
        int lastPct = -1;
        try (InputStream in = h.getInputStream(); OutputStream out = new FileOutputStream(to)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                md.update(buf, 0, n);
                got += n;
                if (total > 0) {
                    int pct = (int) (got * 100 / total);
                    if (pct / 10 != lastPct / 10) {
                        lastPct = pct;
                        shown.update("Downloading Hotspot Keeper " + version + " · " + pct + "%");
                    }
                }
            }
        } finally {
            h.disconnect();
        }
        if (total > 0 && got != total) throw new IOException("download stopped at " + got + " of " + total + " bytes");
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) sb.append(String.format(Locale.US, "%02x", b));
        return sb.toString();
    }

    private static String fetchText(String url) throws Exception {
        HttpURLConnection h = open(url);
        try (InputStream in = h.getInputStream()) {
            return new String(readAll(in), "UTF-8");
        } finally {
            h.disconnect();
        }
    }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        h.setConnectTimeout(15_000);
        h.setReadTimeout(15_000);
        h.setInstanceFollowRedirects(true);
        h.setRequestProperty("User-Agent", "HotspotKeeper-car-app");
        return h;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[16 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        return b.toByteArray();
    }

    /** True if version a is newer than b ("1.6.10" > "1.6.9"). */
    static boolean newer(String a, String b) {
        String[] x = a.split("[^0-9]+"), y = b.split("[^0-9]+");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length && !x[i].isEmpty() ? Integer.parseInt(x[i]) : 0;
            int q = i < y.length && !y[i].isEmpty() ? Integer.parseInt(y[i]) : 0;
            if (p != q) return p > q;
        }
        return false;
    }
}
