package com.iunx.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.text.TextUtils;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Saved computers. The home screen groups them by whether their gateway answers, and opens one on tap. */
public class MainActivity extends Activity {
    static final String PREFS = "iunx";
    static final int INK = Color.rgb(22, 24, 29);
    static final int MUTED = Color.rgb(95, 103, 116);
    static final int FAINT = Color.rgb(128, 135, 148);
    static final int ACCENT = Color.rgb(54, 95, 195);
    static final int CARD = Color.rgb(247, 248, 250);
    static final int LINE = Color.rgb(226, 229, 235);
    static final int DANGER = Color.rgb(186, 48, 58);
    static final int PAGE = Color.rgb(243, 244, 247);
    static final int ONLINE = Color.rgb(52, 199, 89);

    private static final int REQ_COVER = 2001;
    private static final long HEALTH_EVERY = 5000L;   // ms, only while the device list is visible
    private static final long PREVIEW_EVERY = 3000L;  // ms: the least between two attempts to reach a gateway's live stream
    private static final long PREVIEW_STALE = 8000L;  // ms: a frame older than this gives way to the static cover
    private static final long PREVIEW_RETRY = 5000L;  // ms: how long to wait after a gateway dropped the stream
    private static final long FRAME_REST = 300L;      // ms: how long a frame is left alone after leaving the screen
    private static final long AWAY_STAY = 2400L;      // ms: how long the offline notice stays after the last tap

    private SharedPreferences prefs;
    private LinearLayout body;
    private final Handler ui = new Handler(Looper.getMainLooper());
    /** Address to whether its gateway answered. An address that is absent has not been checked yet. */
    private final Map<String, Boolean> online = new ConcurrentHashMap<String, Boolean>();
    private final Set<String> probing = ConcurrentHashMap.newKeySet();
    private long nextHealthCheck;
    private String pendingOpen;
    private final LruCache<String, Bitmap> covers = new LruCache<String, Bitmap>(8 << 20);
    /** What the last render() drew. The probes report in one by one, and a report that moves nothing must not rebuild the list. */
    private String drawn = "";
    private boolean onlineCollapsed, offlineCollapsed;
    private Server coverTarget;
    private final Map<String, Long> previewAsked = new ConcurrentHashMap<String, Long>();  // address → when its screenshot was last requested
    private final Map<String, Long> previewFrame = new ConcurrentHashMap<String, Long>();  // address → when its screenshot arrived
    private final Map<String, Long> previewRetry = new ConcurrentHashMap<String, Long>();  // address → when to ask again
    private final Map<String, Bitmap> latestFrames = new ConcurrentHashMap<String, Bitmap>(); // address → its newest frame, decoded into again later
    private final Deque<Bitmap> spareFrames = new ArrayDeque<Bitmap>();                    // frames nobody is looking at
    private final Set<Bitmap> heldFrames = Collections.newSetFromMap(new IdentityHashMap<Bitmap, Boolean>()); // frames out of the pool, so one is handed back once at most
    private final Set<String> streaming = ConcurrentHashMap.newKeySet();                   // computers whose stream is open or opening
    private final Map<String, HttpURLConnection> streams = new ConcurrentHashMap<String, HttpURLConnection>(); // to close when the screen goes away
    /** The cards on screen, so a new screenshot can be swapped into one without rebuilding the list under the user's finger. */
    private final Map<String, LiveSpot> spots = new ConcurrentHashMap<String, LiveSpot>();
    private View headerRow;
    /** The notice that drops in from the top when an offline computer is tapped; null while there is none. */
    private View away;
    private boolean awayLeaving;                      // it is sliding back out, so another tap has to bring it down again
    private final Runnable awayEnter = new Runnable() {
        @Override public void run() {
            if (away == null || awayLeaving) return;
            away.setTranslationY(-away.getHeight());
            away.animate().translationY(0f).alpha(1f).setDuration(280)
                    .setInterpolator(new OvershootInterpolator(1.2f)).start();
        }
    };
    private final Runnable awayHide = new Runnable() {
        @Override public void run() {
            if (away == null || isFinishing() || isDestroyed()) return;
            awayLeaving = true;
            away.animate().translationY(-away.getHeight()).alpha(0f).setDuration(220)
                    .setInterpolator(new AccelerateInterpolator()).withEndAction(awayDrop).start();
        }
    };
    private final Runnable awayDrop = new Runnable() {
        @Override public void run() {
            if (away == null) return;
            ((ViewGroup) away.getParent()).removeView(away);
            away = null;
            awayLeaving = false;
        }
    };
    private volatile boolean foreground;

    private final class LiveSpot {
        ImageView cover;
        View online, live;
        Bitmap frame; // the frame on screen now, which goes back to the pool once it has been replaced
    }

    /** Refresh gateway status even if the computer starts after the phone, independently of live covers. */
    private final Runnable deviceTick = new Runnable() {
        @Override public void run() {
            if (!foreground) return;
            long now = SystemClock.elapsedRealtime();
            boolean refresh = now >= nextHealthCheck;
            if (refresh) nextHealthCheck = now + HEALTH_EVERY;
            for (Server s : Server.load(prefs)) {
                if (refresh) check(s);
                Long asked = previewAsked.get(s.address()), retry = previewRetry.get(s.address());
                boolean due = Boolean.TRUE.equals(online.get(s.address())) && !streaming.contains(s.address())
                        && (asked == null || now - asked >= PREVIEW_EVERY) && (retry == null || now >= retry);
                if (!due) continue;
                previewAsked.put(s.address(), now);
                streaming.add(s.address());
                new Thread(() -> streamCover(s), "preview-" + s.host).start();
            }
            ui.postDelayed(this, 1000);
        }
    };

    static int dp(Activity a, int value) {
        return Math.round(value * a.getResources().getDisplayMetrics().density);
    }

    static GradientDrawable rounded(int color, int radiusPx, int strokeColor) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(radiusPx);
        if (strokeColor != 0) drawable.setStroke(Math.max(1, radiusPx / 10), strokeColor);
        return drawable;
    }

    static TextView text(Activity a, String value, float sp, int color, boolean bold) {
        TextView view = new TextView(a);
        view.setText(value);
        view.setTextSize(sp);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        view.setLineSpacing(0, 1.15f);
        return view;
    }

    static LinearLayout column(Activity a, int padding) {
        LinearLayout layout = new LinearLayout(a);
        layout.setOrientation(LinearLayout.VERTICAL);
        int p = dp(a, padding);
        layout.setPadding(p, p, p, p);
        return layout;
    }

    static LinearLayout.LayoutParams margins(Activity a, int left, int top, int right, int bottom) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMargins(dp(a, left), dp(a, top), dp(a, right), dp(a, bottom));
        return params;
    }

    static void lightBars(Activity a) {
        View decor = a.getWindow().getDecorView();
        int flags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        decor.setSystemUiVisibility(flags);
        a.getWindow().setStatusBarColor(Color.TRANSPARENT);
        a.getWindow().setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 30) a.getWindow().setDecorFitsSystemWindows(false);
        else decor.setSystemUiVisibility(flags | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    /** The first view keeps clear of the status bar, the second of the navigation bar. */
    static void padSystemBars(View top, View bottom, boolean withKeyboard) {
        top.setOnApplyWindowInsetsListener((v, insets) -> {
            int upper, lower;
            if (Build.VERSION.SDK_INT >= 30) {
                int types = WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                        | (withKeyboard ? WindowInsets.Type.ime() : 0);
                Insets bars = insets.getInsets(types);
                if (top == bottom) {
                    v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                    // The frame already fits these insets. Do not apply them again inside WebView.
                    return new WindowInsets.Builder(insets).setInsets(types, Insets.NONE).build();
                }
                upper = bars.top;
                lower = bars.bottom;
            } else {
                upper = insets.getSystemWindowInsetTop();
                lower = insets.getSystemWindowInsetBottom();
                if (top == bottom) {
                    v.setPadding(insets.getSystemWindowInsetLeft(), upper, insets.getSystemWindowInsetRight(), lower);
                    return insets.replaceSystemWindowInsets(0, 0, 0, 0);
                }
            }
            top.setPadding(0, upper, 0, 0);
            bottom.setPadding(0, 0, 0, lower);
            return insets;
        });
    }

    /** One view that spans the whole window, keyboard included. */
    static void padSystemBars(View root, boolean withKeyboard) {
        padSystemBars(root, root, withKeyboard);
    }

    /** An image from the app's drawables, tinted one colour. */
    private ImageView icon(int drawable, int sizeDp, int color) {
        ImageView view = new ImageView(this);
        view.setImageResource(drawable);
        view.setImageTintList(ColorStateList.valueOf(color));
        view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        view.setLayoutParams(new LinearLayout.LayoutParams(dp(this, sizeDp), dp(this, sizeDp)));
        return view;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        lightBars(this);
        getWindow().setBackgroundDrawable(new ColorDrawable(PAGE));
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(this, 20), dp(this, 20), dp(this, 16), dp(this, 6));
        // The wordmark stands in for a title: a star sits at the corner of the x.
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.iunx_logo);
        logo.setScaleType(ImageView.ScaleType.FIT_START);
        logo.setContentDescription("Iunx");
        header.addView(logo, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        header.addView(addPill());
        root.addView(header);
        headerRow = header;

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setFillViewport(true);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(body, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View bar = bottomBar();
        root.addView(bar);
        padSystemBars(root, bar, false);

        setContentView(root, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    @Override
    protected void onResume() {
        super.onResume();
        foreground = true;
        render();
        nextHealthCheck = 0;
        ui.removeCallbacks(deviceTick);
        ui.post(deviceTick);
    }

    @Override
    protected void onPause() {
        foreground = false;
        pendingOpen = null;
        ui.removeCallbacks(deviceTick);
        for (HttpURLConnection stream : streams.values()) stream.disconnect();
        super.onPause();
    }

    /** Draws the list unless it would look the same as what is already on screen. */
    private void render() {
        List<Server> servers = Server.load(prefs);
        List<Server> up = new ArrayList<Server>(), down = new ArrayList<Server>(), pending = new ArrayList<Server>();
        StringBuilder seen = new StringBuilder(onlineCollapsed + "/" + offlineCollapsed);
        for (Server s : servers) {
            Boolean state = online.get(s.address());
            seen.append('|').append(s.name).append(s.address()).append(state).append(coverFile(s).isFile()).append(liveFrame(s) != null);
            if (state == null) pending.add(s);
            else if (state) up.add(s);
            else down.add(s);
        }
        if (seen.toString().equals(drawn)) return;
        drawn = seen.toString();
        body.removeAllViews();
        for (LiveSpot spot : spots.values()) retire(spot.frame);
        spots.clear();
        if (servers.isEmpty()) {
            body.setGravity(Gravity.CENTER_VERTICAL);
            body.addView(emptyState());
            return;
        }
        body.setGravity(Gravity.TOP);
        // A computer that has not answered yet is listed with the online ones, so a working computer never jumps around.
        List<Server> reachable = new ArrayList<Server>(up);
        reachable.addAll(pending);
        if (!reachable.isEmpty()) {
            body.addView(section("在线设备", reachable.size(), onlineCollapsed, 18, () -> {
                onlineCollapsed = !onlineCollapsed;
                drawn = "";
                render();
            }));
            if (!onlineCollapsed) for (Server s : reachable) body.addView(row(s, online.get(s.address())));
        }
        if (!down.isEmpty()) {
            body.addView(section("离线设备", down.size(), offlineCollapsed, 12, () -> {
                offlineCollapsed = !offlineCollapsed;
                drawn = "";
                render();
            }));
            if (!offlineCollapsed) for (Server s : down) body.addView(row(s, false));
        }
        View tail = new View(this);
        body.addView(tail, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(this, 12)));
    }

    /** A tap joins an ongoing health check. Only the last tapped card can open a page. */
    private void check(Server s) {
        String address = s.address();
        if (!probing.add(address)) return;
        new Thread(() -> {
            boolean up = false;
            try { up = probe(s.host, s.port); } catch (IOException ignored) {}
            final boolean reachable = up;
            ui.post(() -> {
                probing.remove(address);
                if (isFinishing() || isDestroyed()) return;
                online.put(address, reachable);
                if (!foreground) return;
                render();
                if (address.equals(pendingOpen)) {
                    pendingOpen = null;
                    if (reachable) openUrl(s.url());
                    else showAwayNotice();
                }
            });
        }, "probe-" + s.host).start();
    }

    /** This computer's newest frame if it is still fresh, else null. */
    private Bitmap liveFrame(Server s) {
        Long at = previewFrame.get(s.address());
        Bitmap frame = at == null ? null : latestFrames.get(s.address());
        return frame != null && SystemClock.elapsedRealtime() - at < PREVIEW_STALE ? frame : null;
    }

    /**
     * Holds one request open and shows every frame the gateway sends, the way a slow live video plays. The gateway
     * sends a frame whenever the computer's DSH page repaints, and repeats the last one now and then to show it is alive.
     */
    private void streamCover(final Server s) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL("http://" + s.address() + "/_phone/stream").openConnection();
            connection.setConnectTimeout(2500);
            connection.setReadTimeout(12000);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("Cache-Control", "no-store");
            int status = connection.getResponseCode();
            // 503: the gateway's headless browser is still starting, so ask again at the normal pace.
            if (status == 503) { previewRetry.put(s.address(), SystemClock.elapsedRealtime() + PREVIEW_EVERY); return; }
            if (status != 200) throw new IOException("HTTP " + status);
            streams.put(s.address(), connection);
            DataInputStream in = new DataInputStream(new BufferedInputStream(connection.getInputStream(), 65536));
            long shown = 0;
            for (int length; foreground && (length = frameLength(in)) >= 0;) {
                byte[] bytes = new byte[length];
                in.readFully(bytes);
                // At most about twelve frames a second on screen.
                long arrived = SystemClock.elapsedRealtime();
                if (arrived - shown < 80) continue;
                shown = arrived;
                final Bitmap frame = decodeFrame(bytes, length);
                if (frame == null) continue;
                previewFrame.put(s.address(), arrived);
                ui.post(() -> showFrame(s, frame));
            }
        } catch (Exception e) {
            previewRetry.put(s.address(), SystemClock.elapsedRealtime() + PREVIEW_RETRY);
        } finally {
            streaming.remove(s.address());
            streams.remove(s.address());
            if (connection != null) connection.disconnect();
            // A frame that stopped coming gives way to the static cover; one that keeps coming keeps its place.
            ui.postDelayed(() -> { if (!isFinishing() && !isDestroyed()) render(); }, PREVIEW_STALE);
        }
    }

    /** Reads up to the next JPEG of a stream: its length, or -1 once the stream has ended. */
    private static int frameLength(InputStream in) throws IOException {
        String line;
        do { line = textLine(in); } while (line != null && !line.startsWith("--"));
        if (line == null) return -1;
        int length = -1;
        while ((line = textLine(in)) != null && !line.isEmpty()) {
            if (line.toLowerCase(Locale.US).startsWith("content-length:")) length = Integer.parseInt(line.substring(15).trim());
        }
        return line == null ? -1 : length;
    }

    /** One line of a stream, without its line ending; null once the stream has ended. */
    private static String textLine(InputStream in) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(80);
        for (int b = in.read(); b != -1; b = in.read()) {
            if (b == '\n') return buffer.toString("UTF-8");
            if (b != '\r') buffer.write(b);
        }
        return null;
    }

    /**
     * Swaps a new frame into the card on screen. Rebuilding the list instead would cancel a tap in progress.
     * The frame that was there is not needed any more, and is handed back for reuse once the screen has moved on.
     */
    private void showFrame(Server s, Bitmap frame) {
        if (isFinishing() || isDestroyed()) return;
        LiveSpot spot = spots.get(s.address());
        Bitmap previous = spot == null ? latestFrames.get(s.address()) : spot.frame;
        latestFrames.put(s.address(), frame);
        if (spot != null) {
            spot.frame = frame;
            spot.cover.setImageBitmap(frame);
            spot.cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            spot.online.setVisibility(View.GONE);
            spot.live.setVisibility(View.VISIBLE);
        }
        if (previous != frame) retire(previous);
    }

    // Frames come ten a second and each is half a megabyte, far too fast to leave them all to the collector.
    // A decoded frame is kept and decoded into again, once nothing shows it any more.
    private Bitmap decodeFrame(byte[] bytes, int length) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, length, bounds);
        Bitmap spare = takeFrame(bounds.outWidth, bounds.outHeight);
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inPreferredConfig = Bitmap.Config.RGB_565;
        if (spare != null) options.inBitmap = spare;
        try {
            return BitmapFactory.decodeByteArray(bytes, 0, length, options);
        } catch (IllegalArgumentException ignored) {
            // The spare did not fit after all; a plain frame will do for now.
            options.inBitmap = null;
            return BitmapFactory.decodeByteArray(bytes, 0, length, options);
        }
    }

    private Bitmap takeFrame(int width, int height) {
        if (width <= 0 || height <= 0) return null;
        synchronized (spareFrames) {
            for (Bitmap spare : spareFrames) {
                if (spare.getWidth() == width && spare.getHeight() == height) { spareFrames.remove(spare); heldFrames.add(spare); return spare; }
            }
            Bitmap fresh = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565);
            heldFrames.add(fresh);
            return fresh;
        }
    }

    private void retire(Bitmap frame) {
        if (frame != null) ui.postDelayed(() -> handBack(frame), FRAME_REST);
    }

    /** Hands a frame back, but only the first time: a list rebuilt while a stream is running asks twice. */
    private void handBack(Bitmap frame) {
        synchronized (spareFrames) {
            if (!heldFrames.remove(frame)) return;
            if (frame.isMutable() && spareFrames.size() < 6) spareFrames.addLast(frame);
        }
    }

    /** The "添加电脑" pill at the top right. */
    private TextView addPill() {
        TextView pill = text(this, "添加电脑", 13, INK, false);
        Drawable plus = getResources().getDrawable(R.drawable.ic_add, getTheme());
        plus.setBounds(0, 0, dp(this, 14), dp(this, 14));
        pill.setCompoundDrawables(plus, null, null, null);
        pill.setCompoundDrawablePadding(dp(this, 4));
        pill.setCompoundDrawableTintList(ColorStateList.valueOf(INK));
        pill.setGravity(Gravity.CENTER);
        pill.setMinHeight(dp(this, 32));
        pill.setPadding(dp(this, 12), 0, dp(this, 14), 0);
        pill.setClickable(true);
        pill.setFocusable(true);
        int radius = dp(this, 16);
        pill.setBackground(new RippleDrawable(ColorStateList.valueOf(Color.argb(28, 0, 0, 0)),
                rounded(Color.rgb(232, 234, 239), radius, 0), rounded(Color.WHITE, radius, 0)));
        pill.setOnClickListener(v -> showAddDialog(null));
        return pill;
    }

    /** Only one destination for now; the tab shows where you are. */
    private View bottomBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackgroundColor(Color.WHITE);
        View line = new View(this);
        line.setBackgroundColor(LINE);
        bar.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
        LinearLayout tab = new LinearLayout(this);
        tab.setOrientation(LinearLayout.VERTICAL);
        tab.setGravity(Gravity.CENTER_HORIZONTAL);
        tab.setPadding(0, dp(this, 7), 0, dp(this, 7));
        tab.addView(icon(R.drawable.ic_devices, 22, ACCENT));
        TextView label = text(this, "我的设备", 11, ACCENT, false);
        label.setGravity(Gravity.CENTER);
        tab.addView(label, margins(this, 0, 2, 0, 0));
        bar.addView(tab, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return bar;
    }

    private View emptyState() {
        LinearLayout block = new LinearLayout(this);
        block.setOrientation(LinearLayout.VERTICAL);
        block.setGravity(Gravity.CENTER_HORIZONTAL);
        block.addView(icon(R.drawable.ic_devices, 76, Color.rgb(201, 205, 213)));
        TextView title = text(this, "还没有电脑", 17, INK, true);
        title.setGravity(Gravity.CENTER);
        block.addView(title, margins(this, 0, 16, 0, 0));
        TextView hint = text(this, "添加一台电脑，接着电脑上的原会话", 13, MUTED, false);
        hint.setGravity(Gravity.CENTER);
        block.addView(hint, margins(this, 0, 6, 0, 0));

        Button add = new Button(this);
        add.setText("添加电脑");
        add.setAllCaps(false);
        add.setTextSize(15);
        add.setTextColor(Color.WHITE);
        add.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        int radius = dp(this, 22);
        add.setBackground(new RippleDrawable(ColorStateList.valueOf(Color.argb(48, 255, 255, 255)),
                rounded(ACCENT, radius, 0), rounded(ACCENT, radius, 0)));
        add.setStateListAnimator(null);
        add.setMinWidth(0);
        add.setMinimumWidth(0);
        add.setMinHeight(dp(this, 44));
        add.setMinimumHeight(dp(this, 44));
        add.setPadding(dp(this, 36), 0, dp(this, 36), dp(this, 2));
        add.setOnClickListener(v -> showAddDialog(null));
        LinearLayout.LayoutParams button = margins(this, 0, 28, 0, 0);
        button.width = ViewGroup.LayoutParams.WRAP_CONTENT;
        block.addView(add, button);
        return block;
    }

    /** A collapsible "在线设备 2" heading. */
    private View section(String label, int count, boolean collapsed, int top, final Runnable onToggle) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(this, 20), dp(this, top), dp(this, 20), dp(this, 8));
        row.addView(text(this, label + " " + count, 13, MUTED, false));
        ImageView chevron = icon(R.drawable.ic_chevron, 14, FAINT);
        chevron.setRotation(collapsed ? 90 : -90);
        LinearLayout.LayoutParams arrow = new LinearLayout.LayoutParams(dp(this, 14), dp(this, 14));
        arrow.leftMargin = dp(this, 2);
        row.addView(chevron, arrow);
        TypedValue feedback = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, feedback, true);
        row.setBackgroundResource(feedback.resourceId);
        row.setOnClickListener(v -> onToggle.run());
        row.setLayoutParams(margins(this, 0, 0, 0, 0));
        return row;
    }

    /** One computer: a white card whose left side is its cover, clipped to the card's rounded corners. */
    private View row(final Server s, Boolean state) {
        final boolean up = Boolean.TRUE.equals(state);
        FrameLayout card = new FrameLayout(this);
        card.setClipToOutline(true);
        int radius = dp(this, 12);
        card.setBackground(new RippleDrawable(ColorStateList.valueOf(Color.argb(28, 0, 0, 0)),
                rounded(Color.WHITE, radius, 0), rounded(Color.WHITE, radius, 0)));
        card.setClickable(true);
        card.setFocusable(true);
        LinearLayout.LayoutParams params = margins(this, 16, 0, 16, 10);
        params.height = dp(this, 74);
        card.setLayoutParams(params);

        // The cover is a live screenshot of this computer's DSH page, else a photo the user picked, else its own colours.
        FrameLayout cover = new FrameLayout(this);
        ImageView image = new ImageView(this);
        // A copy, because the frame itself is decoded into again a moment later.
        Bitmap shot = up ? liveFrame(s) : null, photo = shot != null ? shot.copy(Bitmap.Config.RGB_565, false) : covers.get(s.address());
        if (photo == null && coverFile(s).isFile()) {
            photo = BitmapFactory.decodeFile(coverFile(s).getPath());
            covers.put(s.address(), photo);
        }
        if (photo != null) image.setImageBitmap(photo);
        else {
            image.setImageDrawable(new Cover(getResources().getDrawable(R.drawable.ic_pc, getTheme()), s.address()));
            image.setScaleType(ImageView.ScaleType.FIT_XY);
        }
        cover.addView(image, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (state == null) cover.addView(badge("检测中", false));
        else if (up) {
            // Both tags exist from the start, so a screenshot arriving later only flips them.
            LiveSpot spot = new LiveSpot();
            spot.cover = image;
            spot.online = badge("在线", true);
            spot.live = badge("实时", true);
            spot.online.setVisibility(shot == null ? View.VISIBLE : View.GONE);
            spot.live.setVisibility(shot == null ? View.GONE : View.VISIBLE);
            cover.addView(spot.online);
            cover.addView(spot.live);
            spots.put(s.address(), spot);
        }
        card.addView(cover, new FrameLayout.LayoutParams(dp(this, 125), ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        TextView name = text(this, s.name, 15, INK, true);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(name);
        LinearLayout detail = new LinearLayout(this);
        detail.setOrientation(LinearLayout.HORIZONTAL);
        detail.setGravity(Gravity.CENTER_VERTICAL);
        detail.addView(icon(R.drawable.ic_pc, 16, up ? ACCENT : Color.rgb(190, 195, 203)));
        TextView address = text(this, s.address(), 12, FAINT, false);
        LinearLayout.LayoutParams addressParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        addressParams.leftMargin = dp(this, 5);
        detail.addView(address, addressParams);
        info.addView(detail, margins(this, 0, 7, 0, 0));
        FrameLayout.LayoutParams infoParams = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL);
        infoParams.leftMargin = dp(this, 141);
        infoParams.rightMargin = dp(this, 44);
        card.addView(info, infoParams);

        ImageView chevron = icon(R.drawable.ic_chevron, 18, Color.rgb(198, 202, 210));
        FrameLayout.LayoutParams arrow = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL | Gravity.END);
        arrow.rightMargin = dp(this, 14);
        card.addView(chevron, arrow);

        card.setOnClickListener(v -> {
            pendingOpen = s.address();
            check(s);
        });
        card.setOnLongClickListener(v -> {
            showMenu(s);
            return true;
        });
        return card;
    }

    /** The "在线" / "检测中" tag pinned to a cover's top-left corner. */
    private View badge(String label, boolean dot) {
        LinearLayout tag = new LinearLayout(this);
        tag.setOrientation(LinearLayout.HORIZONTAL);
        tag.setGravity(Gravity.CENTER_VERTICAL);
        tag.setPadding(dp(this, 6), dp(this, 2), dp(this, 7), dp(this, 3));
        tag.setBackground(rounded(Color.argb(132, 36, 40, 48), dp(this, 7), 0));
        if (dot) {
            View mark = new View(this);
            mark.setBackground(rounded(ONLINE, dp(this, 3), 0));
            LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(dp(this, 6), dp(this, 6));
            dotParams.rightMargin = dp(this, 4);
            tag.addView(mark, dotParams);
        }
        tag.addView(text(this, label, 10, Color.WHITE, false));
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        params.leftMargin = dp(this, 8);
        params.topMargin = dp(this, 8);
        tag.setLayoutParams(params);
        return tag;
    }

    private void openUrl(String url) {
        startActivity(new Intent(this, WebActivity.class).putExtra("url", url));
    }

    /**
     * Says from the top of the screen that this computer is offline. The notice drops in once; a tap while it is
     * there only makes it stay longer, and it leaves by itself when the time is up.
     */
    private void showAwayNotice() {
        if (away == null) {
            away = awayNotice();
            FrameLayout content = findViewById(android.R.id.content);
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            // Just under the header row, so it covers neither the name nor the button there.
            params.topMargin = headerRow.getBottom() + dp(this, 2);
            away.setAlpha(0f);
            content.addView(away, params);
            // Its height is known only once it is laid out, and the slide starts from a full height above.
            away.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override public void onLayoutChange(View v, int l, int t, int r, int b, int oldl, int oldt, int oldr, int oldb) {
                    v.removeOnLayoutChangeListener(this);
                    awayEnter.run();
                }
            });
        } else if (awayLeaving) {
            away.animate().cancel();
            awayLeaving = false;
            awayEnter.run();
        }
        ui.removeCallbacks(awayHide);
        ui.postDelayed(awayHide, AWAY_STAY);
    }

    /** A small white pill: a sleeping face, then the reason. */
    private View awayNotice() {
        LinearLayout notice = new LinearLayout(this);
        notice.setOrientation(LinearLayout.HORIZONTAL);
        notice.setGravity(Gravity.CENTER_VERTICAL);
        notice.setPadding(dp(this, 18), dp(this, 11), dp(this, 22), dp(this, 11));
        notice.setBackground(rounded(Color.WHITE, dp(this, 28), 0));
        notice.setElevation(dp(this, 6));
        notice.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        notice.addView(text(this, "( ˘ω˘ )zzZ", 13, MUTED, false));
        LinearLayout hint = column(this, 0);
        hint.addView(text(this, "未连上电脑网关", 14, INK, true));
        hint.addView(text(this, "检查 Wi-Fi，并在电脑上运行 start.bat", 12, MUTED, false));
        notice.addView(hint, margins(this, 10, 0, 0, 0));
        return notice;
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(awayHide);
        super.onDestroy();
    }

    private void showMenu(final Server s) {
        pendingOpen = null;
        final boolean hasCover = coverFile(s).isFile();
        new AlertDialog.Builder(this).setTitle(s.name)
                .setItems(new String[]{"重新检测", hasCover ? "移除封面" : "选择封面", "删除这台电脑"}, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) showAddDialog(s);
                        else if (which == 1) {
                            if (hasCover) {
                                clearCover(s);
                                render();
                            } else pickCover(s);
                        } else remove(s);
                    }
                }).show();
    }

    private void remove(Server s) {
        clearCover(s);
        latestFrames.remove(s.address());
        previewFrame.remove(s.address());
        Server.remove(prefs, s);
        render();
        Toast.makeText(this, "已删除 " + s.name, Toast.LENGTH_SHORT).show();
    }

    // Covers: a JPEG the user picked, cropped to the thumbnail's shape, next to the saved list.

    private File coverFile(Server s) {
        return new File(new File(getFilesDir(), "covers"), s.host.replaceAll("[^A-Za-z0-9]", "_") + "_" + s.port + ".jpg");
    }

    private void clearCover(Server s) {
        coverFile(s).delete();
        covers.remove(s.address());
    }

    private void pickCover(Server s) {
        coverTarget = s;
        try {
            Intent pick = new Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(Intent.createChooser(pick, "选择封面"), REQ_COVER);
        } catch (Exception e) {
            coverTarget = null;
            Toast.makeText(this, "打不开图片选择器", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_COVER) {
            final Server target = coverTarget;
            coverTarget = null;
            final Uri photo = resultCode == RESULT_OK && data != null ? data.getData() : null;
            if (target == null || photo == null) return;
            // The photo may be large, so crop it off the main thread.
            new Thread(() -> {
                Bitmap cover = loadCover(photo);
                boolean saved = cover != null && storeCover(target, cover);
                ui.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (!saved) Toast.makeText(this, "这张图片设不了封面，换一张试试", Toast.LENGTH_SHORT).show();
                    render();
                });
            }, "cover").start();
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    private boolean storeCover(Server target, Bitmap cover) {
        File file = coverFile(target);
        File dir = file.getParentFile();
        if (!dir.isDirectory() && !dir.mkdirs()) return false;
        try {
            FileOutputStream out = new FileOutputStream(file);
            try {
                cover.compress(Bitmap.CompressFormat.JPEG, 88, out);
            } finally {
                out.close();
            }
        } catch (IOException e) {
            file.delete();
            return false;
        }
        covers.put(target.address(), cover);
        return true;
    }

    /** Reads a picked photo, honours its EXIF rotation and centre-crops it to the thumbnail's 5:3. */
    private Bitmap loadCover(Uri photo) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        decode(photo, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = Math.max(1, Math.min(bounds.outWidth, bounds.outHeight) / 320);
        Bitmap bitmap = decode(photo, options);
        if (bitmap == null) return null;
        int turn = 0;
        float flipX = 1, flipY = 1;
        switch (orientation(photo)) {
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: flipX = -1; break;
            case ExifInterface.ORIENTATION_ROTATE_180: turn = 180; break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL: flipY = -1; break;
            case ExifInterface.ORIENTATION_TRANSPOSE: turn = 90; flipX = -1; break;
            case ExifInterface.ORIENTATION_ROTATE_90: turn = 90; break;
            case ExifInterface.ORIENTATION_TRANSVERSE: turn = 90; flipY = -1; break;
            case ExifInterface.ORIENTATION_ROTATE_270: turn = 270; break;
            default: break;
        }
        if (turn != 0 || flipX != 1 || flipY != 1) {
            Matrix matrix = new Matrix();
            matrix.setScale(flipX, flipY);
            matrix.postRotate(turn);
            Bitmap turned = Bitmap.createBitmap(bitmap, 0, 0, bitmap.getWidth(), bitmap.getHeight(), matrix, true);
            if (turned != bitmap) bitmap.recycle();
            bitmap = turned;
        }
        int width = bitmap.getWidth(), height = bitmap.getHeight();
        int cropWidth = Math.min(width, Math.round(height * 5f / 3)), cropHeight = Math.min(height, Math.round(width * 3f / 5));
        Bitmap cover = Bitmap.createBitmap(500, 300, Bitmap.Config.ARGB_8888);
        new Canvas(cover).drawBitmap(bitmap,
                new Rect((width - cropWidth) / 2, (height - cropHeight) / 2, (width + cropWidth) / 2, (height + cropHeight) / 2),
                new Rect(0, 0, 500, 300), new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG));
        bitmap.recycle();
        return cover;
    }

    private int orientation(Uri photo) {
        try {
            InputStream in = getContentResolver().openInputStream(photo);
            try {
                return in == null ? ExifInterface.ORIENTATION_NORMAL
                        : new ExifInterface(in).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            } finally {
                if (in != null) in.close();
            }
        } catch (Exception e) {
            return ExifInterface.ORIENTATION_NORMAL;
        }
    }

    private Bitmap decode(Uri photo, BitmapFactory.Options options) {
        try {
            InputStream in = getContentResolver().openInputStream(photo);
            try {
                return in == null ? null : BitmapFactory.decodeStream(in, null, options);
            } finally {
                if (in != null) in.close();
            }
        } catch (Exception e) {
            return null;
        }
    }

    private void showAddDialog(Server existing) {
        pendingOpen = null;
        LinearLayout form = column(this, 22);
        form.addView(text(this, "电脑地址", 13, MUTED, true));
        final EditText address = new EditText(this);
        address.setSingleLine(true);
        address.setHint("192.168.130.135:8765");
        address.setTextSize(17);
        address.setTextColor(INK);
        address.setHintTextColor(FAINT);
        address.setRawInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_NEXT);
        address.setPadding(dp(this, 12), dp(this, 12), dp(this, 12), dp(this, 10));
        address.setBackground(rounded(CARD, dp(this, 12), LINE));
        form.addView(address, margins(this, 0, 6, 0, 0));

        form.addView(text(this, "名称（可选）", 13, MUTED, true), margins(this, 0, 16, 0, 0));
        final EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setHint("例如：我的电脑");
        name.setTextSize(17);
        name.setTextColor(INK);
        name.setHintTextColor(FAINT);
        name.setRawInputType(InputType.TYPE_CLASS_TEXT);
        name.setPadding(dp(this, 12), dp(this, 12), dp(this, 12), dp(this, 10));
        name.setBackground(rounded(CARD, dp(this, 12), LINE));
        form.addView(name, margins(this, 0, 6, 0, 0));

        final TextView status = text(this, "", 13, MUTED, false);
        form.addView(status, margins(this, 0, 12, 0, 0));

        if (existing != null) {
            address.setText(existing.address());
            name.setText(existing.name);
        }

        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(existing == null ? "添加电脑" : "重新检测 " + existing.name)
                .setView(form)
                .setNegativeButton("取消", null)
                .setPositiveButton("检测并保存", null)
                .create();
        dialog.show();
        final Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        positive.setOnClickListener(v -> {
            String value = address.getText().toString().trim();
            if (value.startsWith("http://")) value = value.substring(7);
            else if (value.startsWith("https://")) value = value.substring(8);
            while (value.endsWith("/")) value = value.substring(0, value.length() - 1);
            String host = value;
            int port = 8765;
            if (value.startsWith("[")) {
                int end = value.indexOf(']');
                if (end < 0) { address.setError("地址格式应为 ip:端口"); return; }
                host = value.substring(1, end);
                if (value.length() > end + 1 && value.charAt(end + 1) == ':') {
                    try { port = Integer.parseInt(value.substring(end + 2)); } catch (NumberFormatException e) { address.setError("端口无效"); return; }
                }
            } else if (value.contains(":")) {
                int colon = value.lastIndexOf(':');
                host = value.substring(0, colon);
                try { port = Integer.parseInt(value.substring(colon + 1)); } catch (NumberFormatException e) { address.setError("端口无效"); return; }
            }
            if (host.isEmpty() || port < 1 || port > 65535) { address.setError("地址格式应为 ip:端口"); return; }
            final String targetHost = host;
            final int targetPort = port;
            final String label = name.getText().toString().trim();
            address.setError(null);
            positive.setEnabled(false);
            status.setTextColor(MUTED);
            status.setText("正在检测 " + targetHost + ":" + targetPort + " …");
            new Thread(() -> {
                try {
                    final boolean found = probe(targetHost, targetPort);
                    ui.post(() -> {
                        if (!found) {
                            positive.setEnabled(true);
                            status.setTextColor(DANGER);
                            status.setText("这个地址上没有发现 Iunx 手机服务，请确认电脑已启动服务（node proxy/iunx-server.mjs），手机和电脑在同一网络。");
                            return;
                        }
                        Server server = new Server();
                        server.host = targetHost;
                        server.port = targetPort;
                        server.name = label.isEmpty() ? (existing != null ? existing.name : targetHost) : label;
                        Server.upsert(prefs, server);
                        online.put(server.address(), true);
                        dialog.dismiss();
                        render();
                        Toast.makeText(this, "已保存 " + server.name, Toast.LENGTH_SHORT).show();
                    });
                } catch (final Exception e) {
                    ui.post(() -> {
                        positive.setEnabled(true);
                        status.setTextColor(DANGER);
                        status.setText("连不上 " + targetHost + ":" + targetPort + "，请检查地址和网络。");
                    });
                }
            }, "server-probe").start();
        });
    }

    /** The gateway answers /_phone/health even while DSH is closed. Throws when nothing answers at all. */
    static boolean probe(String host, int port) throws IOException {
        try {
            return "iunx".equals(getJson("http://" + host + ":" + port + "/_phone/health").optString("service"));
        } catch (IOException e) { throw e; } catch (Exception ignored) {}
        return false;
    }

    private static JSONObject getJson(String address) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
        connection.setConnectTimeout(3500);
        connection.setReadTimeout(3500);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("Accept", "application/json, */*");
        try {
            if (connection.getResponseCode() != 200) throw new Exception("HTTP " + connection.getResponseCode());
            InputStream in = connection.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) > 0 && out.size() < 65536) out.write(buffer, 0, read);
            return new JSONObject(out.toString("UTF-8"));
        } finally {
            connection.disconnect();
        }
    }
}
