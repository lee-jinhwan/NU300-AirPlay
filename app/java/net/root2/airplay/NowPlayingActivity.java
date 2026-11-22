package net.root2.airplay;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.lang.ref.WeakReference;

/**
 * The now-playing screen, in the manner of Apple's: the artwork, blurred, fills the background;
 * on it the artwork with rounded corners, the track in white of three strengths, and a thin
 * progress line with the elapsed and the remaining time. Paused, the artwork shrinks a little.
 * The panel is 1280x800 at 240 dpi (853x533 dp), landscape.
 */
public final class NowPlayingActivity extends Activity implements NowPlaying.Observer {
    private static final int WHITE = 0xFFFFFFFF;
    private static final int WHITE_70 = 0xB3FFFFFF;
    private static final int WHITE_45 = 0x73FFFFFF;
    private static final float PAUSED_SCALE = 0.88f;
    private static final int LYRIC_DIM = 0x59FFFFFF;
    /** A timed line lights up this much before it is sung. */
    private static final long LYRIC_LEAD_MS = 300;
    /** The lyrics stay open from track to track until the button closes them. */
    private static boolean wantLyrics;

    private ImageView background;
    private FrameLayout tile;
    private ImageView art;
    private TextView placeholder;
    private TextView title;
    private TextView artist;
    private TextView album;
    private Line line;
    private LinearLayout info;
    private TextView lyricsHeader;
    private ScrollView lyricsScroll;
    private LinearLayout lyricsRows;
    private TextView lyricsButton;
    private Lyrics.Result shownLyrics;
    private boolean lyricsOpen;
    private int lyricLine = -2; // the highlighted timed line; -2: not set yet
    private TextView elapsed;
    private TextView remaining;
    private Handler handler;
    private Refresh refresh;
    private String shownArt;
    private boolean shownPlaying = true;
    private boolean built;

    private static final class Refresh implements Runnable {
        private final WeakReference<NowPlayingActivity> ref;
        Refresh(NowPlayingActivity a) { ref = new WeakReference<NowPlayingActivity>(a); }
        public void run() {
            NowPlayingActivity a = ref.get();
            if (a == null) { return; }
            try {
                a.render();
                // render() finishes the activity when the session ended: stop ticking then.
                if (!a.isFinishing()) {
                    a.handler.postDelayed(this, 250);
                }
            } catch (Throwable t) {
                // a rendering error must not crash the app
            }
        }
    }

    /** The lyrics button: opens and closes the lyrics. */
    private static final class Toggle implements View.OnClickListener {
        private final WeakReference<NowPlayingActivity> ref;
        Toggle(NowPlayingActivity a) { ref = new WeakReference<NowPlayingActivity>(a); }
        public void onClick(View view) {
            NowPlayingActivity a = ref.get();
            if (a == null) { return; }
            try {
                wantLyrics = !wantLyrics;
                a.render();
            } catch (Throwable t) {
                // a rendering error must not crash the app
            }
        }
    }

    /** Rounded corners for the artwork (and the shape of its shadow). */
    private static final class Rounded extends ViewOutlineProvider {
        private final float radius;
        Rounded(float radius) { this.radius = radius; }
        public void getOutline(View view, Outline outline) {
            outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
        }
    }

    /** The progress line: a thin rounded track, filled up to the position. */
    private static final class Line extends View {
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private float fraction;

        Line(Context context) {
            super(context);
            track.setColor(0x40FFFFFF);
            fill.setColor(0xE6FFFFFF);
        }

        void setFraction(float value) {
            float f = value < 0f ? 0f : (value > 1f ? 1f : value);
            if (f != fraction) {
                fraction = f;
                invalidate();
            }
        }

        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float r = h / 2f;
            rect.set(0, 0, w, h);
            canvas.drawRoundRect(rect, r, r, track);
            if (fraction > 0f) {
                rect.set(0, 0, Math.max(h, w * fraction), h);
                canvas.drawRoundRect(rect, r, r, fill);
            }
        }
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private TextView text(float sp, int color, String family, int lines) {
        TextView tv = new TextView(this);
        tv.setTextSize(sp);
        tv.setTextColor(color);
        tv.setTypeface(Typeface.create(family, Typeface.NORMAL));
        tv.setMaxLines(lines);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setIncludeFontPadding(false);
        return tv;
    }

    private static LinearLayout.LayoutParams row(int topMargin) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = topMargin;
        return p;
    }

    private static FrameLayout.LayoutParams fill() {
        return new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT);
    }

    protected void onCreate(Bundle b) {
        super.onCreate(b);
        try {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            handler = new Handler(Looper.getMainLooper());
            refresh = new Refresh(this);

            FrameLayout root = new FrameLayout(this);
            root.setBackgroundColor(0xFF16161A);

            // The artwork, blurred, behind everything; a scrim keeps the text readable on any cover.
            background = new ImageView(this);
            background.setScaleType(ImageView.ScaleType.CENTER_CROP);
            root.addView(background, fill());
            View scrim = new View(this);
            scrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                    new int[] {0x73000000, 0xA6000000}));
            root.addView(scrim, fill());

            LinearLayout content = new LinearLayout(this);
            content.setOrientation(LinearLayout.HORIZONTAL);
            content.setGravity(Gravity.CENTER_VERTICAL);
            content.setPadding(dp(64), 0, dp(64), 0);
            root.addView(content, fill());

            tile = new FrameLayout(this);
            GradientDrawable empty = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    new int[] {0xFF3A3A44, 0xFF24242B});
            tile.setBackground(empty);
            tile.setOutlineProvider(new Rounded(dp(14)));
            tile.setClipToOutline(true);
            tile.setElevation(dp(24));
            content.addView(tile, new LinearLayout.LayoutParams(dp(372), dp(372)));

            placeholder = new TextView(this);
            placeholder.setText("\u266B");
            placeholder.setTextSize(120);
            placeholder.setTextColor(0x59FFFFFF);
            placeholder.setGravity(Gravity.CENTER);
            tile.addView(placeholder, fill());

            art = new ImageView(this);
            art.setScaleType(ImageView.ScaleType.CENTER_CROP);
            art.setVisibility(View.GONE);
            tile.addView(art, fill());

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams colParams = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
            colParams.leftMargin = dp(56);
            content.addView(col, colParams);

            // Either the track (info) or its lyrics (a one-line header and the scrolling text).
            info = new LinearLayout(this);
            info.setOrientation(LinearLayout.VERTICAL);
            col.addView(info, row(0));

            TextView label = text(12, WHITE_45, "sans-serif-medium", 1);
            label.setText("AIRPLAY");
            label.setLetterSpacing(0.18f);
            info.addView(label, row(0));

            title = text(31, WHITE, "sans-serif-medium", 2);
            info.addView(title, row(dp(14)));

            artist = text(22, WHITE_70, "sans-serif", 1);
            info.addView(artist, row(dp(8)));

            album = text(16, WHITE_45, "sans-serif", 1);
            info.addView(album, row(dp(6)));

            lyricsHeader = text(15, WHITE_70, "sans-serif-medium", 1);
            lyricsHeader.setVisibility(View.GONE);
            col.addView(lyricsHeader, row(0));

            lyricsScroll = new ScrollView(this);
            lyricsScroll.setVerticalScrollBarEnabled(false);
            lyricsScroll.setVerticalFadingEdgeEnabled(true);
            lyricsScroll.setFadingEdgeLength(dp(40));
            lyricsScroll.setVisibility(View.GONE);
            lyricsRows = new LinearLayout(this);
            lyricsRows.setOrientation(LinearLayout.VERTICAL);
            lyricsScroll.addView(lyricsRows, new ScrollView.LayoutParams(ScrollView.LayoutParams.MATCH_PARENT,
                    ScrollView.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams scrollParams = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(280));
            scrollParams.topMargin = dp(10);
            col.addView(lyricsScroll, scrollParams);

            line = new Line(this);
            LinearLayout.LayoutParams lineParams = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(5));
            lineParams.topMargin = dp(34);
            col.addView(line, lineParams);

            FrameLayout times = new FrameLayout(this);
            elapsed = text(13, WHITE_45, "sans-serif-medium", 1);
            remaining = text(13, WHITE_45, "sans-serif-medium", 1);
            times.addView(elapsed, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.START));
            times.addView(remaining, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.END));
            col.addView(times, row(dp(9)));

            // Shown only when lyrics were found for the track.
            lyricsButton = text(14, WHITE, "sans-serif-medium", 1);
            GradientDrawable pill = new GradientDrawable();
            pill.setColor(0x33FFFFFF);
            pill.setCornerRadius(dp(20));
            lyricsButton.setBackground(pill);
            lyricsButton.setPadding(dp(20), dp(11), dp(20), dp(11));
            lyricsButton.setVisibility(View.INVISIBLE);
            lyricsButton.setOnClickListener(new Toggle(this));
            LinearLayout.LayoutParams buttonParams = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            buttonParams.topMargin = dp(20);
            col.addView(lyricsButton, buttonParams);

            setContentView(root);
            built = true;
        } catch (Throwable t) {
            finish();
        }
    }

    protected void onStart() {
        super.onStart();
        try {
            if (built) {
                App.NOW_PLAYING.setObserver(this);
                handler.removeCallbacks(refresh);
                handler.post(refresh);
            }
        } catch (Throwable t) {
            // the screen stays as built; a later event refreshes it
        }
    }

    protected void onStop() {
        super.onStop();
        try {
            App.NOW_PLAYING.setObserver(null);
            if (handler != null) {
                handler.removeCallbacks(refresh);
            }
        } catch (Throwable t) {
            // nothing to clean up further
        }
    }

    public void onNowPlayingChanged() {
        try {
            Handler h = handler;
            if (h != null) {
                h.removeCallbacks(refresh);
                h.post(refresh);
            }
        } catch (Throwable t) {
            // called on one of Shairport's threads: never let an error reach the receiver
        }
    }

    private static void show(TextView view, String value) {
        if (value == null || value.length() == 0) {
            view.setVisibility(View.GONE);
        } else {
            view.setText(value);
            view.setVisibility(View.VISIBLE);
        }
    }

    void render() {
        NowPlaying.Snapshot s = App.NOW_PLAYING.snapshot(NowPlaying.nowMs());
        if (!s.active) {
            finish();
            return;
        }
        title.setText(s.title != null ? s.title : "AirPlay");
        show(artist, s.artist);
        show(album, s.album);

        renderLyrics(s);

        boolean timed = s.durationMs > 0 && s.positionMs >= 0;
        line.setFraction(timed ? (float) s.positionMs / (float) s.durationMs : 0f);
        if (timed) {
            int position = (int) (s.positionMs / 1000L);
            int duration = (int) (s.durationMs / 1000L);
            elapsed.setText(clock(position));
            remaining.setText("-" + clock(duration - position));
        } else {
            elapsed.setText(s.positionMs >= 0 ? clock((int) (s.positionMs / 1000L)) : "");
            remaining.setText("");
        }

        if (s.playing != shownPlaying) { // paused: the artwork steps back, as on Apple's screen
            shownPlaying = s.playing;
            float scale = s.playing ? 1f : PAUSED_SCALE;
            tile.animate().scaleX(scale).scaleY(scale).setDuration(350).start();
        }

        String path = s.artworkPath;
        if (path == null ? shownArt != null : !path.equals(shownArt)) {
            shownArt = path;
            showArt(path);
        }
    }

    /** The lyrics button, and behind it the lyrics: timed lines follow the track, plain text is scrolled by hand. */
    private void renderLyrics(NowPlaying.Snapshot s) {
        Lyrics.Result r = s.title == null || s.artist == null ? null : Lyrics.of(s.title, s.artist);
        if (r != shownLyrics) {
            shownLyrics = r;
            lyricLine = -2;
            lyricsRows.removeAllViews();
            lyricsScroll.scrollTo(0, 0);
            if (r != null && r.synced != null) {
                // Room above and below, so the first and the last line can stand in the middle.
                lyricsRows.setPadding(0, dp(110), 0, dp(110));
                for (int i = 0; i < r.synced.length; i++) {
                    TextView row = text(21, LYRIC_DIM, "sans-serif-medium", 4);
                    row.setText(r.synced[i].text);
                    row.setPadding(0, dp(7), 0, dp(7));
                    lyricsRows.addView(row, row(0));
                }
            } else if (r != null) {
                lyricsRows.setPadding(0, dp(8), 0, dp(40));
                TextView all = new TextView(this);
                all.setTextSize(19);
                all.setTextColor(0xD9FFFFFF);
                all.setLineSpacing(dp(7), 1f);
                all.setText(r.plain);
                lyricsRows.addView(all, row(0));
            }
        }
        boolean open = r != null && wantLyrics;
        if (open != lyricsOpen) {
            lyricsOpen = open;
            lyricLine = -2;
            info.setVisibility(open ? View.GONE : View.VISIBLE);
            lyricsHeader.setVisibility(open ? View.VISIBLE : View.GONE);
            lyricsScroll.setVisibility(open ? View.VISIBLE : View.GONE);
        }
        lyricsButton.setVisibility(r != null ? View.VISIBLE : View.INVISIBLE);
        lyricsButton.setText(open ? "\uAC00\uC0AC \uB2EB\uAE30" : "\uAC00\uC0AC");
        if (!open) {
            return;
        }
        lyricsHeader.setText(s.title + "  \u00B7  " + s.artist);
        if (r.synced == null || s.positionMs < 0) {
            return;
        }
        int now = Lrc.indexAt(r.synced, s.positionMs + LYRIC_LEAD_MS);
        if (now == lyricLine) {
            return;
        }
        if (lyricsScroll.getHeight() == 0 || lyricsRows.getChildCount() != r.synced.length
                || (now >= 0 && lyricsRows.getChildAt(now).getHeight() == 0)) {
            return; // not laid out yet: the next tick
        }
        if (lyricLine >= 0 && lyricLine < lyricsRows.getChildCount()) {
            ((TextView) lyricsRows.getChildAt(lyricLine)).setTextColor(LYRIC_DIM);
        }
        boolean jump = lyricLine == -2; // just opened, or a new track: no long scroll
        lyricLine = now;
        int y = 0;
        if (now >= 0) {
            TextView row = (TextView) lyricsRows.getChildAt(now);
            row.setTextColor(WHITE);
            y = row.getTop() - (lyricsScroll.getHeight() - row.getHeight()) / 2;
        }
        if (jump) {
            lyricsScroll.scrollTo(0, y);
        } else {
            lyricsScroll.smoothScrollTo(0, y);
        }
    }

    private static String clock(int sec) {
        if (sec < 0) { sec = 0; }
        int m = sec / 60;
        int r = sec % 60;
        return m + ":" + (r < 10 ? "0" : "") + r;
    }

    /** uri: Shairport's cover art file, a file:// URI, or null. */
    private void showArt(String uri) {
        Bitmap bmp = null;
        Bitmap blurred = null;
        if (uri != null) {
            try {
                String file = uri.startsWith("file://") ? uri.substring(7) : uri;
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(file, bounds);
                int sample = 1;
                while (bounds.outWidth / sample > 1024 || bounds.outHeight / sample > 1024) {
                    sample *= 2;
                }
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inSampleSize = sample;
                bmp = BitmapFactory.decodeFile(file, opts);
                if (bmp != null) {
                    blurred = blur(bmp);
                }
            } catch (Throwable t) {
                // undecodable or too large: show the placeholder
                bmp = null;
                blurred = null;
            }
        }
        if (bmp != null) {
            art.setAlpha(0f);
            art.setImageBitmap(bmp);
            art.setVisibility(View.VISIBLE);
            art.animate().alpha(1f).setDuration(400).start();
            background.setAlpha(0f);
            background.setImageBitmap(blurred);
            background.animate().alpha(1f).setDuration(600).start();
        } else {
            art.setImageDrawable(null);
            art.setVisibility(View.GONE);
            background.setImageDrawable(null);
        }
    }

    /**
     * The artwork as a soft wash of its colours: 32x32 pixels, box-blurred three times (close to a
     * Gaussian), which the background view scales up with filtering.
     */
    private static Bitmap blur(Bitmap source) {
        final int n = 32;
        final int radius = 3;
        Bitmap small = Bitmap.createScaledBitmap(source, n, n, true);
        int[] a = new int[n * n];
        int[] b = new int[n * n];
        small.getPixels(a, 0, n, 0, 0, n, n);
        for (int pass = 0; pass < 3; pass++) {
            box(a, b, n, radius, true);
            box(b, a, n, radius, false);
        }
        Bitmap out = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        out.setPixels(a, 0, n, 0, 0, n, n);
        return out;
    }

    /** One box-blur pass along rows (horizontal) or columns, edges clamped. */
    private static void box(int[] in, int[] out, int n, int radius, boolean horizontal) {
        int window = 2 * radius + 1;
        for (int line = 0; line < n; line++) {
            for (int i = 0; i < n; i++) {
                int r = 0;
                int g = 0;
                int bl = 0;
                for (int k = -radius; k <= radius; k++) {
                    int j = i + k;
                    if (j < 0) { j = 0; }
                    if (j >= n) { j = n - 1; }
                    int p = horizontal ? in[line * n + j] : in[j * n + line];
                    r += (p >> 16) & 0xFF;
                    g += (p >> 8) & 0xFF;
                    bl += p & 0xFF;
                }
                int value = 0xFF000000 | ((r / window) << 16) | ((g / window) << 8) | (bl / window);
                if (horizontal) {
                    out[line * n + i] = value;
                } else {
                    out[i * n + line] = value;
                }
            }
        }
    }
}
