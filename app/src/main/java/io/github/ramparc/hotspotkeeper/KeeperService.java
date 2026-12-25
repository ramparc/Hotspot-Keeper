package io.github.ramparc.hotspotkeeper;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Runs in the background and hosts the hotspot keeper (Hotspot.java, the same keeper as
 * Ignite's Hotspot tab). It also keeps the background helper running and the car's wireless
 * debugging on, which the keeper needs for its connect requests.
 */
public class KeeperService extends Service {
    static final String TAG = "HotspotKeeper";
    /** What the screen asks for: one of the ACTION_ values below. */
    static final String EXTRA_ACTION = "action";
    /** Who started the service, for the log. */
    static final String EXTRA_FROM = "from";
    /** Sent by the background helper (hk_watchdog.sh) when the hotspot may be back. */
    static final String EXTRA_KICK = "kick";
    static final String ACTION_HOTSPOT_APPLY = "hotspot_apply";
    static final String ACTION_HOTSPOT_CHANGED = "hotspot_changed";
    static final String ACTION_HOTSPOT_PAUSE = "hotspot_pause";
    static final String ACTION_HOTSPOT_KICK = "hotspot_kick";

    private static final String CHANNEL_ID = "keeper";
    private static final int NOTIF_ID = 1;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService work = Executors.newSingleThreadExecutor();
    /** The hotspot keeper, running inside this service. */
    private volatile Hotspot hotspot;
    /** For the screen (same process): the running keeper, or null. */
    static volatile Hotspot keeper;

    private boolean started = false;
    private int helperFails = 0;

    private void onWork(Runnable r) {
        try {
            work.execute(r);
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // service is closing
        }
    }

    /** Every minute: keep the background helper and car debugging up, and the keeper running. */
    private final Runnable helperMonitor = new Runnable() {
        @Override
        public void run() {
            onWork(() -> AdbSetup.ensureDebuggingOn(KeeperService.this));
            if (hotspot != null && !hotspot.running() && HsConfig.keeperWanted(KeeperService.this)) {
                hotspot.start("hotspot saved");
            }
            if (HelperScript.isAlive(KeeperService.this)) {
                helperFails = 0;
                handler.postDelayed(this, 60_000);
                return;
            }
            handler.postDelayed(this, 15_000);
            if (helperFails++ == 0) HkLog.warn(KeeperService.this, "background helper not running: starting it");
            AdbSetup.startHelperQuietly(KeeperService.this, r -> handler.post(() -> onHelper(r)));
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        installCrashLogger(getApplicationContext());
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL_ID, "Hotspot Keeper",
                NotificationManager.IMPORTANCE_MIN));
        startForeground(NOTIF_ID, notification("Running"));
        HelperScript.export(this);
        HelperScript.writeSsid(this);
        hotspot = new Hotspot(this);
        keeper = hotspot;
        handler.post(() -> hotspot.start("Hotspot Keeper started"));
        // Updates: look at GitHub about a minute after start-up, then every few hours.
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                Updater.checkIfDue(KeeperService.this);
                handler.postDelayed(this, 3600_000L);
            }
        }, 60_000);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getStringExtra(EXTRA_ACTION);
        boolean kick = ACTION_HOTSPOT_KICK.equals(action)
                || (intent != null && intent.getBooleanExtra(EXTRA_KICK, false));
        if (!started) {
            started = true;
            String from = intent == null ? null : intent.getStringExtra(EXTRA_FROM);
            HkLog.log(this, "──────── Hotspot Keeper " + appVersion() + " started by: "
                    + (from != null ? from : kick ? "background helper" : "Android (restarted the service)")
                    + " · Android " + android.os.Build.VERSION.RELEASE + " · " + android.os.Build.DISPLAY);
        }
        if (action == null && !kick) {
            // Plain start (app opened, Grant access done, boot, or brought back by the helper):
            // check the helper now, and keep checking every minute.
            handler.removeCallbacks(helperMonitor);
            handler.post(helperMonitor);
        }
        if (kick) {
            if (hotspot != null) hotspot.kick();
        } else if (ACTION_HOTSPOT_APPLY.equals(action)) {
            if (hotspot != null) hotspot.applyNow("Apply on the Hotspot tab");
        } else if (ACTION_HOTSPOT_CHANGED.equals(action)) {
            HelperScript.writeSsid(this);
            if (hotspot != null) hotspot.settingsChanged();
        } else if (ACTION_HOTSPOT_PAUSE.equals(action)) {
            if (hotspot != null) hotspot.pauseChanged();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        if (hotspot != null) hotspot.destroy();
        keeper = null;
        handler.removeCallbacksAndMessages(null);
        work.shutdownNow();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ---------------------------------------------------------------- Helper

    private void onHelper(AdbSetup.HelperResult r) {
        switch (r) {
            case STARTED:
                helperFails = 0;
                HsConfig.setHelperSeen(this, System.currentTimeMillis());
                HkLog.log(this, "Background helper started");
                break;
            case NOT_SET_UP:
                handler.removeCallbacks(helperMonitor); // nothing to do until Grant access
                updateNotification("Open Hotspot Keeper and tap Grant access");
                break;
            case NOT_ALLOWED:
                HkLog.problem(this, "the car no longer allows Hotspot Keeper's debugging access: tap Grant access again");
                updateNotification("Open Hotspot Keeper and tap Grant access again");
                break;
            case ADB_OFF:
                if (helperFails == 1) HkLog.warn(this, "background helper can't start yet: car debugging off");
                break;
            default:
                break;
        }
    }

    // ---------------------------------------------------------------- Notification

    private void updateNotification(String s) {
        getSystemService(NotificationManager.class).notify(NOTIF_ID, notification(s));
    }

    private Notification notification(String text) {
        PendingIntent pi = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Hotspot Keeper")
                .setContentText(text)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    private String appVersion() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    /** Writes any crash to the app's own log before the app closes. */
    private static void installCrashLogger(final Context app) {
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        if (prev instanceof CrashLogger) return;
        Thread.setDefaultUncaughtExceptionHandler(new CrashLogger(app, prev));
    }

    private static final class CrashLogger implements Thread.UncaughtExceptionHandler {
        private final Context app;
        private final Thread.UncaughtExceptionHandler prev;

        CrashLogger(Context app, Thread.UncaughtExceptionHandler prev) {
            this.app = app;
            this.prev = prev;
        }

        @Override
        public void uncaughtException(Thread t, Throwable e) {
            try {
                java.io.StringWriter sw = new java.io.StringWriter();
                e.printStackTrace(new java.io.PrintWriter(sw));
                String trace = sw.toString();
                if (trace.length() > 2_000) trace = trace.substring(0, 2_000);
                HkLog.log(app, "CRASH: in " + t.getName() + ": " + trace.replace("\n", " | "));
            } catch (Throwable ignored) {}
            if (prev != null) prev.uncaughtException(t, e);
        }
    }
}
