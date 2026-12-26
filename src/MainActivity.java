package com.butterflugel.mediaplayer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.*;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.*;
import android.graphics.drawable.*;
import android.media.*;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.util.Base64;
import android.view.*;
import android.webkit.WebView;
import android.widget.*;
import com.butterflugel.mediaplayer.Library.Node;
import com.butterflugel.mediaplayer.Library.Tab;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

public class MainActivity extends Activity implements TextureView.SurfaceTextureListener {
    private static final int OPEN_FILES = 1, OPEN_FOLDER = 2, ADD_FOLDER = 3;
    private static final int HISTORY_LIMIT = 10;
    private static final float[] SPEEDS = {0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f};

    private static final class Row {
        final Node node;
        final List<Node> siblings;
        final int depth;
        final String note;
        Row(Node node, List<Node> siblings, int depth, String note) {
            this.node = node;
            this.siblings = siblings;
            this.depth = depth;
            this.note = note;
        }
    }

    private final List<Tab> tabs = new ArrayList<>();
    private final List<Tab> history = new ArrayList<>();
    private final List<Row> rows = new ArrayList<>();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ExecutorService disk = Executors.newSingleThreadExecutor();
    private Tab active, playingTab;
    private Node current;
    private List<Node> siblings;
    private JSONObject pendingResume;
    private int bg, surfaceColor, surfaceSecond, line, text, muted, accent, danger;
    private boolean dark, prepared, playWhenReady, looping, muteOn, seeking, rendered, flipX, flipY;
    private boolean seekBusy, started, hidden, barsShown = true, showHidden;
    private ClipDrawable nowProgress;
    private int themeMode, resumeAt, generation, resumeToken, rotation, level, speedAt, ticks;
    private int pendingSeek = -1, pendingMode, paneSide;
    private float scale = 1f, lastX, lastY;
    private SharedPreferences prefs;
    private ArrayAdapter<Row> adapter;
    private LinearLayout titleBar, library, viewer, topBar, controls, transport, tabStrip, imageBar, nowBar;
    private HorizontalScrollView tabScroll;
    private ListView list;
    private FrameLayout stage, scrim;
    private ScrollView pane;
    private TextureView video;
    private Surface videoSurface;
    private ImageView image, cover;
    private WebView svg;
    private TextView title, message, elapsed, total, empty, nowTitle;
    private SeekBar seek;
    private Icon playIcon, muteIcon, noArt, nowPlay;
    private MediaPlayer player;
    private AudioManager audio;
    private AudioFocusRequest focus;

    private final Runnable tick = new Runnable() {
        public void run() {
            if (prepared && !seeking && !seekBusy) showTime(player.getCurrentPosition(), true);
            if (++ticks % 50 == 0 && prepared && player.isPlaying()) saveSession(false);
            handler.postDelayed(this, 100);
        }
    };

    private final Runnable checkVideo = () -> {
        if (prepared && !rendered && videoSurface != null && current != null && current.is("video")
                && viewer.getVisibility() == View.VISIBLE && player.isPlaying()) {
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
        surfaceSecond = dark ? 0xFF1C202B : 0xFFECEFF4;
        line = dark ? 0xFF272C38 : 0xFFD7DCE6;
        text = dark ? 0xFFE7E9F0 : 0xFF171A21;
        muted = dark ? 0xFF8F97AB : 0xFF667085;
        accent = dark ? 0xFF1098AD : 0xFF0B7285;
        danger = dark ? 0xFFF47067 : 0xFFD92D20;
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(surfaceColor);
        if (!dark) getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        looping = prefs.getBoolean("loop", false);
        level = prefs.getInt("level", 100);
        muteOn = prefs.getBoolean("mute", false);
        speedAt = Math.max(0, Math.min(SPEEDS.length - 1, prefs.getInt("speedAt", 2)));
        showHidden = prefs.getBoolean("showHidden", false);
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
        JSONObject saved = loadSession();
        pendingResume = saved;
        selectTab(active);
        boolean external = state != null && state.containsKey("external");
        Intent intent = getIntent();
        boolean opened = state == null && (intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0
                && Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null;
        if (external) {
            Uri uri = Uri.parse(state.getString("external"));
            showExternal(uri, state.getInt("position"), state.getBoolean("playing"));
        } else if (opened) {
            handleIntent(intent);
        } else if (saved != null) {
            resume(saved, state != null && state.getBoolean("playing"));
        }
        if (state != null && state.getBoolean("drawer")) openPane(Gravity.LEFT);
    }

    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putBoolean("drawer", pane != null && paneSide == Gravity.LEFT);
        out.putBoolean("playing", prepared && player.isPlaying());
        if (current != null && playingTab == null) {
            out.putString("external", current.uri.toString());
            out.putInt("position", position());
        }
    }

    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (resolveDark(c) != dark) {
            saveSession(true);
            recreate();
        }
    }

    private boolean resolveDark(Configuration c) {
        if (themeMode != 0) return themeMode == 2;
        return (c.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        setIntent(i);
        handleIntent(i);
    }

    protected void onStart() {
        super.onStart();
        hidden = false;
    }

    protected void onStop() {
        super.onStop();
        hidden = true;
        saveSession(true);
    }

    protected void onDestroy() {
        unregisterReceiver(noisy);
        release();
        handler.removeCallbacksAndMessages(null);
        stopService(new Intent(this, PlaybackService.class));
        PlaybackService.control = null;
        io.shutdown();
        disk.shutdown();
        super.onDestroy();
    }

    public void onBackPressed() {
        if (pane != null) closePane();
        else if (viewer.getVisibility() == View.VISIBLE) leaveViewer();
        else super.onBackPressed();
    }

    private void handleIntent(Intent i) {
        if (!Intent.ACTION_VIEW.equals(i.getAction()) || i.getData() == null) return;
        closePane();
        showExternal(i.getData(), 0, true);
    }

    private void showExternal(Uri uri, int position, boolean autoplay) {
        final int token = ++resumeToken;
        pendingResume = null;
        io.execute(() -> {
            Node node = describe(uri);
            handler.post(() -> {
                if (isDestroyed() || token != resumeToken) return;
                show(null, Collections.singletonList(node), node, position, autoplay, true);
            });
        });
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(bg);
        LinearLayout main = column();

        titleBar = new LinearLayout(this);
        titleBar.setGravity(Gravity.CENTER_VERTICAL);
        titleBar.setBackgroundColor(Color.BLACK);
        titleBar.setPadding(dp(16), 0, dp(16), 0);
        TextView brand = plain("Media Player", 15, Color.WHITE);
        brand.setTypeface(null, Typeface.BOLD);
        titleBar.addView(brand, weighted());
        titleBar.addView(plain("v" + Version.NAME, 12, 0xFF9AA3B2));
        main.addView(titleBar, new LinearLayout.LayoutParams(-1, dp(42)));

        FrameLayout screens = new FrameLayout(this);
        main.addView(screens, new LinearLayout.LayoutParams(-1, 0, 1));
        buildLibrary();
        buildViewer();
        screens.addView(library);
        screens.addView(viewer);
        root.addView(main);

        scrim = new FrameLayout(this);
        scrim.setBackgroundColor(0x66000000);
        scrim.setVisibility(View.GONE);
        scrim.setOnClickListener(v -> closePane());
        root.addView(scrim);
        setContentView(root);
    }

    private LinearLayout toolbar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(surfaceColor);
        bar.setPadding(dp(4), dp(4), dp(4), dp(4));
        return bar;
    }

    private LinearLayout.LayoutParams tool() {
        return new LinearLayout.LayoutParams(0, dp(44), 1);
    }

    private void buildLibrary() {
        library = column();
        LinearLayout tools = toolbar();
        tools.addView(button("panelLeft", "Open files panel", v -> openPane(Gravity.LEFT)), tool());
        tools.addView(button("file", "Open files", v -> pick(OPEN_FILES)), tool());
        tools.addView(button("folder", "Open folder", v -> pick(OPEN_FOLDER)), tool());
        tools.addView(button("panelRight", "Open actions panel", v -> openPane(Gravity.RIGHT)), tool());
        library.addView(tools);

        tabScroll = new HorizontalScrollView(this);
        tabScroll.setBackgroundColor(surfaceColor);
        tabScroll.setHorizontalScrollBarEnabled(false);
        tabScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        tabStrip = new LinearLayout(this);
        tabStrip.setGravity(Gravity.BOTTOM);
        tabStrip.setPadding(dp(12), dp(6), dp(8), 0);
        tabScroll.addView(tabStrip);
        library.addView(tabScroll);
        library.addView(divider());

        adapter = new ArrayAdapter<Row>(this, 0, rows) {
            public View getView(int at, View old, ViewGroup parent) {
                return rowView(getItem(at));
            }
        };
        list = new ListView(this);
        list.setDivider(null);
        list.setAdapter(adapter);
        list.setOnScrollListener(new AbsListView.OnScrollListener() {
            public void onScrollStateChanged(AbsListView view, int state) {
                if (state == SCROLL_STATE_IDLE) active.scroll = view.getFirstVisiblePosition();
            }
            public void onScroll(AbsListView view, int first, int visible, int count) {}
        });
        list.setOnItemClickListener((p, v, at, id) -> tapped(rows.get(at)));
        list.setOnItemLongClickListener((p, v, at, id) -> {
            Row row = rows.get(at);
            if (row.node == null || row.depth > 0) return false;
            confirm("Remove from tab", "Remove " + row.node.name + " from this tab? Nothing is deleted.", "Remove", () -> {
                if (playingTab == active && within(row.node, current)) stop();
                active.roots.remove(row.node);
                if (active.roots.isEmpty()) number(active);
                changed();
            });
            return true;
        });
        empty = plain("Open files or a folder", 14, muted);
        empty.setGravity(Gravity.CENTER);
        library.addView(empty, new LinearLayout.LayoutParams(-1, 0, 1));
        library.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        list.setEmptyView(empty);

        nowBar = toolbar();
        nowProgress = new ClipDrawable(new ColorDrawable((accent & 0x00FFFFFF) | 0x40000000),
                Gravity.LEFT, ClipDrawable.HORIZONTAL);
        nowBar.setBackground(new LayerDrawable(new Drawable[]{new ColorDrawable(surfaceSecond), nowProgress}));
        nowTitle = plain("", 14, text);
        nowTitle.setSingleLine();
        nowTitle.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        nowTitle.setPadding(dp(12), dp(12), dp(8), dp(12));
        nowTitle.setOnClickListener(v -> reveal());
        nowPlay = button("play", "Play or pause", v -> toggle());
        nowBar.addView(nowTitle, weighted());
        nowBar.addView(nowPlay, square(44));
        nowBar.addView(button("close", "Stop", v -> stop()), square(44));
        nowBar.setVisibility(View.GONE);
        library.addView(nowBar);
    }

    private void buildViewer() {
        viewer = column();
        viewer.setBackgroundColor(bg);
        viewer.setClickable(true);
        viewer.setVisibility(View.GONE);
        topBar = toolbar();
        topBar.addView(button("panelLeft", "Open files panel", v -> openPane(Gravity.LEFT)), square(44));
        topBar.addView(button("back", "Back to list", v -> leaveViewer()), square(44));
        title = plain("", 15, text);
        title.setSingleLine();
        title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        title.setPadding(dp(8), 0, dp(8), 0);
        topBar.addView(title, weighted());
        topBar.addView(button("panelRight", "Open actions panel", v -> openPane(Gravity.RIGHT)), square(44));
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
        message = plain("", 15, 0xFFE7E9F0);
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
                setBars(!barsShown);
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
        buildControls();
        viewer.addView(controls);
    }

    private void buildControls() {
        controls = column();
        controls.setBackgroundColor(surfaceColor);
        controls.addView(divider());
        transport = column();
        transport.setPadding(dp(12), dp(14), dp(12), dp(8));
        LinearLayout timeline = new LinearLayout(this);
        timeline.setGravity(Gravity.CENTER_VERTICAL);
        elapsed = plain("", 12, muted);
        total = plain("", 12, muted);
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
        buttons.addView(button("prev", "Previous", v -> step(-1)), square(56));
        playIcon = new Icon(this, "play", Color.WHITE);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(accent);
        playIcon.setBackground(circle);
        playIcon.setContentDescription("Play or pause");
        playIcon.setOnClickListener(v -> toggle());
        LinearLayout.LayoutParams middle = square(60);
        middle.setMargins(dp(20), 0, dp(20), 0);
        buttons.addView(playIcon, middle);
        buttons.addView(button("next", "Next", v -> step(1)), square(56));
        transport.addView(buttons);

        LinearLayout sound = new LinearLayout(this);
        sound.setGravity(Gravity.CENTER_VERTICAL);
        muteIcon = button(muteOn ? "mute" : "volume", "Mute", v -> {
            muteOn = !muteOn;
            applyVolume();
        });
        SeekBar volume = slider(100, level);
        TextView percent = plain(level + "%", 12, muted);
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
        imageBar.setPadding(0, dp(6), 0, dp(6));
        imageBar.addView(button("prev", "Previous", v -> step(-1)), new LinearLayout.LayoutParams(0, dp(52), 1));
        imageBar.addView(button("next", "Next", v -> step(1)), new LinearLayout.LayoutParams(0, dp(52), 1));
        controls.addView(imageBar);
    }

    private View rowView(Row row) {
        LinearLayout view = new LinearLayout(this);
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setMinimumHeight(dp(48));
        view.setPadding(dp(12) + dp(20) * Math.min(row.depth, 8), dp(2), dp(12), dp(2));
        if (row.node == null) {
            TextView note = plain(row.note, 13, muted);
            note.setPadding(dp(24), dp(8), 0, dp(8));
            view.addView(note, weighted());
            return view;
        }
        Node node = row.node;
        Icon arrow = new Icon(this, node.folder ? node.expanded ? "expand" : "collapse" : "none", muted);
        arrow.size = 16;
        view.addView(arrow, square(24));
        Icon kind = new Icon(this, node.kind(), node.folder ? accent : tint(node));
        view.addView(kind, square(36));
        boolean playing = current != null && playingTab == active && current.uri.equals(node.uri);
        TextView name = plain(node.name, 15, playing ? accent : text);
        if (playing) name.setTypeface(null, Typeface.BOLD);
        name.setSingleLine();
        name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        name.setPadding(dp(8), 0, 0, 0);
        view.addView(name, weighted());
        return view;
    }

    private void tapped(Row row) {
        Node node = row.node;
        if (node == null) return;
        if (!node.folder) {
            resumeToken++;
            pendingResume = null;
            show(active, row.siblings, node, 0, true, true);
            return;
        }
        node.expanded = !node.expanded;
        if (node.expanded && (node.children == null || node.failed)) load(node, null);
        changed();
    }

    private void rebuild() {
        rows.clear();
        flatten(active.roots, 0);
        adapter.notifyDataSetChanged();
    }

    private void flatten(List<Node> nodes, int depth) {
        for (Node node : nodes) {
            if (concealed(node)) continue;
            rows.add(new Row(node, nodes, depth, null));
            if (!node.folder || !node.expanded) continue;
            if (node.loading) rows.add(new Row(null, null, depth + 1, "Loading…"));
            else if (node.failed) rows.add(new Row(null, null, depth + 1, "Couldn’t read this folder. Tap it twice to retry"));
            else if (node.children != null) {
                if (node.children.stream().allMatch(this::concealed)) rows.add(new Row(null, null, depth + 1, "No media or folders"));
                else flatten(node.children, depth + 1);
            }
        }
    }

    private boolean concealed(Node node) {
        return !showHidden && node.tree != null && !node.uri.equals(node.tree) && node.name.startsWith(".");
    }

    private void number(Tab tab) {
        Set<Integer> used = new HashSet<>();
        for (Tab other : tabs) if (other != tab && other.roots.isEmpty()) used.add(other.number);
        int n = 1;
        while (used.contains(n)) n++;
        tab.number = n;
    }

    private void changed() {
        rebuild();
        renderTabs();
        saveSession(false);
    }

    private void selectTab(Tab tab) {
        active = tab;
        for (Node node : tab.roots) reopen(node);
        rebuild();
        list.setSelection(tab.scroll);
        renderTabs();
        saveSession(false);
    }

    private void reopen(Node node) {
        if (node.folder && node.expanded && node.children == null && !node.loading) load(node, null);
    }

    private Tab newTab() {
        Tab tab = new Tab();
        number(tab);
        tabs.add(tab);
        return tab;
    }

    private void closeTab(Tab tab) {
        if (tab == playingTab) stop();
        int at = tabs.indexOf(tab);
        tabs.remove(tab);
        if (!tab.roots.isEmpty()) {
            history.add(0, tab);
            while (history.size() > HISTORY_LIMIT) history.remove(history.size() - 1);
        }
        if (tabs.isEmpty()) newTab();
        if (tab == active) {
            active = null;
            selectTab(tabs.get(Math.min(at, tabs.size() - 1)));
        } else {
            renderTabs();
            saveSession(false);
        }
    }

    private void restoreTab(Tab tab) {
        history.remove(tab);
        if (active.roots.isEmpty()) tabs.set(tabs.indexOf(active), tab);
        else tabs.add(tab);
        active = null;
        selectTab(tab);
    }

    private void renderTabs() {
        tabStrip.removeAllViews();
        View selected = null;
        float r = dp(10);
        float[] corners = {r, r, r, r, 0, 0, 0, 0};
        for (Tab tab : tabs) {
            LinearLayout view = new LinearLayout(this);
            view.setGravity(Gravity.CENTER_VERTICAL);
            view.setPadding(dp(12), dp(8), dp(6), dp(8));
            GradientDrawable fill = new GradientDrawable();
            fill.setColor(tab == active ? bg : 0);
            fill.setCornerRadii(corners);
            GradientDrawable mask = new GradientDrawable();
            mask.setColor(Color.WHITE);
            mask.setCornerRadii(corners);
            view.setBackground(new RippleDrawable(ColorStateList.valueOf(rippleColor()), fill, mask));
            TextView dot = plain(tab == playingTab && current != null ? "●" : "", 11, accent);
            dot.setPadding(0, 0, tab == playingTab && current != null ? dp(6) : 0, 0);
            TextView label = plain(tab.title(), 13, tab == active ? text : muted);
            label.setTypeface(null, tab == active ? Typeface.BOLD : Typeface.NORMAL);
            label.setSingleLine();
            label.setMaxWidth(dp(150));
            label.setEllipsize(TextUtils.TruncateAt.END);
            Icon close = button("close", "Close " + tab.title(), v -> closeTab(tab));
            close.setBackground(null);
            close.tint(muted);
            close.size = 14;
            view.addView(dot);
            view.addView(label);
            view.addView(close, square(28));
            view.setOnClickListener(v -> { if (tab != active) selectTab(tab); });
            LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(-2, -2);
            place.setMargins(0, 0, dp(4), 0);
            tabStrip.addView(view, place);
            if (tab == active) selected = view;
        }
        Icon plus = button("plus", "New tab", v -> selectTab(newTab()));
        plus.tint(muted);
        plus.size = 20;
        tabStrip.addView(plus, square(36));
        final View target = selected;
        if (target != null) tabScroll.post(() -> tabScroll.smoothScrollTo(
                Math.max(0, target.getLeft() - (tabScroll.getWidth() - target.getWidth()) / 2), 0));
    }

    private void pick(int request) {
        closePane();
        if (request == OPEN_FILES) {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"video/*", "audio/*", "image/*"});
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            startActivityForResult(i, request);
        } else {
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), request);
        }
    }

    protected void onActivityResult(int request, int result, Intent data) {
        if (result != RESULT_OK || data == null) return;
        final Tab target = active;
        final List<Uri> uris = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) uris.add(clip.getItemAt(i).getUri());
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        for (Uri uri : uris) persist(uri);
        if (uris.isEmpty()) return;
        io.execute(() -> {
            List<Node> found = new ArrayList<>();
            for (Uri uri : uris) found.add(request == OPEN_FILES ? describe(uri) : folder(uri));
            handler.post(() -> {
                if (!isDestroyed()) add(target, found, request);
            });
        });
    }

    private void add(Tab target, List<Node> found, int request) {
        Tab tab = tabs.contains(target) ? target : active;
        if (request == OPEN_FOLDER && !tab.roots.isEmpty()) tab = newTab();
        Node added = null;
        for (Node node : found) {
            boolean known = false;
            for (Node root : tab.roots) if (root.uri.equals(node.uri)) known = true;
            if (known) continue;
            tab.roots.add(node);
            added = node;
            if (node.folder) {
                node.expanded = true;
                load(node, null);
            }
        }
        Library.sort(tab.roots, order());
        selectTab(tab);
        if (request == OPEN_FILES && found.size() == 1 && added != null) {
            resumeToken++;
            pendingResume = null;
            show(tab, tab.roots, added, 0, true, true);
        }
    }

    private Node describe(Uri uri) {
        String name = "Media", type = null;
        try {
            type = getContentResolver().getType(uri);
            try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst() && c.getString(0) != null) name = c.getString(0);
            }
        } catch (Exception ignored) {}
        return new Node(uri, null, name, type == null ? "video/*" : type, false);
    }

    private Node folder(Uri tree) {
        String name = "Folder";
        try {
            Uri self = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
            try (Cursor c = getContentResolver().query(self,
                    new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst() && c.getString(0) != null) name = c.getString(0);
            }
        } catch (Exception ignored) {}
        return new Node(tree, tree, name, DocumentsContract.Document.MIME_TYPE_DIR, true);
    }

    private void load(Node node, Runnable done) {
        node.loading = true;
        node.failed = false;
        final Comparator<Node> order = order();
        io.execute(() -> {
            List<Node> found = new ArrayList<>();
            boolean ok = false;
            try {
                String id = node.uri.equals(node.tree) ? DocumentsContract.getTreeDocumentId(node.tree)
                        : DocumentsContract.getDocumentId(node.uri);
                Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(node.tree, id);
                String[] columns = {DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE};
                try (Cursor c = getContentResolver().query(children, columns, null, null, null)) {
                    ok = c != null;
                    while (c != null && c.moveToNext()) {
                        String name = c.getString(1), type = c.getString(2);
                        if (name == null || type == null) continue;
                        boolean dir = DocumentsContract.Document.MIME_TYPE_DIR.equals(type);
                        if (dir || type.startsWith("video/") || type.startsWith("audio/") || type.startsWith("image/")) {
                            found.add(new Node(DocumentsContract.buildDocumentUriUsingTree(node.tree, c.getString(0)),
                                    node.tree, name, type, dir));
                        }
                    }
                }
            } catch (Exception e) {
                ok = false;
            }
            found.sort(order);
            final boolean success = ok;
            handler.post(() -> {
                if (isDestroyed()) return;
                node.loading = false;
                node.failed = !success;
                node.children = success ? found : null;
                if (success) {
                    applyOpen(node);
                    Library.sort(node.children, order());
                }
                rebuild();
                if (done != null) done.run();
            });
        });
    }

    private void applyOpen(Node parent) {
        if (parent.pendingOpen == null) return;
        for (int i = 0; i < parent.pendingOpen.length(); i++) {
            JSONObject saved = parent.pendingOpen.optJSONObject(i);
            if (saved == null) continue;
            for (Node child : parent.children) {
                if (!child.folder || !child.uri.toString().equals(saved.optString("uri"))) continue;
                child.expanded = true;
                child.pendingOpen = saved.optJSONArray("open");
                load(child, null);
            }
        }
        parent.pendingOpen = null;
    }

    private List<Node> pathTo(List<Node> nodes, Node wanted) {
        for (Node node : nodes) {
            if (node == wanted) return new ArrayList<>();
            if (node.children == null) continue;
            List<Node> below = pathTo(node.children, wanted);
            if (below != null) {
                below.add(0, node);
                return below;
            }
        }
        return null;
    }

    private boolean within(Node root, Node wanted) {
        return wanted != null && pathTo(Collections.singletonList(root), wanted) != null;
    }

    private JSONObject snapshot() throws JSONException {
        JSONObject o = new JSONObject();
        JSONArray open = new JSONArray(), closed = new JSONArray();
        for (Tab tab : tabs) open.put(tab.toJson());
        for (Tab tab : history) closed.put(tab.toJson());
        o.put("tabs", open);
        o.put("history", closed);
        o.put("active", tabs.indexOf(active));
        if (pendingResume != null) {
            o.put("playing", pendingResume);
        } else if (current != null && playingTab != null) {
            JSONObject playing = new JSONObject();
            playing.put("tab", tabs.indexOf(playingTab));
            playing.put("uri", current.uri.toString());
            playing.put("position", position());
            playing.put("viewer", viewer.getVisibility() == View.VISIBLE);
            JSONArray path = new JSONArray();
            List<Node> folders = pathTo(playingTab.roots, current);
            if (folders != null) for (Node node : folders) path.put(node.uri.toString());
            playing.put("path", path);
            o.put("playing", playing);
        }
        return o;
    }

    private File sessionFile() {
        return new File(getFilesDir(), "session.json");
    }

    private void saveSession(boolean wait) {
        if (disk.isShutdown() || tabs.isEmpty()) return;
        try {
            final String value = snapshot().toString();
            final File file = sessionFile();
            Future<?> task = disk.submit(() -> Library.write(file, value));
            if (wait) task.get();
        } catch (Exception ignored) {}
    }

    private JSONObject loadSession() {
        JSONObject playing = null;
        try {
            String raw = Library.read(sessionFile());
            if (!raw.isEmpty()) {
                JSONObject o = new JSONObject(raw);
                readTabs(o.getJSONArray("tabs"), tabs);
                readTabs(o.getJSONArray("history"), history);
                int at = o.optInt("active");
                if (at >= 0 && at < tabs.size()) active = tabs.get(at);
                playing = o.optJSONObject("playing");
            }
        } catch (Exception e) {
            sessionFile().renameTo(new File(getFilesDir(), "session.bad"));
            tabs.clear();
            history.clear();
        }
        if (tabs.isEmpty()) newTab();
        if (active == null) active = tabs.get(0);
        for (Tab tab : tabs) if (tab.roots.isEmpty() && tab.number == 0) number(tab);
        return playing;
    }

    private void readTabs(JSONArray from, List<Tab> into) throws JSONException {
        for (int i = 0; i < from.length(); i++) into.add(Tab.fromJson(from.getJSONObject(i)));
    }

    private void resume(JSONObject playing, boolean autoplay) {
        int at = playing.optInt("tab", -1);
        if (at < 0 || at >= tabs.size()) return;
        pendingResume = playing;
        resumeStep(tabs.get(at), tabs.get(at).roots, playing, 0, ++resumeToken, autoplay);
    }

    private void resumeStep(Tab tab, List<Node> nodes, JSONObject playing, int depth, int token, boolean autoplay) {
        if (token != resumeToken || !tabs.contains(tab)) return;
        JSONArray path = playing.optJSONArray("path");
        boolean last = path == null || depth >= path.length();
        String wanted = last ? playing.optString("uri") : path.optString(depth);
        for (Node node : nodes) {
            if (!node.uri.toString().equals(wanted)) continue;
            if (last) {
                pendingResume = null;
                show(tab, nodes, node, playing.optInt("position"), autoplay, playing.optBoolean("viewer"));
            } else {
                Runnable next = () -> {
                    if (node.children != null) resumeStep(tab, node.children, playing, depth + 1, token, autoplay);
                };
                if (node.loading) handler.postDelayed(() -> resumeStep(tab, nodes, playing, depth, token, autoplay), 100);
                else if (node.children == null) load(node, next);
                else next.run();
            }
            return;
        }
        pendingResume = null;
    }

    private boolean viewable(Node node) {
        return !node.folder && !concealed(node) && !(node.is("image") && (hidden || viewer.getVisibility() != View.VISIBLE));
    }

    private void step(int by) {
        if (current == null || siblings == null) return;
        int from = siblings.indexOf(current);
        if (from < 0) return;
        for (int i = 1; i < siblings.size(); i++) {
            Node next = siblings.get(Math.floorMod(from + by * i, siblings.size()));
            if (!viewable(next)) continue;
            show(playingTab, siblings, next, 0, true, viewer.getVisibility() == View.VISIBLE);
            return;
        }
    }

    private void advance() {
        int from = siblings == null ? -1 : siblings.indexOf(current);
        for (int i = from + 1; from >= 0 && i < siblings.size(); i++) {
            Node next = siblings.get(i);
            if (!viewable(next)) continue;
            show(playingTab, siblings, next, 0, true, viewer.getVisibility() == View.VISIBLE);
            return;
        }
        pause();
    }

    private void show(Tab tab, List<Node> folder, Node node, int position, boolean autoplay, boolean open) {
        release();
        playingTab = tab;
        siblings = folder;
        current = node;
        resumeAt = position;
        playWhenReady = autoplay;
        title.setText(node.name);
        nowTitle.setText(node.name);
        message.setText("");
        rotation = 0;
        flipX = flipY = false;
        scale = 1f;
        image.setImageDrawable(null);
        image.setTranslationX(0);
        image.setTranslationY(0);
        zoom(1f);
        boolean picture = node.is("image"), vector = node.type.startsWith("image/svg");
        image.setVisibility(picture && !vector ? View.VISIBLE : View.GONE);
        svg.loadUrl("about:blank");
        svg.setVisibility(vector ? View.VISIBLE : View.GONE);
        video.setVisibility(node.is("video") ? View.VISIBLE : View.GONE);
        transport.setVisibility(picture ? View.GONE : View.VISIBLE);
        int pictures = 0;
        for (Node other : folder) if (!other.folder && !concealed(other)) pictures++;
        imageBar.setVisibility(picture && pictures > 1 ? View.VISIBLE : View.GONE);
        cover.setImageDrawable(null);
        cover.setVisibility(View.GONE);
        noArt.setVisibility(node.is("audio") ? View.VISIBLE : View.GONE);
        if (open) reveal();
        else leave();
        if (picture) endNotification();
        if (vector) loadSvg(node);
        else if (picture) loadImage(node);
        else {
            if (node.is("audio")) loadCover(node);
            prepare(node);
        }
        rebuild();
        renderTabs();
        saveSession(false);
    }

    private void reveal() {
        if (current == null) return;
        viewer.setVisibility(View.VISIBLE);
        nowBar.setVisibility(View.GONE);
        setBars(true);
    }

    private void leave() {
        viewer.setVisibility(View.GONE);
        setBars(true);
        nowBar.setVisibility(current != null && !current.is("image") ? View.VISIBLE : View.GONE);
    }

    private void leaveViewer() {
        closePane();
        if (current == null || current.is("image") || playingTab == null) {
            stop();
            return;
        }
        leave();
        saveSession(false);
    }

    private void stop() {
        resumeToken++;
        pendingResume = null;
        release();
        endNotification();
        current = null;
        siblings = null;
        playingTab = null;
        image.setImageDrawable(null);
        svg.loadUrl("about:blank");
        closePane();
        leave();
        rebuild();
        renderTabs();
        saveSession(false);
    }

    private void endNotification() {
        stopService(new Intent(this, PlaybackService.class));
        started = false;
    }

    private void setBars(boolean on) {
        barsShown = on;
        int visible = on ? View.VISIBLE : View.GONE;
        titleBar.setVisibility(visible);
        topBar.setVisibility(visible);
        controls.setVisibility(visible);
    }

    private void loadImage(Node item) {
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

    private void loadSvg(Node item) {
        final int wanted = generation;
        io.execute(() -> {
            String encoded = null;
            try (InputStream in = getContentResolver().openInputStream(item.uri)) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                for (int n; (n = in.read(buffer)) > 0; ) {
                    out.write(buffer, 0, n);
                    if (out.size() > 5 * 1024 * 1024) throw new IOException();
                }
                encoded = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
            } catch (Exception | OutOfMemoryError ignored) {}
            final String data = encoded;
            handler.post(() -> {
                if (wanted != generation) return;
                if (data == null) message.setText("This image can’t be opened");
                else svg.loadData(data, "image/svg+xml", "base64");
            });
        });
    }

    private void loadCover(Node item) {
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

    private AudioAttributes attributes() {
        return new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build();
    }

    private void prepare(Node item) {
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
            player.setOnCompletionListener(p -> advance());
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
        endNotification();
        cover.setVisibility(View.GONE);
        noArt.setVisibility(View.GONE);
        message.setText(reason);
        if (viewer.getVisibility() != View.VISIBLE) toast(reason);
    }

    private void toggle() {
        if (prepared && player.isPlaying()) pause();
        else if (player == null && current != null && !current.is("image")) {
            show(playingTab, siblings, current, 0, true, viewer.getVisibility() == View.VISIBLE);
        } else play();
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
        setPlayIcons("pause");
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        handler.removeCallbacks(checkVideo);
        handler.postDelayed(checkVideo, 3000);
        publish();
    }

    private void pause() {
        playWhenReady = false;
        setPlayIcons("play");
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (prepared) {
            if (player.isPlaying()) player.pause();
            publish();
            saveSession(false);
        }
    }

    private void setPlayIcons(String name) {
        if (playIcon != null) playIcon.set(name);
        if (nowPlay != null) nowPlay.set(name);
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
        setPlayIcons("play");
        if (nowProgress != null) nowProgress.setLevel(0);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private int position() {
        return prepared ? player.getCurrentPosition() : resumeAt;
    }

    private void publish() {
        if (!prepared || !started) return;
        PlaybackService.update(this, current.name, player.isPlaying(), player.getCurrentPosition(),
                player.getDuration(), SPEEDS[speedAt]);
    }

    private void applySpeed() {
        try {
            player.setPlaybackParams(player.getPlaybackParams().setSpeed(SPEEDS[speedAt]));
        } catch (Exception e) {
            toast("This speed isn’t supported");
        }
    }

    private void applyVolume() {
        float v = muteOn ? 0 : (level / 100f) * (level / 100f);
        if (player != null) player.setVolume(v, v);
        muteIcon.set(muteOn || level == 0 ? "mute" : "volume");
        prefs.edit().putInt("level", level).putBoolean("mute", muteOn).apply();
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

    private void showTime(int ms, boolean moveThumb) {
        int length = player.getDuration();
        if (moveThumb) seek.setProgress(ms);
        nowProgress.setLevel(length > 0 ? (int) (Math.min(ms, length) * 10000L / length) : 0);
        elapsed.setText(clock(ms, length));
        total.setText(clock(length, length));
    }

    private String clock(int ms, int length) {
        ms = Math.max(0, ms);
        int s = ms / 1000;
        if (length < 60000) return String.format(Locale.US, "0:%02d.%d", s, ms / 100 % 10);
        return s >= 3600 ? String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
                : String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    public void onSurfaceTextureAvailable(SurfaceTexture texture, int w, int h) {
        videoSurface = new Surface(texture);
        if (player == null || current == null || !current.is("video")) return;
        player.setSurface(videoSurface);
        transform();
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

    private void turn(int degrees) {
        rotation = (rotation + degrees) % 360;
        scale = 1f;
        transform();
    }

    private void openPane(int side) {
        boolean fresh = pane == null || paneSide != side;
        int y = fresh ? 0 : pane.getScrollY();
        scrim.removeAllViews();
        paneSide = side;
        pane = new ScrollView(this);
        pane.setOverScrollMode(View.OVER_SCROLL_NEVER);
        pane.setBackgroundColor(surfaceColor);
        pane.setClickable(true);
        LinearLayout body = column();
        body.setPadding(dp(20), dp(16), dp(20), dp(24));
        pane.addView(body);
        if (side == Gravity.LEFT) appPane(body);
        else if (viewer.getVisibility() == View.VISIBLE && current != null) filePane(body);
        else tabPane(body);
        scrim.addView(pane, new FrameLayout.LayoutParams(dp(300), -1, side));
        scrim.setVisibility(View.VISIBLE);
        if (fresh) {
            pane.setTranslationX(side == Gravity.LEFT ? -dp(300) : dp(300));
            pane.animate().translationX(0).setDuration(200).start();
        } else {
            final ScrollView now = pane;
            now.post(() -> now.scrollTo(0, y));
        }
    }

    private void closePane() {
        if (pane == null) return;
        final ScrollView closing = pane;
        pane = null;
        closing.animate().translationX(paneSide == Gravity.LEFT ? -dp(300) : dp(300)).setDuration(180)
                .withEndAction(() -> {
                    scrim.removeView(closing);
                    if (pane == null) scrim.setVisibility(View.GONE);
                }).start();
    }

    private void header(LinearLayout body, String name, String detail) {
        TextView t = plain(name, 16, text);
        t.setTypeface(null, Typeface.BOLD);
        t.setSingleLine();
        t.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        body.addView(t);
        TextView d = plain(detail, 12, muted);
        d.setPadding(0, dp(2), 0, dp(10));
        body.addView(d);
    }

    private void section(LinearLayout body, String name) {
        TextView t = plain(name, 11, muted);
        t.setTypeface(null, Typeface.BOLD);
        t.setLetterSpacing(0.08f);
        t.setPadding(0, dp(22), 0, dp(6));
        body.addView(t);
    }

    private LinearLayout entry(LinearLayout body, String name, String value, int color, Runnable action) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(48));
        row.setBackground(ripple());
        TextView t = plain(name, 15, color);
        t.setSingleLine();
        t.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        row.addView(t, weighted());
        if (value != null) row.addView(plain(value, 13, muted));
        row.setOnClickListener(v -> action.run());
        body.addView(row);
        return row;
    }

    private void choice(LinearLayout body, String name, String[] names, int selected, java.util.function.IntConsumer picked) {
        TextView heading = plain(name, 15, text);
        heading.setPadding(0, dp(16), 0, dp(4));
        body.addView(heading);
        body.addView(new Steps(this, names, selected, accent, line, text, muted, picked), new LinearLayout.LayoutParams(-1, dp(58)));
    }

    private void appPane(LinearLayout body) {
        header(body, active.title(), tabs.size() == 1 ? "1 tab open" : tabs.size() + " tabs open");
        section(body, "FILE");
        entry(body, "New tab", null, text, () -> {
            closePane();
            if (viewer.getVisibility() == View.VISIBLE) leaveViewer();
            selectTab(newTab());
        });
        entry(body, "Open files", null, text, () -> pick(OPEN_FILES));
        entry(body, "Open folder", null, text, () -> pick(OPEN_FOLDER));
        section(body, "HISTORY");
        if (history.isEmpty()) {
            TextView none = plain("Closed tabs will appear here", 13, muted);
            none.setPadding(0, dp(2), 0, dp(6));
            body.addView(none);
        }
        for (Tab tab : history) entry(body, tab.title(), null, text, () -> {
            closePane();
            if (viewer.getVisibility() == View.VISIBLE) leaveViewer();
            restoreTab(tab);
        });
        if (!history.isEmpty()) entry(body, "Clear history", null, danger, () ->
                confirm("Clear history", "Remove all closed tabs from this list? Open tabs and files are not affected.", "Clear", () -> {
                    history.clear();
                    saveSession(false);
                    if (pane != null) openPane(Gravity.LEFT);
                }));
        section(body, "SETTINGS");
        choice(body, "Theme", new String[]{"System", "Day", "Night"}, themeMode, at -> {
            themeMode = at;
            prefs.edit().putInt("themeMode", at).apply();
            if (resolveDark(getResources().getConfiguration()) != dark) {
                saveSession(true);
                recreate();
            }
        });
        choice(body, "Sort", new String[]{"Name A–Z", "Name Z–A", "Type"}, prefs.getInt("sort", 0), at -> {
            prefs.edit().putInt("sort", at).apply();
            for (Tab tab : tabs) Library.sort(tab.roots, order());
            if (playingTab == null && siblings != null && siblings.size() > 1) siblings.sort(order());
            changed();
        });
        entry(body, "Hidden files", showHidden ? "On" : "Off", text, () -> {
            showHidden = !showHidden;
            prefs.edit().putBoolean("showHidden", showHidden).apply();
            rebuild();
            openPane(Gravity.LEFT);
        });
    }

    private void tabPane(LinearLayout body) {
        header(body, active.title(), active.roots.size() == 1 ? "1 item" : active.roots.size() + " items");
        section(body, "TAB");
        entry(body, "Add files", null, text, () -> pick(OPEN_FILES));
        entry(body, "Add folder", null, text, () -> pick(ADD_FOLDER));
        entry(body, "Refresh folders", null, text, () -> {
            closePane();
            refresh(active.roots);
            rebuild();
        });
        entry(body, "Collapse all", null, text, () -> {
            closePane();
            collapse(active.roots);
            changed();
        });
        entry(body, "Close tab", null, danger, () -> {
            closePane();
            closeTab(active);
        });
    }

    private void refresh(List<Node> nodes) {
        for (Node node : nodes) {
            if (!node.folder || node.loading) continue;
            if (node.children != null) {
                try {
                    node.pendingOpen = node.openChildren();
                } catch (JSONException ignored) {}
            }
            if (!node.expanded) {
                node.children = null;
                continue;
            }
            load(node, () -> relink(node));
        }
    }

    private void relink(Node folder) {
        if (current == null || folder.children == null || siblings == null) return;
        for (Node child : folder.children) {
            if (child.uri.equals(current.uri)) {
                current = child;
                siblings = folder.children;
                return;
            }
        }
    }

    private void collapse(List<Node> nodes) {
        for (Node node : nodes) {
            node.expanded = false;
            node.pendingOpen = null;
            if (node.children != null) collapse(node.children);
        }
    }

    private void filePane(LinearLayout body) {
        Node item = current;
        header(body, item.name, item.type);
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

    private void info(Node item) {
        final String length = prepared ? clock(player.getDuration(), player.getDuration()) : null;
        final int w = prepared ? player.getVideoWidth() : 0, h = prepared ? player.getVideoHeight() : 0;
        io.execute(() -> {
            StringBuilder out = new StringBuilder(item.name + "\n\nType: " + item.type);
            try (Cursor c = getContentResolver().query(item.uri, new String[]{OpenableColumns.SIZE}, null, null, null)) {
                if (c != null && c.moveToFirst() && !c.isNull(0)) {
                    out.append("\nSize: ").append(android.text.format.Formatter.formatFileSize(this, c.getLong(0)));
                }
            } catch (Exception ignored) {}
            if (item.is("image") && !item.type.startsWith("image/svg")) {
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                try (InputStream in = getContentResolver().openInputStream(item.uri)) {
                    BitmapFactory.decodeStream(in, null, bounds);
                } catch (Exception ignored) {}
                if (bounds.outWidth > 0) out.append("\nResolution: ").append(bounds.outWidth).append(" × ").append(bounds.outHeight);
            }
            if (length != null) out.append("\nDuration: ").append(length);
            if (w > 0) out.append("\nResolution: ").append(w).append(" × ").append(h);
            handler.post(() -> {
                if (!isDestroyed()) new AlertDialog.Builder(this).setTitle("File info").setMessage(out).setPositiveButton("OK", null).show();
            });
        });
    }

    private void confirm(String heading, String body, String action, Runnable run) {
        new AlertDialog.Builder(this)
                .setTitle(heading)
                .setMessage(body)
                .setPositiveButton(action, (d, w) -> run.run())
                .setNegativeButton("Cancel", null)
                .show();
    }

    private Comparator<Node> order() {
        return Library.order(prefs.getInt("sort", 0));
    }

    private void persist(Uri uri) {
        try {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) {}
    }

    private int tint(Node item) {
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

    private void toast(String value) {
        Toast.makeText(this, value, Toast.LENGTH_SHORT).show();
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private int rippleColor() { return (text & 0x00FFFFFF) | 0x1E000000; }

    private Drawable ripple() {
        return new RippleDrawable(ColorStateList.valueOf(rippleColor()), null, new ColorDrawable(Color.WHITE));
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(line);
        v.setLayoutParams(new LinearLayout.LayoutParams(-1, Math.max(1, dp(1))));
        return v;
    }

    private LinearLayout.LayoutParams weighted() { return new LinearLayout.LayoutParams(0, -2, 1); }

    private LinearLayout.LayoutParams square(int size) { return new LinearLayout.LayoutParams(dp(size), dp(size)); }

    private TextView plain(String value, int size, int color) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color);
        return t;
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

    private Icon button(String name, String description, View.OnClickListener click) {
        Icon i = new Icon(this, name, text);
        i.setContentDescription(description);
        i.setBackground(ripple());
        i.setOnClickListener(click);
        return i;
    }
}
