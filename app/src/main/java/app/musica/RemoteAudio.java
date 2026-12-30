package app.musica;

import android.media.MediaDataSource;
import android.util.LruCache;

import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.stream.StreamInfo;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;

/**
 * Audio de YouTube para MediaPlayer. El cliente HTTP propio de MediaPlayer recibe errores de YouTube
 * porque no pide rangos cerrados; aquí se piden bloques y solo se baja lo que se escucha.
 */
final class RemoteAudio extends MediaDataSource {
    private static final int BLOCK = 512 * 1024;
    private final LruCache<Long, byte[]> blocks = new LruCache<>(16);
    private static final int ATTEMPTS = 4;
    private final String page;
    private String link;
    private long size = -1;
    private volatile boolean closed;
    private volatile HttpURLConnection current;

    /** Baja el primer bloque, así un enlace rechazado falla aquí. */
    RemoteAudio(String page) throws Exception {
        this.page = page;
        link = newLink();
        blocks.put(0L, fetch(0));
    }

    @Override
    public long getSize() {
        return size;
    }

    @Override
    public synchronized int readAt(long pos, byte[] buf, int offset, int count) throws IOException {
        if (pos >= size) return -1;
        if (count == 0) return 0;
        long index = pos / BLOCK;
        byte[] block = blocks.get(index);
        for (int n = 1; block == null; n++) {
            try {
                block = fetch(index);
                blocks.put(index, block);
            } catch (IOException e) {
                android.util.Log.w("Musica", "Bloque " + index + ", intento " + n + ": " + e);
                if (closed || n == ATTEMPTS) throw e;
                renew(n); // YouTube puede rechazar un enlace a mitad de canción; con otro suele seguir
            }
        }
        int from = (int) (pos % BLOCK);
        int n = Math.min(count, block.length - from);
        System.arraycopy(block, from, buf, offset, n);
        return n;
    }

    private String newLink() throws Exception {
        return DownloadService.best(StreamInfo.getInfo(ServiceList.YouTube, page)).getContent();
    }

    private void renew(int attempt) throws IOException {
        try {
            if (attempt > 1) Thread.sleep(500L * attempt);
            link = newLink();
        } catch (InterruptedException e) {
            throw new IOException(e);
        } catch (Exception e) {
            android.util.Log.w("Musica", "Sin enlace nuevo: " + e); // se reintenta con el que hay
        }
    }

    private byte[] fetch(long index) throws IOException {
        if (closed) throw new IOException("Cerrado");
        long start = index * BLOCK;
        HttpURLConnection c = Http.open(link);
        current = c;
        try {
            c.setRequestProperty("Range", "bytes=" + start + "-" + (start + BLOCK - 1));
            if (c.getResponseCode() != 206) throw new IOException("HTTP " + c.getResponseCode());
            String range = c.getHeaderField("Content-Range");
            long total = Long.parseLong(range.substring(range.indexOf('/') + 1));
            if (size >= 0 && size != total) throw new IOException("El audio cambió");
            size = total;
            byte[] data;
            try (InputStream in = c.getInputStream()) {
                data = Http.readAll(in);
            }
            if (data.length != Math.min(BLOCK, size - start)) throw new IOException("Bloque incompleto");
            return data;
        } finally {
            current = null;
            c.disconnect();
        }
    }

    /** Corta también una lectura en curso. */
    @Override
    public void close() {
        closed = true;
        HttpURLConnection c = current;
        if (c != null) c.disconnect();
    }
}
