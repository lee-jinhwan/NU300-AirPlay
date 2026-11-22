package net.root2.airplay;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.SystemClock;
import android.util.Log;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * The speaker's seven RGB LEDs follow the music while AirPlay plays: their colours come from the
 * artwork, their brightness from the sound, both changing slowly.
 *
 * Hardware: an IS31FL3236 on i2c 3-003c. Its driver takes all 21 PWM values (r g b for LED 1..7,
 * 0..255) in one write to "brset"; the per-LED "brightness" files read them back. The vendor's
 * device module writes the same file (mood light, the voice assistant's animations), only when its
 * picture changes. So: the values found at the start are put back at the end, and when the LEDs no
 * longer hold what this class wrote, someone else is using them: it waits until they have been
 * still for a while and starts again from there.
 *
 * Sound: Engine.audioWrite hands in every buffer on its way to AudioTrack with the time it will be
 * heard; the level is shown at that time, so the light moves with what is heard, not 0.5 s early.
 */
public final class Lights implements Runnable {
    private static final String TAG = "NuAirplay";
    private static final String BRSET = "/sys/bus/i2c/devices/3-003c/brset";
    private static final String[] CHANNELS = {"red", "green", "blue"};
    private static final int LEDS = 7;
    private static final int VALUES = LEDS * 3;
    private static final int FRAME_MS = 40;
    /** Highest PWM value written (of 255). */
    private static final int MAX = 220;
    /** Brightness (before gamma) with no sound at all while playing, and while paused. */
    private static final float PLAYING_FLOOR = 0.35f;
    private static final float PAUSED_LEVEL = 0.20f;
    /** One turn of the colours around the LEDs. */
    private static final float TURN_MS = 14000f;
    private static final float[][] WARM = {{1f, 0.72f, 0.42f}, {1f, 0.84f, 0.62f}, {1f, 0.62f, 0.30f}};
    private static final String RESTORE_FILE = "lights.restore";

    private static final Lights INSTANCE = new Lights();

    private volatile boolean active;
    private volatile boolean playing;
    private volatile String artwork;
    private boolean running; // under this
    private volatile boolean wantsAudio;
    private boolean failed;

    // The sound's level, queued until it is heard. Under QUEUE.
    private static final Object QUEUE = new Object();
    private static final int QUEUE_SIZE = 256;
    private static final long[] AT = new long[QUEUE_SIZE];
    private static final float[] LEVEL = new float[QUEUE_SIZE];
    private static int head;
    private static int count;
    private static float lowPass; // the player thread's

    private Lights() {}

    /** From Engine.nowPlaying: a session is there (playing or paused), with this artwork (a file:// URI or null). */
    public static void state(boolean active, boolean playing, String artwork) {
        INSTANCE.update(active, playing, artwork);
    }

    private synchronized void update(boolean nowActive, boolean nowPlaying, String nowArtwork) {
        playing = nowPlaying;
        artwork = nowArtwork;
        active = nowActive;
        if (nowActive && !running && !failed) {
            running = true;
            new Thread(this, "airplay-lights").start();
        }
    }

    public static boolean wantsAudio() {
        return INSTANCE.wantsAudio;
    }

    /**
     * From Engine.audioWrite, on Shairport's player thread: 16-bit PCM about to be written, heard
     * after delayFrames more frames. Every fourth frame is enough for a light.
     */
    public static void audio(ByteBuffer buffer, int bytes, int rate, int frameBytes, long delayFrames) {
        if (rate <= 0 || frameBytes < 2 || bytes < frameBytes) {
            return;
        }
        buffer.order(ByteOrder.LITTLE_ENDIAN);
        int step = frameBytes * 4;
        // One-pole low pass around 160 Hz at a quarter of the rate: the beat, not the hi-hat.
        float a = (float) (1.0 - Math.exp(-2.0 * Math.PI * 160.0 / (rate / 4.0)));
        float lp = lowPass;
        double bass = 0;
        double full = 0;
        int n = 0;
        for (int i = 0; i + frameBytes <= bytes; i += step) {
            float s = buffer.getShort(i) / 32768f;
            if (frameBytes >= 4) {
                s = (s + buffer.getShort(i + 2) / 32768f) * 0.5f;
            }
            lp += a * (s - lp);
            bass += lp * lp;
            full += s * s;
            n++;
        }
        lowPass = lp;
        if (n == 0) {
            return;
        }
        float level = 0.75f * (float) Math.sqrt(bass / n) + 0.25f * (float) Math.sqrt(full / n);
        long at = System.nanoTime() + delayFrames * 1000000000L / rate;
        synchronized (QUEUE) {
            if (count == QUEUE_SIZE) { // nobody reads: drop the oldest
                head = (head + 1) % QUEUE_SIZE;
                count--;
            }
            int tail = (head + count) % QUEUE_SIZE;
            AT[tail] = at;
            LEVEL[tail] = level;
            count++;
        }
    }

    /** After a start: if the last run died with the LEDs lit, put back what they showed before. */
    public static void recover(Context context) {
        try {
            File file = new File(context.getFilesDir(), RESTORE_FILE);
            if (!file.exists()) {
                return;
            }
            byte[] data = new byte[(int) file.length()];
            FileInputStream in = new FileInputStream(file);
            try {
                in.read(data);
            } finally {
                in.close();
            }
            String[] parts = new String(data, "US-ASCII").trim().split(" ");
            if (parts.length == VALUES) {
                int[] values = new int[VALUES];
                for (int i = 0; i < VALUES; i++) {
                    values[i] = Integer.parseInt(parts[i]);
                }
                write(values);
                Log.i(TAG, "lights: restored the LEDs after an unclean stop");
            }
            file.delete();
        } catch (Throwable t) {
            Log.w(TAG, "lights: recover: " + t);
        }
    }

    public void run() {
        try {
            loop();
        } catch (Throwable t) {
            Log.w(TAG, "lights: stopped: " + t);
            synchronized (this) {
                failed = true; // e.g. the driver file is not writable: don't try again in this process
                running = false;
            }
        } finally {
            wantsAudio = false;
        }
    }

    private void loop() throws Exception {
        int[] baseline = readAll();
        remember(baseline);
        Log.i(TAG, "lights: on, LEDs were " + Arrays.toString(baseline));
        wantsAudio = true;
        float[][] palette = copy(WARM);
        float[][] target = WARM;
        String shownArt = null;
        boolean first = true;
        int[] last = null;
        int[] frame = new int[VALUES];
        float gain = 0f;     // 0: the LEDs as they were; 1: ours
        float playMix = 0f;  // 0: paused; 1: playing
        float env = 0f;      // the sound's envelope, 0..1
        float raw = 0f;
        float peak = 0.02f;  // slow peak, so quiet and loud music move alike
        long heardAt = System.nanoTime();
        float phase = 0f;
        long logAt = 0;

        while (true) {
            long started = SystemClock.uptimeMillis();
            boolean on = active;

            String art = artwork;
            if (first || (art == null ? shownArt != null : !art.equals(shownArt))) {
                first = false;
                shownArt = art;
                target = palette(art);
                Log.i(TAG, "lights: colours " + describe(target));
            }

            if (last != null && changedByOthers(last)) {
                Log.i(TAG, "lights: the LEDs are in use by the speaker; waiting");
                baseline = waitUntilStill();
                remember(baseline);
                last = null;
                gain = 0f;
                Log.i(TAG, "lights: back, LEDs are " + Arrays.toString(baseline));
                continue;
            }

            // The sound heard now.
            long now = System.nanoTime();
            boolean heard = false;
            float level = 0f;
            synchronized (QUEUE) {
                while (count > 0 && AT[head] <= now) {
                    if (LEVEL[head] > level) {
                        level = LEVEL[head];
                    }
                    head = (head + 1) % QUEUE_SIZE;
                    count--;
                    heard = true;
                }
            }
            if (heard) {
                raw = level;
                heardAt = now;
            } else if (now - heardAt > 250000000L) {
                raw = 0f;
            }
            peak = Math.max(raw, Math.max(0.01f, peak * 0.9985f)); // halves in about 18 s
            float norm = Math.min(1f, raw / peak);
            norm = (float) Math.pow(norm, 1.6);
            env += (norm - env) * (norm > env ? 0.45f : 0.07f); // quick up, slow down

            gain += ((on ? 1f : 0f) - gain) * 0.06f;
            if (!on && gain < 0.01f) {
                write(baseline);
                forget();
                synchronized (this) {
                    if (!active) {
                        running = false;
                        Log.i(TAG, "lights: off");
                        return;
                    }
                }
                last = null; // a new session began meanwhile
                continue;
            }
            playMix += ((playing ? 1f : 0f) - playMix) * 0.05f;
            float bright = PAUSED_LEVEL + (PLAYING_FLOOR + (1f - PLAYING_FLOOR) * env - PAUSED_LEVEL) * playMix;
            phase += FRAME_MS / TURN_MS;
            if (phase >= 1f) {
                phase -= 1f;
            }
            for (int k = 0; k < 3; k++) {
                for (int c = 0; c < 3; c++) {
                    palette[k][c] += (target[k][c] - palette[k][c]) * 0.04f;
                }
            }
            for (int led = 0; led < LEDS; led++) {
                float x = (phase + led * 0.5f / LEDS) * 3f; // half of the colour wheel across the LEDs
                int k = ((int) x) % 3;
                float f = x - (int) x;
                f = f * f * (3f - 2f * f);
                for (int c = 0; c < 3; c++) {
                    float colour = palette[k][c] + (palette[(k + 1) % 3][c] - palette[k][c]) * f;
                    float linear = colour * bright;
                    float ours = linear * linear * MAX; // gamma 2: even steps for the eye
                    int value = Math.round(baseline[led * 3 + c] * (1f - gain) + ours * gain);
                    frame[led * 3 + c] = value < 0 ? 0 : (value > 255 ? 255 : value);
                }
            }
            if (last == null || !Arrays.equals(frame, last)) {
                write(frame);
                last = frame.clone();
            }
            if (started - logAt > 30000) {
                logAt = started;
                Log.i(TAG, "lights: level " + raw + " of " + peak + ", brightness " + bright + ", LED 4 "
                        + frame[9] + "," + frame[10] + "," + frame[11]);
            }

            long spent = SystemClock.uptimeMillis() - started;
            if (spent < FRAME_MS) {
                Thread.sleep(FRAME_MS - spent);
            }
        }
    }

    /** True when LED 1 or LED 4 no longer holds what was written last. */
    private static boolean changedByOthers(int[] last) {
        for (int led = 0; led < LEDS; led += 3) {
            for (int c = 0; c < 3; c++) {
                int value = read(led, c);
                if (value >= 0 && value != last[led * 3 + c]) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The LEDs' values once they have not changed for 2.4 s (or the session ended). */
    private int[] waitUntilStill() throws InterruptedException {
        int[] seen = readAll();
        int still = 0;
        while (still < 12 && active) {
            Thread.sleep(200);
            int[] current = readAll();
            if (Arrays.equals(current, seen)) {
                still++;
            } else {
                still = 0;
                seen = current;
            }
        }
        return seen;
    }

    private static int[] readAll() {
        int[] values = new int[VALUES];
        for (int led = 0; led < LEDS; led++) {
            for (int c = 0; c < 3; c++) {
                int value = read(led, c);
                values[led * 3 + c] = value < 0 ? 0 : value;
            }
        }
        return values;
    }

    /** One LED channel's PWM value, -1 when unreadable. */
    private static int read(int led, int channel) {
        try {
            FileInputStream in = new FileInputStream("/sys/class/leds/" + CHANNELS[channel] + "0" + led + "/brightness");
            try {
                byte[] buffer = new byte[8];
                int n = in.read(buffer);
                return n <= 0 ? -1 : Integer.parseInt(new String(buffer, 0, n, "US-ASCII").trim());
            } finally {
                in.close();
            }
        } catch (Throwable t) {
            return -1;
        }
    }

    private static void write(int[] values) throws Exception {
        StringBuilder text = new StringBuilder(96);
        for (int i = 0; i < VALUES; i++) {
            if (i > 0) {
                text.append(' ');
            }
            text.append(values[i]);
        }
        FileOutputStream out = new FileOutputStream(BRSET);
        try {
            out.write(text.toString().getBytes("US-ASCII"));
        } finally {
            out.close();
        }
    }

    private static void remember(int[] baseline) {
        try {
            Context context = App.context;
            if (context == null) {
                return;
            }
            StringBuilder text = new StringBuilder(96);
            for (int i = 0; i < VALUES; i++) {
                if (i > 0) {
                    text.append(' ');
                }
                text.append(baseline[i]);
            }
            FileOutputStream out = new FileOutputStream(new File(context.getFilesDir(), RESTORE_FILE));
            try {
                out.write(text.toString().getBytes("US-ASCII"));
            } finally {
                out.close();
            }
        } catch (Throwable t) {
            Log.w(TAG, "lights: remember: " + t);
        }
    }

    private static void forget() {
        Context context = App.context;
        if (context != null) {
            new File(context.getFilesDir(), RESTORE_FILE).delete();
        }
    }

    private static float[][] copy(float[][] source) {
        float[][] out = new float[3][3];
        for (int k = 0; k < 3; k++) {
            System.arraycopy(source[k], 0, out[k], 0, 3);
        }
        return out;
    }

    private static String describe(float[][] palette) {
        StringBuilder text = new StringBuilder();
        for (int k = 0; k < 3; k++) {
            text.append(String.format(java.util.Locale.US, "#%02X%02X%02X ", Math.round(palette[k][0] * 255),
                    Math.round(palette[k][1] * 255), Math.round(palette[k][2] * 255)));
        }
        return text.toString().trim();
    }

    /**
     * Three colours for the LEDs from the artwork: its strongest hues, vivid (an LED washes out
     * pale colours). A cover with hardly any colour, or none at all: warm white.
     */
    static float[][] palette(String uri) {
        if (uri == null) {
            return WARM;
        }
        try {
            String file = uri.startsWith("file://") ? uri.substring(7) : uri;
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file, bounds);
            int sample = 1;
            while (bounds.outWidth / sample > 128 || bounds.outHeight / sample > 128) {
                sample *= 2;
            }
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = sample;
            Bitmap decoded = BitmapFactory.decodeFile(file, options);
            if (decoded == null) {
                return WARM;
            }
            final int n = 32;
            Bitmap small = Bitmap.createScaledBitmap(decoded, n, n, true);
            int[] pixels = new int[n * n];
            small.getPixels(pixels, 0, n, 0, 0, n, n);

            final int bins = 12; // 30 degrees of hue each
            double[] weight = new double[bins];
            double[] cos = new double[bins];
            double[] sin = new double[bins];
            double[] saturation = new double[bins];
            double total = 0;
            float[] hsv = new float[3];
            for (int i = 0; i < pixels.length; i++) {
                Color.colorToHSV(pixels[i], hsv);
                double w = hsv[1] * hsv[2];
                int bin = ((int) (hsv[0] / 30f)) % bins;
                double angle = Math.toRadians(hsv[0]);
                weight[bin] += w;
                cos[bin] += Math.cos(angle) * w;
                sin[bin] += Math.sin(angle) * w;
                saturation[bin] += hsv[1] * w;
                total += w;
            }
            if (total / pixels.length < 0.06) {
                return WARM; // black and white, or nearly
            }
            int first = strongest(weight, bins, -1, -1, 0);
            int second = strongest(weight, bins, first, -1, weight[first] * 0.2);
            int third = second < 0 ? -1 : strongest(weight, bins, first, second, weight[first] * 0.2);
            float hue = hue(cos[first], sin[first]);
            float sat = (float) Math.max(0.7, saturation[first] / weight[first]);
            float[][] out = new float[3][];
            out[0] = rgb(hue, sat);
            out[1] = second < 0 ? rgb(hue + 28f, sat)
                    : rgb(hue(cos[second], sin[second]), (float) Math.max(0.7, saturation[second] / weight[second]));
            out[2] = third < 0 ? rgb(hue - 28f, sat)
                    : rgb(hue(cos[third], sin[third]), (float) Math.max(0.7, saturation[third] / weight[third]));
            return out;
        } catch (Throwable t) {
            Log.w(TAG, "lights: artwork: " + t);
            return WARM;
        }
    }

    /** The heaviest hue bin at least two bins away from a and b, and at least min heavy; -1: none. */
    private static int strongest(double[] weight, int bins, int a, int b, double min) {
        int best = -1;
        for (int i = 0; i < bins; i++) {
            if (weight[i] <= min || near(i, a, bins) || near(i, b, bins)) {
                continue;
            }
            if (best < 0 || weight[i] > weight[best]) {
                best = i;
            }
        }
        return best;
    }

    private static boolean near(int bin, int other, int bins) {
        if (other < 0) {
            return false;
        }
        int d = Math.abs(bin - other);
        return Math.min(d, bins - d) < 2;
    }

    private static float hue(double cos, double sin) {
        float degrees = (float) Math.toDegrees(Math.atan2(sin, cos));
        return degrees < 0 ? degrees + 360f : degrees;
    }

    private static float[] rgb(float hue, float saturation) {
        float h = hue % 360f;
        if (h < 0) {
            h += 360f;
        }
        int colour = Color.HSVToColor(new float[] {h, saturation, 1f});
        return new float[] {Color.red(colour) / 255f, Color.green(colour) / 255f, Color.blue(colour) / 255f};
    }
}
