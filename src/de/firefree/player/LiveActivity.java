package de.firefree.player;

import android.app.Activity;
import android.content.pm.ActivityInfo;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.hls.HlsMediaSource;
import java.util.Collections;

/**
 * The live picture of one camera, large and without sound. Where there is no video, or it breaks, a picture every second; over mobile data
 * one, and the next with a tap. On the phone also across, two fingers zoom. Ends as soon as it is not in front any more.
 */
public final class LiveActivity extends Activity {
    static final String CAMERA = "kamera";

    private final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
    private HomeNet net;
    private String id, auth;
    private FrameLayout root, scene; // scene: what the fingers move
    private ImageView still;
    private TextView note;
    private View video;
    private VideoSize size = VideoSize.UNKNOWN;
    private ExoPlayer player;
    private String nr = "";
    private boolean tv, plays; // plays: the video stands, no more single pictures
    private int run; // an older row of pictures ends
    private volatile boolean over;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.init(this);
        id = getIntent().getStringExtra(CAMERA);
        if (id == null || !HomeNet.CAMERA.matcher(id).matches()) { over = true; finish(); return; }
        tv = PhoneActivity.isTv(this);
        if (!tv) setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (android.os.Build.VERSION.SDK_INT >= 28) getWindow().getAttributes().layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);
        scene = new FrameLayout(this);
        root.addView(scene, new FrameLayout.LayoutParams(-1, -1));
        still = new ImageView(this);
        still.setContentDescription("Livebild");
        scene.addView(still, new FrameLayout.LayoutParams(-1, -1));
        note = Ui.text(this, "Wird geladen …", 14, 0xFFB0B0B0, Ui.REGULAR);
        root.addView(note, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        root.addOnLayoutChangeListener((v, l, t, r, c, ol, ot, or, oc) -> { if (r - l != or - ol) root.post(() -> { move(1, 0, 0); fit(); }); }); // turned
        if (!tv) {
            fingers();
            FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(Ui.dp(P.CTRL), Ui.dp(P.CTRL));
            p.leftMargin = Ui.dp(P.EDGE);
            p.topMargin = P.top + Ui.dp(P.TOP_GAP);
            root.addView(HomeUi.back(this, this::finish), p);
        }
        setContentView(root);
        Jf jf = new Jf(this);
        net = HomeNet.of(jf);
        auth = jf.auth();
        root.postDelayed(this::finish, 600_000); // as long as the service gives a stream
        pictures(0); // there is something to see while the video gets ready
        new Thread(() -> {
            HomeNet.Film f;
            try { f = net.live(id); } catch (Exception none) { return; } // the pictures go on
            if (over) { net.end(f.nr); return; } // closed before the answer came
            ui.post(() -> {
                if (over) { net.end(f.nr); return; }
                nr = f.nr;
                if (f.url != null) video(f.url);
            });
        }, "ff-home-live").start();
    }

    // ------------------------------------------------------------------ fingers

    /** Two fingers zoom up to five times, one moves what is larger than the screen, a double tap goes in and out. */
    private void fingers() {
        ScaleGestureDetector two = new ScaleGestureDetector(this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector g) { zoom(g.getScaleFactor(), g.getFocusX(), g.getFocusY()); return true; }
        });
        GestureDetector one = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onScroll(MotionEvent a, MotionEvent b, float x, float y) { if (!two.isInProgress()) move(scene.getScaleX(), scene.getTranslationX() - x, scene.getTranslationY() - y); return true; }
            @Override public boolean onDoubleTap(MotionEvent e) { if (scene.getScaleX() > 1.05f) move(1, 0, 0); else zoom(2.5f, e.getX(), e.getY()); return true; }
            @Override public boolean onSingleTapConfirmed(MotionEvent e) { if (!plays && nr.isEmpty() && !Line.free(LiveActivity.this)) pictures(0); return true; }
        });
        root.setOnTouchListener((v, e) -> { two.onTouchEvent(e); one.onTouchEvent(e); return true; });
    }

    /** What lies under the fingers stays there. */
    private void zoom(float by, float x, float y) {
        float old = scene.getScaleX(), z = Math.max(1, Math.min(5, old * by)), cx = x - root.getWidth() / 2f, cy = y - root.getHeight() / 2f;
        move(z, cx - (cx - scene.getTranslationX()) * z / old, cy - (cy - scene.getTranslationY()) * z / old);
    }

    private void move(float z, float x, float y) {
        float mx = root.getWidth() * (z - 1) / 2, my = root.getHeight() * (z - 1) / 2; // never past the edge
        scene.setScaleX(z);
        scene.setScaleY(z);
        scene.setTranslationX(Math.max(-mx, Math.min(mx, x)));
        scene.setTranslationY(Math.max(-my, Math.min(my, y)));
    }

    // ------------------------------------------------------------------ video

    private void video(String url) {
        player = new ExoPlayer.Builder(this).build();
        player.setVolume(0);
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build());
        if (tv) { SurfaceView v = new SurfaceView(this); video = v; player.setVideoSurfaceView(v); } // cheapest way to the screen
        else { TextureView v = new TextureView(this); video = v; player.setVideoTextureView(v); }     // can be zoomed
        scene.addView(video, 0, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        player.addListener(new Player.Listener() {
            @Override public void onRenderedFirstFrame() {
                plays = true;
                still.setImageDrawable(null);
                note.setVisibility(View.GONE);
            }
            @Override public void onVideoSizeChanged(VideoSize s) { size = s; fit(); }
            @Override public void onPlaybackStateChanged(int s) { if (s == Player.STATE_ENDED) finish(); }
            @Override public void onPlayerError(PlaybackException e) { stop(); if (!over) pictures(0); }
        });
        // The list and every part of it come from our own service and need the sign-in; a redirect to another protocol would carry it away.
        player.setMediaSource(new HlsMediaSource.Factory(new DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(false).setConnectTimeoutMs(5000).setReadTimeoutMs(30_000)
                .setDefaultRequestProperties(Collections.singletonMap("Authorization", auth))).createMediaSource(MediaItem.fromUri(Uri.parse(url))));
        player.prepare();
        player.setPlayWhenReady(true);
    }

    private void fit() {
        if (video == null || size.width == 0 || size.height == 0 || root.getWidth() == 0) return;
        float a = size.width * size.pixelWidthHeightRatio, z = Math.min(root.getWidth() / a, root.getHeight() / (float) size.height);
        video.setLayoutParams(new FrameLayout.LayoutParams(Math.round(a * z), Math.round(size.height * z), Gravity.CENTER));
    }

    /** One picture after the other until the video stands, or for good. */
    private void pictures(int wait) { pictures(wait, ++run); }

    private void pictures(int wait, int mine) {
        ui.postDelayed(() -> new Thread(() -> {
            Bitmap b = null;
            try { b = HomeNews.decode(net.still(id, true), 1280); } catch (Exception | OutOfMemoryError none) {}
            Bitmap got = b;
            ui.post(() -> {
                if (over || plays || mine != run) return;
                if (got != null) still.setImageBitmap(got);
                note.setText(got != null ? "" : "Die Kamera antwortet gerade nicht.");
                note.setVisibility(got != null ? View.GONE : View.VISIBLE);
                if (tv || Line.free(this)) pictures(got != null ? 1000 : 5000, mine);
            });
        }, "ff-home-still").start(), wait);
    }

    private void stop() {
        ui.removeCallbacksAndMessages(null);
        plays = false;
        if (player != null) player.release();
        player = null;
        if (video != null) scene.removeView(video);
        video = null;
        if (!nr.isEmpty()) net.end(nr);
        nr = "";
    }

    /** Back, Home, another app, screen off: the camera is let go. */
    @Override protected void onStop() {
        super.onStop();
        if (over) return;
        over = true;
        stop();
        finish();
    }
}
