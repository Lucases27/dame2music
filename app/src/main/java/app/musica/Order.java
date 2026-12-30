package app.musica;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** Qué sigue y qué va antes en la lista de música o en la de videos. */
final class Order {
    private final boolean video;
    private final SharedPreferences prefs;
    private final Random random = new Random();
    /** Orden en que ha sonado el modo aleatorio, para no repetir y poder volver atrás. */
    private final List<String> played = new ArrayList<>();

    Order(Context c, boolean video) {
        this.video = video;
        prefs = c.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    private String key(String name) {
        return video ? "video_" + name : name;
    }

    boolean auto() {
        return prefs.getBoolean(key("auto"), true);
    }

    boolean shuffle() {
        return prefs.getBoolean(key("shuffle"), false);
    }

    void setAuto(boolean on) {
        prefs.edit().putBoolean(key("auto"), on).apply();
    }

    void setShuffle(boolean on, String current) {
        prefs.edit().putBoolean(key("shuffle"), on).apply();
        played.clear();
        if (current != null) played.add(current);
    }

    void started(String id) {
        if (!played.contains(id)) played.add(id);
    }

    void removed(String id) {
        played.remove(id);
    }

    /** El siguiente, o null si se acabó la lista y no hay que volver a empezar. */
    String next(String current, boolean wrap) {
        List<String> list = Library.list(video);
        if (list.isEmpty()) return null;
        if (shuffle()) {
            List<String> left = new ArrayList<>(list);
            left.removeAll(played);
            if (left.isEmpty()) {
                if (!wrap) return null;
                played.clear();
                left.addAll(list);
                if (left.size() > 1) left.remove(current);
            }
            return left.get(random.nextInt(left.size()));
        }
        int i = list.indexOf(current) + 1;
        return i < list.size() ? list.get(i) : wrap ? list.get(0) : null;
    }

    /** El anterior, o null si no hay. */
    String previous(String current) {
        if (shuffle()) {
            played.remove(current);
            return played.isEmpty() ? null : played.get(played.size() - 1);
        }
        List<String> list = Library.list(video);
        int i = list.indexOf(current);
        return i > 0 ? list.get(i - 1) : null;
    }
}
