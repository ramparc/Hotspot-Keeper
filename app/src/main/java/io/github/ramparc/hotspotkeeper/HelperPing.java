package io.github.ramparc.hotspotkeeper;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** The background helper script sends this about once a minute to say it's alive. */
public class HelperPing extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        HsConfig.setHelperSeen(context, System.currentTimeMillis());
    }
}
