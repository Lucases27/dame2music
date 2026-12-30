package app.musica;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;
import android.widget.Toast;

/** Reproductor de la lista descargada. Sigue sonando fuera de la app gracias a PlayerService. */
final class Player {
    private static final AudioAttributes MUSIC = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
    private static Player instance;

    static Player get(Context c) {
        if (instance == null) instance = new Player(c.getApplicationContext());
        return instance;
    }

    private final Context context;
    private final AudioManager audio;
    private final AudioFocusRequest focus;
    final Order order;
    final MediaSession session;
    private MediaPlayer player;
    private boolean ready, wanted, interrupted;
    String current;
    Runnable listener;

    private Player(Context c) {
        context = c;
        Library.init(c);
        order = new Order(c, false);
        audio = c.getSystemService(AudioManager.class);
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(MUSIC)
                .setOnAudioFocusChangeListener(this::focusChanged, new Handler(Looper.getMainLooper())).build();
        c.registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context x, Intent i) {
                pause(); // se desconectaron los audífonos
            }
        }, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        session = new MediaSession(c, "dame2music");
        session.setCallback(new MediaSession.Callback() {
            @Override
            public void onPlay() {
                if (!active()) toggle();
            }

            @Override
            public void onPause() {
                pause();
            }

            @Override
            public void onSkipToNext() {
                next();
            }

            @Override
            public void onSkipToPrevious() {
                previous();
            }

            @Override
            public void onSeekTo(long ms) {
                seek((int) ms);
            }
        });
    }

    boolean active() {
        return wanted;
    }

    /** Suena, o está en pausa por una llamada y seguirá sola. */
    boolean holding() {
        return wanted || interrupted;
    }

    int position() {
        return ready ? player.getCurrentPosition() : 0;
    }

    int duration() {
        return ready ? Math.max(0, player.getDuration()) : 0;
    }

    void seek(int ms) {
        if (!ready) return;
        player.seekTo(ms, MediaPlayer.SEEK_CLOSEST_SYNC);
        changed();
    }

    void play(String id) {
        Library.Item it = Library.get(id);
        if (it == null) return;
        free();
        current = id;
        wanted = true;
        interrupted = false;
        order.started(id);
        MediaPlayer p = player = new MediaPlayer();
        p.setAudioAttributes(MUSIC);
        p.setWakeMode(context, PowerManager.PARTIAL_WAKE_LOCK);
        p.setOnPreparedListener(x -> {
            if (p != player) return;
            ready = true;
            session.setMetadata(new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, it.title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, it.artist)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, duration()).build());
            begin();
            changed();
        });
        p.setOnCompletionListener(x -> {
            if (p != player || !ready) return;
            String next = order.auto() ? order.next(current, false) : null;
            if (next != null) {
                play(next);
            } else {
                p.seekTo(0);
                pause();
            }
        });
        p.setOnErrorListener((x, what, extra) -> {
            if (p == player) failed("MediaPlayer " + what + "/" + extra);
            return true;
        });
        try {
            p.setDataSource(context, Uri.parse(it.uri));
            p.prepareAsync();
        } catch (Exception e) {
            failed(e.toString());
            return;
        }
        changed();
        PlayerService.ensure(context);
    }

    private void failed(String why) {
        Log.w("Musica", "Reproductor: " + why);
        Toast.makeText(context, "No se pudo abrir el archivo. Si está en la microSD, revisa que esté puesta.",
                Toast.LENGTH_LONG).show();
        free();
        wanted = false;
        audio.abandonAudioFocusRequest(focus);
        changed();
    }

    void toggle() {
        if (wanted) {
            pause();
        } else if (current == null || player == null) {
            String id = current != null ? current : order.next(null, true);
            if (id != null) play(id);
        } else {
            wanted = true;
            interrupted = false;
            begin();
            changed();
            if (wanted) PlayerService.ensure(context);
        }
    }

    void pause() {
        if (!holding()) return;
        wanted = interrupted = false;
        if (ready && player.isPlaying()) player.pause();
        audio.abandonAudioFocusRequest(focus);
        changed();
    }

    void next() {
        String id = order.next(current, true);
        if (id != null) play(id);
    }

    void previous() {
        if (current == null) return;
        String to = position() < 3000 ? order.previous(current) : null;
        if (to != null) play(to);
        else seek(0);
    }

    /** Quita la canción de la lista; si era la que sonaba, pasa a la siguiente. */
    void remove(String id) {
        boolean was = id.equals(current), playing = wanted;
        String next = was && playing && order.auto() ? order.next(current, false) : null;
        Library.removeFromList(id);
        order.removed(id);
        if (was) {
            free();
            current = null;
            wanted = interrupted = false;
            if (next != null && !next.equals(id)) {
                play(next);
                return;
            }
            audio.abandonAudioFocusRequest(focus);
        }
        changed();
    }

    private void begin() {
        if (!ready || !wanted) return;
        if (audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) player.start();
        else wanted = false;
    }

    private void focusChanged(int f) {
        if (f == AudioManager.AUDIOFOCUS_LOSS) {
            pause();
        } else if (f == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT && wanted) {
            wanted = false;
            interrupted = true;
            if (ready && player.isPlaying()) player.pause();
            changed();
        } else if (f == AudioManager.AUDIOFOCUS_GAIN && interrupted) {
            interrupted = false;
            wanted = true;
            if (ready) player.start();
            changed();
        }
    }

    private void free() {
        ready = false;
        if (player != null) player.release();
        player = null;
    }

    private void changed() {
        session.setActive(current != null);
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                        | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_SEEK_TO)
                .setState(wanted ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, position(), wanted ? 1 : 0)
                .build());
        PlayerService.sync();
        if (listener != null) listener.run();
    }
}
