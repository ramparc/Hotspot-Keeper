package io.github.ramparc.hotspotkeeper;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * The background helper script sends this about once a minute to say it's alive.
 * Based on Nag Killer by jasoisjaso (https://github.com/jasoisjaso/byd-nag-killer),
 * MIT licence, Copyright (c) 2026 jasoisjaso. See THIRD_PARTY_NOTICES.md.
 */
public class HelperPing extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        HsConfig.setHelperSeen(context, System.currentTimeMillis());
    }
}
