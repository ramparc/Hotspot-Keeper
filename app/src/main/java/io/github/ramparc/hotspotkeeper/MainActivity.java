package io.github.ramparc.hotspotkeeper;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.net.wifi.ScanResult;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Settings screen: search for or type the hotspot name, enter the password,
 * tap "Save & Exit". The background service keeps running after the screen
 * closes and starts by itself every time the car turns on.
 *
 * Optional ADB shortcut (skips the screen):
 *   am start -n io.github.ramparc.hotspotkeeper/.MainActivity --es ssid "Name" --es password "Pass"
 */
public class MainActivity extends Activity {
    private static final int REQ_LOCATION = 1;
    private static final int REQ_LOCATION_STARTUP = 2;

    private EditText ssidBox;
    private EditText passBox;
    private TextView savedLine;
    /** Picked from the network list: TRUE open, FALSE secured, null typed by hand. */
    private Boolean pickedOpen = null;
    private Button scanButton;
    private TextView scanStatus;
    private Button setupButton;
    private TextView setupStatus;
    private TextView fastStatus;
    private TextView helperStatus;
    private TextView adbStatus;
    private TextView liveStatus;
    private Switch pauseSwitch;
    private TextView pauseNote;
    private Switch prioritySwitch;
    private TextView priorityNote;

    /** Refreshes the live status line every 2 s while the screen is open. */
    private int refreshTicks = 0;
    private final Runnable statusRefresher = new Runnable() {
        @Override
        public void run() {
            showLiveStatus();
            // System badges are checked less often (one opens a connection to the car's
            // debugging): every 16 s while the screen is open.
            if (++refreshTicks % 8 == 0 && fastStatus != null) refreshStatus();
            handler.postDelayed(this, 2_000);
        }
    };
    private LinearLayout networkList;

    private WifiManager wifi;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean receiverRegistered = false;

    private final BroadcastReceiver scanReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            showResults();
        }
    };

    private final Runnable scanTimeout = this::showResults;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        HkLog.log(this, "App screen opened");
        wifi = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);

        // Make sure the background service is running whenever the app is opened.
        startForegroundService(new Intent(this, KeeperService.class));

        // ADB shortcut: save the extras and close without showing the screen.
        Intent in = getIntent();
        String extraSsid = in.getStringExtra("ssid");
        String extraPass = in.getStringExtra("password");
        if (extraSsid != null || extraPass != null) {
            saveAndRestart(extraSsid, extraPass);
            finish();
            return;
        }

        setContentView(buildUi());

        // Ask for location once, up front. Android needs it so the app can see
        // which network the car is on and search for your hotspot.
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION},
                    REQ_LOCATION_STARTUP);
        }
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (receiverRegistered) {
            try { unregisterReceiver(scanReceiver); } catch (Exception ignored) {}
        }
        super.onDestroy();
    }

    // ---------------------------------------------------------------- UI

    // Dark palette (car-friendly: low glare at night, high contrast by day).
    private static final int BG = 0xFF0E1116;
    private static final int CARD = 0xFF171B22;
    private static final int CARD_EDGE = 0xFF252B36;
    private static final int FIELD = 0xFF0E1116;
    private static final int TEXT = 0xFFE6EAF0;
    private static final int MUTED = 0xFF8B95A5;
    private static final int ACCENT = 0xFF3B82F6;
    private static final int GREEN = 0xFF22C55E;
    private static final int AMBER = 0xFFF59E0B;
    private static final int RED = 0xFFEF4444;
    private static final int GREY = 0xFF6B7280;

    private TextView statusDot;
    private TextView statusSince;
    private LinearLayout statusCard;
    private TextView fastChip;
    private TextView systemChecked;
    private boolean adbChecking = false;
    private boolean adbCheckedOnce = false;
    private TextView scanCount;
    private ScrollView listScroll;
    private View saveSpacer;
    private TextView helperChip;
    private TextView adbChip;

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(24), dp(12), dp(24), dp(2));

        root.addView(header());

        // Two columns on the wide car screen, one column on narrow screens.
        boolean wide = getResources().getConfiguration().screenWidthDp >= 900;
        LinearLayout left = column();
        LinearLayout right = column();

        // ---- Left: live status, controls, system health
        left.addView(statusCard());
        left.addView(controlsCard());
        left.addView(fill(healthCard()));

        // ---- Right: hotspot settings
        right.addView(fill(hotspotCard()));

        if (wide) {
            LinearLayout cols = new LinearLayout(this);
            cols.setOrientation(LinearLayout.HORIZONTAL);
            cols.addView(scroll(left), new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            View gap = new View(this);
            cols.addView(gap, new LinearLayout.LayoutParams(dp(16), 1));
            cols.addView(scroll(right), new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            root.addView(cols, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        } else {
            LinearLayout one = column();
            one.addView(statusCardDetach(left));
            for (int i = 0; i < right.getChildCount(); ) {
                View v = right.getChildAt(i);
                right.removeViewAt(i);
                one.addView(v);
            }
            root.addView(scroll(one), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }

        showLiveStatus();
        HelperScript.export(this);
        refreshStatus();
        return root;
    }

    /** Narrow screens: move the left column's cards into the single column. */
    private View statusCardDetach(LinearLayout left) {
        LinearLayout box = column();
        while (left.getChildCount() > 0) {
            View v = left.getChildAt(0);
            left.removeViewAt(0);
            box.addView(v);
        }
        return box;
    }

    private View header() {
        LinearLayout h = new LinearLayout(this);
        h.setOrientation(LinearLayout.HORIZONTAL);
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

    // ---- Status card: big coloured status, updated every 2 s
    private View statusCard() {
        statusCard = card();
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        statusDot = new TextView(this);
        row.addView(statusDot, new LinearLayout.LayoutParams(dp(14), dp(14)));

        LinearLayout texts = column();
        texts.setPadding(dp(14), 0, 0, 0);
        liveStatus = text("Starting…", 19, TEXT);
        liveStatus.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        texts.addView(liveStatus);
        statusSince = text("", 12, MUTED);
        statusSince.setPadding(0, dp(2), 0, 0);
        texts.addView(statusSince);
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        statusCard.addView(row);
        return statusCard;
    }

    // ---- Controls: hotspot priority + pause
    private View controlsCard() {
        LinearLayout c = card();
        c.addView(sectionTitle("Controls"));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout texts = column();
        texts.addView(text("Hotspot priority", 16, TEXT));
        priorityNote = text("", 12, MUTED);
        priorityNote.setPadding(0, dp(2), dp(12), 0);
        texts.addView(priorityNote);
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        prioritySwitch = new Switch(this);
        prioritySwitch.setScaleX(1.15f);
        prioritySwitch.setScaleY(1.15f);
        row.addView(prioritySwitch);
        c.addView(row);

        c.addView(divider());

        // Pause switch: lets you join another Wi-Fi (e.g. for atvTools) without the app
        // switching back to the hotspot. Turns itself off after 30 minutes.
        LinearLayout prow = new LinearLayout(this);
        prow.setOrientation(LinearLayout.HORIZONTAL);
        prow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout ptexts = column();
        ptexts.addView(text("Pause for 30 minutes", 16, TEXT));
        pauseNote = text("", 12, MUTED);
        pauseNote.setPadding(0, dp(2), dp(12), 0);
        ptexts.addView(pauseNote);
        prow.addView(ptexts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        pauseSwitch = new Switch(this);
        pauseSwitch.setScaleX(1.15f);
        pauseSwitch.setScaleY(1.15f);
        prow.addView(pauseSwitch);
        c.addView(prow);
        return c;
    }

    // ---- System health: fast search, helper, car debugging, setup
    private View healthCard() {
        LinearLayout c = card();
        // Section title with the time the badges were last checked (they update live).
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.addView(sectionTitle("System"), new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        systemChecked = text("", 11, MUTED);
        head.addView(systemChecked);
        c.addView(head, fullWidth());

        fastChip = chip();
        fastStatus = text("", 12, MUTED);
        c.addView(healthRow("Fast search", fastChip, fastStatus));
        helperChip = chip();
        helperStatus = text("", 12, MUTED);
        c.addView(healthRow("Background helper", helperChip, helperStatus));
        adbChip = chip();
        adbStatus = text("", 12, MUTED);
        c.addView(healthRow("Car debugging", adbChip, adbStatus));

        // Bottom block mirrors the "Your hotspot" card (button, then a one-line note), so
        // "Set up background helper" lines up with "Save & Exit".
        c.addView(spacer());
        setupStatus = text("", 12, MUTED);
        setupStatus.setPadding(0, 0, 0, dp(4));
        c.addView(setupStatus);

        setupButton = button("Set up background helper", false);
        setupButton.setOnClickListener(v -> runSetup());
        LinearLayout.LayoutParams slp = fullWidth();
        slp.topMargin = dp(10);
        c.addView(setupButton, slp);

        TextView info = text("Brings the app back after the car switches off. Needs car debugging on.",
                11, MUTED);
        info.setGravity(Gravity.CENTER_HORIZONTAL);
        info.setSingleLine(true);
        info.setPadding(0, dp(8), 0, 0);
        c.addView(info);
        return c;
    }

    // ---- Hotspot settings: search, name, password, save
    private View hotspotCard() {
        LinearLayout c = card();
        c.addView(sectionTitle("Your hotspot"));
        // What's saved now. The boxes below start empty; fill in only what you change.
        savedLine = text(savedSummary(), 12, MUTED);
        savedLine.setPadding(0, 0, 0, dp(8));
        c.addView(savedLine, fullWidth());

        scanButton = button("Search for networks", false);
        scanButton.setOnClickListener(v -> startSearch());
        c.addView(scanButton, fullWidth());

        // Header line: what to do on the left, how many networks on the right.
        LinearLayout listHeader = new LinearLayout(this);
        listHeader.setOrientation(LinearLayout.HORIZONTAL);
        listHeader.setPadding(0, dp(6), 0, dp(4));
        scanStatus = text("", 12, MUTED);
        listHeader.addView(scanStatus, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        scanCount = text("", 12, MUTED);
        listHeader.addView(scanCount);
        c.addView(listHeader, fullWidth());

        // Network list: its own scrolling box that fills the free space in the card, so a
        // long list never stretches the screen. Hidden until you search.
        listScroll = new ScrollView(this) {
            @Override
            protected void onMeasure(int widthSpec, int heightSpec) {
                // When the whole column scrolls (e.g. keyboard open), cap the list's height.
                if (MeasureSpec.getMode(heightSpec) == MeasureSpec.UNSPECIFIED) {
                    heightSpec = MeasureSpec.makeMeasureSpec(dp(220), MeasureSpec.AT_MOST);
                }
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        listScroll.setBackground(rounded(0xFF12161D, CARD_EDGE, 12));
        listScroll.setPadding(dp(6), dp(6), dp(6), 0);
        listScroll.setClipToPadding(false);
        listScroll.setVerticalScrollBarEnabled(true);
        listScroll.setScrollbarFadingEnabled(false);
        listScroll.setVerticalFadingEdgeEnabled(true);
        listScroll.setFadingEdgeLength(dp(28));
        listScroll.setNestedScrollingEnabled(true);
        networkList = column();
        listScroll.addView(networkList);
        listScroll.setVisibility(View.GONE);
        c.addView(listScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        c.addView(fieldLabel("Hotspot name"));
        ssidBox = field();
        ssidBox.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        ssidBox.setHint("Hotspot name");
        ssidBox.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_NEXT);
        ssidBox.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence t, int a, int b, int n) {}
            @Override public void onTextChanged(CharSequence t, int a, int b, int n) {}
            @Override public void afterTextChanged(android.text.Editable e) { pickedOpen = null; }
        });
        liftAboveKeyboard(ssidBox);
        c.addView(ssidBox, fullWidth());

        c.addView(fieldLabel("Password"));
        passBox = field();
        passBox.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        passBox.setHint("Password");
        passBox.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        liftAboveKeyboard(passBox);
        c.addView(passBox, fullWidth());

        CheckBox show = new CheckBox(this);
        show.setText("Show password");
        show.setTextColor(MUTED);
        show.setTextSize(13);
        show.setButtonTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        show.setOnCheckedChangeListener((b, checked) -> {
            passBox.setInputType(InputType.TYPE_CLASS_TEXT | (checked
                    ? InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    : InputType.TYPE_TEXT_VARIATION_PASSWORD));
            passBox.setSelection(passBox.getText().length());
        });
        LinearLayout.LayoutParams clp = fullWidth();
        clp.topMargin = dp(2);
        c.addView(show, clp);

        saveSpacer = spacer();
        c.addView(saveSpacer);
        Button save = button("Save & Exit", true);
        save.setOnClickListener(v -> onSave());
        LinearLayout.LayoutParams lp = fullWidth();
        lp.topMargin = dp(10);
        c.addView(save, lp);

        TextView note = text("Hotspot Keeper keeps running in the background and starts "
                + "by itself every time the car turns on.", 11, MUTED);
        note.setGravity(Gravity.CENTER_HORIZONTAL);
        note.setSingleLine(true);
        note.setPadding(0, dp(8), 0, 0);
        c.addView(note);
        return c;
    }

    // ---- Small UI builders

    /**
     * Makes the last card of a column stretch to the bottom of the screen, so both columns
     * end on the same line and the main buttons sit at the bottom. If the content is taller
     * than the screen (e.g. a long network list), the column scrolls instead.
     */
    private View fill(View card) {
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) card.getLayoutParams();
        lp.height = 0;
        lp.weight = 1f;
        lp.bottomMargin = 0;
        card.setLayoutParams(lp);
        return card;
    }

    /** Flexible empty space inside a stretched card. */
    private View spacer() {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, 0, 1f));
        return v;
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private ScrollView scroll(View content) {
        ScrollView s = new ScrollView(this);
        s.setFillViewport(true);
        s.setVerticalScrollBarEnabled(false);
        s.addView(content);
        return s;
    }

    private LinearLayout card() {
        LinearLayout c = column();
        c.setBackground(rounded(CARD, CARD_EDGE, 16));
        c.setPadding(dp(18), dp(14), dp(18), dp(14));
        LinearLayout.LayoutParams lp = fullWidth();
        lp.bottomMargin = dp(10);
        c.setLayoutParams(lp);
        return c;
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    private TextView sectionTitle(String s) {
        TextView t = text(s.toUpperCase(java.util.Locale.US), 11, MUTED);
        t.setLetterSpacing(0.12f);
        t.setPadding(0, 0, 0, dp(6));
        return t;
    }

    private TextView fieldLabel(String s) {
        TextView t = text(s, 12, MUTED);
        t.setPadding(0, dp(8), 0, dp(4));
        return t;
    }

    private EditText field() {
        EditText e = new EditText(this);
        e.setTextSize(16);
        e.setTextColor(TEXT);
        e.setHintTextColor(GREY);
        e.setSingleLine(true);
        e.setBackground(rounded(FIELD, CARD_EDGE, 12));
        e.setPadding(dp(14), dp(9), dp(14), dp(9));
        return e;
    }

    private Button button(String label, boolean primary) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setTextColor(primary ? 0xFFFFFFFF : TEXT);
        b.setStateListAnimator(null);
        b.setBackground(pressable(primary ? ACCENT : 0xFF222834, primary ? ACCENT : CARD_EDGE));
        b.setPadding(dp(14), dp(9), dp(14), dp(9));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        return b;
    }

    private TextView chip() {
        TextView t = text("…", 11, 0xFFFFFFFF);
        t.setPadding(dp(10), dp(2), dp(10), dp(2));
        t.setBackground(rounded(GREY, GREY, 50));
        return t;
    }

    private void setChip(TextView chip, String label, int color) {
        if (chip == null) return;
        chip.setText(label);
        chip.setBackground(rounded(color, color, 50));
    }

    private View healthRow(String name, TextView chip, TextView detail) {
        LinearLayout box = column();
        box.setPadding(0, dp(3), 0, dp(5));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(text(name, 15, TEXT), new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(chip);
        box.addView(row);
        detail.setPadding(0, dp(1), 0, 0);
        box.addView(detail);
        return box;
    }

    private View divider() {
        View d = new View(this);
        d.setBackgroundColor(CARD_EDGE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        lp.topMargin = dp(10);
        lp.bottomMargin = dp(10);
        d.setLayoutParams(lp);
        return d;
    }

    private android.graphics.drawable.GradientDrawable rounded(int fill, int edge, int radiusDp) {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        g.setStroke(Math.max(1, dp(1)), edge);
        return g;
    }

    /** Rounded button background that darkens while pressed and greys out when disabled. */
    private android.graphics.drawable.Drawable pressable(int fill, int edge) {
        android.graphics.drawable.StateListDrawable s = new android.graphics.drawable.StateListDrawable();
        s.addState(new int[]{-android.R.attr.state_enabled}, rounded(0xFF1A1F27, CARD_EDGE, 12));
        s.addState(new int[]{android.R.attr.state_pressed}, rounded(darker(fill), edge, 12));
        s.addState(new int[]{}, rounded(fill, edge, 12));
        return s;
    }

    private static int darker(int c) {
        int r = (int) (((c >> 16) & 0xFF) * 0.8), g = (int) (((c >> 8) & 0xFF) * 0.8),
                b = (int) ((c & 0xFF) * 0.8);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    /** Colour for the status dot, from the service's status text. */
    private static int statusColor(String s) {
        String l = s.toLowerCase(java.util.Locale.US);
        if (l.startsWith("connected")) return GREEN;
        if (l.startsWith("error") || l.contains("could not") || l.contains("not set up")) return RED;
        if (l.contains("not answering")) return AMBER;
        if (l.startsWith("paused") || l.contains("priority off")) return GREY;
        if (l.contains("joining") || l.contains("connecting") || l.contains("switching")
                || l.contains("in range")) return AMBER;
        return ACCENT;
    }

    // ---------------------------------------------------------------- Search

    private void startSearch() {
        // Android only shows nearby networks to apps with location permission.
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, REQ_LOCATION);
            return;
        }

        // ...and only while location is switched on.
        LocationManager lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        if (lm != null && Build.VERSION.SDK_INT >= 28 && !lm.isLocationEnabled()) {
            scanStatus.setText("Turn on Location in the car's settings to search for networks.");
            try {
                startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS));
            } catch (Exception ignored) {}
            return;
        }

        if (!wifi.isWifiEnabled()) {
            wifi.setWifiEnabled(true);
        }

        if (!receiverRegistered) {
            registerReceiver(scanReceiver,
                    new IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION));
            receiverRegistered = true;
        }

        scanStatus.setText("Searching…");
        scanButton.setEnabled(false);
        // Android limits how often apps can scan. If it refuses, recent results
        // are still shown when the timeout below fires.
        wifi.startScan();
        handler.removeCallbacks(scanTimeout);
        handler.postDelayed(scanTimeout, 8_000);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        if (requestCode == REQ_LOCATION_STARTUP) {
            if (results.length == 0 || results[0] != PackageManager.PERMISSION_GRANTED) {
                scanStatus.setText("Without location permission you can't search, "
                        + "but you can still type the hotspot name below.");
            }
            return;
        }
        if (requestCode != REQ_LOCATION) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            startSearch();
        } else {
            scanStatus.setText("Location permission is needed to search. "
                    + "You can still type the name below.");
        }
    }

    private void showResults() {
        handler.removeCallbacks(scanTimeout);
        scanButton.setEnabled(true);

        List<ScanResult> raw;
        try {
            raw = wifi.getScanResults();
        } catch (SecurityException e) {
            scanStatus.setText("Location permission is needed to search.");
            return;
        }

        // One entry per name, keeping the strongest signal.
        Map<String, ScanResult> best = new HashMap<>();
        if (raw != null) {
            for (ScanResult r : raw) {
                if (r.SSID == null || r.SSID.isEmpty()) continue; // hidden networks
                ScanResult prev = best.get(r.SSID);
                if (prev == null || r.level > prev.level) best.put(r.SSID, r);
            }
        }
        List<ScanResult> sorted = new ArrayList<>(best.values());
        Collections.sort(sorted, (a, b) -> Integer.compare(b.level, a.level));

        networkList.removeAllViews();
        if (sorted.isEmpty()) {
            showList(false);
            scanStatus.setText("No networks found. Check that your phone hotspot is on, "
                    + "then search again.");
            return;
        }
        // Your hotspot first, then the strongest signals.
        final String mine = enteredSsid();
        Collections.sort(sorted, (a, b) -> a.SSID.equals(mine) ? -1 : b.SSID.equals(mine) ? 1
                : Integer.compare(b.level, a.level));
        scanStatus.setText("Tap your hotspot");
        scanCount.setText(sorted.size() + " found" + (sorted.size() > 5 ? " · scroll for more" : ""));
        showList(true);
        listScroll.scrollTo(0, 0);

        for (ScanResult r : sorted) {
            final String ssid = r.SSID;
            boolean open = isOpen(r);
            boolean current = ssid.equals(enteredSsid());

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), dp(8), dp(12), dp(8));
            row.setBackground(pressable(current ? 0xFF1E293B : FIELD, current ? ACCENT : CARD_EDGE));
            row.setClickable(true);

            TextView bars = text(signalBars(r.level), 14, current ? ACCENT : MUTED);
            row.addView(bars);
            TextView name = text(ssid, 16, TEXT);
            name.setPadding(dp(12), 0, dp(8), 0);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.addView(name, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(text((open ? "Open" : "Secured") + (is5GHz(r) ? " · 5 GHz" : ""),
                    12, MUTED));

            row.setOnClickListener(v -> {
                ssidBox.setText(ssid);
                ssidBox.setError(null);
                pickedOpen = open;
                networkList.removeAllViews();
                showList(false);
                if (open) {
                    passBox.setText("");
                    scanStatus.setText("Selected " + ssid + " (open network). Tap Save & Exit.");
                } else {
                    scanStatus.setText("Selected " + ssid + ". Enter its password.");
                    passBox.requestFocus();
                }
            });
            LinearLayout.LayoutParams lp = fullWidth();
            lp.bottomMargin = dp(6);
            networkList.addView(row, lp);
        }
    }

    /** Shows the scrolling network list (or the empty space that keeps Save at the bottom). */
    private void showList(boolean show) {
        listScroll.setVisibility(show ? View.VISIBLE : View.GONE);
        saveSpacer.setVisibility(show ? View.GONE : View.VISIBLE);
        if (!show) scanCount.setText("");
    }

    private static boolean isOpen(ScanResult r) {
        String c = r.capabilities == null ? "" : r.capabilities;
        return !(c.contains("WPA") || c.contains("WEP") || c.contains("SAE") || c.contains("PSK"));
    }

    private static boolean is5GHz(ScanResult r) {
        return r.frequency > 4900;
    }

    private static String signalBars(int level) {
        int bars = WifiManager.calculateSignalLevel(level, 4); // 0..3
        switch (bars) {
            case 3: return "▂▄▆█";
            case 2: return "▂▄▆_";
            case 1: return "▂▄__";
            default: return "▂___";
        }
    }

    // ---------------------------------------------------------------- Background setup

    @Override
    protected void onPause() {
        handler.removeCallbacks(statusRefresher);
        super.onPause();
    }

    private void onPauseChanged(boolean pausing) {
        Config.setPauseUntil(this, pausing ? System.currentTimeMillis() + 30 * 60_000L : 0);
        Intent svc = new Intent(this, KeeperService.class);
        svc.putExtra(KeeperService.EXTRA_PAUSE_CHANGED, true);
        startForegroundService(svc);
        Toast.makeText(this, pausing
                ? "Paused for 30 minutes: you can join another Wi-Fi now."
                : "Resumed: switching back to your hotspot.", Toast.LENGTH_LONG).show();
        showLiveStatus();
    }

    private void onPriorityChanged(boolean on) {
        Config.setPriorityOn(this, on);
        Intent svc = new Intent(this, KeeperService.class);
        svc.putExtra(KeeperService.EXTRA_PRIORITY_CHANGED, true);
        startForegroundService(svc);
        Toast.makeText(this, on
                ? "Hotspot priority ON: the car joins your hotspot whenever it's in range."
                : "Hotspot priority OFF: choose any Wi-Fi in the car's menu. It turns back on at your next drive.",
                Toast.LENGTH_LONG).show();
        showLiveStatus();
    }

    private void showLiveStatus() {
        if (prioritySwitch != null) {
            boolean on = Config.priorityOn(this);
            prioritySwitch.setOnCheckedChangeListener(null); // don't react to our own update
            prioritySwitch.setChecked(on);
            prioritySwitch.setOnCheckedChangeListener((b, checked) -> onPriorityChanged(checked));
            priorityNote.setText(on
                    ? "On: the car always switches to your hotspot when it's in range."
                    : "Off until your next drive: the car stays on the Wi-Fi you choose. "
                      + "It still joins your hotspot if the car isn't on any Wi-Fi.");
        }
        if (pauseSwitch != null) {
            boolean paused = Config.isPaused(this); // turns false by itself after 30 min
            pauseSwitch.setOnCheckedChangeListener(null); // don't react to our own update
            pauseSwitch.setChecked(paused);
            pauseSwitch.setOnCheckedChangeListener((b, checked) -> onPauseChanged(checked));
            pauseNote.setText(paused
                    ? "On until " + new java.text.SimpleDateFormat("HH:mm", java.util.Locale.US)
                            .format(new java.util.Date(Config.pauseUntil(this)))
                      + ": the app leaves Wi-Fi alone so you can use another network. "
                      + "Turns off by itself."
                    : "Off: switch on to use another Wi-Fi for 30 minutes without the app "
                      + "switching back.");
        }
        if (liveStatus == null) return;
        String s = Config.status(this);
        long at = Config.statusAt(this);
        if (s.isEmpty()) s = "Starting…";
        liveStatus.setText(s);
        int color = statusColor(s);
        statusDot.setBackground(rounded(color, color, 50));
        statusSince.setText(at == 0 ? "" : "Since " + new java.text.SimpleDateFormat("HH:mm:ss",
                java.util.Locale.US).format(new java.util.Date(at)));
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.removeCallbacks(statusRefresher);
        handler.post(statusRefresher);
        if (fastStatus != null) refreshStatus();
    }

    private void refreshStatus() {
        boolean fast = Config.disableScanThrottle(this);
        setChip(fastChip, fast ? "ON" : "OFF", fast ? GREEN : RED);
        fastStatus.setText(fast
                ? "Searches every " + (Config.CHECK_INTERVAL_MS / 1000) + " s while not connected"
                : "Tap Set up to turn it on");

        boolean helperAlive = HelperScript.isAlive(this);
        setChip(helperChip, helperAlive ? "RUNNING" : "NOT RUNNING", helperAlive ? GREEN : AMBER);
        helperStatus.setText(helperAlive
                ? "Brings the app back after the car switches off"
                : "Restarts by itself within a minute; tap Set up if it stays off");

        // Check car debugging off the main thread (it opens a connection). Only the first
        // check shows "CHECKING", so the live refresh doesn't make the badge flicker.
        if (adbChecking) return;
        adbChecking = true;
        if (!adbCheckedOnce) {
            setChip(adbChip, "CHECKING", GREY);
            adbStatus.setText("");
        }
        final Context app = getApplicationContext();
        new Thread(() -> {
            boolean ready = AdbSetup.isAdbReady(app);
            runOnUiThread(() -> {
                adbChecking = false;
                adbCheckedOnce = true;
                if (isFinishing()) return;
                if (systemChecked != null) {
                    systemChecked.setText("Checked " + new java.text.SimpleDateFormat("HH:mm:ss",
                            java.util.Locale.US).format(new java.util.Date()));
                }
                setChip(adbChip, ready ? "ON" : "OFF", ready ? GREEN : RED);
                adbStatus.setText(ready
                        ? "Kept on by the app"
                        : helperAlive
                            ? "The app switches it back on within a minute"
                            : "Turn it on, then tap Set up");
            });
        }, "hk-adb-check").start();
    }

    private void runSetup() {
        setupButton.setEnabled(false);
        final Context app = getApplicationContext();
        new Thread(() -> {
            boolean ok = AdbSetup.runFull(app, msg -> runOnUiThread(() -> setupStatus.setText(msg)));
            runOnUiThread(() -> {
                setupButton.setEnabled(true);
                setupButton.setText(ok ? "Run setup again" : "Set up background helper");
                refreshStatus();
            });
        }, "hk-setup").start();
    }

    // ---------------------------------------------------------------- Save

    private void onSave() {
        // Empty boxes keep what's saved: the name box falls back to the saved name, and an
        // empty password box keeps the saved password for that same hotspot.
        String typed = ssidBox.getText().toString().trim();
        String ssid = enteredSsid();
        String pass = passBox.getText().toString();
        boolean sameHotspot = Config.hasHotspot(this) && ssid.equals(Config.ssid(this));

        if (ssid.isEmpty()) {
            ssidBox.setError("Enter or pick the hotspot name");
            ssidBox.requestFocus();
            return;
        }
        if (pass.isEmpty()) {
            if (Boolean.TRUE.equals(pickedOpen)) {
                pass = "";                  // open network picked from the list
            } else if (sameHotspot) {
                pass = null;                // keep the saved password
            } else if (Boolean.FALSE.equals(pickedOpen) || !typed.isEmpty()) {
                passBox.setError("Enter the password for " + ssid);
                passBox.requestFocus();
                return;
            }
        } else if (pass.length() < 8 || pass.length() > 63) {
            passBox.setError("WPA2 passwords are 8–63 characters");
            passBox.requestFocus();
            return;
        }

        saveAndRestart(ssid, pass);
        Toast.makeText(this, "Saved. Connecting to " + ssid + " in the background.",
                Toast.LENGTH_LONG).show();
        askToRunInBackground();
        finish();
    }

    /**
     * Asks the driver (with Android's own pop-up) to let the app run without
     * battery limits, so the car doesn't stop it in the background. This is the
     * in-app version of the "deviceidle whitelist" ADB command.
     */
    private void askToRunInBackground() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm == null || pm.isIgnoringBatteryOptimizations(getPackageName())) return;

        Uri pkg = Uri.parse("package:" + getPackageName());
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkg));
            return;
        } catch (Exception e) {
            // Some car systems don't have this pop-up; fall back to the app's info page once.
        }
        android.content.SharedPreferences prefs = getSharedPreferences("ui", MODE_PRIVATE);
        if (prefs.getBoolean("shownAppInfo", false)) return;
        prefs.edit().putBoolean("shownAppInfo", true).apply();
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg));
            Toast.makeText(this, "Allow Hotspot Keeper to run in the background "
                    + "(battery / auto-start) if your car shows that option.",
                    Toast.LENGTH_LONG).show();
        } catch (Exception ignored) {}
    }

    /** Saves settings and tells the running service to use them right away. */
    private void saveAndRestart(String ssid, String pass) {
        Config.save(this, ssid, pass);
        Intent svc = new Intent(this, KeeperService.class);
        svc.putExtra(KeeperService.EXTRA_RESET, true);
        startForegroundService(svc);
    }

    // ---------------------------------------------------------------- Helpers

    /** The name in the box, or the saved one if the box is empty. */
    private String enteredSsid() {
        String t = ssidBox.getText().toString().trim();
        if (!t.isEmpty()) return t;
        return Config.hasHotspot(this) ? Config.ssid(this) : "";
    }

    /** "Saved: Roopu iPhone · password saved", shown above the boxes. */
    private String savedSummary() {
        if (!Config.hasHotspot(this)) return "No hotspot saved yet. Search, or type its name.";
        return "Saved: " + Config.ssid(this) + " · "
                + (Config.password(this).isEmpty() ? "open, no password" : "password saved")
                + ". Leave a box empty to keep it.";
    }

    /**
     * The car's keyboard covers the lower half of the screen without resizing the app.
     * While a box has focus, give its column extra room at the bottom and scroll the box
     * up near the top, so you can see what you type.
     */
    private void liftAboveKeyboard(EditText box) {
        box.setOnFocusChangeListener((v, has) -> {
            ScrollView sv = parentScroll(v);
            if (sv == null || sv.getChildCount() == 0) return;
            View content = sv.getChildAt(0);
            if (content.getTag() == null) content.setTag(content.getPaddingBottom());
            int base = (Integer) content.getTag();
            if (has) {
                int room = (int) (getResources().getDisplayMetrics().heightPixels * 0.55f);
                content.setPadding(content.getPaddingLeft(), content.getPaddingTop(),
                        content.getPaddingRight(), base + room);
                scrollIntoView(sv, v);
            } else {
                // Moving from one box to the other: keep the room.
                sv.post(() -> {
                    if (!ssidBox.hasFocus() && !passBox.hasFocus()) {
                        content.setPadding(content.getPaddingLeft(), content.getPaddingTop(),
                                content.getPaddingRight(), base);
                    }
                });
            }
        });
        // Tapping a box that already has focus (keyboard was closed) lifts it again.
        box.setOnClickListener(v -> {
            ScrollView sv = parentScroll(v);
            if (sv != null) scrollIntoView(sv, v);
        });
    }

    private void scrollIntoView(ScrollView sv, View box) {
        sv.postDelayed(() -> {
            int y = 0;
            View v = box;
            while (v != null && v != sv) {
                y += v.getTop();
                v = v.getParent() instanceof View ? (View) v.getParent() : null;
            }
            // Leave the label above the box visible.
            sv.smoothScrollTo(0, Math.max(0, y - dp(56)));
        }, 250);
    }

    private static ScrollView parentScroll(View v) {
        for (android.view.ViewParent p = v.getParent(); p != null; p = p.getParent()) {
            if (p instanceof ScrollView) return (ScrollView) p;
        }
        return null;
    }

    private LinearLayout.LayoutParams fullWidth() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
