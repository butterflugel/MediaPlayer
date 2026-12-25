package com.butterflugel.mediaplayer;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.*;
import android.graphics.drawable.*;
import android.media.*;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.util.Base64;
import android.view.*;
import android.webkit.WebView;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

public class MainActivity extends Activity implements TextureView.SurfaceTextureListener {
    private static final int OPEN_FILES = 1, OPEN_FOLDER = 2;
    private static final float[] SPEEDS = {0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f};

    static class Item {
        final Uri uri;
        final String name, type;
        Item(Uri uri, String name, String type) { this.uri = uri; this.name = name; this.type = type; }
        boolean is(String kind) { return type.startsWith(kind + "/"); }
        String kind() { return is("video") ? "video" : is("audio") ? "audio" : "image"; }
    }

    private final List<Item> items = new ArrayList<>();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private int bg, surfaceColor, line, text, muted, accent, danger;
    private boolean dark, prepared, playWhenReady, looping, muteOn, seeking, rendered, external, flipX, flipY;
    private int themeMode, index = -1, resumeAt, generation, rotation, level, speedAt;
    private float scale = 1f, lastX, lastY;
    private SharedPreferences prefs;
    private ArrayAdapter<Item> adapter;
    private LinearLayout library, viewer, topBar, controls, transport;
    private FrameLayout stage, scrim;
    private ScrollView pane;
    private int paneSide;
    private TextureView video;
    private Surface videoSurface;
    private ImageView image;
    private WebView svg;
    private TextView title, message, elapsed, total;
    private SeekBar seek;
    private Icon playIcon, muteIcon, noArt;
    private ImageView cover;
    private LinearLayout imageBar;
    private boolean seekBusy;
    private int pendingSeek = -1, pendingMode;
    private MediaPlayer player;
    private AudioManager audio;
    private AudioFocusRequest focus;

    private final Runnable tick = new Runnable() {
        public void run() {
            if (prepared && !seeking && !seekBusy) showTime(player.getCurrentPosition(), true);
            handler.postDelayed(this, 100);
        }
    };

    private final Runnable checkVideo = () -> {
        if (prepared && !rendered && videoSurface != null && items.get(index).is("video") && player.isPlaying()) {
            message.setText("This phone’s video decoder can’t display this video"
                    + (player.getVideoWidth() > 0 ? " (" + player.getVideoWidth() + " × " + player.getVideoHeight() + ")" : ""));
        }
    };

    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        public void onReceive(Context c, Intent i) { pause(); }
    };

    protected void onCreate(Bundle state) {
        prefs = getSharedPreferences("media", MODE_PRIVATE);
        themeMode = prefs.getInt("themeMode", 0);
        dark = resolveDark(getResources().getConfiguration());
        setTheme(dark ? android.R.style.Theme_Material_NoActionBar : android.R.style.Theme_Material_Light_NoActionBar);
        super.onCreate(state);
        bg = dark ? 0xFF0F1116 : 0xFFF4F6F9;
        surfaceColor = dark ? 0xFF161922 : 0xFFFFFFFF;
        line = dark ? 0xFF272C38 : 0xFFD7DCE6;
        text = dark ? 0xFFE7E9F0 : 0xFF171A21;
        muted = dark ? 0xFF8F97AB : 0xFF667085;
        accent = dark ? 0xFF1098AD : 0xFF0B7285;
        danger = dark ? 0xFFFF6B6B : 0xFFC92A2A;
        getWindow().setStatusBarColor(surfaceColor);
        getWindow().setNavigationBarColor(surfaceColor);
        if (!dark) getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        looping = prefs.getBoolean("loop", false);
        level = prefs.getInt("level", 100);
        muteOn = prefs.getBoolean("mute", false);
        speedAt = Math.max(0, Math.min(SPEEDS.length - 1, prefs.getInt("speedAt", 2)));
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attributes())
                .setOnAudioFocusChangeListener(change -> { if (change < 0) pause(); })
                .build();
        buildUi();
        registerReceiver(noisy, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        PlaybackService.control = action -> {
            if (action.equals("play")) play();
            else if (action.equals("pause")) pause();
            else if (action.equals("next")) step(1);
            else if (action.equals("prev")) step(-1);
            else if (action.startsWith("seek:") && prepared) {
                seekTo((int) Long.parseLong(action.substring(5)), MediaPlayer.SEEK_CLOSEST);
                publish();
            }
        };
        if (state == null) {
            handleIntent(getIntent());
            return;
        }
        external = state.getBoolean("external");
        ArrayList<String> uris = state.getStringArrayList("uris");
        ArrayList<String> names = state.getStringArrayList("names");
        ArrayList<String> types = state.getStringArrayList("types");
        if (uris != null) {
            for (int i = 0; i < uris.size(); i++) items.add(new Item(Uri.parse(uris.get(i)), names.get(i), types.get(i)));
            adapter.notifyDataSetChanged();
            int at = state.getInt("index", -1);
            if (at >= 0) show(at, state.getInt("position"), state.getBoolean("playing"));
        }
        if (state.getBoolean("drawer")) openPane(Gravity.LEFT);
    }

    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putBoolean("external", external);
        out.putBoolean("drawer", pane != null && paneSide == Gravity.LEFT);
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
        out.putBoolean("playing", prepared && player.isPlaying());
    }

    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (resolveDark(c) != dark) recreate();
    }

    private boolean resolveDark(Configuration c) {
        if (themeMode != 0) return themeMode == 2;
        return (c.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        handleIntent(i);
    }

    protected void onDestroy() {
        unregisterReceiver(noisy);
        release();
        stopService(new Intent(this, PlaybackService.class));
        PlaybackService.control = null;
        io.shutdown();
        super.onDestroy();
    }

    public void onBackPressed() {
        if (pane != null) closePane();
        else if (viewer.getVisibility() == View.VISIBLE) closeViewer();
        else super.onBackPressed();
    }

    private void handleIntent(Intent i) {
        if (!Intent.ACTION_VIEW.equals(i.getAction()) || i.getData() == null) return;
        closePane();
        setList(Collections.singletonList(describe(i.getData())));
        external = true;
        show(0, 0, true);
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(bg);

        library = column();
        LinearLayout header = bar();
        header.addView(icon("panelLeft", v -> openPane(Gravity.LEFT)), square(48));
        TextView brand = label("Media Player", 17, text);
        brand.setTypeface(null, Typeface.BOLD);
        header.addView(brand, weighted());
        TextView version = label("v" + Version.NAME, 12, muted);
        version.setPadding(dp(8), 0, dp(12), 0);
        header.addView(version);
        library.addView(header);
        library.addView(divider());
        adapter = new ArrayAdapter<Item>(this, 0, items) {
            public View getView(int at, View old, ViewGroup parent) {
                Item item = getItem(at);
                LinearLayout row = new LinearLayout(MainActivity.this);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(8), dp(6), dp(8), dp(6));
                row.addView(new Icon(MainActivity.this, item.kind(), tint(item)), square(44));
                TextView name = label(item.name, 15, text);
                name.setSingleLine();
                name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                row.addView(name, weighted());
                return row;
            }
        };
        ListView list = new ListView(this);
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, at, id) -> show(at, 0, true));
        TextView empty = label("Open the left panel to add files or a folder", 14, muted);
        empty.setGravity(Gravity.CENTER);
        library.addView(empty, new LinearLayout.LayoutParams(-1, 0, 1));
        library.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        list.setEmptyView(empty);
        root.addView(library);

        viewer = column();
        viewer.setVisibility(View.GONE);
        topBar = bar();
        topBar.addView(icon("panelLeft", v -> openPane(Gravity.LEFT)), square(48));
        topBar.addView(icon("back", v -> closeViewer()), square(48));
        title = label("", 15, text);
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        topBar.addView(title, weighted());
        topBar.addView(icon("panelRight", v -> openPane(Gravity.RIGHT)), square(48));
        viewer.addView(topBar);

        stage = new FrameLayout(this);
        stage.setBackgroundColor(Color.BLACK);
        video = new TextureView(this);
        video.setSurfaceTextureListener(this);
        image = new ImageView(this);
        cover = new ImageView(this);
        cover.setPadding(dp(24), dp(24), dp(24), dp(24));
        noArt = new Icon(this, "audio", accent);
        noArt.size = 96;
        svg = new WebView(this);
        svg.getSettings().setBuiltInZoomControls(true);
        svg.getSettings().setDisplayZoomControls(false);
        svg.getSettings().setBlockNetworkLoads(true);
        svg.getSettings().setUseWideViewPort(true);
        svg.getSettings().setLoadWithOverviewMode(true);
        message = label("", 15, 0xFFE7E9F0);
        message.setGravity(Gravity.CENTER);
        stage.addView(video, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        stage.addView(image, new FrameLayout.LayoutParams(-1, -1));
        stage.addView(cover, new FrameLayout.LayoutParams(-1, -1));
        stage.addView(noArt, new FrameLayout.LayoutParams(-1, -1));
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
                setBars(topBar.getVisibility() != View.VISIBLE);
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
            pan(e);
            return true;
        });
        stage.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol || b - t != ob - ot) handler.post(this::transform);
        });
        viewer.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));

        controls = column();
        controls.setBackgroundColor(surfaceColor);
        controls.addView(divider());
        transport = column();
        transport.setPadding(dp(12), dp(14), dp(12), dp(8));
        LinearLayout timeline = new LinearLayout(this);
        timeline.setGravity(Gravity.CENTER_VERTICAL);
        elapsed = label("", 12, muted);
        total = label("", 12, muted);
        elapsed.setGravity(Gravity.CENTER);
        total.setGravity(Gravity.CENTER);
        seek = slider(1, 0);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int value, boolean user) {
                if (!user || !prepared) return;
                seekTo(value, MediaPlayer.SEEK_CLOSEST_SYNC);
                showTime(value, false);
            }
            public void onStartTrackingTouch(SeekBar s) { seeking = true; }
            public void onStopTrackingTouch(SeekBar s) {
                seeking = false;
                if (prepared) seekTo(s.getProgress(), MediaPlayer.SEEK_CLOSEST);
                publish();
            }
        });
        timeline.addView(elapsed, new LinearLayout.LayoutParams(dp(56), -2));
        timeline.addView(seek, weighted());
        timeline.addView(total, new LinearLayout.LayoutParams(dp(56), -2));
        transport.addView(timeline);
        LinearLayout buttons = new LinearLayout(this);
        buttons.setGravity(Gravity.CENTER);
        buttons.setPadding(0, dp(6), 0, dp(6));
        buttons.addView(icon("prev", v -> step(-1)), square(56));
        playIcon = new Icon(this, "play", Color.WHITE);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(accent);
        playIcon.setBackground(circle);
        playIcon.setOnClickListener(v -> { if (prepared && player.isPlaying()) pause(); else play(); });
        LinearLayout.LayoutParams middle = square(60);
        middle.setMargins(dp(20), 0, dp(20), 0);
        buttons.addView(playIcon, middle);
        buttons.addView(icon("next", v -> step(1)), square(56));
        transport.addView(buttons);
        LinearLayout sound = new LinearLayout(this);
        sound.setGravity(Gravity.CENTER_VERTICAL);
        muteIcon = icon(muteOn ? "mute" : "volume", v -> {
            muteOn = !muteOn;
            applyVolume();
        });
        SeekBar volume = slider(100, level);
        TextView percent = label(level + "%", 12, muted);
        percent.setGravity(Gravity.CENTER);
        volume.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int value, boolean user) {
                percent.setText(value + "%");
                if (!user) return;
                level = value;
                muteOn = false;
                applyVolume();
            }
            public void onStartTrackingTouch(SeekBar s) {}
            public void onStopTrackingTouch(SeekBar s) {}
        });
        sound.addView(muteIcon, new LinearLayout.LayoutParams(dp(56), dp(44)));
        sound.addView(volume, weighted());
        sound.addView(percent, new LinearLayout.LayoutParams(dp(56), -2));
        transport.addView(sound);
        controls.addView(transport);
        imageBar = new LinearLayout(this);
        imageBar.setGravity(Gravity.CENTER);
        imageBar.setPadding(0, dp(6), 0, dp(6));
        imageBar.addView(icon("prev", v -> step(-1)), new LinearLayout.LayoutParams(0, dp(52), 1));
        imageBar.addView(icon("next", v -> step(1)), new LinearLayout.LayoutParams(0, dp(52), 1));
        controls.addView(imageBar);
        viewer.addView(controls);
        root.addView(viewer);

        scrim = new FrameLayout(this);
        scrim.setBackgroundColor(0x88000000);
        scrim.setVisibility(View.GONE);
        scrim.setOnClickListener(v -> closePane());
        root.addView(scrim);
        setContentView(root);
    }

    private void setBars(boolean on) {
        topBar.setVisibility(on ? View.VISIBLE : View.GONE);
        controls.setVisibility(on ? View.VISIBLE : View.GONE);
    }

    private float[] shown() {
        Drawable d = image.getDrawable();
        float w = image.getWidth(), h = image.getHeight();
        if (d == null || d.getIntrinsicWidth() <= 0 || w == 0 || h == 0) return new float[]{w, h, 1};
        float dw = d.getIntrinsicWidth(), dh = d.getIntrinsicHeight();
        boolean turned = rotation % 180 != 0;
        float ow = turned ? dh : dw, oh = turned ? dw : dh;
        float fit = Math.min(w / ow, h / oh);
        return new float[]{ow * fit, oh * fit, fit / Math.min(w / dw, h / dh)};
    }

    private float signX() { return (rotation % 180 != 0 ? flipY : flipX) ? -1 : 1; }

    private float signY() { return (rotation % 180 != 0 ? flipX : flipY) ? -1 : 1; }

    private void zoom(float next) {
        scale = next;
        float base = shown()[2];
        image.setRotation(rotation);
        image.setScaleX(base * scale * signX());
        image.setScaleY(base * scale * signY());
        clampPan(image.getTranslationX(), image.getTranslationY());
    }

    private void clampPan(float x, float y) {
        float[] size = shown();
        float mx = Math.max(0, (size[0] * scale - image.getWidth()) / 2);
        float my = Math.max(0, (size[1] * scale - image.getHeight()) / 2);
        image.setTranslationX(Math.max(-mx, Math.min(mx, x)));
        image.setTranslationY(Math.max(-my, Math.min(my, y)));
    }

    private void transform() {
        zoom(scale);
        if (player == null || !prepared) return;
        int w = player.getVideoWidth(), h = player.getVideoHeight();
        if (w <= 0 || h <= 0 || stage.getWidth() == 0) return;
        boolean turned = rotation % 180 != 0;
        float s = Math.min((float) stage.getWidth() / (turned ? h : w), (float) stage.getHeight() / (turned ? w : h));
        video.setLayoutParams(new FrameLayout.LayoutParams(Math.round(w * s), Math.round(h * s), Gravity.CENTER));
        video.setRotation(rotation);
        video.setScaleX(signX());
        video.setScaleY(signY());
    }

    private void pan(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        if (e.getActionMasked() == MotionEvent.ACTION_MOVE && e.getPointerCount() == 1 && scale > 1f
                && Math.abs(x - lastX) < dp(80) && Math.abs(y - lastY) < dp(80)) {
            clampPan(image.getTranslationX() + x - lastX, image.getTranslationY() + y - lastY);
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
        closeViewer();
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
        if (index < 0) return;
        boolean playing = player != null;
        for (int i = 1; i < items.size(); i++) {
            int at = Math.floorMod(index + by * i, items.size());
            if (hidden && playing && items.get(at).is("image")) continue;
            show(at, 0, true);
            return;
        }
    }

    private void show(int at, int position, boolean autoplay) {
        release();
        index = at;
        resumeAt = position;
        playWhenReady = autoplay;
        Item item = items.get(at);
        library.setVisibility(View.GONE);
        viewer.setVisibility(View.VISIBLE);
        setBars(true);
        title.setText(item.name);
        message.setText("");
        if (!external) remember(item);
        rotation = 0;
        flipX = flipY = false;
        scale = 1f;
        image.setImageDrawable(null);
        image.setTranslationX(0);
        image.setTranslationY(0);
        zoom(1f);
        boolean picture = item.is("image"), vector = item.type.startsWith("image/svg");
        image.setVisibility(picture && !vector ? View.VISIBLE : View.GONE);
        svg.loadUrl("about:blank");
        svg.setVisibility(vector ? View.VISIBLE : View.GONE);
        video.setVisibility(item.is("video") ? View.VISIBLE : View.GONE);
        transport.setVisibility(picture ? View.GONE : View.VISIBLE);
        imageBar.setVisibility(picture && items.size() > 1 ? View.VISIBLE : View.GONE);
        cover.setImageDrawable(null);
        cover.setVisibility(View.GONE);
        noArt.setVisibility(item.is("audio") ? View.VISIBLE : View.GONE);
        if (item.is("audio")) loadCover(item);
        if (picture) stopService(new Intent(this, PlaybackService.class));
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
                if (Build.VERSION.SDK_INT >= 28 && d instanceof AnimatedImageDrawable) {
                    ((AnimatedImageDrawable) d).setRepeatCount(AnimatedImageDrawable.REPEAT_INFINITE);
                    ((AnimatedImageDrawable) d).start();
                }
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
        seek.setProgress(0);
        elapsed.setText("…");
        total.setText("");
        rendered = false;
        player = new MediaPlayer();
        try {
            player.setAudioAttributes(attributes());
            player.setWakeMode(getApplicationContext(), PowerManager.PARTIAL_WAKE_LOCK);
            player.setDataSource(this, item.uri);
            player.setLooping(looping);
            player.setSurface(item.is("video") ? videoSurface : null);
            applyVolume();
            player.setOnVideoSizeChangedListener((p, w, h) -> transform());
            player.setOnInfoListener((p, what, extra) -> {
                if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                    rendered = true;
                    message.setText("");
                }
                return false;
            });
            player.setOnSeekCompleteListener(p -> {
                seekBusy = false;
                if (pendingSeek >= 0) {
                    int next = pendingSeek;
                    pendingSeek = -1;
                    seekTo(next, pendingMode);
                }
            });
            player.setOnPreparedListener(p -> {
                prepared = true;
                seek.setMax(Math.max(1, p.getDuration()));
                if (resumeAt > 0) seekTo(resumeAt, MediaPlayer.SEEK_CLOSEST);
                showTime(resumeAt, true);
                transform();
                if (playWhenReady) play();
                else publish();
                handler.post(tick);
            });
            player.setOnCompletionListener(p -> {
                for (int at = index + 1; at < items.size(); at++) {
                    if (hidden && items.get(at).is("image")) continue;
                    show(at, 0, true);
                    return;
                }
                pause();
            });
            player.setOnErrorListener((p, what, extra) -> {
                fail("This format isn’t supported on this device");
                return true;
            });
            player.prepareAsync();
        } catch (Exception e) {
            fail("This file can’t be opened");
        }
    }

    private void fail(String reason) {
        release();
        cover.setVisibility(View.GONE);
        noArt.setVisibility(View.GONE);
        message.setText(reason);
    }

    private void seekTo(int ms, int mode) {
        if (seekBusy) {
            pendingSeek = ms;
            pendingMode = mode;
            return;
        }
        seekBusy = true;
        player.seekTo(ms, mode);
    }

    private void loadCover(Item item) {
        final int wanted = generation;
        io.execute(() -> {
            Bitmap found = null;
            MediaMetadataRetriever reader = new MediaMetadataRetriever();
            try {
                reader.setDataSource(this, item.uri);
                byte[] art = reader.getEmbeddedPicture();
                if (art != null) {
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inJustDecodeBounds = true;
                    BitmapFactory.decodeByteArray(art, 0, art.length, o);
                    o.inSampleSize = 1;
                    while (Math.max(o.outWidth, o.outHeight) / o.inSampleSize > 2048) o.inSampleSize *= 2;
                    o.inJustDecodeBounds = false;
                    found = BitmapFactory.decodeByteArray(art, 0, art.length, o);
                }
            } catch (Exception | OutOfMemoryError ignored) {
            } finally {
                try {
                    reader.release();
                } catch (Exception ignored) {}
            }
            final Bitmap picture = found;
            handler.post(() -> {
                if (wanted != generation || picture == null) return;
                cover.setImageBitmap(picture);
                cover.setVisibility(View.VISIBLE);
                noArt.setVisibility(View.GONE);
            });
        });
    }

    private void showTime(int ms, boolean moveThumb) {
        int length = player.getDuration();
        if (moveThumb) seek.setProgress(ms);
        elapsed.setText(clock(ms, length));
        total.setText(clock(length, length));
    }

    private boolean started, hidden;

    protected void onStart() {
        super.onStart();
        hidden = false;
    }

    protected void onStop() {
        super.onStop();
        hidden = true;
    }

    private void play() {
        if (!prepared) {
            playWhenReady = true;
            return;
        }
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return;
        started = true;
        player.start();
        applySpeed();
        playIcon.set("pause");
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        handler.removeCallbacks(checkVideo);
        handler.postDelayed(checkVideo, 3000);
        publish();
    }

    private void pause() {
        playWhenReady = false;
        if (playIcon != null) playIcon.set("play");
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (prepared) {
            if (player.isPlaying()) player.pause();
            publish();
        }
    }

    private void publish() {
        if (!prepared || !started) return;
        PlaybackService.update(this, items.get(index).name, player.isPlaying(), player.getCurrentPosition(),
                player.getDuration(), SPEEDS[speedAt]);
    }

    private void applySpeed() {
        try {
            player.setPlaybackParams(player.getPlaybackParams().setSpeed(SPEEDS[speedAt]));
        } catch (Exception e) {
            Toast.makeText(this, "This speed isn’t supported", Toast.LENGTH_SHORT).show();
        }
    }

    private void applyVolume() {
        float v = muteOn ? 0 : (level / 100f) * (level / 100f);
        if (player != null) player.setVolume(v, v);
        muteIcon.set(muteOn || level == 0 ? "mute" : "volume");
        prefs.edit().putInt("level", level).putBoolean("mute", muteOn).apply();
    }

    private void release() {
        generation++;
        handler.removeCallbacks(tick);
        handler.removeCallbacks(checkVideo);
        prepared = false;
        playWhenReady = false;
        seeking = false;
        seekBusy = false;
        pendingSeek = -1;
        if (player != null) {
            player.release();
            player = null;
            audio.abandonAudioFocusRequest(focus);
        }
        if (playIcon != null) playIcon.set("play");
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void closeViewer() {
        release();
        stopService(new Intent(this, PlaybackService.class));
        started = false;
        closePane();
        index = -1;
        image.setImageDrawable(null);
        svg.loadUrl("about:blank");
        viewer.setVisibility(View.GONE);
        library.setVisibility(View.VISIBLE);
    }

    public void onSurfaceTextureAvailable(SurfaceTexture texture, int w, int h) {
        videoSurface = new Surface(texture);
        if (player == null || index < 0 || !items.get(index).is("video")) return;
        player.setSurface(videoSurface);
        if (prepared && !player.isPlaying()) seekTo(player.getCurrentPosition(), MediaPlayer.SEEK_CLOSEST);
    }

    public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int w, int h) {}

    public void onSurfaceTextureUpdated(SurfaceTexture texture) {}

    public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
        if (player != null) player.setSurface(null);
        if (videoSurface != null) videoSurface.release();
        videoSurface = null;
        return true;
    }

    private String clock(int ms, int length) {
        ms = Math.max(0, ms);
        int s = ms / 1000;
        if (length < 60000) return String.format(Locale.US, "0:%02d.%d", s, ms / 100 % 10);
        return s >= 3600 ? String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
                : String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    private void openPane(int side) {
        if (side == Gravity.RIGHT && index < 0) return;
        boolean fresh = pane == null || paneSide != side;
        int y = fresh ? 0 : pane.getScrollY();
        scrim.removeAllViews();
        paneSide = side;
        pane = new ScrollView(this);
        pane.setBackgroundColor(surfaceColor);
        pane.setClickable(true);
        LinearLayout body = column();
        body.setPadding(dp(16), dp(12), dp(16), dp(24));
        pane.addView(body);
        if (side == Gravity.LEFT) appPane(body); else filePane(body);
        scrim.addView(pane, new FrameLayout.LayoutParams(dp(300), -1, side));
        scrim.setVisibility(View.VISIBLE);
        if (fresh) {
            pane.setTranslationX(side == Gravity.LEFT ? -dp(300) : dp(300));
            pane.animate().translationX(0).setDuration(200).start();
        } else {
            final ScrollView current = pane;
            current.post(() -> current.scrollTo(0, y));
        }
    }

    private void closePane() {
        if (scrim == null) return;
        scrim.setVisibility(View.GONE);
        scrim.removeAllViews();
        pane = null;
    }

    private void section(LinearLayout body, String name) {
        TextView t = label(name, 12, muted);
        t.setTypeface(null, Typeface.BOLD);
        t.setPadding(0, dp(18), 0, dp(6));
        body.addView(t);
    }

    private LinearLayout entry(LinearLayout body, String name, String value, int color, Runnable action) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(46));
        TextView t = label(name, 15, color);
        t.setPadding(0, 0, dp(8), 0);
        t.setSingleLine();
        t.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        row.addView(t, weighted());
        if (value != null) {
            TextView detail = label(value, 13, muted);
            detail.setPadding(0, 0, 0, 0);
            row.addView(detail);
        }
        row.setOnClickListener(v -> action.run());
        body.addView(row);
        return row;
    }

    private void choice(LinearLayout body, String name, String[] names, int current, java.util.function.IntConsumer picked) {
        LinearLayout top = new LinearLayout(this);
        top.setPadding(0, dp(12), 0, 0);
        TextView heading = label(name, 15, text);
        heading.setPadding(0, 0, 0, 0);
        top.addView(heading, weighted());
        body.addView(top);
        body.addView(new Steps(this, names, current, accent, line, text, muted, picked), new LinearLayout.LayoutParams(-1, dp(58)));
    }

    private SeekBar slider(int max, int progress) {
        SeekBar s = new SeekBar(this);
        s.setMax(max);
        s.setProgress(progress);
        s.setPadding(dp(12), dp(10), dp(12), dp(10));
        s.setProgressDrawable(s.getProgressDrawable().mutate());
        s.setThumb(s.getThumb().mutate());
        s.getProgressDrawable().setColorFilter(accent, PorterDuff.Mode.SRC_IN);
        s.getThumb().setColorFilter(accent, PorterDuff.Mode.SRC_IN);
        return s;
    }

    private void appPane(LinearLayout body) {
        section(body, "FILE");
        entry(body, "Open files", null, text, () -> {
            closePane();
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"video/*", "audio/*", "image/*"});
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            startActivityForResult(i, OPEN_FILES);
        });
        entry(body, "Open folder", null, text, () -> {
            closePane();
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), OPEN_FOLDER);
        });
        section(body, "RECENT");
        List<Item> recent = recent();
        if (recent.isEmpty()) {
            TextView none = label("Files you open will appear here", 13, muted);
            none.setPadding(0, dp(4), 0, dp(4));
            body.addView(none);
        }
        for (Item item : recent) entry(body, item.name, null, text, () -> {
            closeViewer();
            setList(Collections.singletonList(item));
            show(0, 0, true);
        }).addView(new Icon(this, item.kind(), tint(item)), 0, square(32));
        if (!recent.isEmpty()) entry(body, "Clear history", null, danger, () -> new AlertDialog.Builder(this)
                .setTitle("Clear history")
                .setMessage("Remove all recent files from this list? The files are not deleted.")
                .setPositiveButton("Clear", (d, w) -> {
                    prefs.edit().remove("recent").apply();
                    if (pane != null) openPane(Gravity.LEFT);
                })
                .setNegativeButton("Cancel", null)
                .show());
        section(body, "SETTINGS");
        choice(body, "Theme", new String[]{"System", "Day", "Night"}, themeMode, at -> {
            themeMode = at;
            prefs.edit().putInt("themeMode", at).apply();
            if (resolveDark(getResources().getConfiguration()) != dark) recreate();
        });
        choice(body, "Sort", new String[]{"Name A–Z", "Name Z–A", "Type"}, prefs.getInt("sort", 0), at -> {
            prefs.edit().putInt("sort", at).apply();
            Item current = index >= 0 ? items.get(index) : null;
            items.sort(order());
            if (current != null) index = items.indexOf(current);
            adapter.notifyDataSetChanged();
        });
    }

    private void filePane(LinearLayout body) {
        Item item = items.get(index);
        TextView name = label(item.name, 16, text);
        name.setTypeface(null, Typeface.BOLD);
        name.setPadding(0, dp(4), 0, 0);
        body.addView(name);
        if (item.is("video") || item.is("image") && !item.type.startsWith("image/svg")) {
            section(body, "VIEW");
            entry(body, "Rotate clockwise", null, text, () -> turn(90)).addView(new Icon(this, "rotateRight", muted), square(32));
            entry(body, "Rotate counterclockwise", null, text, () -> turn(270)).addView(new Icon(this, "rotateLeft", muted), square(32));
            entry(body, "Flip horizontally", flipX ? "On" : "Off", text, () -> {
                flipX = !flipX;
                transform();
                openPane(Gravity.RIGHT);
            });
            entry(body, "Flip vertically", flipY ? "On" : "Off", text, () -> {
                flipY = !flipY;
                transform();
                openPane(Gravity.RIGHT);
            });
        }
        if (!item.is("image")) {
            section(body, "PLAYBACK");
            entry(body, "Loop", looping ? "On" : "Off", text, () -> {
                looping = !looping;
                prefs.edit().putBoolean("loop", looping).apply();
                if (player != null) player.setLooping(looping);
                openPane(Gravity.RIGHT);
            });
            choice(body, "Speed", new String[]{"0.5×", "0.75×", "1×", "1.25×", "1.5×", "2×"}, speedAt, at -> {
                speedAt = at;
                prefs.edit().putInt("speedAt", at).apply();
                if (prepared && player.isPlaying()) {
                    applySpeed();
                    publish();
                }
            });
        }
        section(body, "DETAILS");
        entry(body, "File info", null, text, () -> {
            closePane();
            info(item);
        });
    }

    private void turn(int degrees) {
        rotation = (rotation + degrees) % 360;
        scale = 1f;
        transform();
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
        for (String s : prefs.getString("recent", "").split("\n")) {
            if (lines.size() < 10 && !s.isEmpty() && !s.startsWith(item.uri + "\t")) lines.add(s);
        }
        prefs.edit().putString("recent", String.join("\n", lines)).apply();
    }

    private List<Item> recent() {
        List<Item> out = new ArrayList<>();
        for (String s : prefs.getString("recent", "").split("\n")) {
            String[] part = s.split("\t", 3);
            if (part.length == 3 && out.size() < 10) out.add(new Item(Uri.parse(part[0]), part[2], part[1]));
        }
        return out;
    }

    private int tint(Item item) {
        int dot = item.name.lastIndexOf('.');
        String format = dot >= 0 ? item.name.substring(dot + 1) : item.type.substring(item.type.indexOf('/') + 1);
        switch (format.toLowerCase(Locale.US)) {
            case "jpg": case "jpeg": case "mp4": case "m4v": case "mp3": return 0xFF1C7ED6;
            case "png": case "mkv": case "wav": return 0xFF2F9E44;
            case "gif": case "webm": case "ogg": case "oga": return 0xFFE8590C;
            case "webp": case "3gp": case "m4a": return 0xFF9C36B5;
            case "heic": case "heif": case "mov": case "flac": return 0xFFE03131;
            case "svg": case "avi": case "aac": return 0xFFF08C00;
            case "bmp": case "ts": case "opus": return 0xFF0C8599;
            default: return 0xFF7F8699;
        }
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private LinearLayout bar() {
        LinearLayout l = new LinearLayout(this);
        l.setBackgroundColor(surfaceColor);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setMinimumHeight(dp(56));
        l.setPadding(dp(4), 0, dp(4), 0);
        return l;
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(line);
        v.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(1)));
        return v;
    }

    private LinearLayout.LayoutParams weighted() { return new LinearLayout.LayoutParams(0, -2, 1); }

    private LinearLayout.LayoutParams square(int size) { return new LinearLayout.LayoutParams(dp(size), dp(size)); }

    private TextView label(String value, int size, int color) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setPadding(dp(8), dp(4), dp(8), dp(4));
        return t;
    }

    private Icon icon(String name, View.OnClickListener click) {
        Icon i = new Icon(this, name, text);
        i.setOnClickListener(click);
        return i;
    }

    private void info(Item item) {
        StringBuilder out = new StringBuilder(item.name + "\n\nType: " + item.type);
        try (Cursor c = getContentResolver().query(item.uri, new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) out.append("\nSize: ").append(android.text.format.Formatter.formatFileSize(this, c.getLong(0)));
        } catch (Exception ignored) {}
        if (item.is("image") && !item.type.startsWith("image/svg")) {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream in = getContentResolver().openInputStream(item.uri)) {
                BitmapFactory.decodeStream(in, null, bounds);
            } catch (Exception ignored) {}
            if (bounds.outWidth > 0) out.append("\nResolution: ").append(bounds.outWidth).append(" × ").append(bounds.outHeight);
        }
        if (prepared) {
            out.append("\nDuration: ").append(clock(player.getDuration(), player.getDuration()));
            if (player.getVideoWidth() > 0) out.append("\nResolution: ").append(player.getVideoWidth()).append(" × ").append(player.getVideoHeight());
        }
        new AlertDialog.Builder(this).setTitle("File info").setMessage(out).setPositiveButton("OK", null).show();
    }

    public static class Icon extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private String name;
        int size = 22;

        public Icon(Context c, String name, int color) {
            super(c);
            this.name = name;
            paint.setColor(color);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            setContentDescription(name);
        }

        public void set(String next) {
            name = next;
            setContentDescription(next);
            invalidate();
        }

        protected void onDraw(Canvas c) {
            float px = size * getResources().getDisplayMetrics().density;
            c.translate((getWidth() - px) / 2f, (getHeight() - px) / 2f);
            c.scale(px / 24f, px / 24f);
            paint.setStrokeWidth(1.8f);
            paint.setStyle(Paint.Style.STROKE);
            Path p = new Path();
            switch (name) {
                case "panelLeft":
                case "panelRight":
                    c.drawRoundRect(3, 4, 21, 20, 2.5f, 2.5f, paint);
                    float x = name.equals("panelLeft") ? 9 : 15;
                    c.drawLine(x, 4, x, 20, paint);
                    return;
                case "rotateRight":
            case "rotateLeft":
                if (name.equals("rotateLeft")) c.scale(-1, 1, 12, 12);
                p.arcTo(3, 3, 21, 21, 0, 270, true);
                p.cubicTo(14.52f, 3, 16.93f, 4, 18.74f, 5.74f);
                p.lineTo(21, 8);
                p.moveTo(21, 3); p.lineTo(21, 8); p.lineTo(16, 8);
                break;
            case "back":
                    p.moveTo(15, 5); p.lineTo(8, 12); p.lineTo(15, 19);
                    break;
                case "play":
                    paint.setStyle(Paint.Style.FILL_AND_STROKE);
                    p.moveTo(8, 5.5f); p.lineTo(19, 12); p.lineTo(8, 18.5f); p.close();
                    break;
                case "pause":
                    paint.setStrokeWidth(3.2f);
                    p.moveTo(8.5f, 6); p.lineTo(8.5f, 18); p.moveTo(15.5f, 6); p.lineTo(15.5f, 18);
                    break;
                case "prev":
                case "next":
                    if (name.equals("prev")) c.scale(-1, 1, 12, 12);
                    paint.setStyle(Paint.Style.FILL_AND_STROKE);
                    p.moveTo(6, 6); p.lineTo(15, 12); p.lineTo(6, 18); p.close();
                    p.moveTo(18, 6); p.lineTo(18, 18);
                    break;
                case "volume":
                case "mute":
                    p.moveTo(4, 9); p.lineTo(8, 9); p.lineTo(13, 5); p.lineTo(13, 19); p.lineTo(8, 15); p.lineTo(4, 15); p.close();
                    if (name.equals("mute")) {
                        p.moveTo(17, 9.5f); p.lineTo(22, 14.5f); p.moveTo(22, 9.5f); p.lineTo(17, 14.5f);
                    } else {
                        p.moveTo(16.5f, 9); p.quadTo(19, 12, 16.5f, 15); p.moveTo(19, 6.5f); p.quadTo(24, 12, 19, 17.5f);
                    }
                    break;
                case "video":
                    c.drawRoundRect(3, 6, 16, 18, 2.5f, 2.5f, paint);
                    p.moveTo(16, 10.5f); p.lineTo(21, 8); p.lineTo(21, 16); p.lineTo(16, 13.5f);
                    break;
                case "audio":
                    c.drawCircle(6.5f, 17.5f, 2.5f, paint);
                    c.drawCircle(17.5f, 15.5f, 2.5f, paint);
                    p.moveTo(9, 17.5f); p.lineTo(9, 6); p.lineTo(20, 4); p.lineTo(20, 15.5f);
                    break;
                default:
                    c.drawRoundRect(3, 4, 21, 20, 2.5f, 2.5f, paint);
                    c.drawCircle(8.5f, 9, 1.5f, paint);
                    p.moveTo(4, 18); p.lineTo(10, 13); p.lineTo(13, 15.5f); p.lineTo(16.5f, 12); p.lineTo(21, 16);
            }
            c.drawPath(p, paint);
        }
    }

    public static class PlaybackService extends Service {
        static Consumer<String> control;
        private MediaSession session;

        static void update(Context c, String title, boolean playing, long position, long duration, float speed) {
            Intent i = new Intent(c, PlaybackService.class).putExtra("title", title).putExtra("playing", playing)
                    .putExtra("position", position).putExtra("duration", duration).putExtra("speed", speed);
            try {
                c.startForegroundService(i);
            } catch (Exception ignored) {}
        }

        public void onCreate() {
            super.onCreate();
            getSystemService(NotificationManager.class).createNotificationChannel(
                    new NotificationChannel("playback", "Playback", NotificationManager.IMPORTANCE_LOW));
            session = new MediaSession(this, "MediaPlayer");
            session.setCallback(new MediaSession.Callback() {
                public void onPlay() { send("play"); }
                public void onPause() { send("pause"); }
                public void onSkipToNext() { send("next"); }
                public void onSkipToPrevious() { send("prev"); }
                public void onSeekTo(long to) { send("seek:" + to); }
            });
            session.setActive(true);
        }

        private void send(String action) {
            if (control != null) control.accept(action);
        }

        private Notification.Action action(int icon, String label, String name) {
            PendingIntent p = PendingIntent.getService(this, name.hashCode(),
                    new Intent(this, PlaybackService.class).setAction(name), PendingIntent.FLAG_IMMUTABLE);
            return new Notification.Action.Builder(icon, label, p).build();
        }

        public int onStartCommand(Intent i, int flags, int id) {
            if (i == null) {
                stopSelf();
                return START_NOT_STICKY;
            }
            if (i.getAction() != null) {
                send(i.getAction());
                return START_NOT_STICKY;
            }
            String title = i.getStringExtra("title");
            boolean playing = i.getBooleanExtra("playing", false);
            session.setMetadata(new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, i.getLongExtra("duration", 0)).build());
            session.setPlaybackState(new PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                            | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_SEEK_TO)
                    .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                            i.getLongExtra("position", 0), playing ? i.getFloatExtra("speed", 1f) : 0f)
                    .build());
            PendingIntent open = PendingIntent.getActivity(this, 0, getPackageManager().getLaunchIntentForPackage(getPackageName()),
                    PendingIntent.FLAG_IMMUTABLE);
            startForeground(1, new Notification.Builder(this, "playback")
                    .setSmallIcon(android.R.drawable.ic_media_play)
                    .setContentTitle(title)
                    .setContentIntent(open)
                    .setVisibility(Notification.VISIBILITY_PUBLIC)
                    .addAction(action(android.R.drawable.ic_media_previous, "Previous", "prev"))
                    .addAction(playing ? action(android.R.drawable.ic_media_pause, "Pause", "pause")
                            : action(android.R.drawable.ic_media_play, "Play", "play"))
                    .addAction(action(android.R.drawable.ic_media_next, "Next", "next"))
                    .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0, 1, 2))
                    .build());
            return START_NOT_STICKY;
        }

        public void onTaskRemoved(Intent root) {
            send("pause");
            stopSelf();
        }

        public void onDestroy() {
            session.release();
            super.onDestroy();
        }

        public IBinder onBind(Intent i) {
            return null;
        }
    }

    static class Steps extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final String[] names;
        private final int accent, track, strong, soft;
        private final java.util.function.IntConsumer picked;
        private int saved, shown;
        private float startX, startY;
        private boolean dragging;

        Steps(Context c, String[] names, int current, int accent, int track, int strong, int soft, java.util.function.IntConsumer picked) {
            super(c);
            this.names = names;
            this.accent = accent;
            this.track = track;
            this.strong = strong;
            this.soft = soft;
            this.picked = picked;
            saved = shown = Math.max(0, Math.min(names.length - 1, current));
            setContentDescription(names[shown]);
        }

        private float unit() {
            return getResources().getDisplayMetrics().density;
        }

        private float at(int i) {
            float edge = 10 * unit();
            return edge + i * (getWidth() - 2 * edge) / (names.length - 1);
        }

        private void move(float x) {
            float gap = at(1) - at(0);
            shown = Math.max(0, Math.min(names.length - 1, Math.round((x - at(0)) / gap)));
            invalidate();
        }

        public boolean onTouchEvent(MotionEvent e) {
            float x = e.getX(), y = e.getY();
            int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    startX = x;
                    startY = y;
                    dragging = false;
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (!dragging && Math.abs(x - startX) > slop && Math.abs(x - startX) > Math.abs(y - startY)) {
                        dragging = true;
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    if (dragging) move(x);
                    break;
                case MotionEvent.ACTION_UP:
                    if (dragging || Math.hypot(x - startX, y - startY) <= slop) {
                        move(x);
                        if (shown != saved) {
                            saved = shown;
                            setContentDescription(names[shown]);
                            picked.accept(shown);
                        }
                    }
                    break;
                case MotionEvent.ACTION_CANCEL:
                    shown = saved;
                    invalidate();
                    break;
            }
            return true;
        }

        protected void onDraw(Canvas c) {
            float u = unit(), y = 18 * u;
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(4 * u);
            paint.setColor(track);
            c.drawLine(at(0), y, at(names.length - 1), y, paint);
            paint.setColor(accent);
            c.drawLine(at(0), y, at(shown), y, paint);
            for (int i = 0; i < names.length; i++) {
                paint.setColor(i <= shown ? accent : track);
                c.drawCircle(at(i), y, 3 * u, paint);
            }
            paint.setColor(accent);
            c.drawCircle(at(shown), y, 9 * u, paint);
            paint.setTextSize(11 * getResources().getDisplayMetrics().scaledDensity);
            for (int i = 0; i < names.length; i++) {
                paint.setColor(i == shown ? strong : soft);
                paint.setFakeBoldText(i == shown);
                paint.setTextAlign(i == 0 ? Paint.Align.LEFT : i == names.length - 1 ? Paint.Align.RIGHT : Paint.Align.CENTER);
                float x = i == 0 ? 0 : i == names.length - 1 ? getWidth() : at(i);
                c.drawText(names[i], x, 46 * u, paint);
            }
            paint.setFakeBoldText(false);
        }
    }
}
