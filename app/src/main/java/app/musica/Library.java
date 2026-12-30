package app.musica;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Lo descargado y la lista del reproductor. Se usa solo desde el hilo principal. */
final class Library {
    static final class Item {
        String url, uri, title, artist;
        boolean video;
        long seconds, size;

        String id() {
            return Library.id(url, video);
        }
    }

    private static Map<String, Item> items;
    private static final List<String> list = new ArrayList<>();
    private static SharedPreferences prefs;

    static String id(String url, boolean video) {
        return (video ? "v:" : "a:") + url;
    }

    static void init(Context c) {
        if (items != null) return;
        items = new LinkedHashMap<>();
        prefs = c.getSharedPreferences("library", Context.MODE_PRIVATE);
        try {
            JSONArray a = new JSONArray(prefs.getString("items", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Item it = new Item();
                it.url = o.getString("url");
                it.uri = o.getString("uri");
                it.title = o.getString("title");
                it.artist = o.getString("artist");
                it.video = o.getBoolean("video");
                it.seconds = o.getLong("seconds");
                it.size = o.getLong("size");
                items.put(it.id(), it);
            }
            JSONArray l = new JSONArray(prefs.getString("list", "[]"));
            for (int i = 0; i < l.length(); i++) if (items.containsKey(l.getString(i))) list.add(l.getString(i));
        } catch (JSONException e) {
            Log.e("Musica", "Biblioteca", e);
        }
        importOld(c);
    }

    /** Descargas hechas con la versión 1.0, que solo guardaba enlace y archivo. */
    private static void importOld(Context c) {
        SharedPreferences old = c.getSharedPreferences("saved", Context.MODE_PRIVATE);
        if (old.getAll().isEmpty()) return;
        for (Map.Entry<String, ?> e : old.getAll().entrySet()) {
            try (Cursor q = c.getContentResolver().query(Uri.parse((String) e.getValue()),
                    new String[]{"title", "artist", "duration", "_size"}, null, null, null)) {
                if (q == null || !q.moveToFirst()) continue;
                Item it = new Item();
                it.url = e.getKey();
                it.uri = (String) e.getValue();
                it.title = q.getString(0) == null ? "" : q.getString(0);
                it.artist = q.getString(1) == null ? "" : q.getString(1);
                it.seconds = q.getLong(2) / 1000;
                it.size = q.getLong(3);
                items.put(it.id(), it);
            } catch (RuntimeException x) {
                Log.w("Musica", "No se pudo importar " + e.getValue(), x);
            }
        }
        save();
        old.edit().clear().apply();
    }

    static Item get(String id) {
        return items.get(id);
    }

    /** Lo más nuevo primero. */
    static List<Item> all() {
        List<Item> r = new ArrayList<>(items.values());
        Collections.reverse(r);
        return r;
    }

    /** La lista del reproductor de música o la del de video. */
    static List<String> list(boolean video) {
        List<String> r = new ArrayList<>();
        for (String id : list) if (id.startsWith(video ? "v:" : "a:")) r.add(id);
        return r;
    }

    static void put(Item it) {
        items.remove(it.id());
        items.put(it.id(), it);
        save();
    }

    static void remove(String id) {
        items.remove(id);
        list.remove(id);
        save();
    }

    static void addToList(String id) {
        if (items.containsKey(id) && !list.contains(id)) list.add(id);
        save();
    }

    static void removeFromList(String id) {
        list.remove(id);
        save();
    }

    private static void save() {
        try {
            JSONArray a = new JSONArray();
            for (Item it : items.values()) {
                a.put(new JSONObject().put("url", it.url).put("uri", it.uri).put("title", it.title)
                        .put("artist", it.artist).put("video", it.video).put("seconds", it.seconds).put("size", it.size));
            }
            prefs.edit().putString("items", a.toString()).putString("list", new JSONArray(list).toString()).apply();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }
}
