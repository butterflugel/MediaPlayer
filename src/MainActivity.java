package com.butterflugel.mediaplayer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.pm.PackageManager;
import android.media.audiofx.Visualizer;
import android.content.*;
import android.database.Cursor;
import android.graphics.*;
import android.graphics.drawable.*;
import android.media.*;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.util.Base64;
import android.view.*;
import android.webkit.WebView;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends Activity implements SurfaceHolder.Callback {
    private static final int OPEN_FILES = 1, OPEN_FOLDER = 2;
    private int bg, bar, text, muted, accent;
    private SharedPreferences prefs;
    private FrameLayout scrim;
    private Icon playIcon;
    private LinearLayout volumeRow;
    private SeekBar volume;
    private VisualView visual;
    private Visualizer capture;
    private boolean visualOn, external;
    private int rotation, style, volumeStart;
    private float speed = 1f;

    static class Item {
        final Uri uri;
        final String name, type;
        Item(Uri uri, String name, String type) { this.uri = uri; this.name = name; this.type = type; }
    }

    private final List<Item> items = new ArrayList<>();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private ArrayAdapter<Item> adapter;
    private LinearLayout library, viewer, topBar, controls;
    private FrameLayout stage;
    private SurfaceView surface;
    private ImageView image;
    private WebView svg;
    private TextView title, message, time;
    private SeekBar seek;
    private MediaPlayer player;
    private AudioManager audio;
    private AudioFocusRequest focus;
    private int index = -1, resumeAt, generation;
    private boolean prepared, playWhenReady, looping, seeking;
    private float downX, downY, lastX, lastY;
    private boolean moved;

    private final Runnable tick = new Runnable() {
        public void run() {
            if (prepared && !seeking) {
                seek.setProgress(player.getCurrentPosition());
                time.setText(clock(player.getCurrentPosition()) + " / " + clock(player.getDuration()));
            }
            volume.setProgress(audio.getStreamVolume(AudioManager.STREAM_MUSIC));
            handler.postDelayed(this, 500);
        }
    };

    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        public void onReceive(Context c, Intent i) { pause(); }
    };

    protected void onCreate(Bundle state) {
        prefs = getSharedPreferences("media", MODE_PRIVATE);
        boolean light = prefs.getBoolean("light", false);
        setTheme(light ? android.R.style.Theme_Material_Light_NoActionBar : android.R.style.Theme_Material_NoActionBar);
        super.onCreate(state);
        bg = light ? 0xFFF4F6F9 : 0xFF0F1116;
        bar = light ? 0xFFFFFFFF : 0xFF161922;
        text = light ? 0xFF171A21 : 0xFFE7E9F0;
        muted = light ? 0xFF667085 : 0xFF8F97AB;
        accent = light ? 0xFF0B7285 : 0xFF1098AD;
        getWindow().setStatusBarColor(0xFF000000);
        getWindow().setNavigationBarColor(0xFF000000);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        style = prefs.getInt("style", 0);
        speed = prefs.getFloat("speed", 1f);
        looping = prefs.getBoolean("loop", false);
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attributes())
                .setOnAudioFocusChangeListener(change -> { if (change < 0) pause(); })
                .build();
        buildUi();
        registerReceiver(noisy, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        if (state != null) {
            visualOn = state.getBoolean("visual") && allowedToCapture();
            external = state.getBoolean("external");
            ArrayList<String> uris = state.getStringArrayList("uris");
            ArrayList<String> names = state.getStringArrayList("names");
            ArrayList<String> types = state.getStringArrayList("types");
            if (uris != null) {
                for (int i = 0; i < uris.size(); i++) items.add(new Item(Uri.parse(uris.get(i)), names.get(i), types.get(i)));
                adapter.notifyDataSetChanged();
                int at = state.getInt("index", -1);
                if (at >= 0) show(at, state.getInt("position"), false);
            }
        } else {
            handleIntent(getIntent());
        }
    }

    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putBoolean("visual", visualOn);
        out.putBoolean("external", external);
        if (items.size() > 1000) return;
        ArrayList<String> uris = new ArrayList<>(), names = new ArrayList<>(), types = new ArrayList<>();
        for (Item i : items) {
            uris.add(i.uri.toString());
            names.add(i.name);
            types.add(i.type);
        }
        out.putStringArrayList("uris", uris);
        out.putStringArrayList("names", names);
        out.putStringArrayList("types", types);
        out.putInt("index", index);
        out.putInt("position", prepared ? player.getCurrentPosition() : resumeAt);
    }

    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        handleIntent(i);
    }

    protected void onPause() {
        super.onPause();
        pause();
        if (visual != null) visual.onPause();
    }

    protected void onDestroy() {
        unregisterReceiver(noisy);
        release();
        io.shutdown();
        super.onDestroy();
    }

    protected void onResume() {
        super.onResume();
        if (visual != null) visual.onResume();
    }

    public void onBackPressed() {
        if (scrim.getVisibility() == View.VISIBLE) scrim.setVisibility(View.GONE);
        else if (viewer.getVisibility() == View.VISIBLE) closeViewer();
        else super.onBackPressed();
    }

    private void handleIntent(Intent i) {
        if (!Intent.ACTION_VIEW.equals(i.getAction()) || i.getData() == null) return;
        setList(Collections.singletonList(describe(i.getData())));
        external = true;
        show(0, 0, true);
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(bg);

        library = column();
        LinearLayout head = row();
        head.addView(icon("menu", v -> appPanel()), square());
        TextView brand = label("Media Player");
        brand.setTextSize(18);
        head.addView(brand, weighted());
        library.addView(head);
        adapter = new ArrayAdapter<Item>(this, 0, items) {
            public View getView(int at, View old, ViewGroup parent) {
                Item item = getItem(at);
                LinearLayout line = new LinearLayout(MainActivity.this);
                line.setGravity(Gravity.CENTER_VERTICAL);
                line.setPadding(dp(8), dp(4), dp(8), dp(4));
                String kind = item.type.startsWith("video/") ? "video" : item.type.startsWith("audio/") ? "audio" : "image";
                line.addView(new Icon(MainActivity.this, kind, accent), square());
                TextView name = label(item.name);
                name.setSingleLine();
                line.addView(name, weighted());
                return line;
            }
        };
        ListView list = new ListView(this);
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, at, id) -> show(at, 0, true));
        TextView empty = label("Open files or a folder to begin");
        empty.setGravity(Gravity.CENTER);
        library.addView(empty, new LinearLayout.LayoutParams(-1, 0, 1));
        library.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        list.setEmptyView(empty);
        root.addView(library);

        viewer = column();
        viewer.setVisibility(View.GONE);
        topBar = row();
        topBar.addView(icon("back", v -> closeViewer()), square());
        title = label("");
        title.setSingleLine();
        topBar.addView(title, weighted());
        topBar.addView(icon("more", v -> filePanel()), square());
        viewer.addView(topBar);

        stage = new FrameLayout(this);
        stage.setBackgroundColor(Color.BLACK);
        surface = new SurfaceView(this);
        surface.getHolder().addCallback(this);
        image = new ImageView(this);
        svg = new WebView(this);
        svg.getSettings().setBuiltInZoomControls(true);
        svg.getSettings().setDisplayZoomControls(false);
        svg.getSettings().setBlockNetworkLoads(true);
        svg.getSettings().setUseWideViewPort(true);
        svg.getSettings().setLoadWithOverviewMode(true);
        message = label("");
        message.setGravity(Gravity.CENTER);
        stage.addView(surface, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        stage.addView(image, new FrameLayout.LayoutParams(-1, -1));
        stage.addView(svg, new FrameLayout.LayoutParams(-1, -1));
        stage.addView(message, new FrameLayout.LayoutParams(-1, -1));
        ScaleGestureDetector pinch = new ScaleGestureDetector(this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            public boolean onScale(ScaleGestureDetector d) {
                if (image.getVisibility() != View.VISIBLE) return false;
                zoom(Math.max(1f, Math.min(8f, scale * d.getScaleFactor())));
                return true;
            }
        });
        GestureDetector taps = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            public boolean onSingleTapConfirmed(MotionEvent e) {
                int v = topBar.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE;
                topBar.setVisibility(v);
                controls.setVisibility(v);
                return true;
            }
            public boolean onDoubleTap(MotionEvent e) {
                if (image.getVisibility() == View.VISIBLE) zoom(scale > 1f ? 1f : 2.5f);
                return true;
            }
        });
        stage.setOnTouchListener((v, e) -> {
            pinch.onTouchEvent(e);
            taps.onTouchEvent(e);
            swipeOrPan(e);
            return true;
        });
        stage.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol || b - t != ob - ot) handler.post(() -> { fitVideo(); zoom(scale); });
        });
        viewer.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));

        controls = column();
        controls.setBackgroundColor(bar);
        seek = new SeekBar(this);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int value, boolean user) {
                if (user && prepared) {
                    player.seekTo(value);
                    time.setText(clock(value) + " / " + clock(player.getDuration()));
                }
            }
            public void onStartTrackingTouch(SeekBar s) { seeking = true; }
            public void onStopTrackingTouch(SeekBar s) { seeking = false; }
        });
        time = label("");
        time.setGravity(Gravity.CENTER);
        controls.addView(seek);
        controls.addView(time);
        LinearLayout buttons = row();
        buttons.setGravity(Gravity.CENTER);
        buttons.addView(icon("prev", v -> step(-1)), weighted(52));
        playIcon = icon("play", v -> { if (prepared && player.isPlaying()) pause(); else play(); });
        buttons.addView(playIcon, weighted(52));
        buttons.addView(icon("next", v -> step(1)), weighted(52));
        controls.addView(buttons);
        volumeRow = row();
        volumeRow.addView(new Icon(this, "volume", muted), square());
        volume = new SeekBar(this);
        volume.setMax(audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        volume.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int value, boolean user) {
                if (user) audio.setStreamVolume(AudioManager.STREAM_MUSIC, value, 0);
            }
            public void onStartTrackingTouch(SeekBar s) {}
            public void onStopTrackingTouch(SeekBar s) {}
        });
        volumeRow.addView(volume, weighted());
        controls.addView(volumeRow);
        viewer.addView(controls);
        root.addView(viewer);
        scrim = new FrameLayout(this);
        scrim.setBackgroundColor(0x88000000);
        scrim.setVisibility(View.GONE);
        scrim.setOnClickListener(v -> scrim.setVisibility(View.GONE));
        root.addView(scrim);
        setContentView(root);
    }

    private float scale = 1f;

    private float[] shown() {
        Drawable d = image.getDrawable();
        float w = image.getWidth(), h = image.getHeight();
        if (d == null || d.getIntrinsicWidth() <= 0 || w == 0 || h == 0) return new float[]{w, h, 1};
        float dw = d.getIntrinsicWidth(), dh = d.getIntrinsicHeight();
        float flat = Math.min(w / dw, h / dh);
        boolean turned = rotation % 180 != 0;
        float ow = turned ? dh : dw, oh = turned ? dw : dh;
        float fit = Math.min(w / ow, h / oh);
        return new float[]{ow * fit, oh * fit, fit / flat};
    }

    private void zoom(float next) {
        scale = next;
        float base = shown()[2];
        image.setRotation(rotation);
        image.setScaleX(base * scale);
        image.setScaleY(base * scale);
        clampPan(image.getTranslationX(), image.getTranslationY());
    }

    private void clampPan(float x, float y) {
        float[] size = shown();
        float mx = Math.max(0, (size[0] * scale - image.getWidth()) / 2);
        float my = Math.max(0, (size[1] * scale - image.getHeight()) / 2);
        image.setTranslationX(Math.max(-mx, Math.min(mx, x)));
        image.setTranslationY(Math.max(-my, Math.min(my, y)));
    }

    private void swipeOrPan(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            downX = lastX = x;
            downY = lastY = y;
            moved = false;
            volumeStart = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
        } else if (e.getPointerCount() > 1) {
            moved = true;
        } else if (action == MotionEvent.ACTION_MOVE && scale > 1f) {
            if (Math.abs(x - lastX) < dp(80) && Math.abs(y - lastY) < dp(80)) {
                clampPan(image.getTranslationX() + x - lastX, image.getTranslationY() + y - lastY);
            }
        } else if (action == MotionEvent.ACTION_MOVE && !moved && surface.getVisibility() == View.VISIBLE
                && Math.abs(y - downY) > dp(30) && Math.abs(y - downY) > 2 * Math.abs(x - downX)) {
            int max = volume.getMax();
            int level = Math.max(0, Math.min(max, volumeStart + Math.round((downY - y) / Math.max(1, stage.getHeight()) * max * 1.5f)));
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0);
            volume.setProgress(level);
        } else if (action == MotionEvent.ACTION_UP && !moved && scale == 1f
                && Math.abs(x - downX) > dp(80) && Math.abs(x - downX) > 2 * Math.abs(y - downY)) {
            if (visual != null) setStyle((style + (x < downX ? 1 : VisualView.STYLES.length - 1)) % VisualView.STYLES.length);
            else step(x < downX ? 1 : -1);
        }
        lastX = x;
        lastY = y;
    }

    protected void onActivityResult(int request, int result, Intent data) {
        if (result != RESULT_OK || data == null) return;
        if (request == OPEN_FOLDER) {
            persist(data.getData());
            scan(data.getData());
            return;
        }
        List<Item> picked = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) picked.add(describe(clip.getItemAt(i).getUri()));
        } else if (data.getData() != null) {
            picked.add(describe(data.getData()));
        }
        for (Item item : picked) persist(item.uri);
        setList(picked);
        if (picked.size() == 1) show(0, 0, true);
    }

    private void scan(Uri tree) {
        Toast.makeText(this, "Reading folder…", Toast.LENGTH_SHORT).show();
        io.execute(() -> {
            List<Item> found = new ArrayList<>();
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
            String[] columns = {DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE};
            try (Cursor c = getContentResolver().query(children, columns, null, null, null)) {
                while (c != null && c.moveToNext()) {
                    String type = c.getString(2);
                    if (type != null && (type.startsWith("video/") || type.startsWith("audio/") || type.startsWith("image/"))) {
                        found.add(new Item(DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)), c.getString(1), type));
                    }
                }
            } catch (Exception ignored) {}
            found.sort(order());
            handler.post(() -> {
                if (isDestroyed()) return;
                closeViewer();
                setList(found);
                if (found.isEmpty()) Toast.makeText(this, "No media in this folder", Toast.LENGTH_LONG).show();
            });
        });
    }

    private Item describe(Uri uri) {
        String name = "Media", type = null;
        try {
            type = getContentResolver().getType(uri);
            try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst()) name = c.getString(0);
            }
        } catch (Exception ignored) {}
        return new Item(uri, name, type == null ? "video/*" : type);
    }

    private void setList(List<Item> next) {
        release();
        external = false;
        index = -1;
        items.clear();
        items.addAll(next);
        adapter.notifyDataSetChanged();
    }

    private void step(int by) {
        if (items.size() > 1) show((index + by + items.size()) % items.size(), 0, true);
    }

    private void show(int at, int position, boolean autoplay) {
        release();
        index = at;
        resumeAt = position;
        playWhenReady = autoplay;
        Item item = items.get(at);
        library.setVisibility(View.GONE);
        viewer.setVisibility(View.VISIBLE);
        topBar.setVisibility(View.VISIBLE);
        controls.setVisibility(View.VISIBLE);
        title.setText(item.name);
        if (!external) remember(item);
        rotation = 0;
        image.setTranslationX(0);
        image.setTranslationY(0);
        message.setText("");
        boolean picture = item.type.startsWith("image/");
        boolean vector = item.type.startsWith("image/svg");
        zoom(1f);
        image.setImageDrawable(null);
        image.setVisibility(picture && !vector ? View.VISIBLE : View.GONE);
        svg.loadUrl("about:blank");
        svg.setVisibility(vector ? View.VISIBLE : View.GONE);
        surface.setVisibility(item.type.startsWith("video/") ? View.VISIBLE : View.GONE);
        seek.setVisibility(picture ? View.GONE : View.VISIBLE);
        time.setVisibility(picture ? View.GONE : View.VISIBLE);
        playIcon.setVisibility(picture ? View.GONE : View.VISIBLE);
        volumeRow.setVisibility(picture ? View.GONE : View.VISIBLE);
        volume.setProgress(audio.getStreamVolume(AudioManager.STREAM_MUSIC));
        showVisual(visualOn && item.type.startsWith("audio/"));
        if (vector) loadSvg(item);
        else if (picture) loadImage(item);
        else prepare(item);
    }

    private void loadImage(Item item) {
        final int wanted = generation;
        io.execute(() -> {
            Drawable result = null;
            try {
                if (Build.VERSION.SDK_INT >= 28) {
                    result = ImageDecoder.decodeDrawable(ImageDecoder.createSource(getContentResolver(), item.uri), (decoder, info, source) -> {
                        int largest = Math.max(info.getSize().getWidth(), info.getSize().getHeight());
                        decoder.setTargetSampleSize(Math.max(1, (int) Math.ceil(largest / 4096.0)));
                    });
                } else {
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inJustDecodeBounds = true;
                    try (InputStream in = getContentResolver().openInputStream(item.uri)) { BitmapFactory.decodeStream(in, null, o); }
                    o.inSampleSize = 1;
                    while (Math.max(o.outWidth, o.outHeight) / o.inSampleSize > 4096) o.inSampleSize *= 2;
                    o.inJustDecodeBounds = false;
                    try (InputStream in = getContentResolver().openInputStream(item.uri)) {
                        Bitmap b = BitmapFactory.decodeStream(in, null, o);
                        if (b != null) result = new BitmapDrawable(getResources(), b);
                    }
                }
            } catch (Exception | OutOfMemoryError ignored) {}
            final Drawable d = result;
            handler.post(() -> {
                if (wanted != generation) return;
                if (d == null) { message.setText("This image can’t be opened"); return; }
                image.setImageDrawable(d);
                zoom(1f);
                if (Build.VERSION.SDK_INT >= 28 && d instanceof AnimatedImageDrawable) ((AnimatedImageDrawable) d).start();
            });
        });
    }

    private void loadSvg(Item item) {
        try (InputStream in = getContentResolver().openInputStream(item.uri)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            for (int n; (n = in.read(buffer)) > 0; ) {
                out.write(buffer, 0, n);
                if (out.size() > 5 * 1024 * 1024) throw new IOException();
            }
            svg.loadData(Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP), "image/svg+xml", "base64");
        } catch (Exception e) {
            message.setText("This image can’t be opened");
        }
    }

    private AudioAttributes attributes() {
        return new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build();
    }

    private void prepare(Item item) {
        if (item.type.startsWith("audio/")) message.setText("🎵\n\n" + item.name);
        time.setText("Loading…");
        player = new MediaPlayer();
        try {
            player.setAudioAttributes(attributes());
            player.setDataSource(this, item.uri);
            player.setLooping(looping);
            if (surface.getHolder().getSurface().isValid()) player.setDisplay(surface.getHolder());
            player.setOnVideoSizeChangedListener((p, w, h) -> fitVideo());
            player.setOnPreparedListener(p -> {
                prepared = true;
                seek.setMax(p.getDuration());
                p.seekTo(resumeAt);
                seek.setProgress(resumeAt);
                time.setText(clock(resumeAt) + " / " + clock(p.getDuration()));
                if (visual != null) startCapture();
                if (playWhenReady) play();
                handler.post(tick);
            });
            player.setOnCompletionListener(p -> {
                if (index < items.size() - 1) step(1);
                else pause();
            });
            player.setOnErrorListener((p, what, extra) -> {
                release();
                message.setText("This format isn’t supported on this device");
                return true;
            });
            player.prepareAsync();
        } catch (Exception e) {
            release();
            message.setText("This file can’t be opened");
        }
    }

    private void play() {
        if (!prepared) {
            playWhenReady = true;
            return;
        }
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return;
        player.start();
        applySpeed();
        playIcon.set("pause");
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void pause() {
        playWhenReady = false;
        if (prepared && player.isPlaying()) player.pause();
        if (playIcon != null) playIcon.set("play");
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void release() {
        generation++;
        handler.removeCallbacks(tick);
        pause();
        prepared = false;
        stopCapture();
        if (player != null) {
            player.release();
            player = null;
            audio.abandonAudioFocusRequest(focus);
        }
        if (seek != null) seek.setProgress(0);
    }

    private void closeViewer() {
        release();
        showVisual(false);
        scrim.setVisibility(View.GONE);
        index = -1;
        image.setImageDrawable(null);
        svg.loadUrl("about:blank");
        viewer.setVisibility(View.GONE);
        library.setVisibility(View.VISIBLE);
    }

    private void fitVideo() {
        if (player == null) return;
        int w = player.getVideoWidth(), h = player.getVideoHeight();
        if (w == 0 || h == 0) return;
        float s = Math.min((float) stage.getWidth() / w, (float) stage.getHeight() / h);
        surface.setLayoutParams(new FrameLayout.LayoutParams((int) (w * s), (int) (h * s), Gravity.CENTER));
    }

    public void surfaceCreated(SurfaceHolder holder) {
        if (player == null) return;
        player.setDisplay(holder);
        if (prepared && !player.isPlaying()) player.seekTo(player.getCurrentPosition());
    }

    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {}

    public void surfaceDestroyed(SurfaceHolder holder) {
        if (player != null) player.setDisplay(null);
    }

    private String clock(int ms) {
        int s = Math.max(0, ms) / 1000;
        return s >= 3600 ? String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
                : String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setBackgroundColor(bar);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setPadding(dp(4), dp(4), dp(4), dp(4));
        return l;
    }

    private LinearLayout.LayoutParams weighted() { return new LinearLayout.LayoutParams(0, -2, 1); }

    private LinearLayout.LayoutParams weighted(int height) { return new LinearLayout.LayoutParams(0, dp(height), 1); }

    private LinearLayout.LayoutParams square() { return new LinearLayout.LayoutParams(dp(44), dp(44)); }

    private TextView label(String value) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextColor(text);
        t.setPadding(dp(12), dp(6), dp(12), dp(6));
        return t;
    }

    private Icon icon(String name, View.OnClickListener click) {
        Icon i = new Icon(this, name, text);
        i.setOnClickListener(click);
        return i;
    }

    private LinearLayout panel(int side, String heading) {
        scrim.removeAllViews();
        LinearLayout body = column();
        body.setPadding(dp(8), dp(16), dp(8), dp(16));
        TextView head = label(heading);
        head.setTextColor(accent);
        head.setTextSize(18);
        body.addView(head);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(bar);
        scroll.setClickable(true);
        scroll.addView(body);
        scrim.addView(scroll, new FrameLayout.LayoutParams(dp(270), -1, side));
        scrim.setVisibility(View.VISIBLE);
        return body;
    }

    private void entry(LinearLayout body, String name, Runnable action) {
        TextView t = label(name);
        t.setTextSize(15);
        t.setPadding(dp(12), dp(12), dp(12), dp(12));
        t.setOnClickListener(v -> {
            scrim.setVisibility(View.GONE);
            action.run();
        });
        body.addView(t);
    }

    private void appPanel() {
        LinearLayout body = panel(Gravity.LEFT, "Menu");
        entry(body, "Open files", () -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"video/*", "audio/*", "image/*"});
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            startActivityForResult(i, OPEN_FILES);
        });
        entry(body, "Open folder", () -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), OPEN_FOLDER));
        entry(body, "Recent files", this::showRecent);
        String[] sorts = {"name A–Z", "name Z–A", "type"};
        int sort = prefs.getInt("sort", 0);
        entry(body, "Sort: " + sorts[sort], () -> {
            prefs.edit().putInt("sort", (sort + 1) % 3).apply();
            items.sort(order());
            adapter.notifyDataSetChanged();
            appPanel();
        });
        boolean light = prefs.getBoolean("light", false);
        entry(body, light ? "Dark theme" : "Light theme", () -> {
            prefs.edit().putBoolean("light", !light).apply();
            recreate();
        });
    }

    private void filePanel() {
        if (index < 0) return;
        Item item = items.get(index);
        LinearLayout body = panel(Gravity.RIGHT, "File");
        entry(body, "File info", () -> info(item));
        entry(body, "Share", () -> {
            Intent send = new Intent(Intent.ACTION_SEND).setType(item.type).putExtra(Intent.EXTRA_STREAM, item.uri);
            send.setClipData(ClipData.newRawUri(item.name, item.uri));
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send, "Share"));
        });
        if (image.getVisibility() == View.VISIBLE) entry(body, "Rotate", () -> {
            rotation = (rotation + 90) % 360;
            zoom(1f);
        });
        if (item.type.startsWith("image/")) return;
        entry(body, looping ? "Loop: on" : "Loop: off", () -> {
            looping = !looping;
            prefs.edit().putBoolean("loop", looping).apply();
            if (player != null) player.setLooping(looping);
            filePanel();
        });
        entry(body, "Speed: " + speed + "×", () -> {
            float[] speeds = {0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f};
            new AlertDialog.Builder(this).setTitle("Playback speed")
                    .setItems(new String[]{"0.5×", "0.75×", "1×", "1.25×", "1.5×", "2×"}, (d, which) -> {
                        speed = speeds[which];
                        prefs.edit().putFloat("speed", speed).apply();
                        if (prepared && player.isPlaying()) applySpeed();
                    }).show();
        });
        if (!item.type.startsWith("audio/")) return;
        entry(body, visualOn ? "Visualizer: on" : "Visualizer: off", () -> {
            if (!visualOn && !allowedToCapture()) {
                requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, 1);
                return;
            }
            visualOn = !visualOn;
            showVisual(visualOn);
        });
        if (visualOn) entry(body, "Style: " + VisualView.STYLES[style], () -> {
            setStyle((style + 1) % VisualView.STYLES.length);
            filePanel();
        });
    }

    private boolean allowedToCapture() {
        return checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    public void onRequestPermissionsResult(int request, String[] names, int[] results) {
        if (results.length == 0 || results[0] != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "The visualizer needs the record audio permission", Toast.LENGTH_LONG).show();
            return;
        }
        visualOn = true;
        if (index >= 0 && items.get(index).type.startsWith("audio/")) showVisual(true);
    }

    private void showVisual(boolean on) {
        if (on && visual == null) {
            visual = new VisualView(this);
            visual.style = style;
            stage.addView(visual, 0, new FrameLayout.LayoutParams(-1, -1));
            if (prepared) startCapture();
        } else if (!on && visual != null) {
            stopCapture();
            stage.removeView(visual);
            visual = null;
        }
        message.setVisibility(on ? View.GONE : View.VISIBLE);
    }

    private void setStyle(int next) {
        style = next;
        prefs.edit().putInt("style", style).apply();
        if (visual != null) visual.style = style;
        Toast.makeText(this, VisualView.STYLES[style], Toast.LENGTH_SHORT).show();
    }

    private void startCapture() {
        stopCapture();
        try {
            capture = new Visualizer(player.getAudioSessionId());
            capture.setEnabled(false);
            capture.setCaptureSize(Visualizer.getCaptureSizeRange()[1]);
            capture.setDataCaptureListener(new Visualizer.OnDataCaptureListener() {
                public void onWaveFormDataCapture(Visualizer v, byte[] data, int rate) {}
                public void onFftDataCapture(Visualizer v, byte[] data, int rate) {
                    if (visual == null) return;
                    visual.bass = level(data, 1, 12);
                    visual.mid = level(data, 12, 90);
                    visual.treble = level(data, 90, 350);
                }
            }, Visualizer.getMaxCaptureRate(), false, true);
            capture.setEnabled(true);
        } catch (Exception e) {
            stopCapture();
            Toast.makeText(this, "Audio reaction isn’t available on this device", Toast.LENGTH_SHORT).show();
        }
    }

    private float level(byte[] data, int from, int to) {
        float sum = 0;
        int end = Math.min(to, data.length / 2);
        for (int i = from; i < end; i++) sum += (float) Math.hypot(data[2 * i], data[2 * i + 1]);
        return Math.min(1f, sum / Math.max(1, end - from) / 40f);
    }

    private void stopCapture() {
        if (capture != null) {
            capture.release();
            capture = null;
        }
        if (visual != null) visual.bass = visual.mid = visual.treble = 0;
    }

    private void applySpeed() {
        try {
            player.setPlaybackParams(player.getPlaybackParams().setSpeed(speed));
        } catch (Exception e) {
            Toast.makeText(this, "This speed isn’t supported", Toast.LENGTH_SHORT).show();
        }
    }

    private Comparator<Item> order() {
        int sort = prefs.getInt("sort", 0);
        Comparator<Item> byName = (a, b) -> a.name.compareToIgnoreCase(b.name);
        if (sort == 1) return byName.reversed();
        if (sort == 2) return (a, b) -> a.type.equals(b.type) ? byName.compare(a, b) : a.type.compareTo(b.type);
        return byName;
    }

    private void persist(Uri uri) {
        try {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) {}
    }

    private void remember(Item item) {
        List<String> lines = new ArrayList<>();
        lines.add(item.uri + "\t" + item.type + "\t" + item.name.replaceAll("[\t\n]", " "));
        for (String line : prefs.getString("recent", "").split("\n")) {
            if (lines.size() < 20 && !line.isEmpty() && !line.startsWith(item.uri + "\t")) lines.add(line);
        }
        prefs.edit().putString("recent", String.join("\n", lines)).apply();
    }

    private void showRecent() {
        List<Item> recent = new ArrayList<>();
        for (String line : prefs.getString("recent", "").split("\n")) {
            String[] part = line.split("\t", 3);
            if (part.length == 3) recent.add(new Item(Uri.parse(part[0]), part[2], part[1]));
        }
        if (recent.isEmpty()) {
            Toast.makeText(this, "No recent files", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] names = new String[recent.size()];
        for (int i = 0; i < names.length; i++) names[i] = recent.get(i).name;
        new AlertDialog.Builder(this).setTitle("Recent files").setItems(names, (d, which) -> {
            setList(Collections.singletonList(recent.get(which)));
            show(0, 0, true);
        }).show();
    }

    private void info(Item item) {
        StringBuilder out = new StringBuilder(item.name + "\n\nType: " + item.type);
        try (Cursor c = getContentResolver().query(item.uri, new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) out.append("\nSize: ").append(android.text.format.Formatter.formatFileSize(this, c.getLong(0)));
        } catch (Exception ignored) {}
        if (image.getDrawable() != null) out.append("\nShown size: ").append(image.getDrawable().getIntrinsicWidth()).append(" × ").append(image.getDrawable().getIntrinsicHeight());
        if (prepared) {
            out.append("\nDuration: ").append(clock(player.getDuration()));
            if (player.getVideoWidth() > 0) out.append("\nResolution: ").append(player.getVideoWidth()).append(" × ").append(player.getVideoHeight());
        }
        new AlertDialog.Builder(this).setTitle("File info").setMessage(out).setPositiveButton("OK", null).show();
    }
}
