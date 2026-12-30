package app.musica;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.IOException;
import java.util.concurrent.ExecutorService;

/** Reproduce una canción por internet, o el archivo si ya está descargada. Se usa desde el hilo principal. */
final class Preview {
    private static final int ATTEMPTS = 4;
    private static final AudioAttributes MUSIC = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();

    private final Context context;
    private final ExecutorService net;
    private final Runnable changed;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AudioManager audio;
    private final AudioFocusRequest focus;
    private final BroadcastReceiver unplugged = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            pause();
        }
    };
    private MediaPlayer player;
    private RemoteAudio source;
    private boolean ready, wanted;
    /** Enlace de la canción actual, o null si no hay ninguna. */
    String url;
    boolean failed;

    Preview(Context context, ExecutorService net, Runnable changed) {
        this.context = context;
        this.net = net;
        this.changed = changed;
        audio = context.getSystemService(AudioManager.class);
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(MUSIC)
                .setOnAudioFocusChangeListener(f -> {
                    if (f == AudioManager.AUDIOFOCUS_LOSS || f == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) pause();
                }, main).build();
        context.registerReceiver(unplugged, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
    }

    void play(String newUrl) {
        stop();
        url = newUrl;
        Library.Item saved = Library.get(Library.id(newUrl, false));
        wanted = true;
        load(newUrl, saved == null ? null : saved.uri, 1);
        changed.run();
    }

    /** Suena, o está cargando para sonar. */
    boolean active() {
        return url != null && wanted && !failed;
    }

    boolean loading() {
        return url != null && !ready && !failed;
    }

    int position() {
        return ready ? player.getCurrentPosition() : 0;
    }

    int duration() {
        return ready ? Math.max(0, player.getDuration()) : 0;
    }

    void seek(int ms) {
        // Saltar al último instante del MP4 fragmentado de YouTube da error en MediaPlayer
        if (ready) player.seekTo(Math.max(0, Math.min(ms, duration() - 2000)), MediaPlayer.SEEK_CLOSEST_SYNC);
    }

    void toggle() {
        if (url == null) return;
        if (failed) {
            play(url);
        } else if (wanted) {
            pause();
        } else {
            wanted = true;
            begin();
            changed.run();
        }
    }

    void pause() {
        if (!wanted) return;
        wanted = false;
        if (ready && player.isPlaying()) player.pause();
        audio.abandonAudioFocusRequest(focus);
        changed.run();
    }

    void stop() {
        url = null;
        wanted = ready = failed = false;
        free();
        audio.abandonAudioFocusRequest(focus);
        changed.run();
    }

    void release() {
        stop();
        context.unregisterReceiver(unplugged);
    }

    private void free() {
        ready = false;
        RemoteAudio old = source;
        source = null;
        if (old != null) new Thread(old::close).start(); // cerrar la red no puede hacerse en el hilo principal
        if (player != null) player.release();
        player = null;
    }

    private void begin() {
        if (!ready || !wanted) return;
        if (audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) player.start();
        else wanted = false;
    }

    private void load(String of, String saved, int attempt) {
        if (saved != null) {
            open(of, p -> p.setDataSource(context, Uri.parse(saved)), attempt);
            return;
        }
        net.execute(() -> {
            try {
                Http.init();
                RemoteAudio remote = new RemoteAudio(of);
                main.post(() -> {
                    if (!of.equals(url)) return; // ya se eligió otra canción
                    open(of, p -> p.setDataSource(remote), attempt);
                    source = remote;
                });
            } catch (Exception e) {
                main.post(() -> retry(of, attempt, e.toString()));
            }
        });
    }

    private interface Source {
        void set(MediaPlayer p) throws IOException;
    }

    private void open(String of, Source from, int attempt) {
        free();
        MediaPlayer p = new MediaPlayer();
        player = p;
        p.setAudioAttributes(MUSIC);
        p.setOnPreparedListener(x -> {
            if (p != player) return;
            ready = true;
            begin();
            changed.run();
        });
        p.setOnCompletionListener(x -> {
            if (p != player || !ready) return;
            p.seekTo(0);
            pause();
        });
        p.setOnErrorListener((x, what, extra) -> {
            if (p == player) retry(of, ready ? ATTEMPTS : attempt, "MediaPlayer " + what + "/" + extra);
            return true;
        });
        try {
            from.set(p);
            p.prepareAsync();
        } catch (Exception e) {
            retry(of, attempt, e.toString());
        }
    }

    /** Pide a YouTube un enlace nuevo, igual que al descargar. */
    private void retry(String of, int attempt, String why) {
        if (!of.equals(url)) return;
        Log.w("Musica", "Vista previa, intento " + attempt + ": " + why);
        free();
        if (attempt < ATTEMPTS) {
            main.postDelayed(() -> {
                if (of.equals(url)) load(of, null, attempt + 1);
            }, 700L * attempt);
        } else {
            failed = true;
            wanted = false;
            audio.abandonAudioFocusRequest(focus);
        }
        changed.run();
    }
}
