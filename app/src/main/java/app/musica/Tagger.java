package app.musica;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/** Escribe título, artista y carátula en un M4A. */
final class Tagger {
    /**
     * Copia el índice (moov) al final con las etiquetas añadidas y marca el original como espacio
     * libre. Así el audio no se mueve y sus posiciones siguen siendo válidas.
     */
    static void write(File file, String title, String artist, byte[] jpeg) throws IOException {
        try (RandomAccessFile f = new RandomAccessFile(file, "rw")) {
            long pos = 0, end = f.length();
            while (pos + 8 <= end) {
                f.seek(pos);
                long size = f.readInt() & 0xffffffffL;
                int type = f.readInt();
                if (size == 1) size = f.readLong();
                if (size == 0) size = end - pos;
                if (size < 8) throw new IOException("MP4 dañado");
                if (type == 0x6d6f6f76) { // moov
                    byte[] body = new byte[(int) size - 8];
                    f.seek(pos + 8);
                    f.readFully(body);
                    f.seek(end);
                    f.write(box("moov", body, tags(title, artist, jpeg)));
                    f.seek(pos + 4);
                    f.write("free".getBytes(StandardCharsets.US_ASCII));
                    return;
                }
                pos += size;
            }
            throw new IOException("MP4 sin índice");
        }
    }

    private static byte[] tags(String title, String artist, byte[] jpeg) {
        byte[] none = new byte[0];
        byte[] hdlr = box("hdlr", new byte[8], "mdirappl".getBytes(StandardCharsets.US_ASCII), new byte[9]);
        byte[] ilst = box("ilst",
                item("\u00a9nam", 1, title.getBytes(StandardCharsets.UTF_8)),
                artist.isEmpty() ? none : item("\u00a9ART", 1, artist.getBytes(StandardCharsets.UTF_8)),
                jpeg == null ? none : item("covr", 13, jpeg));
        return box("udta", box("meta", new byte[4], hdlr, ilst));
    }

    private static byte[] item(String name, int type, byte[] value) {
        return box(name, box("data", ByteBuffer.allocate(8).putInt(type).putInt(0).array(), value));
    }

    private static byte[] box(String type, byte[]... parts) {
        int size = 8;
        for (byte[] p : parts) size += p.length;
        ByteBuffer b = ByteBuffer.allocate(size).putInt(size).put(type.getBytes(StandardCharsets.ISO_8859_1));
        for (byte[] p : parts) b.put(p);
        return b.array();
    }
}
