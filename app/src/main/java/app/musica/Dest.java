package app.musica;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Dónde se guardan las descargas, por separado para música y videos.
 * Valor: "" = memoria del teléfono, "vol:nombre" = microSD, "tree:uri" = carpeta elegida.
 */
final class Dest {
    static final class Missing extends IOException {
        Missing(Throwable cause) {
            super("No se encuentra la carpeta o microSD elegida", cause);
        }
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    static String get(Context c, boolean video) {
        return prefs(c).getString(video ? "dest_video" : "dest_audio", "");
    }

    static void set(Context c, boolean video, String value) {
        prefs(c).edit().putString(video ? "dest_video" : "dest_audio", value).apply();
    }

    /** Tarjetas microSD puestas. Antes de Android 10 solo se llega a ellas eligiendo carpeta. */
    static List<String> cards(Context c) {
        List<String> r = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 29) {
            for (String v : MediaStore.getExternalVolumeNames(c)) {
                if (!v.equals(MediaStore.VOLUME_EXTERNAL_PRIMARY)) r.add(v);
            }
        }
        return r;
    }

    private static String folder(boolean video) {
        return video ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_MUSIC;
    }

    static String label(Context c, boolean video) {
        String d = get(c, video);
        if (d.startsWith("tree:")) {
            String doc = DocumentsContract.getTreeDocumentId(Uri.parse(d.substring(5)));
            int colon = doc.indexOf(':');
            String path = colon < 0 ? doc : doc.substring(colon + 1);
            return (doc.startsWith("primary:") ? "Memoria del teléfono" : "microSD") + " › " + (path.isEmpty() ? "/" : path);
        }
        return (d.isEmpty() ? "Memoria del teléfono" : cards(c).contains(d.substring(4)) ? "microSD" : "microSD (no está puesta)")
                + " › " + folder(video);
    }

    /** Avisa antes de gastar datos si la microSD elegida no está puesta. */
    static void check(Context c, boolean video) throws Missing {
        String d = get(c, video);
        if (d.startsWith("vol:") && !cards(c).contains(d.substring(4))) throw new Missing(null);
    }

    static Uri save(Context c, File file, String name, boolean video) throws IOException {
        name = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        if (name.length() > 80) name = name.substring(0, 80).trim();
        name += video ? ".mp4" : ".m4a";
        String mime = video ? "video/mp4" : "audio/mp4", dest = get(c, video);
        ContentResolver cr = c.getContentResolver();
        Uri uri;
        if (dest.startsWith("tree:")) {
            Uri tree = Uri.parse(dest.substring(5));
            try {
                uri = DocumentsContract.createDocument(cr, DocumentsContract.buildDocumentUriUsingTree(
                        tree, DocumentsContract.getTreeDocumentId(tree)), mime, name);
            } catch (Exception e) {
                throw new Missing(e);
            }
            if (uri == null) throw new Missing(null);
            write(cr, file, uri);
            return uri;
        }
        if (Build.VERSION.SDK_INT < 29) return saveOld(c, file, name, mime, video);
        String volume = dest.isEmpty() ? MediaStore.VOLUME_EXTERNAL_PRIMARY : dest.substring(4);
        if (!dest.isEmpty() && !cards(c).contains(volume)) throw new Missing(null);
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, folder(video));
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        uri = cr.insert(video ? MediaStore.Video.Media.getContentUri(volume)
                : MediaStore.Audio.Media.getContentUri(volume), v);
        if (uri == null) throw new IOException("No se pudo guardar");
        write(cr, file, uri);
        v.clear();
        v.put(MediaStore.MediaColumns.IS_PENDING, 0);
        cr.update(uri, v, null, null);
        return uri;
    }

    @SuppressWarnings("deprecation")
    private static Uri saveOld(Context c, File file, String name, String mime, boolean video) throws IOException {
        File dir = Environment.getExternalStoragePublicDirectory(folder(video));
        dir.mkdirs();
        File to = new File(dir, name);
        int dot = name.lastIndexOf('.');
        for (int n = 1; to.exists(); n++) to = new File(dir, name.substring(0, dot) + " (" + n + ")" + name.substring(dot));
        try (OutputStream out = new FileOutputStream(to)) {
            copy(file, out);
        } catch (IOException e) {
            to.delete();
            throw e;
        }
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DATA, to.getPath());
        v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        v.put(MediaStore.MediaColumns.TITLE, name.substring(0, dot));
        if (!video) v.put(MediaStore.Audio.Media.IS_MUSIC, 1);
        Uri uri = c.getContentResolver().insert(video ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                : MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, v);
        if (uri == null) throw new IOException("No se pudo guardar");
        android.media.MediaScannerConnection.scanFile(c, new String[]{to.getPath()}, null, null);
        return uri;
    }

    private static void write(ContentResolver cr, File file, Uri uri) throws IOException {
        try (OutputStream out = cr.openOutputStream(uri)) {
            copy(file, out);
        } catch (IOException e) {
            try {
                delete(cr, uri);
            } catch (Exception ignored) {
                // el error que importa es el de escritura
            }
            throw e;
        }
    }

    /** Borra el archivo. Si ya no existía no es un error. */
    static void delete(ContentResolver cr, Uri uri) {
        if (!MediaStore.AUTHORITY.equals(uri.getAuthority())) {
            try {
                DocumentsContract.deleteDocument(cr, uri);
            } catch (java.io.FileNotFoundException | IllegalArgumentException e) {
                // ya no estaba
            }
        } else {
            cr.delete(uri, null, null);
        }
    }

    private static void copy(File from, OutputStream out) throws IOException {
        byte[] buf = new byte[65536];
        try (InputStream in = new FileInputStream(from)) {
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        }
    }
}
