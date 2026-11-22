package net.root2.airplay;

import android.content.Context;
import android.content.Intent;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTimestamp;
import android.media.AudioTrack;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.util.Log;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Shairport Sync as a JNI library (native/patches/shairport-sync 0008, 0010, 0011).
 * One run per process: Shairport ends the process when it exits.
 * The static methods below are called from Shairport's threads; their names and signatures are
 * fixed by android.c (JNI_OnLoad fails when one is missing).
 */
public final class Engine {
    private Engine() {}

    private static final String TAG = "NuAirplay";
    private static final Charset UTF8 = Charset.forName("UTF-8");

    static {
        System.loadLibrary("shairport_sync");
    }

    /** Shairport's main(). Never returns: Shairport's exit ends the process. */
    public static native int run(String[] arguments);

    /** Asks Shairport to exit cleanly (mDNS goodbyes), which ends the process. */
    public static native void stop();

    /** Patch 0010: sets the sender's volume, AirPlay's -30..0 dB or -144 (mute). AirPlay 2 only; no session: nothing. */
    private static native void remoteVolume(double airplayVolume);

    static void senderVolume(double airplayVolume) {
        remoteVolume(airplayVolume);
    }

    // ---- mDNS: Shairport's "android" backend registers its services with NsdManager ----

    static volatile NsdManager nsd;
    private static final Map<String, Registration> SERVICES = new HashMap<String, Registration>();

    private static final class Registration implements NsdManager.RegistrationListener {
        private final String type;
        private final CountDownLatch unregistered = new CountDownLatch(1);

        Registration(String type) { this.type = type; }

        void unregister() {
            try {
                nsd.unregisterService(this);
            } catch (Throwable t) {
                return; // never registered
            }
            try {
                // The same name is registered again right away: let the old one go first.
                unregistered.await(1000, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        public void onServiceRegistered(NsdServiceInfo info) {
            Log.i(TAG, "mDNS: advertising \"" + info.getServiceName() + "\" (" + type + ")");
        }

        public void onRegistrationFailed(NsdServiceInfo info, int errorCode) {
            Log.w(TAG, "mDNS: could not advertise (" + type + "): error " + errorCode);
        }

        public void onServiceUnregistered(NsdServiceInfo info) {
            unregistered.countDown();
        }

        public void onUnregistrationFailed(NsdServiceInfo info, int errorCode) {
            unregistered.countDown();
        }
    }

    /** NsdManager can't update a TXT record, so a new one replaces the service of that type. */
    public static void mdnsPublish(String type, byte[] name, int port, byte[][] txt) {
        synchronized (SERVICES) {
            Registration old = SERVICES.remove(type);
            if (old != null) {
                old.unregister();
            }
            NsdServiceInfo info = new NsdServiceInfo();
            info.setServiceName(new String(name, UTF8));
            info.setServiceType(type);
            info.setPort(port);
            for (int i = 0; i < txt.length; i++) {
                String record = new String(txt[i], UTF8);
                int eq = record.indexOf('=');
                try {
                    if (eq < 0) {
                        info.setAttribute(record, "");
                    } else {
                        info.setAttribute(record.substring(0, eq), record.substring(eq + 1));
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "mDNS: TXT \"" + record + "\" dropped: " + t);
                }
            }
            Registration registration = new Registration(type);
            SERVICES.put(type, registration);
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, registration);
            Log.i(TAG, "mDNS: registering " + type + " port " + port + " with " + txt.length + " TXT records");
        }
    }

    public static void mdnsUnpublish() {
        synchronized (SERVICES) {
            for (Registration r : SERVICES.values()) {
                r.unregister();
            }
            SERVICES.clear();
        }
    }

    // ---- now playing: Shairport's metadata hub ----

    private static String text(byte[] bytes) {
        return bytes == null ? null : new String(bytes, UTF8);
    }

    public static void nowPlaying(byte[] title, byte[] artist, byte[] album, byte[] artwork, int state,
            long durationMs, long positionMs, double airplayVolume, boolean airplay2) {
        try {
            boolean started = App.NOW_PLAYING.update(text(title), text(artist), text(album), text(artwork),
                    state, durationMs, positionMs, airplay2);
            Lights.state(state >= NowPlaying.PAUSED, state == NowPlaying.PLAYING, text(artwork));
            if (state >= NowPlaying.PAUSED) {
                Lyrics.track(text(title), text(artist), text(album), durationMs);
            }
            // One line per hub change: what the sender's last report says and what the screen shows.
            Log.i(TAG, "now playing: state " + state + ", reported " + positionMs + " ms, shown "
                    + App.NOW_PLAYING.snapshot(NowPlaying.nowMs()).positionMs + " of " + durationMs + " ms");
            Context context = App.context;
            if (started && context != null) {
                Intent i = new Intent(context, NowPlayingActivity.class);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(i);
            }
        } catch (Throwable t) {
            Log.w(TAG, "nowPlaying: " + t); // audio keeps playing even if the screen cannot open
        }
    }

    // ---- audio: the "audiotrack" backend (audio_audiotrack.c), on Shairport's player thread ----

    private static final Object AUDIO = new Object();
    private static AudioTrack track;
    private static int trackRate;
    private static int frameBytes;
    private static long framesWritten;
    private static boolean trackStarted;
    private static final AudioTimestamp TIMESTAMP = new AudioTimestamp();
    /** Ducking: this receiver's own gain, 1 = as the sender sends it. Kept across tracks (a flush opens a new one). */
    private static float gain = 1f;   // under AUDIO
    private static int lightsTick;    // the player thread's
    private static long lightsDelay;  // frames written but not heard, refreshed every 16 writes

    public static int audioOpen(int rate, int channels, int bufferFrames) {
        synchronized (AUDIO) {
            releaseTrack();
            int mask = channels == 1 ? AudioFormat.CHANNEL_OUT_MONO : AudioFormat.CHANNEL_OUT_STEREO;
            int min = AudioTrack.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT);
            if (min <= 0) {
                Log.w(TAG, "audio: unsupported format " + rate + " Hz, " + channels + " channels");
                return -1;
            }
            int bytes = Math.max(min, bufferFrames * channels * 2);
            AudioTrack t = new AudioTrack(AudioManager.STREAM_MUSIC, rate, mask,
                    AudioFormat.ENCODING_PCM_16BIT, bytes, AudioTrack.MODE_STREAM);
            if (t.getState() != AudioTrack.STATE_INITIALIZED) {
                t.release();
                Log.w(TAG, "audio: AudioTrack not initialised");
                return -1;
            }
            t.setVolume(gain);
            track = t;
            trackRate = rate;
            frameBytes = channels * 2;
            framesWritten = 0;
            trackStarted = false;
            Log.i(TAG, "audio: AudioTrack " + rate + " Hz, " + channels + " ch, buffer " + bytes + " bytes (min " + min + ")");
            return 0;
        }
    }

    /** Blocks while the buffer is full. Returns the bytes written, or a negative AudioTrack error. */
    public static int audioWrite(ByteBuffer buffer, int bytes) {
        AudioTrack t;
        synchronized (AUDIO) {
            t = track;
            if (t == null) {
                return -1;
            }
            if (!trackStarted) {
                t.play();
                trackStarted = true;
            }
        }
        if (Lights.wantsAudio()) { // before the write blocks: the level is queued until it is heard
            if ((lightsTick++ & 15) == 0) {
                lightsDelay = audioDelay();
            }
            Lights.audio(buffer, bytes, trackRate, frameBytes, lightsDelay);
        }
        int written = t.write(buffer, bytes, AudioTrack.WRITE_BLOCKING);
        if (written > 0) {
            synchronized (AUDIO) {
                if (t == track) {
                    framesWritten += written / frameBytes;
                }
            }
        }
        return written;
    }

    /** Frames written but not yet heard. */
    public static long audioDelay() {
        synchronized (AUDIO) {
            AudioTrack t = track;
            if (t == null || !trackStarted) {
                return 0;
            }
            long heard;
            if (t.getTimestamp(TIMESTAMP)) {
                long elapsed = System.nanoTime() - TIMESTAMP.nanoTime;
                heard = TIMESTAMP.framePosition + elapsed * trackRate / 1000000000L;
            } else {
                // No timestamp yet (just started): what left the buffer is an upper bound of what was heard.
                heard = t.getPlaybackHeadPosition() & 0xFFFFFFFFL;
            }
            long delay = framesWritten - heard;
            return delay < 0 ? 0 : delay;
        }
    }

    /** From Ducking: the gain of what this receiver plays (0..1). The music stream's volume is not touched. */
    static void setGain(float value) {
        synchronized (AUDIO) {
            gain = value;
            if (track != null) {
                track.setVolume(value);
            }
        }
    }

    public static void audioClose() {
        synchronized (AUDIO) {
            releaseTrack();
        }
    }

    private static void releaseTrack() {
        AudioTrack t = track;
        track = null;
        trackStarted = false;
        framesWritten = 0;
        if (t != null) {
            try {
                t.pause();
                t.flush();
            } catch (Throwable e) {
                // already stopped
            }
            t.release();
        }
    }
}
