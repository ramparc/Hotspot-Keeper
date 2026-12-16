package io.github.ramparc.hotspotkeeper;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Starts the keeper service when the head unit boots or the app is updated. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String a = String.valueOf(intent.getAction());
        HkLog.log(context, "Started by: " + (a.endsWith("MY_PACKAGE_REPLACED")
                ? "app update installed" : "system start-up (" + a.substring(a.lastIndexOf('.') + 1) + ")"));
        if (!a.endsWith("MY_PACKAGE_REPLACED")) {
            Config.resetPriorityForNewDrive(context, "car's system restarted: new drive");
        }
        context.startForegroundService(new Intent(context, KeeperService.class));
    }
}
