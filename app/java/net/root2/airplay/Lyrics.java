package net.root2.airplay;

import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.LinkedHashMap;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Lyrics for the track that plays. AirPlay carries none (the sender shows its own), so they come
 * from LRCLIB (https://lrclib.net, a free public database, no key): the track's title, artist,
 * album and length are sent there once per track. Time-stamped lyrics are only taken from an entry
 * whose length is within 3 s of the track's, so the times fit this recording; otherwise plain text.
 */
public final class Lyrics {
    private Lyrics() {}

    private static final String TAG = "NuAirplay";
    private static final String BASE = "https://lrclib.net/api/";
    private static final String USER_AGENT = "nu300-airplay2/1 (private AirPlay receiver)";
    private static final int SYNC_TOLERANCE_S = 3;

    public static final class Result {
        final String title;
        final String artist;
        /** Time-stamped lines, or null. */
        public final Lrc.Line[] synced;
        /** Plain text, or null. */
        public final String plain;

        Result(String title, String artist, Lrc.Line[] synced, String plain) {
            this.title = title;
            this.artist = artist;
            this.synced = synced != null && synced.length > 0 ? synced : null;
            this.plain = plain != null && plain.trim().length() > 0 ? plain.trim() : null;
        }

        public boolean any() {
            return synced != null || plain != null;
        }
    }

    private static final class Cache extends LinkedHashMap<String, Result> {
        Cache() {} // explicit: see Lrc.ByTime
        protected boolean removeEldestEntry(Map.Entry<String, Result> eldest) {
            return size() > 30;
        }
    }

    private static final Cache CACHE = new Cache(); // under itself
    private static String requested;                // under CACHE
    private static volatile Result current;

    /** From Engine.nowPlaying, on every change: starts one lookup per track (title, artist, length). */
    public static void track(String title, String artist, String album, long durationMs) {
        if (title == null || artist == null || durationMs <= 0) {
            return; // the length comes a moment after the title; it is needed to pick the right recording
        }
        String key = title + "\n" + artist + "\n" + (durationMs / 1000L);
        synchronized (CACHE) {
            if (key.equals(requested)) {
                return;
            }
            requested = key;
            Result cached = CACHE.get(key);
            if (cached != null) {
                current = cached;
                return;
            }
        }
        Thread t = new Thread(new Fetch(key, title, artist, album, (int) (durationMs / 1000L)), "airplay-lyrics");
        t.setDaemon(true);
        t.start();
    }

    /** The lyrics of this track, if they have arrived and there are any. */
    public static Result of(String title, String artist) {
        Result r = current;
        return r != null && r.any() && r.title.equals(title) && r.artist.equals(artist) ? r : null;
    }

    private static final class Fetch implements Runnable {
        private final String key, title, artist, album;
        private final int seconds;

        Fetch(String key, String title, String artist, String album, int seconds) {
            this.key = key;
            this.title = title;
            this.artist = artist;
            this.album = album;
            this.seconds = seconds;
        }

        public void run() {
            Result result;
            try {
                result = lookup(title, artist, album, seconds);
            } catch (Throwable t) {
                Log.w(TAG, "lyrics: \"" + title + "\": " + t);
                synchronized (CACHE) {
                    if (key.equals(requested)) {
                        requested = null; // a network error: the next change of the hub tries again
                    }
                }
                return;
            }
            Log.i(TAG, "lyrics: \"" + title + "\" (" + seconds + " s): "
                    + (result.synced != null ? result.synced.length + " timed lines" : (result.plain != null ? "plain text" : "none")));
            synchronized (CACHE) {
                CACHE.put(key, result);
                if (!key.equals(requested)) {
                    return; // another track plays by now
                }
                current = result;
            }
            App.NOW_PLAYING.notifyObserver();
        }
    }

    static Result lookup(String title, String artist, String album, int seconds) throws Exception {
        // 1. The exact entry (LRCLIB matches the length within 2 s).
        String q = "get?track_name=" + enc(title) + "&artist_name=" + enc(artist) + "&duration=" + seconds
                + (album != null && album.length() > 0 ? "&album_name=" + enc(album) : "");
        String body = http(q);
        if (body != null) {
            JSONObject o = new JSONObject(body);
            Result r = new Result(title, artist, Lrc.parse(text(o, "syncedLyrics")), text(o, "plainLyrics"));
            if (r.any()) {
                return r;
            }
        }
        // 2. A search; the title also without "(feat. ...)", " - Remastered" and the like.
        Result best = search(title, artist, seconds, title);
        String simple = simplify(title);
        if ((best == null || best.synced == null) && !simple.equals(title)) {
            Result second = search(title, artist, seconds, simple);
            if (second != null && (best == null || second.synced != null)) {
                best = second;
            }
        }
        return best != null ? best : new Result(title, artist, null, null);
    }

    private static Result search(String title, String artist, int seconds, String searchTitle) throws Exception {
        String body = http("search?track_name=" + enc(searchTitle) + "&artist_name=" + enc(artist));
        if (body == null) {
            return null;
        }
        JSONArray list = new JSONArray(body);
        Lrc.Line[] synced = null;
        int syncedDiff = Integer.MAX_VALUE;
        String plain = null;
        int plainDiff = Integer.MAX_VALUE;
        for (int i = 0; i < list.length(); i++) {
            JSONObject o = list.getJSONObject(i);
            int diff = (int) Math.abs(o.optDouble("duration", -1000) - seconds);
            String s = text(o, "syncedLyrics");
            if (s != null && diff <= SYNC_TOLERANCE_S && diff < syncedDiff) {
                Lrc.Line[] lines = Lrc.parse(s);
                if (lines.length > 0) {
                    synced = lines;
                    syncedDiff = diff;
                }
            }
            String p = text(o, "plainLyrics");
            if (p != null && diff < plainDiff) {
                plain = p;
                plainDiff = diff;
            }
        }
        return synced == null && plain == null ? null : new Result(title, artist, synced, plain);
    }

    static String simplify(String title) {
        String t = title.replaceAll("\\s*[\\(\\[][^\\)\\]]*[\\)\\]]", "");
        int dash = t.indexOf(" - ");
        if (dash > 0) {
            t = t.substring(0, dash);
        }
        t = t.trim();
        return t.length() == 0 ? title : t;
    }

    private static String text(JSONObject o, String name) {
        if (o.isNull(name)) {
            return null;
        }
        String s = o.optString(name, "");
        return s.trim().length() == 0 ? null : s;
    }

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s, "UTF-8");
    }

    /** The response body, or null for 404 (no such entry). */
    private static String http(String pathAndQuery) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(BASE + pathAndQuery).openConnection();
        try {
            c.setConnectTimeout(6000);
            c.setReadTimeout(10000);
            c.setRequestProperty("User-Agent", USER_AGENT);
            int code = c.getResponseCode();
            if (code == 404) {
                return null;
            }
            if (code != 200) {
                throw new java.io.IOException("HTTP " + code);
            }
            InputStream in = c.getInputStream();
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) > 0) {
                    out.write(buffer, 0, n);
                    if (out.size() > 2 * 1024 * 1024) {
                        throw new java.io.IOException("response too large");
                    }
                }
                return out.toString("UTF-8");
            } finally {
                in.close();
            }
        } finally {
            c.disconnect();
        }
    }
}
