package io.github.ramparc.hotspotkeeper;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** The app screen, in the same look as Ignite: a Hotspot tab and a System tab. */
public class MainActivity extends Activity {
    static final int BG = 0xFF0E1116;
    static final int CARD = 0xFF171B22;
    static final int CARD_EDGE = 0xFF252B36;
    static final int TEXT = 0xFFE6EAF0;
    static final int MUTED = 0xFF8B95A5;
    static final int ACCENT = 0xFF3B82F6;
    static final int GREEN = 0xFF22C55E;
    static final int AMBER = 0xFFF59E0B;
    static final int RED = 0xFFEF4444;
    static final int GREY = 0xFF6B7280;
    static final int BUTTON = 0xFF222834;

    private static final String[] TABS = {"Hotspot", "System"};
    private static final int[] TAB_ICONS = {R.drawable.ig_wifi, R.drawable.ig_chip};
    static final int TAB_HOTSPOT = 0, TAB_SYSTEM = 1;
    /** Opens the app on this tab (the hotspot "not answering" pop-up opens Hotspot). */
    static final String EXTRA_TAB = "tab";

    final Handler handler = new Handler(Looper.getMainLooper());
    /** One background lane for the screen's reads (debugging check, log). */
    private final java.util.concurrent.ExecutorService bg =
            java.util.concurrent.Executors.newSingleThreadExecutor();

    void inBackground(Runnable r) {
        try {
            bg.execute(r);
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // screen closing
        }
    }

    private int ticks = 0;
    private boolean adbChecking = false;
    private boolean wide;

    private final Button[] tabButtons = new Button[TABS.length];
    private final View[] tabViews = new View[TABS.length];
    private int tab = 0;
    private HotspotTab hotspotTab;

    private TextView statusDot, statusText, statusSub;
    // System
    private TextView helperChip, helperDetail, adbChip, adbDetail, hsChip, hsDetail, setupStatus;
    private Button setupButton;

    private final Runnable refresher = new Runnable() {
        @Override
        public void run() {
            showStatus();
            if (tab == TAB_SYSTEM && ticks % 4 == 0) refreshSystem(); // System tab only, every 8 s
            if (tab == TAB_HOTSPOT) hotspotTab.refresh();
            ticks++;
            handler.postDelayed(this, 2_000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        HkLog.log(this, "App screen opened");
        startForegroundService(new Intent(this, KeeperService.class).putExtra(KeeperService.EXTRA_FROM, "app screen"));
        wide = getResources().getConfiguration().screenWidthDp >= 900;
        setContentView(buildUi());
        openTabFrom(getIntent());
        askToRunInBackground();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        openTabFrom(intent);
    }

    private void openTabFrom(Intent i) {
        int t = i == null ? -1 : i.getIntExtra(EXTRA_TAB, -1);
        if (t >= 0 && t < TABS.length) showTab(t);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code == HotspotTab.REQ_LOCATION && results.length > 0
                && results[0] == PackageManager.PERMISSION_GRANTED && hotspotTab != null) {
            hotspotTab.startSearch();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.removeCallbacks(refresher);
        handler.post(refresher);
    }

    @Override
    protected void onPause() {
        if (hotspotTab != null) hotspotTab.onHide();
        handler.removeCallbacks(refresher);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        bg.shutdownNow();
        super.onDestroy();
    }

    // ================================================================ Layout

    private View buildUi() {
        LinearLayout root = column();
        root.setBackgroundColor(BG);
        root.setPadding(dp(24), dp(12), dp(24), dp(8));
        root.addView(header());
        root.addView(statusCard());

        LinearLayout tabs = new LinearLayout(this);
        tabs.setPadding(0, 0, 0, dp(10));
        for (int i = 0; i < TABS.length; i++) {
            final int t = i;
            tabButtons[i] = button(TABS[i], false);
            tabButtons[i].setSingleLine(true);
            tabButtons[i].setPadding(dp(6), dp(9), dp(6), dp(9));
            tabButtons[i].setOnClickListener(v -> showTab(t));
            if (i > 0) tabs.addView(new View(this), new LinearLayout.LayoutParams(dp(8), 1));
            tabs.addView(tabButtons[i], new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        root.addView(tabs, fullWidth());

        FrameLayout content = new FrameLayout(this);
        hotspotTab = new HotspotTab(this);
        tabViews[TAB_HOTSPOT] = hotspotTab.build();
        tabViews[TAB_SYSTEM] = twoColumns(new View[]{systemCard()}, new View[]{updateCard(), logCard()});
        for (View v : tabViews) content.addView(v);
        root.addView(content, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        showTab(AdbSetup.wasAllowed(this) ? TAB_HOTSPOT : TAB_SYSTEM); // first time: System, for Grant access
        HelperScript.export(this);
        return root;
    }

    private void showTab(int t) {
        if (tab == TAB_HOTSPOT && t != TAB_HOTSPOT && hotspotTab != null) hotspotTab.onHide();
        tab = t;
        for (int i = 0; i < TABS.length; i++) {
            boolean sel = i == t;
            tabViews[i].setVisibility(sel ? View.VISIBLE : View.GONE);
            tabButtons[i].setBackground(pressable(sel ? ACCENT : BUTTON, sel ? ACCENT : CARD_EDGE));
            tabButtons[i].setTextColor(sel ? 0xFFFFFFFF : TEXT);
            boolean dot = i == TAB_SYSTEM && !Updater.available(this).isEmpty();
            tabButtons[i].setText(withIcon(TAB_ICONS[i], 20, sel, TABS[i] + (dot ? "  \u25CF" : "")));
        }
        if (t == TAB_SYSTEM) refreshSystem();
        if (t == TAB_HOTSPOT) hotspotTab.refresh();
    }

    /** Two columns on the wide car screen (last card of each fills down), one on narrow screens. */
    View twoColumns(View[] left, View[] right) {
        if (!wide) {
            LinearLayout one = column();
            for (View[] col : new View[][]{left, right}) for (View v : col) one.addView(v);
            return scroll(one);
        }
        LinearLayout cols = new LinearLayout(this);
        LinearLayout l = column(), r = column();
        for (View v : left) l.addView(v);
        for (View v : right) r.addView(v);
        fill(l.getChildAt(l.getChildCount() - 1));
        fill(r.getChildAt(r.getChildCount() - 1));
        cols.addView(scroll(l), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        cols.addView(new View(this), new LinearLayout.LayoutParams(dp(16), 1));
        cols.addView(scroll(r), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        return cols;
    }

    private View header() {
        LinearLayout h = new LinearLayout(this);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.setPadding(0, 0, 0, dp(10));
        android.widget.ImageView icon = new android.widget.ImageView(this);
        icon.setImageResource(getApplicationInfo().icon);
        h.addView(icon, new LinearLayout.LayoutParams(dp(36), dp(36)));
        LinearLayout titles = column();
        titles.setPadding(dp(12), 0, 0, 0);
        TextView title = text("Hotspot Keeper", 22, TEXT);
        title.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        titles.addView(title);
        titles.addView(text("Keeps your car on your phone's hotspot", 13, MUTED));
        h.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        String version = "";
        try {
            version = "v" + getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {}
        TextView v = text(version, 12, MUTED);
        v.setBackground(rounded(CARD, CARD_EDGE, 12));
        v.setPadding(dp(10), dp(4), dp(10), dp(4));
        h.addView(v);
        return h;
    }

    private View statusCard() {
        LinearLayout c = card();
        c.setPadding(dp(18), dp(10), dp(18), dp(10));
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        statusDot = new TextView(this);
        row.addView(statusDot, new LinearLayout.LayoutParams(dp(12), dp(12)));
        LinearLayout texts = column();
        texts.setPadding(dp(14), 0, 0, 0);
        statusText = text("", 17, TEXT);
        statusText.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        texts.addView(statusText);
        statusSub = text("", 12, MUTED);
        texts.addView(statusSub);
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        c.addView(row);
        return c;
    }

    /** The line at the top: is the car on the hotspot, and is the app set up. */
    private void showStatus() {
        String s, sub;
        int col;
        Hotspot k = KeeperService.keeper;
        boolean on = k != null && k.connected();
        if (!AdbSetup.wasAllowed(this)) {
            s = "Tap Grant access on the System tab";
            sub = "Needed once, with wireless debugging on";
            col = RED;
        } else if (!HsConfig.hasHotspot(this)) {
            s = "Add your phone's hotspot";
            sub = "On the Hotspot tab";
            col = AMBER;
        } else if (HsConfig.isPaused(this)) {
            s = "Paused: Wi-Fi left alone";
            sub = "Resumes by itself, or tap Resume on the Hotspot tab";
            col = GREY;
        } else if (on) {
            s = "Connected to " + HsConfig.ssid(this);
            long since = HsConfig.connectedSince(this);
            sub = since > 0 ? "For " + Hotspot.dur(System.currentTimeMillis() - since) : "Keeping the connection alive";
            col = GREEN;
        } else {
            String st = HsConfig.status(this);
            s = st.isEmpty() ? "Looking for " + HsConfig.ssid(this) : st;
            sub = "Joins by itself as soon as the hotspot is in range";
            col = s.contains("not answering") || s.contains("lost mobile data") ? RED : ACCENT;
        }
        statusText.setText(s);
        statusSub.setText(sub);
        statusDot.setBackground(rounded(col, col, 50));
    }

    // ================================================================ System tab

    private View systemCard() {
        LinearLayout c = card();
        c.addView(sectionTitle("System"));
        helperChip = chip();
        helperDetail = text("", 12, MUTED);
        c.addView(healthRow("Background helper", helperChip, helperDetail));
        adbChip = chip();
        adbDetail = text("", 12, MUTED);
        c.addView(healthRow("Wireless debugging", adbChip, adbDetail));
        hsChip = chip();
        hsDetail = text("", 12, MUTED);
        c.addView(healthRow("Hotspot keeper", hsChip, hsDetail));
        c.addView(spacer());
        setupStatus = text("", 12, MUTED);
        c.addView(setupStatus);
        setupButton = button("Grant access", true);
        setupButton.setOnClickListener(v -> runSetup());
        LinearLayout.LayoutParams lp = fullWidth();
        lp.topMargin = dp(10);
        c.addView(setupButton, lp);
        TextView info = text("Needed once, with wireless debugging on: lets Hotspot Keeper start with the car, "
                + "see Wi-Fi networks and join your hotspot.", 11, MUTED);
        info.setGravity(Gravity.CENTER_HORIZONTAL);
        info.setPadding(0, dp(8), 0, 0);
        c.addView(info, fullWidth());
        TextView thanks = text("The background helper is the idea of jasoisjaso's Nag Killer app. Thank you!", 11, MUTED);
        thanks.setGravity(Gravity.CENTER_HORIZONTAL);
        thanks.setPadding(0, dp(6), 0, 0);
        c.addView(thanks, fullWidth());
        return c;
    }

    private TextView updateChip, updateDetail, updateNotes;
    private Button updateCheck, updateInstall;

    /** Updates from GitHub: the newest build is found by itself; one tap installs it. */
    private View updateCard() {
        LinearLayout c = card();
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = sectionTitle("Updates");
        t.setPadding(0, 0, 0, 0);
        head.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        updateChip = chip();
        head.addView(updateChip);
        c.addView(head, fullWidth());
        updateDetail = text("", 12, MUTED);
        updateDetail.setPadding(0, dp(8), 0, 0);
        c.addView(updateDetail);
        updateNotes = text("", 12, TEXT);
        updateNotes.setPadding(0, dp(6), 0, 0);
        updateNotes.setMaxLines(5);
        updateNotes.setEllipsize(android.text.TextUtils.TruncateAt.END);
        c.addView(updateNotes);
        LinearLayout row = new LinearLayout(this);
        row.setPadding(0, dp(10), 0, 0);
        updateCheck = button("Check for updates", false);
        updateInstall = button("Install", true);
        row.addView(updateCheck, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(new View(this), new LinearLayout.LayoutParams(dp(8), 1));
        row.addView(updateInstall, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        c.addView(row, fullWidth());
        updateCheck.setOnClickListener(v -> {
            setChip(updateChip, "CHECKING", GREY);
            updateCheck.setEnabled(false);
            Updater.checkAsync(this, () -> runOnUiThread(() -> {
                updateCheck.setEnabled(true);
                showUpdate();
                showTab(tab);
            }));
            if (!Updater.isChecking()) updateCheck.setEnabled(true);
        });
        updateInstall.setOnClickListener(v -> {
            String version = Updater.available(this);
            if (version.isEmpty()) return;
            new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("Install Hotspot Keeper " + version + "?")
                    .setMessage("Hotspot Keeper downloads it from GitHub, checks it, and installs it over the car's "
                            + "debugging. It closes for a few seconds and comes back by itself; your hotspot "
                            + "and settings stay.")
                    .setPositiveButton("Install", (d, w) -> {
                        updateInstall.setEnabled(false);
                        updateCheck.setEnabled(false);
                        setChip(updateChip, "INSTALLING", ACCENT);
                        new Thread(() -> {
                            String problem = Updater.install(this, line -> runOnUiThread(() -> updateDetail.setText(line)));
                            runOnUiThread(() -> {
                                updateCheck.setEnabled(true);
                                if (problem != null) {
                                    showUpdate();
                                    updateDetail.setText(problem);
                                    setChip(updateChip, "NOT INSTALLED", AMBER);
                                }
                            });
                        }, "hk-update").start();
                    })
                    .setNegativeButton("Not now", null)
                    .show();
        });
        showUpdate();
        return c;
    }

    private void showUpdate() {
        if (updateChip == null) return;
        String mine = Updater.installedVersion(this), next = Updater.available(this);
        long when = Updater.lastCheck(this);
        String checked = when == 0 ? "not checked yet"
                : "checked " + new java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.US).format(new java.util.Date(when));
        String err = Updater.lastError(this);
        if (Updater.isBusy()) {
            setChip(updateChip, "INSTALLING", ACCENT);
        } else if (Updater.isChecking()) {
            setChip(updateChip, "CHECKING", GREY);
        } else if (!next.isEmpty()) {
            setChip(updateChip, next + " READY", ACCENT);
        } else if (!err.isEmpty()) {
            setChip(updateChip, "CAN'T CHECK", AMBER);
        } else {
            setChip(updateChip, when == 0 ? "NOT CHECKED" : "UP TO DATE", when == 0 ? GREY : GREEN);
        }
        updateDetail.setText("This car: Hotspot Keeper " + mine + " · " + checked
                + (err.isEmpty() || !next.isEmpty() ? "" : "\n" + err));
        String notes = next.isEmpty() ? "" : Updater.notes(this);
        updateNotes.setText(notes.isEmpty() ? "" : "What's new in " + next + ":\n" + notes);
        updateNotes.setVisibility(notes.isEmpty() ? View.GONE : View.VISIBLE);
        updateInstall.setVisibility(next.isEmpty() ? View.GONE : View.VISIBLE);
        updateInstall.setEnabled(!Updater.isBusy());
        updateInstall.setText("Install " + next);
    }

    private TextView logChip, logLines;
    private boolean problemsOnly = false;
    private Button[] logModeButtons;

    /** The log, on the screen: the newest lines, problems in red, warnings in amber. */
    private View logCard() {
        LinearLayout c = card();
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = sectionTitle("Log");
        t.setPadding(0, 0, 0, 0);
        head.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        logChip = chip();
        head.addView(logChip);
        c.addView(head, fullWidth());

        LinearLayout modes = new LinearLayout(this);
        modes.setPadding(0, dp(8), 0, dp(6));
        logModeButtons = new Button[]{button("All", false), button("Problems only", false)};
        for (int k = 0; k < logModeButtons.length; k++) {
            final boolean only = k == 1;
            logModeButtons[k].setOnClickListener(v -> {
                problemsOnly = only;
                showLog();
            });
            if (k > 0) modes.addView(new View(this), new LinearLayout.LayoutParams(dp(8), 1));
            modes.addView(logModeButtons[k], new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        c.addView(modes, fullWidth());

        logLines = text("", 11, MUTED);
        logLines.setTypeface(android.graphics.Typeface.MONOSPACE);
        logLines.setLineSpacing(dp(2), 1f);
        logLines.setBackground(rounded(BG, CARD_EDGE, 10));
        logLines.setPadding(dp(10), dp(8), dp(10), dp(8));
        c.addView(logLines, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        TextView where = text("Log: /sdcard/Android/data/io.github.ramparc.hotspotkeeper/files/hk.log", 11, MUTED);
        where.setPadding(0, dp(8), 0, 0);
        c.addView(where);
        return c;
    }

    private void showLog() {
        if (logLines == null) return;
        for (int k = 0; k < logModeButtons.length; k++) {
            boolean sel = (k == 1) == problemsOnly;
            logModeButtons[k].setBackground(pressable(sel ? ACCENT : BUTTON, sel ? ACCENT : CARD_EDGE));
            logModeButtons[k].setTextColor(sel ? 0xFFFFFFFF : TEXT);
        }
        final boolean only = problemsOnly;
        inBackground(() -> {
            int problems = HkLog.problemsSince(this, 24);
            java.util.List<String> all = new java.util.ArrayList<>();
            if (only) {
                for (String l : HkLog.tail(this, 500)) if (LogFile.isProblemOrWarning(l)) all.add(l);
            } else {
                all.addAll(HkLog.tail(this, 16));
            }
            handler.post(() -> drawLog(problems, all));
        });
    }

    private void drawLog(int problems, java.util.List<String> lines) {
        setChip(logChip, problems == 0 ? "NO PROBLEMS · 24 H" : problems + (problems == 1 ? " PROBLEM" : " PROBLEMS") + " · 24 H",
                problems == 0 ? GREEN : RED);
        while (lines.size() > 16) lines.remove(0);
        android.text.SpannableStringBuilder b = new android.text.SpannableStringBuilder();
        if (lines.isEmpty()) b.append(problemsOnly ? "No problems or warnings logged." : "The log is empty.");
        for (String l : lines) {
            // "[12-16 23:40:01] text" → "23:40:01  text", kept to one line
            String shown = l.length() > 16 && l.charAt(0) == '[' ? l.substring(7, 15) + "  " + l.substring(17) : "          " + l;
            if (shown.length() > 120) shown = shown.substring(0, 119) + "…";
            int start = b.length();
            b.append(shown).append('\n');
            int color = l.contains("PROBLEM:") || l.contains("CRASH:") ? RED
                    : l.contains("WARNING:") ? AMBER : l.contains("Back on") || l.contains("✓") ? GREEN : 0;
            if (color != 0) {
                b.setSpan(new android.text.style.ForegroundColorSpan(color), start, b.length() - 1,
                        android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        logLines.setText(b);
    }

    private void refreshSystem() {
        if (tab == TAB_SYSTEM) showLog();
        showUpdate();
        if (tab == TAB_SYSTEM && !Updater.isBusy() && !Updater.isChecking()
                && System.currentTimeMillis() - Updater.lastCheck(this) > 30 * 60_000L) {
            Updater.checkAsync(this, () -> runOnUiThread(() -> {
                showUpdate();
                showTab(tab);
            }));
        }
        showHotspotHealth();
        boolean helper = HelperScript.isAlive(this);
        setChip(helperChip, helper ? "RUNNING" : "NOT RUNNING", helper ? GREEN : AMBER);
        helperDetail.setText(helper ? "Brings Hotspot Keeper back after the car stops it"
                : AdbSetup.wasAllowed(this) ? "Restarts by itself within a minute; tap Grant access if it stays off"
                : "Tap Grant access once");
        if (adbChecking) return;
        adbChecking = true;
        inBackground(() -> {
            boolean on = AdbSetup.isAdbReady(this);
            handler.post(() -> {
                adbChecking = false;
                setChip(adbChip, on ? "ON" : "OFF", on ? GREEN : RED);
                adbDetail.setText(on ? "On (ADB) · Hotspot Keeper switches it back on if the car turns it off"
                        : "Off · turn on wireless debugging, then tap Grant access");
            });
        });
    }

    private void showHotspotHealth() {
        if (hsChip == null) return;
        boolean has = HsConfig.hasHotspot(this);
        boolean location = checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        Hotspot k = KeeperService.keeper;
        boolean on = k != null && k.connected();
        if (!has) {
            setChip(hsChip, "NOT SET UP", GREY);
            hsDetail.setText("Add your phone's hotspot on the Hotspot tab");
        } else if (!location) {
            setChip(hsChip, "NEEDS ACCESS", RED);
            hsDetail.setText("Tap Grant access once: lets Hotspot Keeper see Wi-Fi networks");
        } else if (HsConfig.isPaused(this)) {
            setChip(hsChip, "PAUSED", GREY);
            hsDetail.setText("Leaves Wi-Fi alone for now (Hotspot tab)");
        } else {
            setChip(hsChip, on ? "CONNECTED" : "SEARCHING", on ? GREEN : AMBER);
            hsDetail.setText(on ? "On " + HsConfig.ssid(this) : HsConfig.status(this));
        }
    }

    private void runSetup() {
        setupButton.setEnabled(false);
        new Thread(() -> {
            boolean ok = AdbSetup.runFull(this, msg -> handler.post(() -> setupStatus.setText(msg)));
            handler.post(() -> {
                setupButton.setEnabled(true);
                refreshSystem();
                if (ok) startForegroundService(new Intent(this, KeeperService.class)
                        .putExtra(KeeperService.EXTRA_FROM, "Grant access"));
            });
        }, "hk-setup").start();
    }

    // ================================================================ Helpers

    void action(String action, String message) {
        startForegroundService(new Intent(this, KeeperService.class).putExtra(KeeperService.EXTRA_ACTION, action));
        toast(message);
    }

    private void askToRunInBackground() {
        try {
            PowerManager pm = getSystemService(PowerManager.class);
            if (pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName())) {
                startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + getPackageName())));
            }
        } catch (Exception ignored) {
            // Grant access also allows background running over ADB.
        }
    }

    void toast(String s) {
        android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show();
    }

    void styleApply(Button b, boolean applied) {
        b.setText(applied ? "Applied \u2713" : "Apply");
        b.setEnabled(!applied);
        b.setBackground(applied ? rounded(0xFF14532D, 0xFF166534, 12) : pressable(BUTTON, CARD_EDGE));
        b.setTextColor(applied ? 0xFF86EFAC : TEXT);
    }

    /** Layout for the buttons at the very bottom of a card (same spot in both columns). */
    LinearLayout.LayoutParams bottomRow() {
        LinearLayout.LayoutParams lp = fullWidth();
        lp.topMargin = dp(12);
        return lp;
    }

    View fill(View card) {
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) card.getLayoutParams();
        lp.height = 0;
        lp.weight = 1f;
        lp.bottomMargin = 0;
        card.setLayoutParams(lp);
        return card;
    }

    View spacer() {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, 0, 1f));
        return v;
    }

    LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    ScrollView scroll(View content) {
        ScrollView s = new ScrollView(this);
        s.setFillViewport(true);
        s.setVerticalScrollBarEnabled(false);
        s.addView(content);
        return s;
    }

    LinearLayout card() {
        LinearLayout c = column();
        c.setBackground(rounded(CARD, CARD_EDGE, 16));
        c.setPadding(dp(18), dp(14), dp(18), dp(14));
        LinearLayout.LayoutParams lp = fullWidth();
        lp.bottomMargin = dp(10);
        c.setLayoutParams(lp);
        return c;
    }

    TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    TextView sectionTitle(String s) {
        TextView t = text("", 11, MUTED);
        t.setLetterSpacing(0.12f);
        t.setPadding(0, 0, 0, dp(6));
        setSectionTitle(t, s);
        return t;
    }

    /** A card's small capital title, with its icon when it has one. */
    void setSectionTitle(TextView t, String s) {
        int res = sectionIcon(s);
        String up = s.toUpperCase(java.util.Locale.US);
        t.setText(res == 0 ? up : withIcon(res, 16, false, up));
    }

    private static int sectionIcon(String s) {
        switch (s.toLowerCase(java.util.Locale.US)) {
            case "system": return R.drawable.ig_chip;
            case "log": return R.drawable.ig_log;
            case "updates": return R.drawable.ig_update;
            case "hotspot status": return R.drawable.ig_wifi;
            case "today": return R.drawable.ig_bars;
            case "your hotspot": return R.drawable.ig_phonelock;
            case "add new hotspot": return R.drawable.ig_phoneadd;
            default: return 0;
        }
    }

    /** Text with an icon in front of it, centred on the text (white on a selected blue button). */
    CharSequence withIcon(int res, int sizeDp, boolean white, String s) {
        android.graphics.drawable.Drawable d = getDrawable(res).mutate();
        if (white) d.setTint(0xFFFFFFFF);
        int gap = Math.max(dp(6), dp(sizeDp) / 2);
        android.graphics.drawable.Drawable inset = new android.graphics.drawable.InsetDrawable(d, 0, 0, gap, 0);
        inset.setBounds(0, 0, dp(sizeDp) + gap, dp(sizeDp));
        android.text.SpannableString sp = new android.text.SpannableString("\u25A1" + s);
        int align = android.os.Build.VERSION.SDK_INT >= 29 ? android.text.style.DynamicDrawableSpan.ALIGN_CENTER
                : android.text.style.DynamicDrawableSpan.ALIGN_BOTTOM;
        sp.setSpan(new android.text.style.ImageSpan(inset, align), 0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return sp;
    }

    TextView fieldLabel(String s) {
        TextView t = text(s, 12, MUTED);
        t.setPadding(0, dp(10), 0, dp(4));
        return t;
    }

    Button button(String label, boolean primary) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTextColor(primary ? 0xFFFFFFFF : TEXT);
        b.setStateListAnimator(null);
        b.setBackground(pressable(primary ? ACCENT : BUTTON, primary ? ACCENT : CARD_EDGE));
        b.setPadding(dp(14), dp(9), dp(14), dp(9));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        return b;
    }

    TextView chip() {
        TextView t = text("…", 11, 0xFFFFFFFF);
        t.setPadding(dp(10), dp(2), dp(10), dp(2));
        t.setBackground(rounded(GREY, GREY, 50));
        return t;
    }

    void setChip(TextView chip, String label, int color) {
        chip.setText(label);
        chip.setBackground(rounded(color, color, 50));
    }

    View healthRow(String name, TextView chip, TextView detail) {
        LinearLayout box = column();
        box.setPadding(0, dp(3), 0, dp(5));
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(text(name, 15, TEXT), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(chip);
        box.addView(row);
        detail.setPadding(0, dp(1), 0, 0);
        box.addView(detail);
        return box;
    }

    android.graphics.drawable.GradientDrawable rounded(int fill, int edge, int radiusDp) {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        g.setStroke(Math.max(1, dp(1)), edge);
        return g;
    }

    /** Rounded button background that darkens while pressed and greys out when disabled. */
    android.graphics.drawable.Drawable pressable(int fill, int edge) {
        android.graphics.drawable.StateListDrawable s = new android.graphics.drawable.StateListDrawable();
        s.addState(new int[]{-android.R.attr.state_enabled}, rounded(0xFF1A1F27, CARD_EDGE, 12));
        s.addState(new int[]{android.R.attr.state_pressed}, rounded(darker(fill), edge, 12));
        s.addState(new int[]{}, rounded(fill, edge, 12));
        return s;
    }

    private static int darker(int c) {
        int r = (int) (((c >> 16) & 0xFF) * 0.8), g = (int) (((c >> 8) & 0xFF) * 0.8), b = (int) ((c & 0xFF) * 0.8);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    LinearLayout.LayoutParams fullWidth() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
