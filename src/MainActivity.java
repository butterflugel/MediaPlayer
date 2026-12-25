package com.butterflugel.mediaplayer;

import android.app.Activity;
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
    private static final int BG = 0xFF11111B, BAR = 0xFF1E1E2E, TEXT = 0xFFCDD6F4;

    static class Item {
        final Uri uri;
        final String name, type;
        Item(Uri uri, String name, String type) { this.uri = uri; this.name = name; this.type = type; }
        public String toString() {
            String icon = type.startsWith("video/") ? "🎬  " : type.startsWith("audio/") ? "🎵  " : "🖼  ";
            return icon + name;
        }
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
    private Button playBtn, loopBtn;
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
            handler.postDelayed(this, 500);
        }
    };

    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        public void onReceive(Context c, Intent i) { pause(); }
    };

    protected void onCreate(Bundle state) {
        super.onCreate(state);
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attributes())
                .setOnAudioFocusChangeListener(change -> { if (change < 0) pause(); })
                .build();
        buildUi();
        registerReceiver(noisy, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        if (state != null) {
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
    }

    protected void onDestroy() {
        unregisterReceiver(noisy);
        release();
        io.shutdown();
        super.onDestroy();
    }

    public void onBackPressed() {
        if (viewer.getVisibility() == View.VISIBLE) closeViewer();
        else super.onBackPressed();
    }

    private void handleIntent(Intent i) {
        if (!Intent.ACTION_VIEW.equals(i.getAction()) || i.getData() == null) return;
        setList(Collections.singletonList(describe(i.getData())));
        show(0, 0, true);
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG);

        library = column();
        LinearLayout actions = row();
        actions.addView(button("Open files", v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"video/*", "audio/*", "image/*"});
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            startActivityForResult(i, OPEN_FILES);
        }), weighted());
        actions.addView(button("Open folder", v -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), OPEN_FOLDER)), weighted());
        library.addView(actions);
        adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, items);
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
        topBar.addView(button("‹ Back", v -> closeViewer()));
        title = label("");
        title.setSingleLine();
        topBar.addView(title, weighted());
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
                float s = Math.max(1f, Math.min(8f, image.getScaleX() * d.getScaleFactor()));
                zoom(s);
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
                if (image.getVisibility() == View.VISIBLE) zoom(image.getScaleX() > 1f ? 1f : 2.5f);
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
            if (r - l != or - ol || b - t != ob - ot) handler.post(this::fitVideo);
        });
        viewer.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));

        controls = column();
        controls.setBackgroundColor(BAR);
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
        buttons.addView(button("Prev", v -> step(-1)), weighted());
        playBtn = button("Play", v -> { if (prepared && player.isPlaying()) pause(); else play(); });
        buttons.addView(playBtn, weighted());
        buttons.addView(button("Next", v -> step(1)), weighted());
        loopBtn = button("Loop off", v -> {
            looping = !looping;
            loopBtn.setText(looping ? "Loop on" : "Loop off");
            if (player != null) player.setLooping(looping);
        });
        buttons.addView(loopBtn, weighted());
        controls.addView(buttons);
        viewer.addView(controls);
        root.addView(viewer);
        setContentView(root);
    }

    private void zoom(float s) {
        image.setScaleX(s);
        image.setScaleY(s);
        clampPan(image.getTranslationX(), image.getTranslationY());
    }

    private void clampPan(float x, float y) {
        float mx = image.getWidth() * (image.getScaleX() - 1) / 2, my = image.getHeight() * (image.getScaleY() - 1) / 2;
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
        } else if (e.getPointerCount() > 1) {
            moved = true;
        } else if (action == MotionEvent.ACTION_MOVE && image.getScaleX() > 1f) {
            if (Math.abs(x - lastX) < dp(80) && Math.abs(y - lastY) < dp(80)) {
                clampPan(image.getTranslationX() + x - lastX, image.getTranslationY() + y - lastY);
            }
        } else if (action == MotionEvent.ACTION_UP && !moved && image.getScaleX() == 1f
                && Math.abs(x - downX) > dp(80) && Math.abs(x - downX) > 2 * Math.abs(y - downY)) {
            step(x < downX ? 1 : -1);
        }
        lastX = x;
        lastY = y;
    }

    protected void onActivityResult(int request, int result, Intent data) {
        if (result != RESULT_OK || data == null) return;
        if (request == OPEN_FOLDER) {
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
            found.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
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
        playBtn.setVisibility(picture ? View.GONE : View.VISIBLE);
        loopBtn.setVisibility(picture ? View.GONE : View.VISIBLE);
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
        playBtn.setText("Pause");
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void pause() {
        playWhenReady = false;
        if (prepared && player.isPlaying()) player.pause();
        if (playBtn != null) playBtn.setText("Play");
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void release() {
        generation++;
        handler.removeCallbacks(tick);
        pause();
        prepared = false;
        if (player != null) {
            player.release();
            player = null;
            audio.abandonAudioFocusRequest(focus);
        }
        if (seek != null) seek.setProgress(0);
    }

    private void closeViewer() {
        release();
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
        l.setBackgroundColor(BAR);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setPadding(dp(4), dp(4), dp(4), dp(4));
        return l;
    }

    private LinearLayout.LayoutParams weighted() { return new LinearLayout.LayoutParams(0, -2, 1); }

    private TextView label(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(TEXT);
        t.setPadding(dp(12), dp(6), dp(12), dp(6));
        return t;
    }

    private Button button(String text, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(click);
        return b;
    }
}
