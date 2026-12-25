package io.github.ramparc.hotspotkeeper;

import android.content.Context;

/** The hotspot keeper's log lines: they go into the app's one log, hk.log. */
final class HsLog {
    private HsLog() {}

    static void log(Context c, String msg) { HkLog.log(c, msg); }

    static void problem(Context c, String msg) { HkLog.problem(c, msg); }

    static void warn(Context c, String msg) { HkLog.warn(c, msg); }
}
