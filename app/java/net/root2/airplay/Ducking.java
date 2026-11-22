package net.root2.airplay;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

/**
 * The speaker's voice assistant turns the AirPlay music down while it listens and answers.
 *
 * It sends the broadcast net.root2.airplay.DUCK with "on" (boolean), "level" (float, the gain while
 * ducked) and "hold_ms" (long, how long this "on" may last without another message). Only this
 * receiver's own AudioTrack is turned down: the music stream's volume stays, so the assistant's
 * answer plays at the normal volume and the sender's volume slider does not move.
 * Without an "off" the music comes back after hold_ms, so a sender that dies cannot leave it quiet.
 *
 * Senders must hold android.permission.DUMP: the system uid (the assistant app) and the adb shell
 * do, ordinary apps do not. Test from adb:
 *   am broadcast -a net.root2.airplay.DUCK -p net.root2.airplay --ez on true --ef level 0.05 --el hold_ms 5000
 */
public final class Ducking extends BroadcastReceiver {
    private static final String TAG = "NuAirplay";
    static final String ACTION = "net.root2.airplay.DUCK";
    private static final String SENDER_PERMISSION = "android.permission.DUMP";
    private static final int STEP_MS = 20;
    private static final float DOWN_MS = 250f; // from full to silent; quick, the assistant is listening
    private static final float UP_MS = 800f;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable step = new Step(this);
    private final Runnable timeout = new Timeout(this);
    private float current = 1f;
    private float target = 1f;
    private boolean stepping;

    public static void register(Context context) {
        context.registerReceiver(new Ducking(), new IntentFilter(ACTION), SENDER_PERMISSION, null);
        Log.i(TAG, "duck: listening for " + ACTION);
    }

    /** On the main thread, like the ramp. */
    public void onReceive(Context context, Intent intent) {
        try {
            boolean on = intent.getBooleanExtra("on", false);
            main.removeCallbacks(timeout);
            if (on) {
                float level = intent.getFloatExtra("level", 0.05f);
                long hold = intent.getLongExtra("hold_ms", 20000L);
                level = level < 0f ? 0f : (level > 1f ? 1f : level);
                hold = hold < 500L ? 500L : (hold > 180000L ? 180000L : hold);
                if (target == 1f) {
                    Log.i(TAG, "duck: on, level " + level + ", at most " + hold + " ms");
                }
                target = level;
                main.postDelayed(timeout, hold);
            } else {
                if (target != 1f) {
                    Log.i(TAG, "duck: off");
                }
                target = 1f;
            }
            start();
        } catch (Throwable t) {
            Log.w(TAG, "duck: " + t);
        }
    }

    private void start() {
        if (!stepping && current != target) {
            stepping = true;
            main.post(step);
        }
    }

    private static final class Timeout implements Runnable {
        private final Ducking d;
        Timeout(Ducking d) { this.d = d; }
        public void run() {
            if (d.target != 1f) {
                Log.i(TAG, "duck: no further message, back to normal");
                d.target = 1f;
                d.start();
            }
        }
    }

    private static final class Step implements Runnable {
        private final Ducking d;
        Step(Ducking d) { this.d = d; }
        public void run() {
            float delta = d.target < d.current ? -STEP_MS / DOWN_MS : STEP_MS / UP_MS;
            float next = d.current + delta;
            if ((delta < 0 && next <= d.target) || (delta > 0 && next >= d.target)) {
                next = d.target;
            }
            d.current = next;
            Engine.setGain(next);
            if (next == d.target) {
                d.stepping = false;
            } else {
                d.main.postDelayed(this, STEP_MS);
            }
        }
    }
}
