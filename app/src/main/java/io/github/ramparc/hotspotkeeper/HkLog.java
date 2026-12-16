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
 * The app's own log file, because BYD hides normal app logs. Read it from atvTools with:
 *   tail -50 /sdcard/Android/data/io.github.ramparc.hotspotkeeper/files/hk.log
 * Kept small: when it passes 128 KB, only the newest half is kept.
 */
final class HkLog {
    static final String NAME = "hk.log";
    private static final long MAX_BYTES = 128 * 1024;
    private static final SimpleDateFormat TIME =
            new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US);

    private HkLog() {}

    static synchronized void log(Context c, String msg) {
        Log.i(KeeperService.TAG, msg);
        try {
            File dir = c.getExternalFilesDir(null);
            if (dir == null) return;
            File f = new File(dir, NAME);
            if (f.length() > MAX_BYTES) trim(f);
            String line = "[" + TIME.format(new Date()) + "] " + msg + "\n";
            try (FileOutputStream out = new FileOutputStream(f, true)) {
                out.write(line.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
            // logging must never break the app
        }
    }

    /** Keeps the newest half of the file. */
    private static void trim(File f) throws Exception {
        byte[] keep;
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            long start = raf.length() / 2;
            keep = new byte[(int) (raf.length() - start)];
            raf.seek(start);
            raf.readFully(keep);
        }
        int nl = 0;
        while (nl < keep.length && keep[nl] != '\n') nl++; // start at a whole line
        try (FileOutputStream out = new FileOutputStream(f, false)) {
            out.write(keep, Math.min(nl + 1, keep.length), keep.length - Math.min(nl + 1, keep.length));
        }
    }
}
