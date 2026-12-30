package app.musica;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.DeliveryMethod;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.VideoStream;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Descarga en segundo plano, de una en una. Las claves son las de Library.id. */
public class DownloadService extends Service {
    static final int QUEUED = -1, FAILED = -2;
    /** Progreso 0..100, o QUEUED / FAILED. Lo terminado sale de aquí y pasa a Library. */
    static final Map<String, Integer> STATE = new ConcurrentHashMap<>();
    static final Map<String, String> ERRORS = new ConcurrentHashMap<>();
    /** Lo que, al terminar, se agrega a la lista del reproductor. */
    static final Set<String> TO_LIST = ConcurrentHashMap.newKeySet();
    static Runnable listener;

    private static final int CHUNK = 5 * 1024 * 1024;
    private static final int ATTEMPTS = 4;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private int pending;

    /** height: 0 para solo música, o la altura máxima del video. */
    static void start(Context c, String url, String title, String artist, int height) {
        STATE.put(Library.id(url, height > 0), QUEUED);
        c.startForegroundService(new Intent(c, DownloadService.class).putExtra("url", url)
                .putExtra("title", title).putExtra("artist", artist).putExtra("height", height));
    }

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    @Override
    public void onCreate() {
        Library.init(this);
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel("dl", "Descargas", NotificationManager.IMPORTANCE_LOW));
    }

    @Override
    public int onStartCommand(Intent i, int flags, int startId) {
        Library.Item it = new Library.Item();
        it.url = i.getStringExtra("url");
        it.title = i.getStringExtra("title");
        it.artist = i.getStringExtra("artist");
        int height = i.getIntExtra("height", 0);
        it.video = height > 0;
        String id = it.id();
        Notification n = notification(it.title, 0);
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else startForeground(1, n);
        pending++;
        worker.execute(() -> {
            String error = null;
            try {
                download(it, height);
            } catch (Throwable e) {
                Log.e("Musica", "Falló " + id, e);
                error = e instanceof Dest.Missing ? e.getMessage()
                        : e instanceof java.net.UnknownHostException ? "Sin conexión"
                        : "No se pudo descargar";
            }
            String why = error;
            main.post(() -> {
                boolean toList = TO_LIST.remove(id);
                if (why == null) {
                    Library.put(it);
                    if (toList) Library.addToList(id);
                    STATE.remove(id);
                } else {
                    ERRORS.put(id, why);
                    STATE.put(id, FAILED);
                }
                changed();
                if (--pending == 0) {
                    stopForeground(STOP_FOREGROUND_REMOVE);
                    stopSelf();
                }
            });
        });
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        worker.shutdownNow();
    }

    private void changed() {
        if (listener != null) listener.run();
    }

    private void progress(Library.Item it, int pct) {
        Integer old = STATE.put(it.id(), pct);
        if (old != null && old == pct) return;
        getSystemService(NotificationManager.class).notify(1, notification(it.title, pct));
        main.post(this::changed);
    }

    private Notification notification(String title, int pct) {
        return new Notification.Builder(this, "dl").setSmallIcon(R.drawable.ic_note)
                .setContentTitle(title).setContentText("Descargando").setProgress(100, pct, pct == 0)
                .setOngoing(true).setOnlyAlertOnce(true)
                .setContentIntent(PendingIntent.getActivity(this, 0,
                        new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE))
                .build();
    }

    private void download(Library.Item it, int height) throws Exception {
        Dest.check(this, it.video);
        Http.init();
        File audio = new File(getCacheDir(), "audio.tmp"), video = new File(getCacheDir(), "video.tmp"),
                out = new File(getCacheDir(), "out.tmp");
        try {
            StreamInfo info;
            // YouTube a veces entrega un enlace que responde 403; pedir uno nuevo suele resolverlo.
            for (int n = 1; ; n++) {
                try {
                    progress(it, 0);
                    info = StreamInfo.getInfo(ServiceList.YouTube, it.url);
                    int part = it.video ? 10 : 98; // del total, lo que pesa el audio
                    fetch(best(info).getContent(), audio, pct -> progress(it, pct * part / 100));
                    if (it.video) {
                        fetch(bestVideo(info, height).getContent(), video, pct -> progress(it, part + pct * 88 / 100));
                    }
                    break;
                } catch (ContentNotAvailableException e) {
                    throw e;
                } catch (Exception e) {
                    if (n == ATTEMPTS) throw e;
                    Log.w("Musica", "Intento " + n + " fallido: " + e);
                    Thread.sleep(1000L * n);
                }
            }
            if (it.video) remux(out, video, audio);
            else remux(out, audio);
            Tagger.write(out, it.title, it.artist, it.video ? null : cover(info));
            it.seconds = info.getDuration();
            it.size = out.length();
            boolean repeated = it.artist.isEmpty() || it.title.toLowerCase().startsWith(it.artist.toLowerCase());
            it.uri = Dest.save(this, out, repeated ? it.title : it.artist + " - " + it.title, it.video).toString();
        } finally {
            audio.delete();
            video.delete();
            out.delete();
        }
    }

    /** El mejor H.264 hasta esa altura: lo reproduce cualquier teléfono. */
    private static VideoStream bestVideo(StreamInfo info, int height) throws IOException {
        VideoStream best = null;
        for (VideoStream v : info.getVideoOnlyStreams()) {
            if (v.getDeliveryMethod() != DeliveryMethod.PROGRESSIVE_HTTP || !v.isUrl()
                    || v.getCodec() == null || !v.getCodec().startsWith("avc1")) continue;
            // En videos verticales la calidad (720p...) es el lado corto
            if (Math.min(v.getHeight(), v.getWidth()) > height) continue;
            if (best == null || v.getHeight() > best.getHeight()
                    || v.getHeight() == best.getHeight() && v.getBitrate() > best.getBitrate()) best = v;
        }
        if (best == null) throw new IOException("Sin video H.264");
        return best;
    }

    /** El mejor AAC: lo reproduce cualquier teléfono sin convertir nada. */
    static AudioStream best(StreamInfo info) throws IOException {
        AudioStream best = null;
        for (AudioStream s : info.getAudioStreams()) {
            if (s.getDeliveryMethod() != DeliveryMethod.PROGRESSIVE_HTTP || !s.isUrl()
                    || s.getFormat() != org.schabi.newpipe.extractor.MediaFormat.M4A) continue;
            // Evita las pistas dobladas automáticamente a otros idiomas
            if (s.getAudioTrackType() != null
                    && s.getAudioTrackType() != org.schabi.newpipe.extractor.stream.AudioTrackType.ORIGINAL) continue;
            if (best == null || s.getAverageBitrate() > best.getAverageBitrate()) best = s;
        }
        if (best == null) throw new IOException("Sin audio M4A");
        return best;
    }

    interface Progress {
        void at(int pct);
    }

    /** Por trozos: YouTube limita la velocidad si se pide el archivo entero de una vez. */
    private static void fetch(String url, File dest, Progress p) throws IOException {
        long done = 0, total = Long.MAX_VALUE;
        byte[] buf = new byte[65536];
        try (OutputStream out = new FileOutputStream(dest)) {
            while (done < total) {
                HttpURLConnection c = Http.open(url);
                try {
                    c.setRequestProperty("Range", "bytes=" + done + "-" + (done + CHUNK - 1));
                    if (c.getResponseCode() != 206) throw new IOException("HTTP " + c.getResponseCode());
                    String range = c.getHeaderField("Content-Range");
                    total = Long.parseLong(range.substring(range.indexOf('/') + 1));
                    long before = done;
                    try (InputStream in = c.getInputStream()) {
                        for (int n; (n = in.read(buf)) > 0; ) {
                            out.write(buf, 0, n);
                            done += n;
                            p.at((int) (done * 100 / total));
                        }
                    }
                    if (done == before) throw new IOException("Descarga interrumpida");
                } finally {
                    c.disconnect();
                }
            }
        }
    }

    /**
     * YouTube entrega MP4 fragmentado, con audio y video por separado. Aquí se unen en un MP4 normal,
     * sin recodificar, que muestra duración y permite adelantar.
     */
    private static void remux(File out, File... inputs) throws IOException {
        MediaExtractor[] ex = new MediaExtractor[inputs.length];
        int[] track = new int[inputs.length];
        MediaMuxer mux = null;
        try {
            mux = new MediaMuxer(out.getPath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            for (int i = 0; i < inputs.length; i++) {
                ex[i] = new MediaExtractor();
                ex[i].setDataSource(inputs[i].getPath());
                MediaFormat format = ex[i].getTrackFormat(0);
                ex[i].selectTrack(0);
                track[i] = mux.addTrack(format);
            }
            // El audio puede empezar en un tiempo negativo; se corre todo por igual para no perder la sincronía
            long shift = 0;
            for (MediaExtractor e : ex) {
                if (e.getSampleTrackIndex() < 0) throw new IOException("Archivo sin contenido");
                shift = Math.max(shift, -e.getSampleTime());
            }
            mux.start();
            ByteBuffer buf = ByteBuffer.allocateDirect(inputs.length > 1 ? 8 << 20 : 1 << 20);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            while (true) {
                int next = -1;
                for (int i = 0; i < ex.length; i++) {
                    if (ex[i].getSampleTrackIndex() >= 0
                            && (next < 0 || ex[i].getSampleTime() < ex[next].getSampleTime())) next = i;
                }
                if (next < 0) break;
                info.offset = 0;
                info.size = ex[next].readSampleData(buf, 0);
                info.presentationTimeUs = ex[next].getSampleTime() + shift;
                info.flags = (ex[next].getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                        ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                mux.writeSampleData(track[next], buf, info);
                ex[next].advance();
            }
            mux.stop();
        } finally {
            if (mux != null) mux.release();
            for (MediaExtractor e : ex) if (e != null) e.release();
        }
    }

    /** Carátula cuadrada; si falla, la canción se guarda sin ella. */
    private static byte[] cover(StreamInfo info) {
        try {
            org.schabi.newpipe.extractor.Image best = null;
            for (org.schabi.newpipe.extractor.Image i : info.getThumbnails()) {
                if (best == null || i.getHeight() > best.getHeight()) best = i;
            }
            byte[] data;
            try (InputStream in = Http.open(best.getUrl()).getInputStream()) {
                data = Http.readAll(in);
            }
            Bitmap b = BitmapFactory.decodeByteArray(data, 0, data.length);
            int side = Math.min(b.getWidth(), b.getHeight());
            b = Bitmap.createBitmap(b, (b.getWidth() - side) / 2, (b.getHeight() - side) / 2, side, side);
            if (side > 500) b = Bitmap.createScaledBitmap(b, 500, 500, true);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            b.compress(Bitmap.CompressFormat.JPEG, 85, out);
            return out.toByteArray();
        } catch (Exception e) {
            Log.w("Musica", "Sin carátula: " + e);
            return null;
        }
    }
}
