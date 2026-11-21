package net.root2.airplay;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * One volume: the AirPlay sender's slider and this speaker's music volume are the same thing.
 * Shairport plays at full scale (ignore_volume_control) and reports the sender's volume as
 * "ssnc/pvol" metadata over loopback UDP; that sets STREAM_MUSIC. A change of STREAM_MUSIC made on
 * the speaker (voice, touch) goes back to the sender, which AirPlay 2 only allows.
 *
 * Both directions are asynchronous, so neither reacts to single events (version 5 did, and the two
 * sides chased each other's stale values):
 * - Speaker to sender: only once the speaker's volume has been still for SETTLE_MS and the sender
 *   has been quiet for SENDER_QUIET_MS, and then from the volume the speaker has at that moment.
 * - Sender to speaker: at once, except for HOLD_MS after the app told the sender a volume. The
 *   sender answers that in steps (Shairport notifies it in 0.09 steps); only where it ends up counts.
 * All state is confined to the main thread.
 */
public final class VolumeLink {
    private static final String TAG = "NuAirplay";
    private static final long SETTLE_MS = 400;
    private static final long SENDER_QUIET_MS = 1000;
    private static final long HOLD_MS = 1500;

    private final AudioManager audio;
    private final DatagramSocket socket;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService toSender = Executors.newSingleThreadExecutor();
    private final Runnable settle = new Settle(this);
    private final Runnable release = new Release(this);
    /** The sender's volume as last reported: -144 (mute) or -30..0 dB. NaN before the first report. */
    private double senderVolume = Double.NaN;
    private long senderAt;  // uptime of the last report from the sender
    private long holdUntil; // reports from the sender are not applied before this uptime

    public VolumeLink(Context context) throws IOException {
        audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        // IPv4 on purpose: Shairport sends to 127.0.0.1.
        socket = new DatagramSocket(0, InetAddress.getByAddress(new byte[] {127, 0, 0, 1}));
        new Thread(new Listener(this), "airplay-volume").start();
        // Not in the SDK, but AudioService sends it on every volume change.
        context.registerReceiver(new Changed(this), new IntentFilter("android.media.VOLUME_CHANGED_ACTION"));
        Log.i(TAG, "volume link: metadata on 127.0.0.1:" + socket.getLocalPort());
    }

    /** The loopback UDP port Shairport must send its metadata to. */
    public int port() {
        return socket.getLocalPort();
    }

    static int toIndex(double airplayVolume, int max) {
        if (airplayVolume <= -30.0) {
            return 0;
        }
        int index = (int) Math.round((airplayVolume + 30.0) / 30.0 * max);
        return index < 0 ? 0 : (index > max ? max : index);
    }

    static double toAirplayVolume(int index, int max) {
        return index <= 0 ? -144.0 : index * 30.0 / max - 30.0;
    }

    // ---- sender to speaker ----

    private static final class Listener implements Runnable {
        private final VolumeLink link;
        Listener(VolumeLink link) { this.link = link; }
        public void run() {
            byte[] buffer = new byte[4096];
            DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
            while (true) {
                try {
                    link.socket.receive(packet);
                } catch (IOException e) {
                    return; // closed
                }
                try {
                    if (packet.getLength() < 9) {
                        continue;
                    }
                    String kind = new String(buffer, 0, 8, "US-ASCII");
                    if (!kind.equals("ssncpvol")) {
                        continue;
                    }
                    String data = new String(buffer, 8, packet.getLength() - 8, "UTF-8");
                    int comma = data.indexOf(',');
                    double volume = Double.parseDouble(comma < 0 ? data : data.substring(0, comma));
                    link.main.post(new FromSender(link, volume));
                } catch (Throwable t) {
                    Log.w(TAG, "volume link: bad metadata packet: " + t);
                }
            }
        }
    }

    private static final class FromSender implements Runnable {
        private final VolumeLink link;
        private final double volume;
        FromSender(VolumeLink link, double volume) { this.link = link; this.volume = volume; }
        public void run() {
            link.senderVolume = volume;
            link.senderAt = SystemClock.uptimeMillis();
            if (link.senderAt < link.holdUntil) {
                return; // the sender is answering what the app told it: Release applies where it ends up
            }
            link.applySenderVolume();
        }
    }

    private static final class Release implements Runnable {
        private final VolumeLink link;
        Release(VolumeLink link) { this.link = link; }
        public void run() {
            link.applySenderVolume();
        }
    }

    private void applySenderVolume() {
        if (Double.isNaN(senderVolume)) {
            return;
        }
        int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        int index = toIndex(senderVolume, max);
        if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) != index) {
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, index, 0);
            Log.i(TAG, "volume link: sender " + senderVolume + " dB, music volume " + index + "/" + max);
        }
    }

    // ---- speaker to sender ----

    private static final class Changed extends BroadcastReceiver {
        private final VolumeLink link;
        Changed(VolumeLink link) { this.link = link; }
        public void onReceive(Context context, Intent intent) {
            int stream = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", AudioManager.STREAM_MUSIC);
            if (stream != AudioManager.STREAM_MUSIC) {
                return;
            }
            link.main.removeCallbacks(link.settle);
            link.main.postDelayed(link.settle, SETTLE_MS);
        }
    }

    private static final class Settle implements Runnable {
        private final VolumeLink link;
        Settle(VolumeLink link) { this.link = link; }
        public void run() {
            try {
                link.settled();
            } catch (Throwable t) {
                Log.w(TAG, "volume link: " + t);
            }
        }
    }

    private static final class Send implements Runnable {
        private final double volume;
        Send(double volume) { this.volume = volume; }
        public void run() {
            Engine.senderVolume(volume); // blocks while AirPlay 2 steps the volume
        }
    }

    /** The speaker's music volume has been still for SETTLE_MS. */
    private void settled() {
        if (Double.isNaN(senderVolume)) {
            return; // no sender has set a volume yet
        }
        long now = SystemClock.uptimeMillis();
        long wait = Math.max(senderAt + SENDER_QUIET_MS, holdUntil) - now;
        if (wait > 0) { // the sender is moving the volume: look again once it has stopped
            main.removeCallbacks(settle);
            main.postDelayed(settle, wait + 50);
            return;
        }
        int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        int index = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
        if (toIndex(senderVolume, max) == index) {
            return; // the same volume on both sides: nothing to tell
        }
        double volume = toAirplayVolume(index, max);
        senderVolume = volume;
        holdUntil = now + HOLD_MS;
        main.removeCallbacks(release);
        main.postDelayed(release, HOLD_MS + 50);
        Log.i(TAG, "volume link: music volume " + index + "/" + max + ", telling the sender " + volume + " dB");
        toSender.execute(new Send(volume));
    }
}
