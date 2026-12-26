package io.matus.handwarmer;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.net.URI;
import java.net.URL;
import java.util.EnumMap;
import java.util.Locale;

public final class MainActivity extends Activity {
    private static final int BACKGROUND = 0xff15110f;
    private static final int PANEL = 0xff221a16;
    private static final int BORDER = 0xff49372d;
    private static final int TEXT = 0xffffefe5;
    private static final int MUTED = 0xffcfb4a5;
    private static final int ACCENT = 0xffffaa73;
    private static final int DARK_ACCENT = 0xff351b0c;
    private static final int UNKNOWN_TEMPERATURE = Integer.MIN_VALUE;
    private static final int SAMPLE_MS = 400;
    private static final int CPU_CORES = Runtime.getRuntime().availableProcessors();

    private final Handler main = new Handler(Looper.getMainLooper());
    private final EnumMap<WarmingSession.Mode, TextView> modeButtons =
            new EnumMap<>(WarmingSession.Mode.class);
    private final Runnable sample = this::sampleActivity;
    private final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            batteryTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, UNKNOWN_TEMPERATURE);
            updateTemperature();
        }
    };

    private ConnectivityManager connectivity;
    private WarmingSession.Mode mode = WarmingSession.Mode.CPU;
    private WarmingSession session;
    private int batteryTenths = UNKNOWN_TEMPERATURE;
    private boolean stopping;
    private String lastResult = "Ready";
    private String endpoint = "";

    private WarmingSession sampledSession;
    private long sampledAt;
    private long sampledCpu;
    private long sampledMemory;
    private long sampledNetwork;
    private int heldPointer = MotionEvent.INVALID_POINTER_ID;

    private ActivityGraph cpuGraph;
    private ActivityGraph memoryGraph;
    private ActivityGraph networkGraph;
    private TextView temperature;
    private TextView status;
    private TextView detail;
    private Button networkSettings;
    private Button action;

    @Override
    public void onCreate(Bundle savedState) {
        super.onCreate(savedState);
        connectivity = getSystemService(ConnectivityManager.class);
        endpoint = getPreferences(MODE_PRIVATE).getString("download_url", "");
        if (savedState != null) {
            mode = WarmingSession.Mode.valueOf(savedState.getString("selected_mode", "CPU"));
        }
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
        } else {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
        buildUi();
        render();
    }

    @Override
    protected void onStart() {
        super.onStart();
        IntentFilter filter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
        Intent battery = Build.VERSION.SDK_INT >= 33
                ? registerReceiver(batteryReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
                : registerReceiver(batteryReceiver, filter);
        batteryTenths = battery == null ? UNKNOWN_TEMPERATURE
                : battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, UNKNOWN_TEMPERATURE);
        updateTemperature();
        sampledAt = SystemClock.elapsedRealtime();
        sampledCpu = android.os.Process.getElapsedCpuTime();
        main.postDelayed(sample, SAMPLE_MS);
    }

    @Override
    protected void onPause() {
        release();
        super.onPause();
    }

    @Override
    protected void onStop() {
        unregisterReceiver(batteryReceiver);
        main.removeCallbacks(sample);
        super.onStop();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus) {
            release();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        outState.putString("selected_mode", mode.name());
        super.onSaveInstanceState(outState);
    }

    @SuppressLint("ClickableViewAccessibility") // Warming needs a held touch or key, rather than a click.
    private void buildUi() {
        LinearLayout root = column();
        root.setBackgroundColor(BACKGROUND);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            var safe = Build.VERSION.SDK_INT >= 30
                    ? insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout())
                    : android.graphics.Insets.of(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                            insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return insets;
        });
        setContentView(root);

        ScrollView scroll = new ScrollView(this);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, -1));
        LinearLayout content = column();
        content.setPadding(dp(18), dp(16), dp(18), dp(16));
        scroll.addView(content);

        TextView title = text("Hand Warmer", 32, TEXT, true);
        title.setAccessibilityHeading(true);
        content.addView(title);
        temperature = text("", 14, MUTED, false);
        content.addView(temperature);
        addSpace(content, 12);

        action = new HoldButton(this);
        action.setText(R.string.hold_to_warm);
        action.setAllCaps(false);
        action.setTextSize(34);
        action.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        action.setGravity(Gravity.CENTER);
        action.setStateListAnimator(null);
        action.setOnTouchListener(this::handleHold);
        action.setOnKeyListener(this::handleHoldKey);
        LinearLayout.LayoutParams buttonLayout = new LinearLayout.LayoutParams(-2, -2);
        buttonLayout.gravity = Gravity.CENTER_HORIZONTAL;
        content.addView(action, buttonLayout);
        addSpace(content, 8);

        status = text("", 15, TEXT, true);
        status.setGravity(Gravity.CENTER);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(status);
        detail = text("", 12, MUTED, false);
        detail.setGravity(Gravity.CENTER);
        content.addView(detail);
        addSpace(content, 14);

        LinearLayout modes = new LinearLayout(this);
        content.addView(modes, new LinearLayout.LayoutParams(-1, -2));
        for (WarmingSession.Mode option : WarmingSession.Mode.values()) {
            if (option != WarmingSession.Mode.CPU) {
                modes.addView(new View(this), new LinearLayout.LayoutParams(dp(6), 1));
            }
            addMode(modes, option);
        }

        networkSettings = button("Network settings", 14);
        networkSettings.setTextColor(ACCENT);
        networkSettings.setBackground(clickable(BACKGROUND, 0, 12));
        networkSettings.setOnClickListener(view -> showNetworkSettings());
        content.addView(networkSettings, new LinearLayout.LayoutParams(-1, -2));

        addSpace(content, 14);
        TextView activityHeading = text("App activity", 17, TEXT, true);
        activityHeading.setAccessibilityHeading(true);
        content.addView(activityHeading);
        addSpace(content, 6);
        LinearLayout graphs = new LinearLayout(this);
        content.addView(graphs, new LinearLayout.LayoutParams(-1, -2));
        cpuGraph = addGraph(graphs, "CPU", true, ACCENT);
        memoryGraph = addGraph(graphs, "RAM copy", false, 0xfff2cf8c);
        networkGraph = addGraph(graphs, "Network", false, 0xffe39586);
    }

    private void addMode(LinearLayout row, WarmingSession.Mode option) {
        LinearLayout card = column();
        card.setPadding(dp(4), dp(7), dp(4), dp(7));
        card.setGravity(Gravity.CENTER);
        card.setFocusable(true);
        card.setMinimumHeight(dp(55));
        row.addView(card, new LinearLayout.LayoutParams(0, -2, 1));
        TextView label = text(option.label, 15, TEXT, true);
        label.setGravity(Gravity.CENTER);
        card.addView(label);
        TextView description = text(option.description, 11, MUTED, false);
        description.setGravity(Gravity.CENTER);
        card.addView(description);
        card.setContentDescription(option.label + ", " + option.description);
        card.setOnClickListener(view -> {
            mode = option;
            lastResult = "Ready";
            render();
        });
        modeButtons.put(option, label);
    }

    private ActivityGraph addGraph(LinearLayout row, String label, boolean percent, int ink) {
        LinearLayout column = column();
        column.setPadding(dp(7), dp(6), dp(7), dp(7));
        column.setBackground(shape(PANEL, BORDER, 12));
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(0, -2, 1);
        if (row.getChildCount() > 0) {
            layout.setMarginStart(dp(6));
        }
        row.addView(column, layout);
        column.addView(text(label, 12, MUTED, false));
        TextView value = text("", 13, TEXT, true);
        column.addView(value);
        ActivityGraph graph = new ActivityGraph(this, value, percent, ink);
        column.addView(graph, new LinearLayout.LayoutParams(-1, dp(38)));
        graph.append(0);
        return graph;
    }

    private boolean handleHold(View view, MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                if (insideButton(event.getX(), event.getY())) {
                    heldPointer = event.getPointerId(0);
                    view.getParent().requestDisallowInterceptTouchEvent(true);
                    start();
                }
            }
            case MotionEvent.ACTION_MOVE -> {
                int index = event.findPointerIndex(heldPointer);
                if (index >= 0 && !insideButton(event.getX(index), event.getY(index))) {
                    release();
                }
            }
            case MotionEvent.ACTION_POINTER_UP -> {
                if (event.getPointerId(event.getActionIndex()) == heldPointer) {
                    release();
                }
            }
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (heldPointer != MotionEvent.INVALID_POINTER_ID) {
                    release();
                }
            }
        }
        return true;
    }

    private boolean insideButton(float x, float y) {
        float radius = action.getWidth() / 2f;
        return Math.hypot(x - radius, y - radius) <= radius;
    }

    private boolean handleHoldKey(View view, int keyCode, KeyEvent event) {
        if (keyCode != KeyEvent.KEYCODE_DPAD_CENTER && keyCode != KeyEvent.KEYCODE_ENTER
                && keyCode != KeyEvent.KEYCODE_SPACE) {
            return false;
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
            start();
        } else if (event.getAction() == KeyEvent.ACTION_UP) {
            release();
        }
        return true;
    }

    private void release() {
        heldPointer = MotionEvent.INVALID_POINTER_ID;
        stop("Released");
    }

    private void showNetworkSettings() {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setHint("https://your-server/file");
        input.setText(endpoint);
        LinearLayout fields = column();
        fields.setPadding(dp(24), 0, dp(24), dp(8));
        fields.addView(input);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Network settings")
                .setMessage("Leave blank for on-device loopback. Enter a file URL from a server you control to download over Wi-Fi while you hold the button.")
                .setView(fields)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save", null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    String value = input.getText().toString().trim();
                    if (!value.isEmpty() && parseUrl(value) == null) {
                        input.setError("Enter a valid HTTP or HTTPS file URL");
                        return;
                    }
                    endpoint = value;
                    getPreferences(MODE_PRIVATE).edit().putString("download_url", value).apply();
                    mode = WarmingSession.Mode.NETWORK;
                    lastResult = "Ready";
                    dialog.dismiss();
                    render();
                }));
        dialog.show();
    }

    private static URL parseUrl(String value) {
        try {
            URI uri = new URI(value);
            String scheme = uri.getScheme();
            if (uri.getHost() == null || uri.getUserInfo() != null
                    || (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme))) {
                return null;
            }
            return uri.toURL();
        } catch (java.net.URISyntaxException | java.net.MalformedURLException ex) {
            return null;
        }
    }

    private void start() {
        if (session != null) {
            return;
        }

        URL url = null;
        Network wifi = null;
        if (mode == WarmingSession.Mode.NETWORK && !endpoint.isEmpty()) {
            url = parseUrl(endpoint);
            wifi = connectivity.getActiveNetwork();
            NetworkCapabilities caps = wifi == null ? null : connectivity.getNetworkCapabilities(wifi);
            if (url == null || caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                lastResult = url == null ? "Check the network file URL" : "Connect to Wi-Fi to download";
                render();
                return;
            }
        }

        session = new WarmingSession(mode, wifi, url, (run, result) ->
                main.post(() -> finishSession(run, result)));
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        session.start();
        render();
    }

    private void stop(String reason) {
        if (session != null && !stopping) {
            stopping = true;
            lastResult = reason;
            session.stop(reason);
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            render();
        }
    }

    private void finishSession(WarmingSession run, String result) {
        if (session != run || isDestroyed()) {
            return;
        }
        lastResult = result;
        if (run.mode == WarmingSession.Mode.NETWORK && run.transferredBytes() > 0) {
            lastResult += " · " + transferLabel(run);
        }
        session = null;
        stopping = false;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        render();
    }

    private void sampleActivity() {
        long now = SystemClock.elapsedRealtime();
        long cpu = android.os.Process.getElapsedCpuTime();
        long memory = session == null ? 0 : session.copiedBytes();
        long network = session == null ? 0 : session.transferredBytes();
        long elapsed = Math.max(1, now - sampledAt);
        long previousMemory = session == sampledSession ? sampledMemory : 0;
        long previousNetwork = session == sampledSession ? sampledNetwork : 0;

        cpuGraph.append(Math.min(100f, (cpu - sampledCpu) * 100f / elapsed / CPU_CORES));
        memoryGraph.append(mibPerSecond(memory - previousMemory, elapsed));
        networkGraph.append(mibPerSecond(network - previousNetwork, elapsed));

        sampledSession = session;
        sampledAt = now;
        sampledCpu = cpu;
        sampledMemory = memory;
        sampledNetwork = network;
        main.postDelayed(sample, SAMPLE_MS);
    }

    private static float mibPerSecond(long bytes, long elapsedMs) {
        return bytes * (1000f / 1048576) / elapsedMs;
    }

    private void updateTemperature() {
        temperature.setText(batteryTenths == UNKNOWN_TEMPERATURE
                ? getString(R.string.battery_unknown)
                : getString(R.string.battery_temperature, batteryTenths / 10.0));
    }

    private void render() {
        updateTemperature();
        boolean warming = session != null && !stopping;
        status.setText(warming ? getString(R.string.warming_status, mode.label) : lastResult);
        detail.setVisibility(mode == WarmingSession.Mode.NETWORK ? View.VISIBLE : View.GONE);
        if (mode == WarmingSession.Mode.NETWORK) {
            detail.setText(endpoint.isEmpty() ? R.string.loopback_route : R.string.wifi_route);
        }

        for (var entry : modeButtons.entrySet()) {
            TextView label = entry.getValue();
            View card = (View) label.getParent();
            boolean selected = mode == entry.getKey();
            card.setSelected(selected);
            card.setEnabled(session == null);
            card.setBackground(clickable(selected ? 0xff44291e : PANEL, selected ? ACCENT : BORDER, 14));
            label.setTextColor(selected ? ACCENT : TEXT);
        }
        networkSettings.setVisibility(mode == WarmingSession.Mode.NETWORK ? View.VISIBLE : View.GONE);
        networkSettings.setEnabled(session == null);
        action.setText(warming ? R.string.release_to_stop : R.string.hold_to_warm);
        action.setTextColor(DARK_ACCENT);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(warming ? 0xfff38b54 : ACCENT);
        action.setBackground(circle);
    }

    private static String transferLabel(WarmingSession run) {
        return String.format(Locale.getDefault(), "%.1f MiB", run.transferredBytes() / 1048576.0);
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) {
            view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        }
        return view;
    }

    private Button button(String label, int size) {
        Button view = new Button(this);
        view.setAllCaps(false);
        view.setText(label);
        view.setTextSize(size);
        view.setMinHeight(dp(48));
        view.setStateListAnimator(null);
        return view;
    }

    private void addSpace(LinearLayout parent, int height) {
        parent.addView(new View(this), new LinearLayout.LayoutParams(1, dp(height)));
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable shape(int color, int border, int radius) {
        GradientDrawable background = new GradientDrawable();
        background.setColor(color);
        background.setCornerRadius(dp(radius));
        if (border != 0) {
            background.setStroke(dp(1), border);
        }
        return background;
    }

    private RippleDrawable clickable(int color, int border, int radius) {
        return new RippleDrawable(ColorStateList.valueOf(0x44ffaa73), shape(color, border, radius), null);
    }

    private final class HoldButton extends Button {
        HoldButton(Context context) {
            super(context);
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int availableWidth = MeasureSpec.getSize(widthSpec);
            int windowHeight = dp(getResources().getConfiguration().screenHeightDp);
            int diameter = Math.min(availableWidth, Math.round(windowHeight * 0.46f));
            int exact = MeasureSpec.makeMeasureSpec(diameter, MeasureSpec.EXACTLY);
            super.onMeasure(exact, exact);
        }
    }

    private final class ActivityGraph extends View {
        private final float[] history = new float[36];
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path line = new Path();
        private final TextView value;
        private final boolean percent;
        private final int ink;
        private int next;

        ActivityGraph(Context context, TextView value, boolean percent, int ink) {
            super(context);
            this.value = value;
            this.percent = percent;
            this.ink = ink;
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(2));
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        void append(float sample) {
            history[next] = sample;
            next = (next + 1) % history.length;
            value.setText(percent ? getString(R.string.cpu_value, Math.round(sample))
                    : getString(R.string.rate_value, sample));
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float top = dp(4);
            float bottom = getHeight() - dp(2);
            float max = percent ? 100 : 1;
            if (!percent) {
                for (float sample : history) {
                    max = Math.max(max, sample);
                }
            }

            paint.setColor(BORDER);
            canvas.drawLine(0, bottom, getWidth(), bottom, paint);
            paint.setColor(ink);
            line.reset();
            for (int index = 0; index < history.length; index++) {
                float x = index * (getWidth() - 1f) / (history.length - 1);
                float y = bottom - (bottom - top) * history[(next + index) % history.length] / max;
                if (index == 0) {
                    line.moveTo(x, y);
                } else {
                    line.lineTo(x, y);
                }
            }
            canvas.drawPath(line, paint);
        }
    }
}
