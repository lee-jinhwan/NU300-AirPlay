package net.root2.airplay;

/** What the sender plays, as Shairport's metadata hub last reported it (Engine.nowPlaying). */
public final class NowPlaying {
    /** Shairport's play_status_type. */
    public static final int STOPPED = 1;
    public static final int PAUSED = 2;
    public static final int PLAYING = 3;

    public interface Observer {
        void onNowPlayingChanged();
    }

    public static final class Snapshot {
        public boolean active;
        public boolean playing;
        public boolean airplay2;
        public String title;
        public String artist;
        public String album;
        public String artworkPath;
        public long positionMs = -1;
        public long durationMs = -1;
    }

    private int state;
    private boolean airplay2;
    private String title;
    private String artist;
    private String album;
    private String artworkPath;
    private long durationMs = -1;
    private long positionMs = -1;
    private long positionAtMs;
    /** The position as the sender reported it last; the hub repeats it on every change. */
    private long reportedMs = -1;
    private Observer observer;

    public static long nowMs() {
        return System.nanoTime() / 1000000L;
    }

    public void setObserver(Observer o) {
        synchronized (this) {
            observer = o;
        }
    }

    /** Something else the screen shows has changed (the lyrics arrived). */
    public void notifyObserver() {
        Observer obs;
        synchronized (this) {
            obs = observer;
        }
        if (obs != null) {
            obs.onNowPlayingChanged();
        }
    }

    /** Returns true when a session became active with this update (the screen should open). */
    public boolean update(String title, String artist, String album, String artworkPath, int state,
            long durationMs, long positionMs, boolean airplay2) {
        boolean started;
        Observer obs;
        synchronized (this) {
            long now = nowMs();
            boolean wasActive = this.state >= PAUSED;
            // The sender reports the position now and then (a new track, a seek, a pause), and the
            // hub passes that same report again on every other change (volume, artwork, state),
            // by then out of date. So only a report that differs is news; otherwise the position
            // runs on from where it is while playing, and stands still while paused.
            if (positionMs >= 0 && positionMs != reportedMs) {
                this.positionMs = positionMs;
            } else if (this.positionMs >= 0 && this.state == PLAYING) {
                this.positionMs += now - positionAtMs;
            }
            reportedMs = positionMs;
            positionAtMs = now;
            this.state = state;
            this.airplay2 = airplay2;
            this.title = title;
            this.artist = artist;
            this.album = album;
            this.artworkPath = artworkPath;
            this.durationMs = durationMs;
            if (state < PAUSED) {
                this.positionMs = -1;
                reportedMs = -1; // the next session's first report counts, even if it is the same number
            }
            started = !wasActive && state == PLAYING;
            obs = observer;
        }
        if (obs != null) {
            obs.onNowPlayingChanged();
        }
        return started;
    }

    public Snapshot snapshot(long nowMs) {
        Snapshot s = new Snapshot();
        synchronized (this) {
            s.active = state >= PAUSED;
            s.playing = state == PLAYING;
            s.airplay2 = airplay2;
            s.title = title;
            s.artist = artist;
            s.album = album;
            s.artworkPath = artworkPath;
            s.durationMs = durationMs;
            long pos = positionMs;
            if (pos >= 0 && state == PLAYING) {
                pos += nowMs - positionAtMs;
            }
            if (durationMs > 0 && pos > durationMs) {
                pos = durationMs;
            }
            s.positionMs = pos;
        }
        return s;
    }
}
