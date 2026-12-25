package io.github.ramparc.hotspotkeeper;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * One of the app's own log files (BYD hides normal app logs). Lines look like
 * "[12-17 21:04:31] text". Labels: "PROBLEM:" something didn't work, "WARNING:" unexpected
 * but handled, "CRASH:" the app crashed. Kept small: past maxBytes only the newest half is
 * kept. Nothing private is ever written (no passwords, no locations).
 */
final class LogFile {
    /** hk.log: everything Hotspot Keeper does (setup, helper, the hotspot). */
    static final LogFile HK = new LogFile("hk.log", 160 * 1024);

    private static final SimpleDateFormat TIME = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US);

    final String name;
    private final long maxBytes;

    private LogFile(String name, long maxBytes) {
        this.name = name;
        this.maxBytes = maxBytes;
    }

    File file(Context c) {
        File dir = c.getExternalFilesDir(null);
        return dir == null ? null : new File(dir, name);
    }

    synchronized void log(Context c, String msg) {
        Log.i(KeeperService.TAG, msg);
        try {
            File f = file(c);
            if (f == null) return;
            if (f.length() > maxBytes) trim(f);
            String line;
            synchronized (TIME) {
                line = "[" + TIME.format(new Date()) + "] " + msg + "\n";
            }
            try (FileOutputStream out = new FileOutputStream(f, true)) {
                out.write(line.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
            // logging must never break the app
        }
    }

    /** The last `n` lines (newest last), for the screen. */
    synchronized java.util.List<String> tail(Context c, int n) {
        java.util.LinkedList<String> out = new java.util.LinkedList<>();
        File f = file(c);
        if (f == null || !f.isFile()) return out;
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            long start = Math.max(0, raf.length() - 32 * 1024);
            byte[] b = new byte[(int) (raf.length() - start)];
            raf.seek(start);
            raf.readFully(b);
            String[] lines = new String(b, StandardCharsets.UTF_8).split("\n");
            for (int i = start > 0 ? 1 : 0; i < lines.length; i++) { // skip a cut first line
                if (lines[i].isEmpty()) continue;
                out.add(lines[i]);
                if (out.size() > n) out.removeFirst();
            }
        } catch (Exception ignored) {
            // nothing to show
        }
        return out;
    }

    /** True for PROBLEM, WARNING and CRASH lines. */
    static boolean isProblemOrWarning(String line) {
        return line.contains("] PROBLEM:") || line.contains("] WARNING:") || line.contains("] CRASH:");
    }

    /** How many PROBLEM / CRASH lines in the last `hours` (from the newest part of the log). */
    int problemsSince(Context c, int hours) {
        long since = System.currentTimeMillis() - hours * 3_600_000L;
        int count = 0;
        for (String line : tail(c, 500)) {
            if (!line.contains("] PROBLEM:") && !line.contains("] CRASH:")) continue;
            long t = timeOf(line);
            if (t != 0 && t >= since) count++;
        }
        return count;
    }

    /** The time of a "[MM-dd HH:mm:ss] …" line (this year, or last year if in the future), else 0. */
    static long timeOf(String line) {
        if (line.length() < 16 || line.charAt(0) != '[') return 0;
        try {
            java.util.Calendar now = java.util.Calendar.getInstance();
            java.util.Calendar t = java.util.Calendar.getInstance();
            synchronized (TIME) {
                t.setTime(TIME.parse(line.substring(1, 15)));
            }
            t.set(java.util.Calendar.YEAR, now.get(java.util.Calendar.YEAR));
            if (t.after(now)) t.add(java.util.Calendar.YEAR, -1); // logged last December
            return t.getTimeInMillis();
        } catch (Exception e) {
            return 0;
        }
    }

    /** Keeps the newest half of the file. */
    private void trim(File f) throws Exception {
        byte[] keep;
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            long start = raf.length() / 2;
            keep = new byte[(int) (raf.length() - start)];
            raf.seek(start);
            raf.readFully(keep);
        }
        int nl = 0;
        while (nl < keep.length && keep[nl] != '\n') nl++; // start at a whole line
        int from = Math.min(nl + 1, keep.length);
        try (FileOutputStream out = new FileOutputStream(f, false)) {
            out.write(keep, from, keep.length - from);
        }
    }
}
