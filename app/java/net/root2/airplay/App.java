package net.root2.airplay;

import android.content.Context;

/** Process-wide state shared by the engine (writer) and the now-playing screen (reader). */
public final class App {
    private App() {}

    public static final NowPlaying NOW_PLAYING = new NowPlaying();

    /** The application context, set by AirplayService before the engine starts. */
    public static volatile Context context;
}
