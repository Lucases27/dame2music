package app.musica;

import android.content.pm.ActivityInfo;
import android.graphics.SurfaceTexture;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

/** Reproductor de los videos descargados. Se pausa al salir de la pestaña o de la app. */
final class VideoPane implements TextureView.SurfaceTextureListener {
    private static final int JUMP = 10_000;
    private static final AudioAttributes MOVIE = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build();

    private final MainActivity a;
    private final Runnable changed;
    final Order order;
    private final AudioManager audio;
    private final AudioFocusRequest focus;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable tick = this::show, hide = this::hideOverlay;
    private final FrameLayout frame;
    private final TextureView texture;
    private final View overlay;
    private final TextView jump, time;
    private final SeekBar seek;
    private final ImageButton toggle, full;
    private MediaPlayer player;
    private Surface surface;
    private boolean ready, wanted, dragging, isFull;
    private int width, height, normalUi;
    String current;

    VideoPane(MainActivity a, Runnable changed) {
        this.a = a;
        this.changed = changed;
        order = new Order(a, true);
        audio = a.getSystemService(AudioManager.class);
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(MOVIE)
                .setOnAudioFocusChangeListener(f -> {
                    if (f == AudioManager.AUDIOFOCUS_LOSS || f == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) pause();
                }, main).build();
        frame = a.findViewById(R.id.videoFrame);
        texture = a.findViewById(R.id.videoTexture);
        overlay = a.findViewById(R.id.videoOverlay);
        jump = a.findViewById(R.id.videoJump);
        time = a.findViewById(R.id.videoTime);
        seek = a.findViewById(R.id.videoSeek);
        toggle = a.findViewById(R.id.videoToggle);
        full = a.findViewById(R.id.videoFull);
        texture.setSurfaceTextureListener(this);
        frame.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol || b - t != ob - ot) frame.post(this::fit);
        });
        toggle.setOnClickListener(v -> toggle());
        a.findViewById(R.id.videoNext).setOnClickListener(v -> next());
        a.findViewById(R.id.videoPrevious).setOnClickListener(v -> previous());
        full.setOnClickListener(v -> setFull(!isFull));
        seek.setOnSeekBarChangeListener(new LibraryTabs.Drag() {
            @Override
            public void onProgressChanged(SeekBar s, int value, boolean user) {
                if (user) times(value);
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
                dragging = true;
                main.removeCallbacks(hide);
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                dragging = false;
                seekTo(s.getProgress());
                showOverlay();
            }
        });
        GestureDetector gestures = new GestureDetector(a, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                if (overlay.getVisibility() == View.VISIBLE && wanted) hideOverlay();
                else showOverlay();
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                jump(e.getX() < frame.getWidth() / 2f ? -JUMP : JUMP);
                return true;
            }
        });
        frame.setOnTouchListener((v, e) -> gestures.onTouchEvent(e));
    }

    boolean active() {
        return wanted;
    }

    boolean isFull() {
        return isFull;
    }

    void play(String id) {
        Library.Item it = Library.get(id);
        if (it == null) return;
        free();
        current = id;
        wanted = true;
        order.started(id);
        MediaPlayer p = player = new MediaPlayer();
        p.setAudioAttributes(MOVIE);
        if (surface != null) p.setSurface(surface);
        p.setOnVideoSizeChangedListener((x, w, h) -> {
            if (p != player || w == 0 || h == 0) return;
            width = w;
            height = h;
            fit();
            if (isFull) rotate();
        });
        p.setOnPreparedListener(x -> {
            if (p != player) return;
            ready = true;
            begin();
            update();
            showOverlay();
        });
        p.setOnCompletionListener(x -> {
            if (p != player || !ready) return;
            String next = order.auto() ? order.next(current, false) : null;
            if (next != null) {
                play(next);
            } else {
                p.seekTo(0);
                pause();
                showOverlay();
            }
        });
        p.setOnErrorListener((x, what, extra) -> {
            if (p == player) failed("MediaPlayer " + what + "/" + extra);
            return true;
        });
        try {
            p.setDataSource(a, Uri.parse(it.uri));
            p.prepareAsync();
        } catch (Exception e) {
            failed(e.toString());
            return;
        }
        update();
    }

    private void failed(String why) {
        Log.w("Musica", "Video: " + why);
        Toast.makeText(a, "No se pudo abrir el video. Si está en la microSD, revisa que esté puesta.",
                Toast.LENGTH_LONG).show();
        free();
        wanted = false;
        audio.abandonAudioFocusRequest(focus);
        update();
    }

    void toggle() {
        if (wanted) {
            pause();
        } else if (player == null) {
            String id = current != null ? current : order.next(null, true);
            if (id != null) play(id);
        } else {
            wanted = true;
            begin();
            update();
        }
        showOverlay();
    }

    void pause() {
        if (!wanted) return;
        wanted = false;
        if (ready && player.isPlaying()) player.pause();
        audio.abandonAudioFocusRequest(focus);
        update();
    }

    private void next() {
        String id = order.next(current, true);
        if (id != null) play(id);
    }

    private void previous() {
        if (current == null) return;
        String id = position() < 3000 ? order.previous(current) : null;
        if (id != null) play(id);
        else seekTo(0);
    }

    /** Lo quita de la lista; si era el que se veía, pasa al siguiente. */
    void remove(String id) {
        boolean was = id.equals(current);
        String next = was && wanted && order.auto() ? order.next(current, false) : null;
        Library.removeFromList(id);
        order.removed(id);
        if (was) {
            free();
            current = null;
            wanted = false;
            if (next != null && !next.equals(id)) {
                play(next);
                return;
            }
            audio.abandonAudioFocusRequest(focus);
        }
        update();
    }

    void release() {
        free();
        audio.abandonAudioFocusRequest(focus);
        main.removeCallbacksAndMessages(null);
    }

    private void free() {
        ready = false;
        if (player != null) player.release();
        player = null;
    }

    private void begin() {
        if (!ready || !wanted) return;
        if (audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) player.start();
        else wanted = false;
    }

    private int position() {
        return ready ? player.getCurrentPosition() : 0;
    }

    private void seekTo(int ms) {
        if (!ready) return;
        int to = Math.max(0, Math.min(ms, player.getDuration()));
        player.seekTo(to, MediaPlayer.SEEK_CLOSEST);
        if (dragging) return;
        seek.setProgress(to);
        times(to);
    }

    private void jump(int ms) {
        if (!ready) return;
        seekTo(position() + ms);
        jump.setText(ms < 0 ? "« 10 s" : "10 s »");
        ((FrameLayout.LayoutParams) jump.getLayoutParams()).gravity =
                Gravity.CENTER_VERTICAL | (ms < 0 ? Gravity.LEFT : Gravity.RIGHT);
        jump.requestLayout();
        jump.animate().cancel();
        jump.setAlpha(1);
        jump.animate().alpha(0).setStartDelay(500).setDuration(250);
    }

    private void showOverlay() {
        overlay.setVisibility(View.VISIBLE);
        main.removeCallbacks(hide);
        main.postDelayed(hide, 3000);
    }

    private void hideOverlay() {
        if (wanted && !dragging) overlay.setVisibility(View.GONE); // en pausa se quedan los controles
    }

    private void update() {
        frame.setKeepScreenOn(wanted);
        if (!wanted) overlay.setVisibility(View.VISIBLE);
        show();
        changed.run();
    }

    private void show() {
        main.removeCallbacks(tick);
        toggle.setImageResource(wanted ? R.drawable.ic_pause : R.drawable.ic_play);
        toggle.setContentDescription(wanted ? "Pausar" : "Reproducir");
        seek.setEnabled(ready);
        if (!dragging) {
            seek.setMax(ready ? Math.max(1, player.getDuration()) : 1);
            seek.setProgress(position());
            times(position());
        }
        if (wanted) main.postDelayed(tick, 500);
    }

    private void times(int ms) {
        time.setText(MainActivity.clock(ms / 1000) + " / "
                + MainActivity.clock(ready ? Math.max(0, player.getDuration()) / 1000 : 0));
    }

    /** Ajusta el video al espacio sin deformarlo. */
    private void fit() {
        if (width == 0 || frame.getWidth() == 0) return;
        float scale = Math.min(frame.getWidth() / (float) width, frame.getHeight() / (float) height);
        ViewGroup.LayoutParams p = texture.getLayoutParams();
        p.width = Math.round(width * scale);
        p.height = Math.round(height * scale);
        texture.setLayoutParams(p);
    }

    void setFull(boolean on) {
        if (on && !isFull) normalUi = a.getWindow().getDecorView().getSystemUiVisibility();
        isFull = on;
        int rest = on ? View.GONE : View.VISIBLE;
        a.findViewById(R.id.videoHeader).setVisibility(rest);
        a.findViewById(R.id.videoBelow).setVisibility(rest);
        a.findViewById(R.id.nav).setVisibility(rest);
        LinearLayout.LayoutParams p = (LinearLayout.LayoutParams) frame.getLayoutParams();
        p.height = on ? ViewGroup.LayoutParams.MATCH_PARENT
                : a.getResources().getDimensionPixelSize(R.dimen.video_height);
        frame.setLayoutParams(p);
        full.setImageResource(on ? R.drawable.ic_fullscreen_exit : R.drawable.ic_fullscreen);
        full.setContentDescription(on ? "Salir de pantalla completa" : "Pantalla completa");
        a.getWindow().getDecorView().setSystemUiVisibility(on ? View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION : normalUi);
        if (on) rotate();
        else a.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        showOverlay();
    }

    private void rotate() {
        a.setRequestedOrientation(width >= height ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                : ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT);
    }

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture t, int w, int h) {
        surface = new Surface(t);
        if (player == null) return;
        player.setSurface(surface);
        if (ready && !wanted) seekTo(position()); // vuelve a dibujar el cuadro en pausa
    }

    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture t, int w, int h) {
    }

    @Override
    public boolean onSurfaceTextureDestroyed(SurfaceTexture t) {
        if (player != null) player.setSurface(null);
        if (surface != null) surface.release();
        surface = null;
        return true;
    }

    @Override
    public void onSurfaceTextureUpdated(SurfaceTexture t) {
    }
}
