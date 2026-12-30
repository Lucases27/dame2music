package app.musica;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.media.ThumbnailUtils;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.util.LruCache;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.AbsListView;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.RadioGroup;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import org.schabi.newpipe.extractor.Image;
import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.ListExtractor;
import org.schabi.newpipe.extractor.Page;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.StreamingService;
import org.schabi.newpipe.extractor.linkhandler.SearchQueryHandler;
import org.schabi.newpipe.extractor.search.SearchInfo;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends Activity {
    private static final Pattern LINK = Pattern.compile("https?://\\S+");

    private static final int[] TABS = {R.id.tabSearch, R.id.tabPlayer, R.id.tabVideo, R.id.tabFiles};
    private static final int[] PANES = {R.id.paneSearch, R.id.panePlayer, R.id.paneVideo, R.id.paneFiles};

    private static final class Song {
        String url, title, artist, thumb;
        long seconds;
        /** Resultado de Videos o de un enlace: se puede bajar también el video. */
        boolean video;
    }

    private final ExecutorService net = Executors.newCachedThreadPool();
    private final ExecutorService images = Executors.newFixedThreadPool(4);
    private final LruCache<String, Bitmap> cache = new LruCache<>(100);
    private final List<Song> songs = new ArrayList<>();
    private final Adapter adapter = new Adapter();
    private EditText query;
    private RadioGroup filter;
    private TextView message;
    private View loading;
    private SearchQueryHandler handler;
    private Page next;
    private boolean loadingMore;
    private int searchId;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable suggest = this::suggest;
    private final Runnable tick = this::showPlayer;
    private ArrayAdapter<String> suggested;
    private ListView suggestions;
    private int suggestId;
    private boolean typing = true;

    private Preview preview;
    private Song playing;
    private View player;
    private TextView playerTitle, time;
    private SeekBar seek;
    private ImageButton toggle;
    private boolean dragging;
    private LibraryTabs library;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Library.init(this);
        setVolumeControlStream(android.media.AudioManager.STREAM_MUSIC);
        setContentView(R.layout.main);
        query = findViewById(R.id.query);
        filter = findViewById(R.id.filter);
        message = findViewById(R.id.message);
        loading = findViewById(R.id.loading);
        ListView list = findViewById(R.id.list);
        list.setAdapter(adapter);
        list.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(AbsListView v, int s) {
            }

            @Override
            public void onScroll(AbsListView v, int first, int visible, int total) {
                if (total > 0 && first + visible >= total - 4) more();
            }
        });
        query.setOnEditorActionListener((v, action, e) -> {
            search();
            return true;
        });
        filter.setOnCheckedChangeListener((g, id) -> {
            if (query.length() > 0) search();
        });
        setUpSuggestions();
        setUpPlayer();
        library = new LibraryTabs(this);
        for (int i = 0; i < TABS.length; i++) {
            int tab = i;
            findViewById(TABS[i]).setOnClickListener(v -> showTab(tab));
        }
        showTab(b == null ? 0 : b.getInt("tab"));
        message.setText("Toca una canción para escucharla. Con + se descarga y se agrega al reproductor.");

        String permission = Build.VERSION.SDK_INT >= 33 ? Manifest.permission.POST_NOTIFICATIONS
                : Build.VERSION.SDK_INT <= 28 ? Manifest.permission.WRITE_EXTERNAL_STORAGE : null;
        if (permission != null && checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{permission}, 1);
        }
        if (b == null) shared(getIntent());
    }

    @Override
    protected void onSaveInstanceState(Bundle b) {
        super.onSaveInstanceState(b);
        for (int i = 0; i < TABS.length; i++) if (findViewById(TABS[i]).isSelected()) b.putInt("tab", i);
    }

    @Override
    protected void onNewIntent(Intent i) {
        shared(i);
    }

    private void shared(Intent i) {
        if ("player".equals(i.getAction())) showTab(1);
        String text = i.getStringExtra(Intent.EXTRA_TEXT);
        if (Intent.ACTION_SEND.equals(i.getAction()) && text != null) {
            showTab(0);
            setQuery(text);
            search();
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        DownloadService.listener = this::refresh;
        library.start();
        refresh();
    }

    @Override
    protected void onStop() {
        DownloadService.listener = null;
        library.stop();
        preview.pause();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        preview.release();
        library.video.release();
        main.removeCallbacksAndMessages(null);
        net.shutdownNow();
        images.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (suggestions.getVisibility() == View.VISIBLE) hideSuggestions();
        else if (library.video.isFull()) library.video.setFull(false);
        else if (!findViewById(R.id.tabSearch).isSelected()) showTab(0);
        else super.onBackPressed();
    }

    private void setUpSuggestions() {
        suggestions = findViewById(R.id.suggestions);
        suggested = new ArrayAdapter<>(this, R.layout.suggestion);
        suggestions.setAdapter(suggested);
        suggestions.setOnItemClickListener((p, v, i, id) -> {
            setQuery(suggested.getItem(i));
            search();
        });
        query.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable e) {
                if (!typing) return;
                suggestId++;
                main.removeCallbacks(suggest);
                if (e.toString().trim().isEmpty()) hideSuggestions();
                else main.postDelayed(suggest, 200); // espera a que pare de teclear
            }
        });
    }

    /** Cambia el texto sin abrir sugerencias. */
    private void setQuery(String text) {
        typing = false;
        query.setText(text);
        query.setSelection(query.length());
        typing = true;
    }

    private void hideSuggestions() {
        suggestId++;
        main.removeCallbacks(suggest);
        suggestions.setVisibility(View.GONE);
    }

    private void suggest() {
        String text = query.getText().toString().trim();
        if (LINK.matcher(text).find()) {
            hideSuggestions();
            return;
        }
        int id = ++suggestId;
        net.execute(() -> {
            try {
                Http.init();
                List<String> found = ServiceList.YouTube.getSuggestionExtractor().suggestionList(text);
                runOnUiThread(() -> {
                    if (id != suggestId) return;
                    suggested.clear();
                    suggested.addAll(found);
                    suggestions.setSelection(0);
                    suggestions.setVisibility(found.isEmpty() ? View.GONE : View.VISIBLE);
                });
            } catch (Exception e) {
                Log.w("Musica", "Sugerencias: " + e); // se puede buscar igual sin ellas
            }
        });
    }

    private void setUpPlayer() {
        player = findViewById(R.id.player);
        playerTitle = findViewById(R.id.playerTitle);
        time = findViewById(R.id.time);
        seek = findViewById(R.id.seek);
        toggle = findViewById(R.id.toggle);
        preview = new Preview(this, net, () -> {
            showPlayer();
            adapter.notifyDataSetChanged();
        });
        toggle.setOnClickListener(v -> preview.toggle());
        findViewById(R.id.close).setOnClickListener(v -> preview.stop());
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int value, boolean user) {
                if (user) time.setText(clock(value / 1000) + " / " + clock(s.getMax() / 1000));
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
                dragging = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                dragging = false;
                preview.seek(s.getProgress());
            }
        });
    }

    private void showPlayer() {
        main.removeCallbacks(tick);
        if (preview == null) return;
        if (preview.url == null || playing == null) {
            player.setVisibility(View.GONE);
            return;
        }
        player.setVisibility(View.VISIBLE);
        playerTitle.setText(playing.artist.isEmpty() ? playing.title : playing.title + " · " + playing.artist);
        toggle.setImageResource(preview.active() ? R.drawable.ic_pause : R.drawable.ic_play);
        toggle.setContentDescription(preview.active() ? "Pausar" : "Reproducir");
        boolean waiting = preview.loading() || preview.failed;
        seek.setEnabled(!waiting);
        if (waiting) {
            seek.setProgress(0);
            time.setText(preview.failed ? "No se pudo reproducir" : "Cargando…");
        } else if (!dragging) {
            seek.setMax(preview.duration());
            seek.setProgress(preview.position());
            time.setText(clock(preview.position() / 1000) + " / " + clock(preview.duration() / 1000));
        }
        if (preview.active() && !waiting) main.postDelayed(tick, 500);
    }

    static String clock(long s) {
        return s >= 3600 ? String.format("%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
                : String.format("%d:%02d", s / 60, s % 60);
    }

    private void search() {
        hideSuggestions();
        String text = query.getText().toString().trim();
        if (text.isEmpty()) return;
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(query.getWindowToken(), 0);
        query.clearFocus();
        int id = ++searchId;
        songs.clear();
        next = null;
        loadingMore = false;
        adapter.notifyDataSetChanged();
        message.setText("");
        loading.setVisibility(View.VISIBLE);
        boolean music = filter.getCheckedRadioButtonId() == R.id.songs;
        net.execute(() -> {
            List<Song> found = new ArrayList<>();
            SearchQueryHandler h = null;
            Page p = null;
            String error = null;
            try {
                Http.init();
                StreamingService yt = ServiceList.YouTube;
                Matcher link = LINK.matcher(text);
                if (link.find()) {
                    StreamInfo s = StreamInfo.getInfo(yt, link.group());
                    found.add(song(s.getUrl(), s.getName(), s.getUploaderName(), s.getDuration(), s.getThumbnails(), true));
                } else {
                    h = yt.getSearchQHFactory().fromQuery(text,
                            Collections.singletonList(music ? "music_songs" : "videos"), "");
                    SearchInfo r = SearchInfo.getInfo(yt, h);
                    add(found, r.getRelatedItems(), !music);
                    p = r.getNextPage();
                }
            } catch (Exception e) {
                Log.e("Musica", "Búsqueda", e);
                error = e instanceof java.io.IOException ? "Sin conexión. Revisa tu internet y vuelve a buscar."
                        : "YouTube no respondió como se esperaba. Vuelve a intentarlo.";
            }
            SearchQueryHandler fh = h;
            Page fp = p;
            String fe = error;
            runOnUiThread(() -> {
                if (id != searchId) return;
                loading.setVisibility(View.GONE);
                handler = fh;
                next = fp;
                songs.addAll(found);
                adapter.notifyDataSetChanged();
                if (fe != null) message.setText(fe);
                else if (found.isEmpty()) message.setText("Sin resultados");
            });
        });
    }

    private void more() {
        if (loadingMore || handler == null || !Page.isValid(next)) return;
        loadingMore = true;
        int id = searchId;
        SearchQueryHandler h = handler;
        Page p = next;
        net.execute(() -> {
            List<Song> found = new ArrayList<>();
            Page after = null;
            try {
                ListExtractor.InfoItemsPage<InfoItem> r = SearchInfo.getMoreItems(ServiceList.YouTube, h, p);
                add(found, r.getItems(), h.getContentFilters().contains("videos"));
                after = r.getNextPage();
            } catch (Exception e) {
                Log.w("Musica", "Más resultados", e);
            }
            Page fa = after;
            runOnUiThread(() -> {
                if (id != searchId) return;
                loadingMore = false;
                next = fa;
                songs.addAll(found);
                adapter.notifyDataSetChanged();
            });
        });
    }

    private static void add(List<Song> to, List<? extends InfoItem> items, boolean video) {
        for (InfoItem i : items) {
            if (!(i instanceof StreamInfoItem)) continue;
            StreamInfoItem s = (StreamInfoItem) i;
            if (s.getDuration() <= 0) continue; // transmisiones en vivo
            to.add(song(s.getUrl(), s.getName(), s.getUploaderName(), s.getDuration(), s.getThumbnails(), video));
        }
    }

    private static Song song(String url, String title, String artist, long seconds, List<Image> thumbs, boolean video) {
        Song s = new Song();
        s.video = video;
        s.url = url;
        s.title = title;
        s.artist = artist == null ? "" : artist;
        s.seconds = seconds;
        s.thumb = thumbs.isEmpty() ? null : thumbs.get(0).getUrl();
        return s;
    }

    private static final String[] QUALITIES = {"Video hasta 360p", "Video hasta 720p", "Video hasta 1080p"};
    private static final int[] HEIGHTS = {360, 720, 1080};

    private void act(Song s, View anchor) {
        if (!s.video) {
            openOrDownload(s, 0);
            return;
        }
        boolean audio = Library.get(Library.id(s.url, false)) != null, video = Library.get(Library.id(s.url, true)) != null;
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add(0, 0, 0, audio ? "Abrir música" : "Solo música");
        if (video) menu.getMenu().add(0, 360, 1, "Abrir video");
        else for (int i = 0; i < HEIGHTS.length; i++) menu.getMenu().add(0, HEIGHTS[i], i + 1, QUALITIES[i]);
        menu.setOnMenuItemClickListener(m -> {
            openOrDownload(s, m.getItemId());
            return true;
        });
        menu.show();
    }

    private void openOrDownload(Song s, int height) {
        String id = Library.id(s.url, height > 0);
        Library.Item saved = Library.get(id);
        if (saved != null) {
            open(saved);
        } else if (!busy(id)) {
            DownloadService.start(this, s.url, s.title, s.artist, height);
            refresh();
        }
    }

    private static boolean busy(String id) {
        Integer state = DownloadService.STATE.get(id);
        return state != null && state != DownloadService.FAILED;
    }

    /** Botón +: en un video se elige si va al reproductor de música o al de video. */
    private void choosePlayer(Song s, View anchor) {
        if (!s.video) {
            addToPlayer(s, 0);
            return;
        }
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add(0, 0, 0, "Música al reproductor (mp3)").setEnabled(!listed(Library.id(s.url, false)));
        if (Library.get(Library.id(s.url, true)) != null || listed(Library.id(s.url, true))) {
            menu.getMenu().add(0, 360, 1, "Video al reproductor (mp4)").setEnabled(!listed(Library.id(s.url, true)));
        } else {
            for (int i = 0; i < HEIGHTS.length; i++) {
                menu.getMenu().add(0, HEIGHTS[i], i + 1, QUALITIES[i] + " al reproductor (mp4)");
            }
        }
        menu.setOnMenuItemClickListener(m -> {
            addToPlayer(s, m.getItemId());
            return true;
        });
        menu.show();
    }

    /** Está en su reproductor, o lo estará al terminar de bajar. */
    private static boolean listed(String id) {
        return Library.list(id.startsWith("v:")).contains(id) || busy(id) && DownloadService.TO_LIST.contains(id);
    }

    /** Descarga si hace falta y agrega a la lista del reproductor. */
    private void addToPlayer(Song s, int height) {
        String id = Library.id(s.url, height > 0);
        if (Library.get(id) != null) {
            Library.addToList(id);
        } else {
            DownloadService.TO_LIST.add(id);
            if (!busy(id)) DownloadService.start(this, s.url, s.title, s.artist, height);
            Toast.makeText(this, "Se agregará al reproductor al terminar la descarga", Toast.LENGTH_SHORT).show();
        }
        refresh();
    }

    void open(Library.Item it) {
        Uri uri = Uri.parse(it.uri);
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) throw new java.io.FileNotFoundException();
        } catch (Exception e) {
            Toast.makeText(this, "No se encuentra el archivo. Si está en la microSD, revisa que esté puesta; "
                    + "si lo borraste, elimínalo también en Descargas.", Toast.LENGTH_LONG).show();
            return;
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(uri, it.video ? "video/mp4" : "audio/mp4")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        } catch (android.content.ActivityNotFoundException e) {
            Toast.makeText(this, "No hay una app para abrir este archivo", Toast.LENGTH_LONG).show();
        }
    }

    void refresh() {
        adapter.notifyDataSetChanged();
        library.refresh();
    }

    void showTab(int tab) {
        if (tab != 0) preview.pause();
        if (tab != 2) {
            library.video.pause();
            if (library.video.isFull()) library.video.setFull(false);
        }
        for (int i = 0; i < TABS.length; i++) {
            findViewById(PANES[i]).setVisibility(i == tab ? View.VISIBLE : View.GONE);
            ViewGroup t = findViewById(TABS[i]);
            t.setSelected(i == tab);
            int color = getColor(i == tab ? R.color.accent : R.color.muted);
            ((ImageView) t.getChildAt(0)).setColorFilter(color);
            ((TextView) t.getChildAt(1)).setTextColor(color);
        }
        if (tab != 0) {
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(query.getWindowToken(), 0);
            query.clearFocus();
        }
        library.refresh();
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        library.picked(request, result, data);
    }

    void thumb(ImageView v, String url) {
        v.setTag(url);
        Bitmap hit = url == null ? null : cache.get(url);
        v.setImageBitmap(hit);
        if (url == null || hit != null) return;
        images.execute(() -> {
            if (!url.equals(v.getTag())) return;
            try {
                Bitmap b = url.startsWith("content:") ? localThumb(Uri.parse(url)) : remoteThumb(url);
                if (b == null) return;
                cache.put(url, b);
                runOnUiThread(() -> {
                    if (url.equals(v.getTag())) v.setImageBitmap(b);
                });
            } catch (Exception ignored) {
                // sin miniatura
            }
        });
    }

    private static Bitmap remoteThumb(String url) throws java.io.IOException {
        try (InputStream in = Http.open(url).getInputStream()) {
            return BitmapFactory.decodeStream(in);
        }
    }

    /** Carátula guardada en la canción, o un cuadro del video. */
    private Bitmap localThumb(Uri uri) throws Exception {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(this, uri);
            byte[] art = r.getEmbeddedPicture();
            if (art != null) {
                BitmapFactory.Options small = new BitmapFactory.Options();
                small.inSampleSize = 2;
                return BitmapFactory.decodeByteArray(art, 0, art.length, small);
            }
            Bitmap frame = r.getFrameAtTime(5_000_000);
            return frame == null ? null : ThumbnailUtils.extractThumbnail(frame, 200, 200);
        } finally {
            r.release();
        }
    }

    private final class Adapter extends BaseAdapter {
        @Override
        public int getCount() {
            return songs.size();
        }

        @Override
        public Object getItem(int i) {
            return songs.get(i);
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
            if (v == null) v = getLayoutInflater().inflate(R.layout.row, parent, false);
            Song s = songs.get(i);
            ((TextView) v.findViewById(R.id.title)).setText(s.title);
            String time = clock(s.seconds);
            String audioId = Library.id(s.url, false), videoId = Library.id(s.url, true);
            String id = s.video && (busy(videoId) || !busy(audioId) && DownloadService.STATE.containsKey(videoId)) ? videoId : audioId;
            Integer state = DownloadService.STATE.get(id);
            boolean failed = state != null && state == DownloadService.FAILED;
            ((TextView) v.findViewById(R.id.sub)).setText(failed ? DownloadService.ERRORS.get(id)
                    : s.artist.isEmpty() ? time : s.artist + " · " + time);
            ImageView image = v.findViewById(R.id.thumb);
            if (s.thumb == null || !s.thumb.equals(image.getTag()) || image.getDrawable() == null) thumb(image, s.thumb);

            boolean current = s.url.equals(preview.url);
            ImageView play = v.findViewById(R.id.play);
            play.setImageResource(current && preview.active() ? R.drawable.ic_pause : R.drawable.ic_play);
            play.setContentDescription(current && preview.active() ? "Pausar" : "Escuchar");
            v.setOnClickListener(x -> {
                if (s.url.equals(preview.url)) {
                    preview.toggle();
                } else {
                    playing = s;
                    preview.play(s.url);
                }
            });

            Button action = v.findViewById(R.id.action);
            boolean saved = Library.get(audioId) != null || s.video && Library.get(videoId) != null;
            boolean busy = busy(id);
            action.setEnabled(!busy);
            action.setText(busy ? state == DownloadService.QUEUED ? "En cola" : state + " %"
                    : failed ? "Reintentar" : saved ? "Abrir" : "Descargar");
            action.setOnClickListener(x -> act(s, x));

            ImageButton plus = v.findViewById(R.id.plus);
            boolean listedAudio = listed(audioId), listed = listedAudio || s.video && listed(videoId);
            plus.setImageResource(listed ? R.drawable.ic_check : R.drawable.ic_add);
            plus.setContentDescription(listed ? "Ya está en el reproductor" : "Descargar y agregar al reproductor");
            plus.setEnabled(s.video ? !listedAudio || !listed(videoId) : !listed);
            plus.setOnClickListener(x -> choosePlayer(s, x));
            return v;
        }
    }
}
