package io.github.ramparc.hotspotkeeper;

import android.content.Context;

import java.io.File;

/**
 * The app's own log file, because BYD hides normal app logs. Read it from atvTools with:
 *   tail -50 /sdcard/Android/data/io.github.ramparc.hotspotkeeper/files/hk.log
 * Nothing private is ever written (no passwords).
 */
final class HkLog {
    static final String NAME = "hk.log";

    private HkLog() {}

    static void problem(Context c, String msg) { log(c, "PROBLEM: " + msg); }

    static void warn(Context c, String msg) { log(c, "WARNING: " + msg); }

    static void log(Context c, String msg) { LogFile.HK.log(c, msg); }

    static File file(Context c) { return LogFile.HK.file(c); }

    static java.util.List<String> tail(Context c, int n) { return LogFile.HK.tail(c, n); }

    static int problemsSince(Context c, int hours) { return LogFile.HK.problemsSince(c, hours); }
}
