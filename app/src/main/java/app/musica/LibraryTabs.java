package app.musica;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.format.Formatter;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/** Pestañas Reproductor y Descargas, y la elección de carpeta. */
final class LibraryTabs {
    private static final int PICK_AUDIO = 10, PICK_VIDEO = 11;

    private final MainActivity a;
    private final Player player;
    private final AudioManager audio;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable tick = this::controls;
    private final Rows queue = new Rows(false), files = new Rows(true), videos = new Rows(false);
    final VideoPane video;
    private final TextView title, time;
    private final SeekBar seek, volume, videoVolume;
    private final ImageButton toggle;
    private boolean dragging;

    LibraryTabs(MainActivity a) {
        this.a = a;
        player = Player.get(a);
        audio = a.getSystemService(AudioManager.class);
        title = a.findViewById(R.id.nowTitle);
        time = a.findViewById(R.id.nowTime);
        seek = a.findViewById(R.id.nowSeek);
        volume = a.findViewById(R.id.volume);
        toggle = a.findViewById(R.id.nowToggle);
        ((ListView) a.findViewById(R.id.queue)).setAdapter(queue);
        ((ListView) a.findViewById(R.id.files)).setAdapter(files);
        ((ListView) a.findViewById(R.id.videoQueue)).setAdapter(videos);
        video = new VideoPane(a, this::refresh);
        videoVolume = a.findViewById(R.id.videoVolume);
        toggle.setOnClickListener(v -> player.toggle());
        a.findViewById(R.id.next).setOnClickListener(v -> player.next());
        a.findViewById(R.id.previous).setOnClickListener(v -> player.previous());
        a.findViewById(R.id.folder).setOnClickListener(v -> chooseKind());

        switches(R.id.auto, R.id.shuffle, player.order, false);
        switches(R.id.videoAuto, R.id.videoShuffle, video.order, true);
        for (SeekBar bar : new SeekBar[]{volume, videoVolume}) {
            bar.setMax(audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
            bar.setOnSeekBarChangeListener(new Drag() {
                @Override
                public void onProgressChanged(SeekBar s, int value, boolean user) {
                    if (user) audio.setStreamVolume(AudioManager.STREAM_MUSIC, value, 0);
                }
            });
        }
        seek.setOnSeekBarChangeListener(new Drag() {
            @Override
            public void onProgressChanged(SeekBar s, int value, boolean user) {
                if (user) time.setText(MainActivity.clock(value / 1000) + " / " + MainActivity.clock(s.getMax() / 1000));
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
                dragging = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                dragging = false;
                player.seek(s.getProgress());
            }
        });
    }

    private void switches(int autoId, int shuffleId, Order order, boolean isVideo) {
        Switch auto = a.findViewById(autoId), shuffle = a.findViewById(shuffleId);
        auto.setChecked(order.auto());
        shuffle.setChecked(order.shuffle());
        auto.setOnCheckedChangeListener((v, on) -> order.setAuto(on));
        shuffle.setOnCheckedChangeListener((v, on) -> order.setShuffle(on, isVideo ? video.current : player.current));
    }

    abstract static class Drag implements SeekBar.OnSeekBarChangeListener {
        @Override
        public void onStartTrackingTouch(SeekBar s) {
        }

        @Override
        public void onStopTrackingTouch(SeekBar s) {
        }
    }

    void start() {
        player.listener = this::refresh;
    }

    void stop() {
        player.listener = null;
        video.pause();
        main.removeCallbacks(tick);
    }

    void refresh() {
        queue.items.clear();
        for (String id : Library.list(false)) queue.items.add(Library.get(id));
        videos.items.clear();
        for (String id : Library.list(true)) videos.items.add(Library.get(id));
        videos.notifyDataSetChanged();
        a.findViewById(R.id.videoQueueEmpty).setVisibility(videos.items.isEmpty() ? View.VISIBLE : View.GONE);
        files.items.clear();
        files.items.addAll(Library.all());
        queue.notifyDataSetChanged();
        files.notifyDataSetChanged();
        a.findViewById(R.id.queueEmpty).setVisibility(queue.items.isEmpty() ? View.VISIBLE : View.GONE);
        a.findViewById(R.id.filesEmpty).setVisibility(files.items.isEmpty() ? View.VISIBLE : View.GONE);
        controls();
    }

    private void controls() {
        main.removeCallbacks(tick);
        boolean inVideo = a.findViewById(R.id.tabVideo).isSelected();
        if (inVideo) {
            videoVolume.setProgress(audio.getStreamVolume(AudioManager.STREAM_MUSIC));
            if (player.listener != null) main.postDelayed(tick, 500);
        }
        if (!a.findViewById(R.id.tabPlayer).isSelected()) return;
        Library.Item it = player.current == null ? null : Library.get(player.current);
        title.setText(it == null ? "Nada en reproducción" : it.artist.isEmpty() ? it.title : it.title + " · " + it.artist);
        toggle.setImageResource(player.active() ? R.drawable.ic_pause : R.drawable.ic_play);
        toggle.setContentDescription(player.active() ? "Pausar" : "Reproducir");
        volume.setProgress(audio.getStreamVolume(AudioManager.STREAM_MUSIC));
        if (!dragging) {
            seek.setEnabled(player.duration() > 0);
            seek.setMax(Math.max(1, player.duration()));
            seek.setProgress(player.position());
            time.setText(MainActivity.clock(player.position() / 1000) + " / " + MainActivity.clock(player.duration() / 1000));
        }
        if (player.listener != null) main.postDelayed(tick, 500); // también sigue las teclas de volumen
    }

    private void confirmDelete(Library.Item it) {
        new AlertDialog.Builder(a).setTitle("¿Eliminar del dispositivo?")
                .setMessage(it.title + "\n\nSe borra el archivo y no se puede deshacer.")
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Eliminar", (d, w) -> delete(it)).show();
    }

    private void delete(Library.Item it) {
        try {
            Dest.delete(a.getContentResolver(), Uri.parse(it.uri));
        } catch (RuntimeException e) {
            android.util.Log.w("Musica", "Borrar", e);
            Toast.makeText(a, "Android no permitió borrar el archivo", Toast.LENGTH_LONG).show();
            return;
        }
        if (it.video) video.remove(it.id());
        else player.remove(it.id());
        Library.remove(it.id());
        a.refresh();
    }

    // --- Carpeta de descargas

    private void chooseKind() {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        int gap = Math.round(12 * a.getResources().getDisplayMetrics().density);
        box.setPadding(gap, gap, gap, 0);
        AlertDialog dialog = new AlertDialog.Builder(a).setTitle("Dónde se guardan las descargas")
                .setView(box).setPositiveButton("Listo", null).create();
        for (boolean video : new boolean[]{false, true}) {
            View row = a.getLayoutInflater().inflate(R.layout.folder_row, box, false);
            ((ImageView) row.findViewById(R.id.kindIcon)).setImageResource(video ? R.drawable.ic_video : R.drawable.ic_note);
            ((TextView) row.findViewById(R.id.kind)).setText(video ? "Videos" : "Música");
            ((TextView) row.findViewById(R.id.path)).setText(Dest.label(a, video));
            row.setOnClickListener(v -> {
                dialog.dismiss();
                choosePlace(video);
            });
            ((LinearLayout.LayoutParams) row.getLayoutParams()).bottomMargin = gap;
            box.addView(row);
        }
        dialog.show();
    }

    private void choosePlace(boolean video) {
        List<String> names = new ArrayList<>(), values = new ArrayList<>();
        names.add("Memoria del teléfono");
        values.add("");
        for (String card : Dest.cards(a)) {
            names.add(Dest.cards(a).size() > 1 ? "microSD " + card : "microSD");
            values.add("vol:" + card);
        }
        names.add("Elegir otra carpeta…");
        values.add(null);
        new AlertDialog.Builder(a).setTitle(video ? "Carpeta para videos" : "Carpeta para música")
                .setSingleChoiceItems(names.toArray(new String[0]), selected(values, Dest.get(a, video)), (d, i) -> {
                    d.dismiss();
                    if (values.get(i) == null) {
                        a.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), video ? PICK_VIDEO : PICK_AUDIO);
                    } else {
                        Dest.set(a, video, values.get(i));
                        chooseKind();
                    }
                }).setNegativeButton("Cancelar", null).show();
    }

    private static int selected(List<String> values, String now) {
        return now.startsWith("tree:") ? values.size() - 1 : values.indexOf(now);
    }

    void picked(int request, int result, Intent data) {
        if (request != PICK_AUDIO && request != PICK_VIDEO || result != Activity.RESULT_OK || data == null) return;
        Uri tree = data.getData();
        a.getContentResolver().takePersistableUriPermission(tree,
                Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        Dest.set(a, request == PICK_VIDEO, "tree:" + tree);
        chooseKind();
    }

    /** Filas de la lista del reproductor (−) o de Descargas (+ y Eliminar). */
    private final class Rows extends BaseAdapter {
        final List<Library.Item> items = new ArrayList<>();
        final boolean files;

        Rows(boolean files) {
            this.files = files;
        }

        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public Object getItem(int i) {
            return items.get(i);
        }

        @Override
        public long getItemId(int i) {
            return i;
        }

        @Override
        public boolean isEnabled(int i) {
            return false;
        }

        @Override
        public View getView(int i, View v, ViewGroup parent) {
            if (v == null) v = a.getLayoutInflater().inflate(R.layout.row, parent, false);
            Library.Item it = items.get(i);
            String id = it.id();
            boolean current = id.equals(it.video ? video.current : player.current);
            boolean sounding = current && (it.video ? video.active() : player.active());
            ((TextView) v.findViewById(R.id.title)).setText(it.title);
            ((TextView) v.findViewById(R.id.title)).setTextColor(
                    a.getColor(!files && current ? R.color.accent : R.color.text));
            String length = MainActivity.clock(it.seconds);
            ((TextView) v.findViewById(R.id.sub)).setText(files
                    ? (it.video ? "Video · " : "Música · ") + length + " · " + Formatter.formatShortFileSize(a, it.size)
                    : it.artist.isEmpty() ? length : it.artist + " · " + length);
            ImageView image = v.findViewById(R.id.thumb);
            if (!it.uri.equals(image.getTag()) || image.getDrawable() == null) a.thumb(image, it.uri);
            ImageView play = v.findViewById(R.id.play);
            play.setImageResource(!files && sounding ? R.drawable.ic_pause : R.drawable.ic_play);
            play.setContentDescription(files ? "Abrir" : sounding ? "Pausar" : "Reproducir");

            ImageButton side = v.findViewById(R.id.plus);
            Button action = v.findViewById(R.id.action);
            if (files) {
                boolean listed = Library.list(it.video).contains(id);
                side.setEnabled(!listed);
                side.setImageResource(listed ? R.drawable.ic_check : R.drawable.ic_add);
                side.setContentDescription(listed ? "Ya está en el reproductor" : "Agregar al reproductor");
                side.setOnClickListener(x -> {
                    Library.addToList(id);
                    a.refresh();
                });
                action.setText("Eliminar");
                action.setOnClickListener(x -> confirmDelete(it));
                v.setOnClickListener(x -> a.open(it));
            } else {
                side.setImageResource(R.drawable.ic_remove);
                side.setContentDescription("Quitar del reproductor");
                side.setOnClickListener(x -> {
                    if (it.video) video.remove(id);
                    else player.remove(id);
                    a.refresh();
                });
                action.setVisibility(View.GONE);
                v.setOnClickListener(x -> {
                    if (it.video) {
                        if (id.equals(video.current)) video.toggle();
                        else video.play(id);
                    } else if (id.equals(player.current)) {
                        player.toggle();
                    } else {
                        player.play(id);
                    }
                });
            }
            return v;
        }
    }
}
