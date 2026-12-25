package io.github.ramparc.hotspotkeeper;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The Hotspot tab (the same as Ignite's). Left: live status, today's drops and Pause.
 * Right: the saved hotspot, locked so it can't be changed by accident, with "Add new hotspot"
 * (empty boxes, network search, Cancel / Save & lock) and Apply (join it now).
 */
final class HotspotTab {
    static final int REQ_LOCATION = 41;
    private static final int GOLD = 0xFFFCD34D;
    private static final String LOCK = "\uD83D\uDD12";

    private final MainActivity a;
    private final WifiManager wifi;

    // Status card
    private TextView statusDot, statusLine, subLine, internetChip, permissionNote;
    private TextView statDrops, statAvg, statLast, statLastLabel;
    private LinearLayout dropList;
    private Button pauseButton;
    // Hotspot card
    private LinearLayout lockedBox, editBox;
    private TextView lockedName, lockedPass, editTitle, editCurrent, scanStatus;
    private CheckBox showLocked, showEdit;
    private Button applyButton, cancelButton, saveButton, searchButton;
    private EditText nameBox, passBox;
    private ScrollView listScroll;
    private LinearLayout netList;
    private boolean editing = false, receiverOn = false;
    private long lastStartAsk = 0;
    /** Picked from the network list: TRUE open, FALSE secured, null typed by hand. */
    private Boolean pickedOpen = null;
    private final Runnable hideLockedPass = () -> {
        if (showLocked != null) showLocked.setChecked(false);
    };

    HotspotTab(MainActivity a) {
        this.a = a;
        this.wifi = (WifiManager) a.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
    }

    View build() {
        View v = a.twoColumns(new View[]{statusCard()}, new View[]{hotspotCard()});
        editing = !HsConfig.hasHotspot(a);
        showMode();
        refresh();
        return v;
    }

    // ================================================================ Status card

    private View statusCard() {
        LinearLayout c = a.card();
        LinearLayout head = new LinearLayout(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = a.sectionTitle("Hotspot status");
        t.setPadding(0, 0, 0, 0);
        head.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        internetChip = a.text("", 12, 0xFF86EFAC);
        internetChip.setPadding(a.dp(10), a.dp(3), a.dp(10), a.dp(3));
        head.addView(internetChip);
        c.addView(head, a.fullWidth());

        LinearLayout status = new LinearLayout(a);
        status.setGravity(Gravity.CENTER_VERTICAL);
        status.setPadding(0, a.dp(8), 0, 0);
        statusDot = new TextView(a);
        status.addView(statusDot, new LinearLayout.LayoutParams(a.dp(12), a.dp(12)));
        statusLine = a.text("", 20, MainActivity.TEXT);
        statusLine.setPadding(a.dp(12), 0, 0, 0);
        status.addView(statusLine, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        c.addView(status, a.fullWidth());
        subLine = a.text("", 13, MainActivity.MUTED);
        subLine.setPadding(a.dp(24), a.dp(2), 0, 0);
        c.addView(subLine, a.fullWidth());
        permissionNote = a.text("Tap Grant access on the System tab once: Hotspot Keeper needs it to see Wi-Fi networks "
                + "and to join the hotspot.", 12, MainActivity.AMBER);
        permissionNote.setPadding(0, a.dp(6), 0, 0);
        c.addView(permissionNote, a.fullWidth());

        LinearLayout stats = new LinearLayout(a);
        stats.setPadding(0, a.dp(12), 0, a.dp(4));
        statDrops = statTile(stats, "Drops today", null);
        stats.addView(new View(a), new LinearLayout.LayoutParams(a.dp(10), 1));
        statAvg = statTile(stats, "Average rejoin", null);
        stats.addView(new View(a), new LinearLayout.LayoutParams(a.dp(10), 1));
        statLastLabel = a.text("Last rejoin", 11, MainActivity.MUTED);
        statLast = statTile(stats, null, statLastLabel);
        c.addView(stats, a.fullWidth());

        TextView today = a.sectionTitle("Today");
        today.setPadding(0, a.dp(8), 0, a.dp(2));
        c.addView(today);
        dropList = a.column();
        c.addView(dropList, a.fullWidth());
        c.addView(a.spacer());

        pauseButton = a.button("Pause for 30 min", false);
        pauseButton.setOnClickListener(v -> {
            boolean paused = HsConfig.isPaused(a);
            HsConfig.setPauseUntil(a, paused ? 0 : System.currentTimeMillis() + 30 * 60_000L);
            a.action(KeeperService.ACTION_HOTSPOT_PAUSE, paused ? "Hotspot keeper back on"
                    : "Paused for 30 minutes: Hotspot Keeper leaves Wi-Fi alone");
            refresh();
        });
        c.addView(pauseButton, a.bottomRow());
        return c;
    }

    private TextView statTile(LinearLayout parent, String label, TextView labelView) {
        LinearLayout box = a.column();
        box.setBackground(a.rounded(0xFF12161D, MainActivity.CARD_EDGE, 12));
        box.setPadding(a.dp(12), a.dp(8), a.dp(12), a.dp(8));
        TextView n = a.text("–", 22, MainActivity.TEXT);
        box.addView(n);
        box.addView(labelView != null ? labelView : a.text(label, 11, MainActivity.MUTED));
        parent.addView(box, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return n;
    }

    // ================================================================ Hotspot card

    private View hotspotCard() {
        LinearLayout c = a.card();
        lockedBox = a.column();
        editBox = a.column();
        c.addView(lockedBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        c.addView(editBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        buildLocked();
        buildEdit();
        return c;
    }

    private void buildLocked() {
        LinearLayout head = new LinearLayout(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = a.sectionTitle("Your hotspot");
        t.setPadding(0, 0, 0, 0);
        head.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView chip = a.text(LOCK + " Saved and locked", 12, GOLD);
        chip.setPadding(a.dp(10), a.dp(3), a.dp(10), a.dp(3));
        chip.setBackground(a.rounded(0xFF2A2410, 0xFF78350F, 50));
        head.addView(chip);
        lockedBox.addView(head, a.fullWidth());

        lockedBox.addView(a.fieldLabel("Hotspot name"));
        lockedName = lockedField();
        lockedBox.addView(lockedName, a.fullWidth());
        lockedBox.addView(a.fieldLabel("Password"));
        lockedPass = lockedField();
        lockedBox.addView(lockedPass, a.fullWidth());

        showLocked = checkBox("Show password");
        showLocked.setOnCheckedChangeListener((b, on) -> {
            showLockedPassword(on);
            a.handler.removeCallbacks(hideLockedPass);
            if (on) a.handler.postDelayed(hideLockedPass, 10_000); // hidden again after 10 s
        });
        lockedBox.addView(showLocked);

        Button addNew = a.button("+  Add new hotspot", false);
        addNew.setTextColor(0xFF93C5FD);
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setCornerRadius(a.dp(12));
        g.setStroke(Math.max(1, a.dp(1)), MainActivity.ACCENT, a.dp(6), a.dp(4));
        addNew.setBackground(g);
        addNew.setOnClickListener(v -> {
            editing = true;
            showMode();
        });
        LinearLayout.LayoutParams alp = a.fullWidth();
        alp.topMargin = a.dp(10);
        lockedBox.addView(addNew, alp);
        lockedBox.addView(a.spacer());
        TextView note = a.text("Hotspot Keeper joins this hotspot by itself at every car start and after every drop. The name "
                + "and password are locked so they can't be changed by accident.", 12, MainActivity.MUTED);
        lockedBox.addView(note, a.fullWidth());
        applyButton = a.button("Apply", false);
        applyButton.setOnClickListener(v -> {
            a.action(KeeperService.ACTION_HOTSPOT_APPLY, "Joining " + HsConfig.ssid(a) + "…");
            a.handler.postDelayed(this::refresh, 1_500);
        });
        lockedBox.addView(applyButton, a.bottomRow());
    }

    private void buildEdit() {
        LinearLayout head = new LinearLayout(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        editTitle = a.sectionTitle("Add new hotspot");
        editTitle.setPadding(0, 0, 0, 0);
        head.addView(editTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        editCurrent = a.text("", 12, MainActivity.MUTED);
        head.addView(editCurrent);
        editBox.addView(head, a.fullWidth());

        searchButton = a.button("Search for networks", false);
        searchButton.setOnClickListener(v -> startSearch());
        LinearLayout.LayoutParams slp = a.fullWidth();
        slp.topMargin = a.dp(8);
        editBox.addView(searchButton, slp);
        scanStatus = a.text("", 12, MainActivity.MUTED);
        scanStatus.setPadding(0, a.dp(4), 0, a.dp(2));
        editBox.addView(scanStatus, a.fullWidth());

        listScroll = new ScrollView(a) {
            @Override
            protected void onMeasure(int w, int h) {
                // Inside the page's own scroll (keyboard open): keep the list a sensible height.
                if (MeasureSpec.getMode(h) == MeasureSpec.UNSPECIFIED) h = MeasureSpec.makeMeasureSpec(a.dp(200), MeasureSpec.AT_MOST);
                super.onMeasure(w, h);
            }
        };
        listScroll.setBackground(a.rounded(0xFF12161D, MainActivity.CARD_EDGE, 12));
        listScroll.setPadding(a.dp(6), a.dp(6), a.dp(6), 0);
        listScroll.setVerticalScrollBarEnabled(true);
        listScroll.setScrollbarFadingEnabled(false);
        netList = a.column();
        listScroll.addView(netList);
        listScroll.setVisibility(View.GONE);
        editBox.addView(listScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        editBox.addView(a.fieldLabel("Hotspot name"));
        nameBox = field("Hotspot name", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        nameBox.setImeOptions(EditorInfo.IME_ACTION_NEXT);
        nameBox.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int b, int n) {}
            @Override public void onTextChanged(CharSequence s, int st, int b, int n) {}
            @Override public void afterTextChanged(android.text.Editable e) { pickedOpen = null; }
        });
        editBox.addView(nameBox, a.fullWidth());
        editBox.addView(a.fieldLabel("Password"));
        passBox = field("Password", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        passBox.setImeOptions(EditorInfo.IME_ACTION_DONE);
        editBox.addView(passBox, a.fullWidth());
        showEdit = checkBox("Show password");
        showEdit.setOnCheckedChangeListener((b, on) -> {
            passBox.setInputType(InputType.TYPE_CLASS_TEXT | (on ? InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    : InputType.TYPE_TEXT_VARIATION_PASSWORD));
            passBox.setSelection(passBox.getText().length());
        });
        editBox.addView(showEdit);
        editBox.addView(a.spacer());

        LinearLayout buttons = new LinearLayout(a);
        cancelButton = a.button("Cancel", false);
        cancelButton.setOnClickListener(v -> {
            editing = false;
            clearEdit();
            showMode();
        });
        saveButton = a.button(LOCK + "  Save & lock", true);
        saveButton.setOnClickListener(v -> save());
        buttons.addView(cancelButton, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        buttons.addView(new View(a), new LinearLayout.LayoutParams(a.dp(10), 1));
        buttons.addView(saveButton, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        editBox.addView(buttons, a.bottomRow());
        TextView note = a.text("Cancel keeps the hotspot you have. Save & lock replaces it.", 11, MainActivity.MUTED);
        note.setPadding(0, a.dp(6), 0, 0);
        editBox.addView(note, a.fullWidth());
        liftAboveKeyboard(nameBox);
        liftAboveKeyboard(passBox);
    }

    private TextView lockedField() {
        TextView t = a.text("", 17, 0xFFCBD5E1);
        t.setSingleLine(true);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setBackground(a.rounded(0xFF12161D, 0xFF3A3320, 12));
        t.setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10));
        return t;
    }

    private EditText field(String hint, int type) {
        EditText e = new EditText(a);
        e.setTextSize(16);
        e.setTextColor(MainActivity.TEXT);
        e.setHintTextColor(0xFF4B5563);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setInputType(type);
        e.setBackground(a.rounded(0xFF0E1116, MainActivity.CARD_EDGE, 12));
        e.setPadding(a.dp(14), a.dp(9), a.dp(14), a.dp(9));
        return e;
    }

    private CheckBox checkBox(String label) {
        CheckBox cb = new CheckBox(a);
        cb.setText(label);
        cb.setTextColor(MainActivity.MUTED);
        cb.setTextSize(13);
        cb.setButtonTintList(android.content.res.ColorStateList.valueOf(MainActivity.ACCENT));
        cb.setPadding(0, a.dp(4), 0, 0);
        return cb;
    }

    private void showLockedPassword(boolean show) {
        String pw = HsConfig.password(a);
        if (pw.isEmpty()) lockedPass.setText("Open hotspot, no password");
        else lockedPass.setText(show ? pw : "\u2022\u2022\u2022\u2022\u2022\u2022\u2022\u2022\u2022\u2022");
        lockedPass.setLetterSpacing(show || pw.isEmpty() ? 0f : 0.25f);
    }

    private void showMode() {
        boolean has = HsConfig.hasHotspot(a);
        if (!has) editing = true;
        lockedBox.setVisibility(editing ? View.GONE : View.VISIBLE);
        editBox.setVisibility(editing ? View.VISIBLE : View.GONE);
        if (editing) {
            a.setSectionTitle(editTitle, has ? "Add new hotspot" : "Your hotspot");
            editCurrent.setText(has ? "Current: " + HsConfig.ssid(a) + " " + LOCK : "");
            cancelButton.setVisibility(has ? View.VISIBLE : View.GONE);
        } else {
            lockedName.setText(HsConfig.ssid(a) + "   " + LOCK);
            showLocked.setChecked(false);
            showLockedPassword(false);
            hideKeyboard();
        }
    }

    private void clearEdit() {
        nameBox.setText("");
        passBox.setText("");
        nameBox.setError(null);
        passBox.setError(null);
        showEdit.setChecked(false);
        pickedOpen = null;
        netList.removeAllViews();
        listScroll.setVisibility(View.GONE);
        scanStatus.setText("");
        hideKeyboard();
    }

    private void save() {
        String name = nameBox.getText().toString().trim();
        String pass = passBox.getText().toString();
        if (name.isEmpty()) {
            nameBox.setError("Enter or pick the hotspot name");
            nameBox.requestFocus();
            return;
        }
        if (pass.isEmpty()) {
            if (!Boolean.TRUE.equals(pickedOpen)) {
                passBox.setError("Enter the password for " + name);
                passBox.requestFocus();
                return;
            }
        } else if (pass.length() < 8 || pass.length() > 63) {
            passBox.setError("WPA2 passwords are 8–63 characters");
            passBox.requestFocus();
            return;
        }
        HsConfig.save(a, name, pass);
        HkLog.log(a, "Hotspot saved and locked: \"" + name + "\" (" + (pass.isEmpty() ? "open" : "password saved") + ")");
        a.action(KeeperService.ACTION_HOTSPOT_CHANGED, "Saved and locked. Joining " + name + "…");
        editing = false;
        clearEdit();
        showMode();
        refresh();
    }

    // ================================================================ Network search

    private final BroadcastReceiver scanReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            showResults();
        }
    };
    private final Runnable scanTimeout = this::showResults;

    void startSearch() {
        if (a.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            scanStatus.setText("Allow location so Hotspot Keeper can see nearby networks (or tap Grant access on the System tab).");
            a.requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, REQ_LOCATION);
            return;
        }
        try {
            android.location.LocationManager lm = (android.location.LocationManager) a.getSystemService(Context.LOCATION_SERVICE);
            if (lm != null && !lm.isLocationEnabled()) {
                scanStatus.setText("Turn on Location in the car's settings to search for networks.");
                return;
            }
        } catch (Exception ignored) {
            // carry on
        }
        if (!wifi.isWifiEnabled()) wifi.setWifiEnabled(true);
        if (!receiverOn) {
            a.registerReceiver(scanReceiver, new IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION));
            receiverOn = true;
        }
        scanStatus.setText("Searching…");
        searchButton.setEnabled(false);
        wifi.startScan();
        a.handler.removeCallbacks(scanTimeout);
        a.handler.postDelayed(scanTimeout, 8_000);
    }

    private void showResults() {
        a.handler.removeCallbacks(scanTimeout);
        stopReceiver();
        searchButton.setEnabled(true);
        List<ScanResult> results;
        try {
            results = wifi.getScanResults();
        } catch (SecurityException e) {
            scanStatus.setText("Allow location so Hotspot Keeper can see nearby networks.");
            return;
        }
        Map<String, ScanResult> best = new HashMap<>();
        if (results != null) {
            for (ScanResult r : results) {
                if (r.SSID == null || r.SSID.isEmpty()) continue;
                ScanResult prev = best.get(r.SSID);
                if (prev == null || r.level > prev.level) best.put(r.SSID, r);
            }
        }
        List<ScanResult> sorted = new ArrayList<>(best.values());
        netList.removeAllViews();
        if (sorted.isEmpty()) {
            listScroll.setVisibility(View.GONE);
            scanStatus.setText("No networks found. Check that the phone's hotspot is on, then search again.");
            return;
        }
        Collections.sort(sorted, (x, y) -> Integer.compare(y.level, x.level));
        scanStatus.setText("Tap your hotspot · " + sorted.size() + " found");
        listScroll.setVisibility(View.VISIBLE);
        listScroll.scrollTo(0, 0);
        for (ScanResult r : sorted) {
            final String ssid = r.SSID;
            final boolean open = isOpen(r);
            LinearLayout row = new LinearLayout(a);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(a.dp(12), a.dp(8), a.dp(12), a.dp(8));
            row.setBackground(a.pressable(0xFF0E1116, MainActivity.CARD_EDGE));
            row.setClickable(true);
            row.addView(a.text(signalBars(r.level), 14, MainActivity.MUTED));
            TextView n = a.text(ssid, 16, MainActivity.TEXT);
            n.setPadding(a.dp(12), 0, a.dp(8), 0);
            n.setSingleLine(true);
            n.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.addView(n, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(a.text((open ? "Open" : "Secured") + (r.frequency > 4900 ? " · 5 GHz" : ""), 12, MainActivity.MUTED));
            row.setOnClickListener(v -> {
                nameBox.setText(ssid);
                nameBox.setError(null);
                pickedOpen = open;
                netList.removeAllViews();
                listScroll.setVisibility(View.GONE);
                if (open) {
                    passBox.setText("");
                    scanStatus.setText("Selected " + ssid + " (open network). Tap Save & lock.");
                } else {
                    scanStatus.setText("Selected " + ssid + ". Enter its password.");
                    passBox.requestFocus();
                }
            });
            LinearLayout.LayoutParams lp = a.fullWidth();
            lp.bottomMargin = a.dp(6);
            netList.addView(row, lp);
        }
    }

    private void stopReceiver() {
        if (!receiverOn) return;
        try {
            a.unregisterReceiver(scanReceiver);
        } catch (Exception ignored) {}
        receiverOn = false;
    }

    private static boolean isOpen(ScanResult r) {
        String c = r.capabilities == null ? "" : r.capabilities;
        return !(c.contains("WPA") || c.contains("WEP") || c.contains("SAE") || c.contains("PSK"));
    }

    private static String signalBars(int level) {
        switch (WifiManager.calculateSignalLevel(level, 4)) {
            case 3: return "\u2582\u2584\u2586\u2588";
            case 2: return "\u2582\u2584\u2586_";
            case 1: return "\u2582\u2584__";
            default: return "\u2582___";
        }
    }

    // ================================================================ Live refresh (every 2 s on this tab)

    void refresh() {
        if (statusLine == null) return;
        boolean has = HsConfig.hasHotspot(a), old = HsConfig.oldAppInstalled(a);
        boolean locationOk = a.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        boolean locationOn = true;
        try {
            android.location.LocationManager lm = (android.location.LocationManager) a.getSystemService(Context.LOCATION_SERVICE);
            locationOn = lm == null || lm.isLocationEnabled();
        } catch (Exception ignored) {}
        String need = null;
        if (!locationOk || !AdbSetup.wasAllowed(a)) {
            need = "Tap Grant access on the System tab once: Hotspot Keeper needs it to see Wi-Fi networks and to join the hotspot.";
        } else if (!locationOn) {
            need = "Location is off in the car's settings: Android then hides Wi-Fi networks, so Hotspot Keeper can't see the hotspot.";
        }
        permissionNote.setText(need == null ? "" : need);
        permissionNote.setVisibility(has && !old && need != null ? View.VISIBLE : View.GONE);

        Hotspot k = KeeperService.keeper;
        // A hotspot was just saved: start the keeper now rather
        // than at the service's next minute check. At most every 10 s.
        if (k != null && !k.running() && has && !old && System.currentTimeMillis() - lastStartAsk > 10_000) {
            lastStartAsk = System.currentTimeMillis();
            a.startForegroundService(new Intent(a, KeeperService.class)
                    .putExtra(KeeperService.EXTRA_ACTION, KeeperService.ACTION_HOTSPOT_CHANGED));
        }
        boolean connected = k != null && k.connected();
        boolean paused = HsConfig.isPaused(a);
        String status;
        int col;
        if (!has) {
            status = "No hotspot saved yet";
            col = MainActivity.GREY;
        } else if (old) {
            status = "Off: Hotspot Keeper app still installed";
            col = MainActivity.AMBER;
        } else if (connected) {
            status = "Connected to " + HsConfig.ssid(a);
            col = MainActivity.GREEN;
        } else if (paused) {
            status = "Paused until " + new java.text.SimpleDateFormat("HH:mm", java.util.Locale.US)
                    .format(new java.util.Date(HsConfig.pauseUntil(a)));
            col = MainActivity.GREY;
        } else {
            String s = HsConfig.status(a);
            status = s.isEmpty() ? "Searching for " + HsConfig.ssid(a) : s;
            col = s.contains("not answering") || s.contains("lost mobile data") ? MainActivity.RED : MainActivity.AMBER;
        }
        statusLine.setText(status);
        statusDot.setBackground(a.rounded(col, col, 50));

        if (connected) {
            String sub = "";
            try {
                WifiInfo wi = wifi.getConnectionInfo();
                if (wi != null) {
                    int bars = WifiManager.calculateSignalLevel(wi.getRssi(), 4);
                    sub = "Signal " + signalBars(wi.getRssi()) + " " + (bars >= 3 ? "strong" : bars == 2 ? "good" : bars == 1 ? "weak" : "very weak");
                    if (wi.getFrequency() > 0) sub += " · " + (wi.getFrequency() > 4900 ? "5 GHz" : "2.4 GHz");
                }
            } catch (Exception ignored) {}
            long since = HsConfig.connectedSince(a);
            if (since > 0) sub += (sub.isEmpty() ? "" : " · ") + "on it for " + Hotspot.dur(System.currentTimeMillis() - since);
            subLine.setText(sub);
            subLine.setVisibility(sub.isEmpty() ? View.GONE : View.VISIBLE);
            boolean net = HsConfig.internetOk(a);
            internetChip.setText(net ? "\u25CF Internet ok" : "No internet right now");
            internetChip.setTextColor(net ? 0xFF86EFAC : 0xFFFCD34D);
            internetChip.setBackground(net ? a.rounded(0xFF14532D, 0xFF166534, 50) : a.rounded(0xFF2A2410, 0xFF78350F, 50));
            internetChip.setVisibility(View.VISIBLE);
        } else {
            subLine.setVisibility(View.GONE);
            internetChip.setVisibility(View.GONE);
        }

        // Today's drops
        List<String> causes = new ArrayList<>();
        List<long[]> drops = HsConfig.dropsToday(a, causes);
        statDrops.setText(String.valueOf(drops.size()));
        long sum = 0;
        int n = 0;
        long[] lastBack = null;
        for (long[] d : drops) {
            if (d[1] >= 0) {
                sum += d[1];
                n++;
                lastBack = d;
            }
        }
        java.text.SimpleDateFormat hm = new java.text.SimpleDateFormat("HH:mm", java.util.Locale.US);
        statAvg.setText(n == 0 ? "–" : Hotspot.dur((sum / n) * 1000));
        statLast.setText(lastBack == null ? "–" : Hotspot.dur(lastBack[1] * 1000));
        statLastLabel.setText(lastBack == null ? "Last rejoin" : "Last rejoin · " + hm.format(new java.util.Date(lastBack[0])));
        dropList.removeAllViews();
        if (drops.isEmpty()) {
            dropList.addView(a.text(has ? "No drops today." : "", 13, MainActivity.MUTED));
        }
        for (int i = drops.size() - 1, shown = 0; i >= 0 && shown < 5; i--, shown++) {
            long[] d = drops.get(i);
            LinearLayout row = new LinearLayout(a);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, a.dp(6), 0, a.dp(6));
            row.addView(a.text(hm.format(new java.util.Date(d[0])), 14, 0xFFCBD5E1),
                    new LinearLayout.LayoutParams(a.dp(64), ViewGroup.LayoutParams.WRAP_CONTENT));
            row.addView(a.text(causes.get(i), 14, MainActivity.MUTED),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            boolean back = d[1] >= 0;
            row.addView(a.text(back ? "back in " + Hotspot.dur(d[1] * 1000) : i == drops.size() - 1 && !connected
                    ? "rejoining…" : "back later", 14, back ? 0xFF86EFAC : MainActivity.MUTED));
            dropList.addView(row, a.fullWidth());
        }

        pauseButton.setText(paused ? "Resume now" : "Pause for 30 min");
        pauseButton.setEnabled(has && !old);
        applyButton.setEnabled(has && !old);
        if (has && !old) a.styleApply(applyButton, connected);
    }

    /** Leaving the tab or the app. */
    void onHide() {
        a.handler.removeCallbacks(hideLockedPass);
        if (showLocked != null && showLocked.isChecked()) showLocked.setChecked(false);
        a.handler.removeCallbacks(scanTimeout);
        stopReceiver();
        if (searchButton != null) searchButton.setEnabled(true);
        hideKeyboard();
    }

    // ================================================================ Keyboard

    private void hideKeyboard() {
        try {
            InputMethodManager imm = (InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE);
            View f = a.getCurrentFocus();
            if (imm != null && f != null) imm.hideSoftInputFromWindow(f.getWindowToken(), 0);
            if (f != null) f.clearFocus();
        } catch (Exception ignored) {}
    }

    /**
     * The car's keyboard covers the lower half of the screen without resizing the app. While
     * a box has focus, give its column extra room at the bottom and scroll the box up near
     * the top, so you can see what you type.
     */
    private void liftAboveKeyboard(EditText box) {
        box.setOnFocusChangeListener((v, has) -> {
            ScrollView sv = parentScroll(v);
            if (sv == null || sv.getChildCount() == 0) return;
            View content = sv.getChildAt(0);
            if (content.getTag() == null) content.setTag(content.getPaddingBottom());
            int base = (Integer) content.getTag();
            if (has) {
                int room = (int) (a.getResources().getDisplayMetrics().heightPixels * 0.55f);
                content.setPadding(content.getPaddingLeft(), content.getPaddingTop(), content.getPaddingRight(), base + room);
                scrollIntoView(sv, v);
            } else {
                sv.post(() -> {
                    if (!nameBox.hasFocus() && !passBox.hasFocus()) {
                        content.setPadding(content.getPaddingLeft(), content.getPaddingTop(), content.getPaddingRight(), base);
                    }
                });
            }
        });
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
            sv.smoothScrollTo(0, Math.max(0, y - a.dp(56)));
        }, 250);
    }

    private ScrollView parentScroll(View v) {
        for (android.view.ViewParent p = v.getParent(); p != null; p = p.getParent()) {
            if (p instanceof ScrollView && p != listScroll) return (ScrollView) p;
        }
        return null;
    }
}
