package net.root2.airplay;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import java.lang.ref.WeakReference;

public final class NowPlayingActivity extends Activity implements NowPlaying.Observer {
    private ImageView art;
    private TextView placeholder;
    private TextView title;
    private TextView artist;
    private TextView album;
    private ProgressBar bar;
    private TextView time;
    private TextView footer;
    private Handler handler;
    private Refresh refresh;
    private String shownArt;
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
                    a.handler.postDelayed(this, 1000);
                }
            } catch (Throwable t) {
                // a rendering error must not crash the app
            }
        }
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private TextView text(float sp, int color) {
        TextView tv = new TextView(this);
        tv.setTextSize(sp);
        tv.setTextColor(color);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        return tv;
    }

    protected void onCreate(Bundle b) {
        super.onCreate(b);
        try {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            handler = new Handler(Looper.getMainLooper());
            refresh = new Refresh(this);

            LinearLayout root = new LinearLayout(this);
            root.setOrientation(LinearLayout.HORIZONTAL);
            root.setBackgroundColor(0xFF101014);
            root.setGravity(Gravity.CENTER_VERTICAL);
            root.setPadding(dp(40), dp(40), dp(40), dp(40));

            FrameLayout tile = new FrameLayout(this);
            tile.setBackgroundColor(0xFF23232B);
            root.addView(tile, new LinearLayout.LayoutParams(dp(420), dp(420)));

            placeholder = new TextView(this);
            placeholder.setText("\u266A");
            placeholder.setTextSize(160);
            placeholder.setTextColor(0xFF55555F);
            placeholder.setGravity(Gravity.CENTER);
            tile.addView(placeholder, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

            art = new ImageView(this);
            art.setScaleType(ImageView.ScaleType.CENTER_CROP);
            art.setVisibility(View.GONE);
            tile.addView(art, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams colParams = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
            colParams.leftMargin = dp(40);
            root.addView(col, colParams);

            title = text(44, 0xFFFFFFFF);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            col.addView(title, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            artist = text(30, 0xFFD0D0D8);
            LinearLayout.LayoutParams artistParams = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            artistParams.topMargin = dp(12);
            col.addView(artist, artistParams);

            album = text(24, 0xFF9090A0);
            LinearLayout.LayoutParams albumParams = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            albumParams.topMargin = dp(6);
            col.addView(album, albumParams);

            bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
            LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            barParams.topMargin = dp(36);
            col.addView(bar, barParams);

            time = text(22, 0xFFB0B0BC);
            LinearLayout.LayoutParams timeParams = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            timeParams.topMargin = dp(10);
            col.addView(time, timeParams);

            footer = text(20, 0xFF707080);
            LinearLayout.LayoutParams footerParams = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            footerParams.topMargin = dp(28);
            col.addView(footer, footerParams);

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
            // called on a network thread: never let an error reach the receiver
        }
    }

    void render() {
        NowPlaying.Snapshot s = App.NOW_PLAYING.snapshot(NowPlaying.nowMs());
        if (!s.active) {
            finish();
            return;
        }
        int positionSec = s.positionMs < 0 ? -1 : (int) (s.positionMs / 1000L);
        int durationSec = s.durationMs <= 0 ? 0 : (int) (s.durationMs / 1000L);
        title.setText(s.title != null ? s.title : "AirPlay");
        artist.setText(s.artist != null ? s.artist : "");
        album.setText(s.album != null ? s.album : "");
        bar.setMax(durationSec > 0 ? durationSec : 1);
        bar.setProgress(durationSec > 0 && positionSec > 0 ? positionSec : 0);
        if (positionSec < 0) {
            time.setText(durationSec > 0 ? clock(durationSec) : "");
        } else {
            time.setText(durationSec > 0 ? clock(positionSec) + " / " + clock(durationSec) : clock(positionSec));
        }
        footer.setText((s.airplay2 ? "AirPlay 2" : "AirPlay") + (s.playing ? "" : " \u00B7 \uC77C\uC2DC\uC815\uC9C0"));
        String path = s.artworkPath;
        if (path == null ? shownArt != null : !path.equals(shownArt)) {
            shownArt = path;
            showArt(path);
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
            } catch (Throwable t) {
                // undecodable or too large: show the placeholder
                bmp = null;
            }
        }
        if (bmp != null) {
            art.setImageBitmap(bmp);
            art.setVisibility(View.VISIBLE);
            placeholder.setVisibility(View.GONE);
        } else {
            art.setImageDrawable(null);
            art.setVisibility(View.GONE);
            placeholder.setVisibility(View.VISIBLE);
        }
    }
}
