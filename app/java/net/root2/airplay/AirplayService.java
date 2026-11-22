package net.root2.airplay;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.nsd.NsdManager;
import android.net.wifi.WifiManager;
import android.os.IBinder;
import android.provider.Settings;
import android.system.Os;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.net.NetworkInterface;
import java.util.Locale;

/**
 * Runs the AirPlay receiver (Shairport Sync, in this process) for as long as the app lives.
 * AirPlay 2 when the firmware's NQPTP service is running (it owns UDP 319/320 and writes the
 * shared clock to /dev/shm/nqptp); classic AirPlay otherwise ("auto").
 */
public final class AirplayService extends Service {
    private static final String TAG = "NuAirplay";
    /** The firmware's nqptp.rc sets the same directory for the NQPTP service. */
    static final String SHM_DIRECTORY = "/dev/shm";

    private static boolean started;
    private WifiManager.MulticastLock multicastLock;
    private WifiManager.WifiLock wifiLock;

    private static final class Runner implements Runnable {
        private final String config;
        Runner(String config) { this.config = config; }
        public void run() {
            Engine.run(new String[] {"shairport-sync", "-c", config});
        }
    }

    public IBinder onBind(Intent intent) {
        return null;
    }

    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            startReceiver();
        } catch (Throwable t) {
            Log.e(TAG, "could not start the receiver", t); // the next start command retries
        }
        return START_STICKY;
    }

    private synchronized void startReceiver() throws Exception {
        if (started) {
            return;
        }
        Context app = getApplicationContext();
        App.context = app;
        Engine.nsd = (NsdManager) getSystemService(Context.NSD_SERVICE);

        WifiManager wifi = (WifiManager) app.getSystemService(Context.WIFI_SERVICE);
        if (wifi != null) {
            multicastLock = wifi.createMulticastLock(TAG);
            multicastLock.setReferenceCounted(false);
            multicastLock.acquire();
            wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, TAG);
            wifiLock.setReferenceCounted(false);
            wifiLock.acquire();
        }

        VolumeLink volumeLink = new VolumeLink(app);
        Lights.recover(app);
        Ducking.register(app);
        long id = deviceId();
        String name = "NUGU " + String.format(Locale.US, "%06X", id & 0xFFFFFFL);
        File coverArt = new File(getCacheDir(), "coverart");
        coverArt.mkdirs();
        File config = new File(getFilesDir(), "shairport-sync.conf");
        FileOutputStream out = new FileOutputStream(config);
        try {
            out.write(config(name, id, coverArt.getPath(), volumeLink.port()).getBytes("UTF-8"));
        } finally {
            out.close();
        }
        Os.setenv("NQPTP_SHM_DIRECTORY", SHM_DIRECTORY, true);
        boolean nqptp = new File(SHM_DIRECTORY, "nqptp").canRead();
        Log.i(TAG, "starting \"" + name + "\", device id " + Long.toHexString(id) + ", NQPTP "
                + (nqptp ? "present: AirPlay 2" : "absent: classic AirPlay"));
        started = true;
        new Thread(new Runner(config.getPath()), "shairport").start();
    }

    /** The Wi-Fi MAC address when the app can read it, else ANDROID_ID as a locally administered address. */
    private long deviceId() {
        try {
            NetworkInterface wlan = NetworkInterface.getByName("wlan0");
            byte[] mac = wlan == null ? null : wlan.getHardwareAddress();
            if (mac != null && mac.length == 6) {
                long id = 0;
                for (int i = 0; i < 6; i++) {
                    id = (id << 8) | (mac[i] & 0xFF);
                }
                if (id != 0 && id != 0x020000000000L) {
                    return id;
                }
            }
        } catch (Throwable t) {
            // fall through to ANDROID_ID
        }
        long bits;
        String androidId = Settings.Secure.getString(getContentResolver(), Settings.Secure.ANDROID_ID);
        try {
            bits = new java.math.BigInteger(androidId, 16).longValue(); // Long.parseUnsignedLong is API 26+
        } catch (Throwable t) {
            bits = String.valueOf(androidId).hashCode();
        }
        return ((bits & 0xFFFFFFFFFFFFL) | (0x02L << 40)) & ~(0x01L << 40);
    }

    // No port: Shairport always uses 7000 for AirPlay 2 and 5000 for classic AirPlay.
    private static String config(String name, long id, String coverArtDirectory, int metadataPort) {
        return "general = {\n"
                + "  name = \"" + name + "\";\n"
                + "  output_backend = \"audiotrack\";\n"
                + "  service_type = \"auto\"; // AirPlay 2 when NQPTP's shared memory exists, else classic\n"
                + "  airplay_device_id = " + String.format(Locale.US, "0x%012XL", id) + ";\n"
                + "  ignore_volume_control = \"yes\"; // VolumeLink maps the sender's volume onto the music volume\n"
                + "  audio_backend_buffer_desired_length_in_seconds = 0.5;\n"
                + "};\n"
                + "metadata = {\n"
                + "  enabled = \"yes\";\n"
                + "  include_cover_art = \"yes\";\n"
                + "  cover_art_cache_directory = \"" + coverArtDirectory + "\";\n"
                + "  socket_address = \"127.0.0.1\";\n"
                + "  socket_port = " + metadataPort + ";\n"
                + "};\n"
                + "diagnostics = {\n"
                + "  statistics = \"yes\";\n"
                + "  log_verbosity = 1;\n"
                + "};\n";
    }

    public void onDestroy() {
        try {
            if (multicastLock != null && multicastLock.isHeld()) {
                multicastLock.release();
            }
            if (wifiLock != null && wifiLock.isHeld()) {
                wifiLock.release();
            }
        } catch (Throwable t) {
            // released with the process anyway
        }
        if (started) {
            Engine.stop(); // Shairport's exit ends this process; START_STICKY brings the service back
        }
        super.onDestroy();
    }
}
