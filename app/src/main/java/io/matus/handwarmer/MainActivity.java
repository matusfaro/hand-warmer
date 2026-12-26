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
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.Locale;

public final class MainActivity extends Activity {
    private static final int BACKGROUND = 0xff15110f;
    private static final int PANEL = 0xff221a16;
    private static final int BORDER = 0xff49372d;
    private static final int TEXT = 0xffffefe5;
    private static final int MUTED = 0xffcfb4a5;
    private static final int ACCENT = 0xffffaa73;
    private static final int UNKNOWN_TEMPERATURE = Integer.MIN_VALUE;
    private static final int SAMPLE_MS = 400;
    private static final int TEMPERATURE_SAMPLE_MS = 250;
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

    private final EnumSet<WarmingSession.Mode> modes = EnumSet.allOf(WarmingSession.Mode.class);
    private final ThermalSensors thermalSensors = new ThermalSensors();
    private final ExecutorService sensorReader = Executors.newSingleThreadExecutor();
    private final Runnable pollSensors = this::pollSensors;
    private Map<String, ThermalSensors.Reading> sensors = Map.of();
    private String preferredSensor = ThermalSensors.CPU_HOTSPOT;
    private boolean pollingSensors;
    private boolean diagnosticsAllowed;
    private boolean awaitingThermalReading;
    private ThermalSensors.Reading displayedReading;
    private int sensorGeneration;
    private boolean locked;
    private float holdX;
    private float holdY;
    private WarmingSession session;
    private int batteryTenths = UNKNOWN_TEMPERATURE;
    private boolean stopping;
    private String lastResult = "Ready";

    private WarmingSession sampledSession;
    private long sampledAt;
    private long sampledCpu;
    private long sampledMemory;
    private long sampledNetwork;
    private int heldPointer = MotionEvent.INVALID_POINTER_ID;

    private ActivityGraph cpuGraph;
    private ActivityGraph memoryGraph;
    private ActivityGraph networkGraph;
    private PhoneHeatView phoneHeat;
    private TextView cpuTemperature;
    private TextView cpuTemperatureLabel;
    private TextView skinTemperature;
    private TextView status;
    private TextView sensorLabel;
    private HoldButton action;

    @Override
    public void onCreate(Bundle savedState) {
        super.onCreate(savedState);
        if (savedState != null) {
            preferredSensor = savedState.getString("temperature_sensor", ThermalSensors.CPU_HOTSPOT);
            var savedModes = savedState.getStringArrayList("selected_modes");
            if (savedModes != null) {
                modes.clear();
                for (String name : savedModes) {
                    modes.add(WarmingSession.Mode.valueOf(name));
                }
            }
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
        diagnosticsAllowed = checkSelfPermission("android.permission.DUMP")
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
        pollingSensors = true;
        awaitingThermalReading = true;
        updateTemperature();
        pollSensors();
    }

    @Override
    protected void onPause() {
        endWarming("Stopped");
        super.onPause();
    }

    @Override
    protected void onStop() {
        unregisterReceiver(batteryReceiver);
        main.removeCallbacks(sample);
        pollingSensors = false;
        sensorGeneration++;
        main.removeCallbacks(pollSensors);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        sensorReader.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus) {
            endWarming("Stopped");
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        var selected = new ArrayList<String>();
        for (WarmingSession.Mode mode : modes) {
            selected.add(mode.name());
        }
        outState.putStringArrayList("selected_modes", selected);
        outState.putString("temperature_sensor", preferredSensor);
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
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout content = column();
        content.setPadding(dp(18), dp(16), dp(18), dp(16));
        scroll.addView(content);

        TextView title = text("Hand Warmer", 32, TEXT, true);
        title.setAccessibilityHeading(true);
        content.addView(title);
        addSpace(content, 8);
        LinearLayout thermometer = column();
        thermometer.setPadding(dp(14), dp(8), dp(14), dp(8));
        thermometer.setBackground(clickable(PANEL, BORDER, 16));
        thermometer.setFocusable(true);
        thermometer.setOnClickListener(view -> showSensors());
        content.addView(thermometer);
        LinearLayout diagram = new LinearLayout(this);
        diagram.setGravity(Gravity.CENTER_VERTICAL);
        thermometer.addView(diagram);
        phoneHeat = new PhoneHeatView(this);
        diagram.addView(phoneHeat, new LinearLayout.LayoutParams(dp(76), dp(108)));

        LinearLayout readings = column();
        LinearLayout.LayoutParams readingsLayout = new LinearLayout.LayoutParams(0, -2, 1);
        readingsLayout.setMarginStart(dp(14));
        diagram.addView(readings, readingsLayout);
        cpuTemperatureLabel = text("", 12, MUTED, true);
        readings.addView(cpuTemperatureLabel);
        cpuTemperature = text("", 25, TEXT, true);
        readings.addView(cpuTemperature);
        addSpace(readings, 4);
        readings.addView(text(getString(R.string.skin_outside), 12, MUTED, true));
        skinTemperature = text("", 25, TEXT, true);
        readings.addView(skinTemperature);

        sensorLabel = text("", 12, MUTED, true);
        thermometer.addView(sensorLabel);
        addSpace(content, 12);

        LinearLayout modes = new LinearLayout(this);
        content.addView(modes, new LinearLayout.LayoutParams(-1, -2));
        for (WarmingSession.Mode option : WarmingSession.Mode.values()) {
            if (option != WarmingSession.Mode.CPU) {
                modes.addView(new View(this), new LinearLayout.LayoutParams(dp(6), 1));
            }
            addMode(modes, option);
        }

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

        LinearLayout bottom = column();
        bottom.setPadding(dp(18), dp(4), dp(18), dp(14));
        root.addView(bottom, new LinearLayout.LayoutParams(-1, -2));
        status = text("", 14, MUTED, true);
        status.setGravity(Gravity.CENTER);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        bottom.addView(status);
        addSpace(bottom, 6);

        action = new HoldButton(this);
        action.setAllCaps(false);
        action.setTextSize(28);
        action.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        action.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        action.setStateListAnimator(null);
        action.setOnTouchListener(this::handleHold);
        action.setOnKeyListener(this::handleHoldKey);
        action.setOnClickListener(view -> {
            if (locked) {
                endWarming("Stopped");
            }
        });
        LinearLayout.LayoutParams buttonLayout = new LinearLayout.LayoutParams(-2, -2);
        buttonLayout.gravity = Gravity.CENTER_HORIZONTAL;
        bottom.addView(action, buttonLayout);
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
            if (!modes.remove(option)) {
                modes.add(option);
            }
            lastResult = modes.isEmpty() ? "Select a mode" : "Ready";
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
                holdX = event.getX();
                holdY = event.getY();
                if (insideButton(holdX, holdY)) {
                    if (locked) {
                        view.performClick();
                    } else if (session == null) {
                        heldPointer = event.getPointerId(0);
                        start();
                    }
                }
            }
            case MotionEvent.ACTION_MOVE -> {
                int index = event.findPointerIndex(heldPointer);
                if (index >= 0 && session != null && !stopping && !locked) {
                    float x = event.getX(index);
                    float y = event.getY(index);
                    float horizontal = Math.abs(x - holdX);
                    float vertical = Math.abs(y - holdY);
                    if (horizontal >= Math.min(dp(60), action.getWidth() * 0.2f)
                            && horizontal >= vertical * 1.5f) {
                        locked = true;
                        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                        render();
                    } else if (!insideButton(x, y) && vertical > horizontal) {
                        endWarming("Released");
                    }
                }
            }
            case MotionEvent.ACTION_POINTER_UP -> {
                if (event.getPointerId(event.getActionIndex()) == heldPointer) {
                    releaseTouch();
                }
            }
            case MotionEvent.ACTION_UP -> releaseTouch();
            case MotionEvent.ACTION_CANCEL -> {
                if (heldPointer != MotionEvent.INVALID_POINTER_ID) {
                    endWarming("Stopped");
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
            if (locked) {
                endWarming("Stopped");
            } else {
                start();
            }
        } else if (event.getAction() == KeyEvent.ACTION_UP && !locked
                && heldPointer == MotionEvent.INVALID_POINTER_ID) {
            endWarming("Released");
        }
        return true;
    }

    private void releaseTouch() {
        if (heldPointer != MotionEvent.INVALID_POINTER_ID) {
            heldPointer = MotionEvent.INVALID_POINTER_ID;
            if (!locked) {
                stop("Released");
            }
        }
    }

    private void endWarming(String reason) {
        heldPointer = MotionEvent.INVALID_POINTER_ID;
        locked = false;
        stop(reason);
    }

    private void start() {
        if (session != null || modes.isEmpty()) {
            return;
        }

        session = new WarmingSession(modes, (run, result) ->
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
        if (run.transferredBytes() > 0) {
            lastResult += " · " + transferLabel(run);
        }
        session = null;
        stopping = false;
        locked = false;
        heldPointer = MotionEvent.INVALID_POINTER_ID;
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

    private void pollSensors() {
        int generation = sensorGeneration;
        long started = SystemClock.uptimeMillis();
        boolean canReadDiagnostics = diagnosticsAllowed;
        sensorReader.execute(() -> {
            Map<String, ThermalSensors.Reading> readings = thermalSensors.read(canReadDiagnostics);
            main.post(() -> {
                if (pollingSensors && generation == sensorGeneration) {
                    sensors = readings;
                    awaitingThermalReading = false;
                    updateTemperature();
                    main.postAtTime(pollSensors, started + TEMPERATURE_SAMPLE_MS);
                }
            });
        });
    }

    private ThermalSensors.Reading currentReading() {
        var preferred = sensors.get(preferredSensor);
        if (preferred != null) {
            return preferred;
        }
        if (!ThermalSensors.BATTERY.equals(preferredSensor)) {
            var hotspot = sensors.get(ThermalSensors.CPU_HOTSPOT);
            if (hotspot != null) {
                return hotspot;
            }
            var processor = sensors.get(ThermalSensors.PROCESSOR);
            if (processor != null) {
                return processor;
            }
            for (var reading : sensors.values()) {
                if (reading.type() == 0) {
                    return reading;
                }
            }
        }
        if (awaitingThermalReading && ThermalSensors.CPU_HOTSPOT.equals(preferredSensor)) {
            return new ThermalSensors.Reading(ThermalSensors.CPU_HOTSPOT, 0, Float.NaN);
        }
        return new ThermalSensors.Reading(ThermalSensors.BATTERY, 2,
                batteryTenths == UNKNOWN_TEMPERATURE ? Float.NaN : batteryTenths / 10f);
    }

    private void showSensors() {
        var available = new LinkedHashMap<String, ThermalSensors.Reading>();
        var hotspot = sensors.get(ThermalSensors.CPU_HOTSPOT);
        if (hotspot != null) {
            available.put(hotspot.name(), hotspot);
        }
        available.putAll(sensors);
        available.put(ThermalSensors.BATTERY, new ThermalSensors.Reading(ThermalSensors.BATTERY, 2,
                batteryTenths == UNKNOWN_TEMPERATURE ? Float.NaN : batteryTenths / 10f));
        var readings = new ArrayList<>(available.values());
        var labels = new String[readings.size()];
        int selected = -1;
        String current = currentReading().name();
        for (int index = 0; index < readings.size(); index++) {
            var reading = readings.get(index);
            labels[index] = reading.label() + "  ·  " + formatTemperature(reading.celsius());
            if (reading.name().equals(current)) {
                selected = index;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.temperature_sensor)
                .setSingleChoiceItems(labels, selected, (dialog, index) -> {
                    preferredSensor = readings.get(index).name();
                    updateTemperature();
                    dialog.dismiss();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private String formatTemperature(float celsius) {
        return Float.isFinite(celsius) ? getString(R.string.temperature_value, celsius) : "—";
    }

    private void updateTemperature() {
        var hotspot = sensors.get(ThermalSensors.CPU_HOTSPOT);
        var processor = hotspot == null ? sensors.get(ThermalSensors.PROCESSOR) : hotspot;
        var skin = sensors.get("SKIN");
        if (skin == null) {
            for (var sensor : sensors.values()) {
                if (sensor.type() == 3) {
                    skin = sensor;
                    break;
                }
            }
        }
        float cpu = processor == null ? Float.NaN : processor.celsius();
        float surface = skin == null ? Float.NaN : skin.celsius();
        phoneHeat.setTemperatures(cpu, surface);
        setTextIfChanged(cpuTemperatureLabel, getString(hotspot == null && processor != null
                ? R.string.processor_inside : R.string.hotspot_inside));
        setTextIfChanged(cpuTemperature, formatTemperature(cpu));
        cpuTemperature.setTextColor(PhoneHeatView.cpuColor(cpu));
        setTextIfChanged(skinTemperature, formatTemperature(surface));
        skinTemperature.setTextColor(PhoneHeatView.skinColor(surface));

        var reading = currentReading();
        boolean alreadyShown = (processor != null && reading.name().equals(processor.name()))
                || (skin != null && reading.name().equals(skin.name()));
        setTextIfChanged(sensorLabel, alreadyShown
                ? getString(R.string.flame_sensor_label, reading.label())
                : getString(R.string.flame_sensor_with_value, reading.label(),
                        formatTemperature(reading.celsius())));
        if (!reading.equals(displayedReading)) {
            displayedReading = reading;
            action.setReading(reading);
        }
    }

    private static void setTextIfChanged(TextView view, String value) {
        if (!value.contentEquals(view.getText())) {
            view.setText(value);
        }
    }

    private void render() {
        updateTemperature();
        boolean warming = session != null && !stopping;
        status.setText(warming ? getString(locked ? R.string.locked_status : R.string.hold_status) : lastResult);

        for (var entry : modeButtons.entrySet()) {
            TextView label = entry.getValue();
            View card = (View) label.getParent();
            boolean selected = modes.contains(entry.getKey());
            card.setSelected(selected);
            card.setEnabled(session == null);
            card.setBackground(clickable(selected ? 0xff44291e : PANEL, selected ? ACCENT : BORDER, 14));
            label.setTextColor(selected ? ACCENT : TEXT);
        }
        action.setText(warming ? (locked ? R.string.tap_to_stop : R.string.slide_to_lock)
                : R.string.hold_to_warm);
        action.setTextColor(TEXT);
        action.setFire(warming);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(warming ? 0xff4a271b : 0xff2c1c16);
        circle.setStroke(dp(locked ? 3 : 2), locked ? 0xffffcc8b : ACCENT);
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
        private final Fireplace fireplace = new Fireplace();
        private ThermalSensors.Reading reading;
        private boolean lit;
        private long litAt;

        HoldButton(Context context) {
            super(context);
        }

        void setReading(ThermalSensors.Reading reading) {
            this.reading = reading;
            invalidate();
        }

        void setFire(boolean lit) {
            if (lit && !this.lit) {
                litAt = SystemClock.elapsedRealtime();
            }
            this.lit = lit;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float scale = getWidth() / 260f;
            long elapsed = SystemClock.elapsedRealtime() - litAt;
            canvas.save();
            canvas.translate((getWidth() - 172 * scale) / 2, 37 * scale);
            canvas.scale(scale, scale);
            fireplace.draw(canvas, reading, lit, elapsed);
            canvas.restore();
            super.onDraw(canvas);
            if (lit) {
                postInvalidateDelayed(40);
            }
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int availableWidth = MeasureSpec.getSize(widthSpec);
            int windowHeight = dp(getResources().getConfiguration().screenHeightDp);
            int diameter = Math.min(availableWidth, Math.round(windowHeight * 0.46f));
            int exact = MeasureSpec.makeMeasureSpec(diameter, MeasureSpec.EXACTLY);
            int bottomPadding = Math.round(diameter * 0.15f);
            if (getPaddingBottom() != bottomPadding) {
                setPadding(dp(6), 0, dp(6), bottomPadding);
            }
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
