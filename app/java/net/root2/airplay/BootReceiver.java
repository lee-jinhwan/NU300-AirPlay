package net.root2.airplay;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class BootReceiver extends BroadcastReceiver {
    public void onReceive(Context context, Intent intent) {
        try {
            context.startService(new Intent(context, AirplayService.class));
        } catch (Throwable t) {
            // the service could not be started now; the next boot or update tries again
        }
    }
}
