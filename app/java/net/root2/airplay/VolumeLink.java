package net.root2.airplay;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioManager;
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
 */
public final class VolumeLink {
    private static final String TAG = "NuAirplay";
    private final AudioManager audio;
    private final DatagramSocket socket;
    private final ExecutorService toSender = Executors.newSingleThreadExecutor();
    /** The sender's volume as last reported: -144 (mute) or -30..0 dB. NaN before the first report. */
    private volatile double senderVolume = Double.NaN;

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
                    link.fromSender(Double.parseDouble(comma < 0 ? data : data.substring(0, comma)));
                } catch (Throwable t) {
                    Log.w(TAG, "volume link: bad metadata packet: " + t);
                }
            }
        }
    }

    private void fromSender(double airplayVolume) {
        senderVolume = airplayVolume;
        int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        int index = toIndex(airplayVolume, max);
        if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) != index) {
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, index, 0);
        }
        Log.i(TAG, "volume link: sender " + airplayVolume + " dB, music volume " + index + "/" + max);
    }

    private static final class Changed extends BroadcastReceiver {
        private final VolumeLink link;
        Changed(VolumeLink link) { this.link = link; }
        public void onReceive(Context context, Intent intent) {
            try {
                link.fromSpeaker();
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

    /** The speaker's music volume changed. Nothing to do when it already matches the sender's (no echo). */
    private void fromSpeaker() {
        double known = senderVolume;
        if (Double.isNaN(known)) {
            return; // no sender has set a volume yet
        }
        int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        int index = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
        if (toIndex(known, max) == index) {
            return;
        }
        double volume = toAirplayVolume(index, max);
        senderVolume = volume;
        Log.i(TAG, "volume link: music volume " + index + "/" + max + ", telling the sender " + volume + " dB");
        toSender.execute(new Send(volume));
    }
}
