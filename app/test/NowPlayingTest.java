import net.root2.airplay.NowPlaying;

/**
 * NowPlaying's position. Shairport's metadata hub calls Engine.nowPlaying on every change (volume,
 * artwork, state) and each time passes the position the sender reported last, which gets older and
 * older: only a report that differs from the previous one is news.
 * Run: app/test.sh
 */
public final class NowPlayingTest {
    private static int failures;

    private static void near(String what, long actual, long expected, long tolerance) {
        boolean ok = Math.abs(actual - expected) <= tolerance;
        System.out.println((ok ? "ok   " : "FAIL ") + what + ": " + actual + " ms (expected " + expected + ")");
        if (!ok) {
            failures++;
        }
    }

    public static void main(String[] args) throws Exception {
        NowPlaying np = new NowPlaying();
        // The sender reports 10 s into the track.
        np.update("t", "a", "b", null, NowPlaying.PLAYING, 300000, 10000, true);
        Thread.sleep(300);
        // The hub changes for other reasons (volume, artwork): the same, now stale, report again.
        np.update("t", "a", "b", "file:///cover", NowPlaying.PLAYING, 300000, 10000, true);
        Thread.sleep(300);
        np.update("t", "a", "b", "file:///cover", NowPlaying.PLAYING, 300000, 10000, true);
        near("stale report repeated while playing", np.snapshot(NowPlaying.nowMs()).positionMs, 10600, 80);

        // Paused: the position stands still, whatever the hub repeats.
        np.update("t", "a", "b", "file:///cover", NowPlaying.PAUSED, 300000, 10000, true);
        Thread.sleep(300);
        np.update("t", "a", "b", "file:///cover", NowPlaying.PAUSED, 300000, 10000, true);
        near("paused", np.snapshot(NowPlaying.nowMs()).positionMs, 10600, 80);

        // Playing again, still the old report.
        np.update("t", "a", "b", "file:///cover", NowPlaying.PLAYING, 300000, 10000, true);
        Thread.sleep(200);
        near("resumed", np.snapshot(NowPlaying.nowMs()).positionMs, 10800, 80);

        // A seek: a report that differs is taken at once.
        np.update("t", "a", "b", "file:///cover", NowPlaying.PLAYING, 300000, 120000, true);
        Thread.sleep(100);
        near("seek", np.snapshot(NowPlaying.nowMs()).positionMs, 120100, 80);

        // The next track.
        np.update("t2", "a", "b", "file:///cover2", NowPlaying.PLAYING, 200000, 500, true);
        Thread.sleep(100);
        np.update("t2", "a", "b", "file:///cover2", NowPlaying.PLAYING, 200000, 500, true);
        near("next track", np.snapshot(NowPlaying.nowMs()).positionMs, 600, 80);

        // The session ends and another begins with the same report as the last one: taken again.
        np.update(null, null, null, null, NowPlaying.STOPPED, -1, -1, true);
        np.update("t2", "a", "b", null, NowPlaying.PLAYING, 200000, 500, true);
        near("new session, same report", np.snapshot(NowPlaying.nowMs()).positionMs, 500, 80);

        // Never past the end.
        np.update("t3", "a", "b", null, NowPlaying.PLAYING, 1000, 990, true);
        Thread.sleep(150);
        near("clamped to the duration", np.snapshot(NowPlaying.nowMs()).positionMs, 1000, 0);

        if (failures > 0) {
            System.out.println(failures + " FAILED");
            System.exit(1);
        }
        System.out.println("all passed");
    }
}
