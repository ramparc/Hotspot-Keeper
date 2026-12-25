package io.github.ramparc.hotspotkeeper;

import android.content.Intent;
import android.service.notification.NotificationListenerService;

/**
 * Based on Nag Killer by jasoisjaso (https://github.com/jasoisjaso/byd-nag-killer),
 * MIT licence, Copyright (c) 2026 jasoisjaso. See THIRD_PARTY_NOTICES.md.
 *
 * Second safety net. Android itself connects enabled notification listeners when the
 * system starts, even for an app BYD force-stopped earlier. When that happens we start
 * the keeper service. Enabled once with:
 *   cmd notification allow_listener io.github.ramparc.hotspotkeeper/io.github.ramparc.hotspotkeeper.ReviveListener
 * The app doesn't read or change any notifications.
 */
public class ReviveListener extends NotificationListenerService {
    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        HkLog.log(this, "Started by: notification access (Android reconnected the app)");
        try {
            startForegroundService(new Intent(this, KeeperService.class));
        } catch (Exception e) {
            HkLog.log(this, "PROBLEM: could not start the service from notification access: " + e);
        }
    }
}
