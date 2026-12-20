package jp.realryo1.hud;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/**
 * 画面上部（または下部）に1行の色分けHUDを重ねて表示する Foreground Service。
 */
public final class HudService extends Service {
    public static final String ACTION_START = "jp.realryo1.hud.action.START";
    public static final String ACTION_STOP = "jp.realryo1.hud.action.STOP";
    public static final String ACTION_RELOAD_CONFIG = "jp.realryo1.hud.action.RELOAD_CONFIG";

    private static final String CHANNEL_ID = "hud_overlay_channel";
    private static final int NOTIFICATION_ID = 1001;

    // 添付写真準拠の色分け
    private static final int COLOR_LABEL = Color.parseColor("#FF4FA3");
    private static final int COLOR_GPU_NAME = Color.parseColor("#FF6BB5");
    private static final int COLOR_GPU_USAGE = Color.parseColor("#7BE86B");
    private static final int COLOR_CPU_USAGE = Color.parseColor("#FFB454");
    private static final int COLOR_MEMORY = Color.parseColor("#6FA8FF");
    private static final int COLOR_POWER = Color.parseColor("#FF6E9C");
    private static final int COLOR_PROC_TEMP = Color.parseColor("#F5E663");
    private static final int COLOR_BATT_TEMP = Color.parseColor("#FF9E64");
    private static final int COLOR_FPS = Color.parseColor("#F0F0F0");
    private static final int COLOR_SEP = Color.parseColor("#99DCDCDC");
    private static final int COLOR_ACCENT_BAR = Color.parseColor("#4BE05D");

    private WindowManager windowManager;
    private LinearLayout rootView;
    private LinearLayout textContainer;
    private LinearLayout row1View;
    private LinearLayout row2View;
    private TextView emptyText;
    private HudSlot slotLabel;
    private HudSlot slotGpuName;
    private HudSlot slotGpuUsage;
    private HudSlot slotCpuUsage;
    private HudSlot slotMemory;
    private HudSlot slotPower;
    private HudSlot slotProcTemp;
    private HudSlot slotBattTemp;
    private HudSlot slotFps;
    private HudSlot[] allSlots;
    private FpsGraphView fpsGraph;
    private WindowManager.LayoutParams layoutParams;
    private boolean isPortraitMode = false;
    private int renderLogCount = 0;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private HandlerThread workerThread;
    private Handler workerHandler;
    private HudSampler sampler;
    private volatile HudConfig config;
    private volatile boolean running = false;
    private volatile boolean screenOn = true;

    private final Runnable sampleTask = new Runnable() {
        @Override
        public void run() {
            if (!running || !screenOn || sampler == null) {
                return;
            }
            HudConfig c = config;
            HudMetrics m = sampler.sample(c);
            mainHandler.post(() -> {
                if (running) {
                    renderMetrics(m, c);
                }
            });
            long delay = Math.max(250L, c.intervalMs);
            if (running && screenOn && workerHandler != null) {
                workerHandler.postDelayed(this, delay);
            }
        }
    };

    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) {
                return;
            }
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                screenOn = false;
                if (workerHandler != null) {
                    workerHandler.removeCallbacks(sampleTask);
                }
            } else if (Intent.ACTION_SCREEN_ON.equals(intent.getAction())) {
                screenOn = true;
                scheduleSamplingNow();
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        config = HudConfig.load(this);
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        sampler = new HudSampler(this);

        workerThread = new HandlerThread("hud-sampler");
        workerThread.start();
        workerHandler = new Handler(workerThread.getLooper());

        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(screenReceiver, filter);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = (intent != null) ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(action)) {
            stopSelf();
            return START_NOT_STICKY;
        }

        if (!Settings.canDrawOverlays(this)) {
            HudConfig.saveRunning(this, false);
            stopSelf();
            return START_NOT_STICKY;
        }

        config = HudConfig.load(this);

        if (ACTION_RELOAD_CONFIG.equals(action) && running) {
            applyConfigToView(config);
            scheduleSamplingNow();
            return START_STICKY;
        }

        startForegroundNotification();
        if (!running) {
            running = true;
            HudConfig.saveRunning(this, true);
            createOverlayView();
            applyConfigToView(config);
            scheduleSamplingNow();
        } else {
            applyConfigToView(config);
            scheduleSamplingNow();
        }
        return START_STICKY;
    }

    private void scheduleSamplingNow() {
        if (!running || !screenOn || workerHandler == null) {
            return;
        }
        workerHandler.removeCallbacks(sampleTask);
        workerHandler.post(sampleTask);
    }

    private void startForegroundNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "HUD Overlay", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            ch.setDescription("画面上にステータスHUDを表示しています");
            nm.createNotificationChannel(ch);
        }

        Intent openIntent = new Intent(this, MainActivity.class);
        PendingIntent openPi = PendingIntent.getActivity(
                this, 0, openIntent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Intent stopIntent = new Intent(this, HudService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(
                this, 1, stopIntent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Notification.Builder nb = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        nb.setSmallIcon(R.drawable.ic_stat_hud)
                .setContentTitle(getString(R.string.app_name))
                .setContentText("HUDオーバーレイ表示中")
                .setOngoing(true)
                .setContentIntent(openPi)
                .addAction(new Notification.Action.Builder(null, "停止", stopPi).build());

        Notification n = nb.build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, n);
        }
    }

    private void createOverlayView() {
        if (rootView != null) {
            return;
        }

        rootView = new LinearLayout(this);
        rootView.setGravity(Gravity.CENTER_VERTICAL);
        int padH = dp(8);
        int padV = dp(2);
        rootView.setPadding(padH, padV, padH, padV);

        textContainer = new LinearLayout(this);
        textContainer.setOrientation(LinearLayout.VERTICAL);

        row1View = new LinearLayout(this);
        row1View.setOrientation(LinearLayout.HORIZONTAL);
        row1View.setGravity(Gravity.CENTER_VERTICAL);
        textContainer.addView(row1View, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        row2View = new LinearLayout(this);
        row2View.setOrientation(LinearLayout.HORIZONTAL);
        row2View.setGravity(Gravity.CENTER_VERTICAL);
        row2View.setVisibility(View.GONE);
        LinearLayout.LayoutParams row2Lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        row2Lp.topMargin = dp(1);
        textContainer.addView(row2View, row2Lp);

        emptyText = makeHudTextView();
        emptyText.setText("HUD starting...");
        emptyText.setTextColor(Color.WHITE);
        textContainer.addView(emptyText, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        slotLabel = new HudSlot(COLOR_LABEL, true);
        slotGpuName = new HudSlot(COLOR_GPU_NAME, true);
        slotGpuUsage = new HudSlot(COLOR_GPU_USAGE, false);
        slotCpuUsage = new HudSlot(COLOR_CPU_USAGE, false);
        slotMemory = new HudSlot(COLOR_MEMORY, false);
        slotPower = new HudSlot(COLOR_POWER, false);
        slotProcTemp = new HudSlot(COLOR_PROC_TEMP, false);
        slotBattTemp = new HudSlot(COLOR_BATT_TEMP, false);
        slotFps = new HudSlot(COLOR_FPS, false);
        allSlots = new HudSlot[] {
            slotLabel, slotGpuName, slotGpuUsage, slotCpuUsage, slotMemory,
            slotPower, slotProcTemp, slotBattTemp, slotFps
        };

        fpsGraph = new FpsGraphView(this, COLOR_ACCENT_BAR, dp(1.5f));

        rootView.addView(textContainer);
        rootView.addView(fpsGraph);

        int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;

        int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;

        layoutParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                type,
                flags,
                PixelFormat.TRANSLUCENT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            layoutParams.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        layoutParams.gravity = Gravity.TOP | Gravity.FILL_HORIZONTAL;

        applyOrientationLayout(isPortrait());

        try {
            windowManager.addView(rootView, layoutParams);
        } catch (Throwable t) {
            rootView = null;
            HudConfig.saveRunning(this, false);
            stopSelf();
        }
    }

    private TextView makeHudTextView() {
        TextView tv = new TextView(this);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setFontFeatureSettings("tnum");
        tv.setIncludeFontPadding(false);
        tv.setShadowLayer(2f, 0f, 1f, Color.BLACK);
        return tv;
    }

    private boolean isPortrait() {
        Configuration cfg = getResources().getConfiguration();
        return cfg.orientation == Configuration.ORIENTATION_PORTRAIT;
    }

    private void applyOrientationLayout(boolean portrait) {
        if (rootView == null || textContainer == null || fpsGraph == null) {
            return;
        }
        isPortraitMode = portrait;
        if (portrait) {
            // 縦画面: 2行テキスト + 下段全幅FPSグラフ
            rootView.setOrientation(LinearLayout.VERTICAL);
            rootView.setGravity(Gravity.START);
            rootView.setPadding(dp(8), dp(3), dp(8), dp(3));

            LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            textContainer.setLayoutParams(textLp);

            attachSlotsToRows(true);

            LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(10));
            barLp.leftMargin = 0;
            barLp.topMargin = dp(2);
            fpsGraph.setLayoutParams(barLp);
        } else {
            // 横画面: 写真準拠の1行テキスト + 右端FPSグラフ
            rootView.setOrientation(LinearLayout.HORIZONTAL);
            rootView.setGravity(Gravity.CENTER_VERTICAL);
            rootView.setPadding(dp(8), dp(2), dp(8), dp(2));

            LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            textContainer.setLayoutParams(textLp);
            row2View.setVisibility(View.GONE);

            attachSlotsToRows(false);

            LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(0, dp(14), 1f);
            barLp.leftMargin = dp(8);
            barLp.topMargin = 0;
            fpsGraph.setLayoutParams(barLp);
        }
        updateSlotWidths(config);
    }

    private void attachSlotsToRows(boolean portrait) {
        if (row1View == null || row2View == null || allSlots == null) {
            return;
        }
        row1View.removeAllViews();
        row2View.removeAllViews();
        HudSlot[] group1 = { slotLabel, slotGpuName, slotGpuUsage, slotCpuUsage, slotMemory };
        HudSlot[] group2 = { slotPower, slotProcTemp, slotBattTemp, slotFps };
        for (HudSlot s : group1) {
            s.attachTo(row1View);
        }
        LinearLayout target2 = portrait ? row2View : row1View;
        for (HudSlot s : group2) {
            s.attachTo(target2);
        }
    }

    private void updateSlotWidths(HudConfig c) {
        if (allSlots == null || c == null) {
            return;
        }
        boolean compact = c.compactLabels || isPortraitMode;
        slotLabel.setFixedWidthFor(null);
        slotGpuName.setFixedWidthFor(null);
        slotGpuUsage.setFixedWidthFor("GPU 888%");
        slotCpuUsage.setFixedWidthFor("CPU 888%");
        slotMemory.setFixedWidthFor(compact ? "Mem 888%" : "Memory 888%");
        slotPower.setFixedWidthFor(compact ? "Pwr 88.8W+" : "Power consumption 88.8W+");
        slotProcTemp.setFixedWidthFor(compact ? "CPU 88.8°C" : "Processor 88.8°C");
        slotBattTemp.setFixedWidthFor(compact ? "Batt 88.8°C" : "Battery 88.8°C");
        slotFps.setFixedWidthFor(compact ? "FPS 888" : "Frame rate 888");
    }

    private final class HudSlot {
        final TextView sepView;
        final TextView valueView;
        final boolean dynamicWidth;
        private String lastSample = "";

        HudSlot(int color, boolean dynamicWidth) {
            this.dynamicWidth = dynamicWidth;
            sepView = makeHudTextView();
            sepView.setText(" | ");
            sepView.setTextColor(COLOR_SEP);
            sepView.setVisibility(View.GONE);

            valueView = makeHudTextView();
            valueView.setTextColor(color);
            valueView.setVisibility(View.GONE);
        }

        void attachTo(LinearLayout parent) {
            parent.addView(sepView, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
            parent.addView(valueView, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
        }

        void setTextSizeSp(float sp) {
            sepView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
            valueView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        }

        void setFixedWidthFor(String sampleText) {
            if (dynamicWidth || sampleText == null) {
                lastSample = "";
                valueView.getLayoutParams().width = LinearLayout.LayoutParams.WRAP_CONTENT;
                return;
            }
            if (!sampleText.equals(lastSample)) {
                lastSample = sampleText;
            }
            float w = valueView.getPaint().measureText(sampleText);
            int targetPx = (int) Math.ceil(w) + dp(1);
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) valueView.getLayoutParams();
            if (lp.width != targetPx) {
                lp.width = targetPx;
                valueView.setLayoutParams(lp);
            }
        }

        void ensureMinWidthFor(String sampleText) {
            if (sampleText == null || sampleText.equals(lastSample)) {
                return;
            }
            setFixedWidthFor(sampleText);
        }

        boolean show(String text, boolean showSeparator) {
            valueView.setText(text);
            valueView.setVisibility(View.VISIBLE);
            sepView.setVisibility(showSeparator ? View.VISIBLE : View.GONE);
            return true;
        }

        void hide() {
            valueView.setVisibility(View.GONE);
            sepView.setVisibility(View.GONE);
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (running && rootView != null) {
            boolean portrait = (newConfig.orientation == Configuration.ORIENTATION_PORTRAIT);
            if (portrait != isPortraitMode) {
                applyOrientationLayout(portrait);
                scheduleSamplingNow();
            }
        }
    }

    private void applyConfigToView(HudConfig c) {
        if (rootView == null || layoutParams == null) {
            return;
        }
        int alpha = Math.max(0, Math.min(255, c.bgAlpha));
        rootView.setBackgroundColor(Color.argb(alpha, 0, 0, 0));
        float sp = Math.max(8f, Math.min(20f, c.textSizeSp));
        emptyText.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        for (HudSlot s : allSlots) {
            s.setTextSizeSp(sp);
        }
        fpsGraph.setVisibility(c.showAccentBar ? View.VISIBLE : View.GONE);
        applyOrientationLayout(isPortrait());

        int targetGravity = (c.position == HudConfig.POS_BOTTOM)
                ? (Gravity.BOTTOM | Gravity.FILL_HORIZONTAL)
                : (Gravity.TOP | Gravity.FILL_HORIZONTAL);
        if (layoutParams.gravity != targetGravity) {
            layoutParams.gravity = targetGravity;
            try {
                windowManager.updateViewLayout(rootView, layoutParams);
            } catch (Throwable ignored) {
            }
        }
    }

    private void renderMetrics(HudMetrics m, HudConfig c) {
        if (row1View == null || row2View == null || allSlots == null) {
            return;
        }
        boolean portrait = isPortraitMode;
        boolean compact = c.compactLabels || portrait;

        boolean hasRow1 = false;
        boolean hasRow2 = false;

        // 上段グループ: ラベル / GPU名 / GPU% / CPU% / Memory%
        if (c.showLabel && c.labelText != null && !c.labelText.trim().isEmpty()) {
            slotLabel.show(c.labelText.trim(), hasRow1);
            hasRow1 = true;
        } else {
            slotLabel.hide();
        }
        if (c.showGpuName && m.gpuName != null && !m.gpuName.isEmpty()) {
            slotGpuName.show(m.gpuName, hasRow1);
            hasRow1 = true;
        } else {
            slotGpuName.hide();
        }
        if (c.showGpuUsage && m.gpuUsagePct >= 0) {
            slotGpuUsage.show(String.format(Locale.US, "GPU %d%%", m.gpuUsagePct), hasRow1);
            hasRow1 = true;
        } else {
            slotGpuUsage.hide();
        }
        if (c.showCpuUsage && m.cpuUsagePct >= 0) {
            String cpuLabel = m.cpuIsProcess ? "CPU(app)" : "CPU";
            slotCpuUsage.ensureMinWidthFor(cpuLabel + " 888%");
            slotCpuUsage.show(String.format(Locale.US, "%s %d%%", cpuLabel, m.cpuUsagePct), hasRow1);
            hasRow1 = true;
        } else {
            slotCpuUsage.hide();
        }
        if (c.showMemory && m.memUsagePct >= 0) {
            slotMemory.show(String.format(Locale.US, "%s %d%%", compact ? "Mem" : "Memory", m.memUsagePct), hasRow1);
            hasRow1 = true;
        } else {
            slotMemory.hide();
        }

        // 下段グループ（横画面では row1 にそのまま連結）: Power / Processor温度 / Battery温度 / FPS
        boolean hasGroup2 = portrait ? hasRow2 : hasRow1;
        if (c.showPower && m.powerWatts >= 0f) {
            String label = compact ? "Pwr" : "Power consumption";
            String suffix = m.charging ? "W+" : "W";
            slotPower.show(String.format(Locale.US, "%s %.1f%s", label, m.powerWatts, suffix), hasGroup2);
            hasGroup2 = true;
        } else {
            slotPower.hide();
        }
        if (c.showProcessorTemp && m.procTempC > -100f) {
            String label = compact ? "CPU" : "Processor";
            slotProcTemp.show(String.format(Locale.US, "%s %.1f°C", label, m.procTempC), hasGroup2);
            hasGroup2 = true;
        } else {
            slotProcTemp.hide();
        }
        if (c.showBatteryTemp && m.battTempC > -100f) {
            String label = compact ? "Batt" : "Battery";
            slotBattTemp.show(String.format(Locale.US, "%s %.1f°C", label, m.battTempC), hasGroup2);
            hasGroup2 = true;
        } else {
            slotBattTemp.hide();
        }
        if (c.showFps) {
            String label = compact ? "FPS" : "Frame rate";
            String value = (m.fps >= 0) ? String.valueOf(m.fps) : "--";
            slotFps.show(label + " " + value, hasGroup2);
            hasGroup2 = true;
        } else {
            slotFps.hide();
        }

        if (portrait) {
            hasRow2 = hasGroup2;
            if (!hasRow1 && !hasRow2) {
                emptyText.setText("HUD (表示可能な項目がありません)");
                emptyText.setVisibility(View.VISIBLE);
                row1View.setVisibility(View.GONE);
                row2View.setVisibility(View.GONE);
            } else {
                emptyText.setVisibility(View.GONE);
                row1View.setVisibility(hasRow1 ? View.VISIBLE : View.GONE);
                row2View.setVisibility(hasRow2 ? View.VISIBLE : View.GONE);
            }
        } else {
            hasRow1 = hasGroup2;
            if (!hasRow1) {
                emptyText.setText("HUD (表示可能な項目がありません)");
                emptyText.setVisibility(View.VISIBLE);
                row1View.setVisibility(View.GONE);
            } else {
                emptyText.setVisibility(View.GONE);
                row1View.setVisibility(View.VISIBLE);
            }
            row2View.setVisibility(View.GONE);
        }

        if (fpsGraph != null && c.showAccentBar) {
            fpsGraph.addSample(Math.max(0, m.fps));
        }
        if (renderLogCount < 3) {
            renderLogCount++;
            android.util.Log.d("FrameHUD", "render portrait=" + portrait
                    + " showPower=" + c.showPower + " pwr=" + m.powerWatts
                    + " showProcTemp=" + c.showProcessorTemp + " procTemp=" + m.procTempC
                    + " fps=" + m.fps);
        }
    }

    private static void appendSegment(SpannableStringBuilder sb, String text, int color) {
        if (sb.length() > 0) {
            int sepStart = sb.length();
            sb.append(" | ");
            sb.setSpan(new ForegroundColorSpan(COLOR_SEP), sepStart, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        int start = sb.length();
        sb.append(text);
        sb.setSpan(new ForegroundColorSpan(color), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private float dp(float v) {
        return TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    /**
     * 右端に表示するフレームレート推移の折れ線グラフ（スパークライン）。
     */
    private static final class FpsGraphView extends View {
        private static final int MAX_SAMPLES = 60;
        private final int[] samples = new int[MAX_SAMPLES];
        private int count = 0;
        private int head = 0;
        private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint basePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        FpsGraphView(Context context, int color, float strokeWidthPx) {
            super(context);
            linePaint.setColor(color);
            linePaint.setStyle(Paint.Style.STROKE);
            linePaint.setStrokeWidth(Math.max(1.5f, strokeWidthPx));
            linePaint.setStrokeJoin(Paint.Join.ROUND);
            linePaint.setStrokeCap(Paint.Cap.ROUND);

            basePaint.setColor(Color.argb(60, Color.red(color), Color.green(color), Color.blue(color)));
            basePaint.setStyle(Paint.Style.STROKE);
            basePaint.setStrokeWidth(1f);
        }

        void addSample(int fps) {
            samples[head] = Math.max(0, fps);
            head = (head + 1) % MAX_SAMPLES;
            if (count < MAX_SAMPLES) {
                count++;
            }
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int w = getWidth();
            int h = getHeight();
            if (w <= 4 || h <= 4) {
                return;
            }
            float padY = linePaint.getStrokeWidth();
            float usableH = Math.max(1f, h - padY * 2f);

            // ベースライン
            canvas.drawLine(0f, h - padY, w, h - padY, basePaint);

            if (count == 0) {
                canvas.drawLine(0f, h * 0.5f, w, h * 0.5f, basePaint);
                return;
            }

            int maxFps = 60;
            for (int i = 0; i < count; i++) {
                int idx = (head - count + i + MAX_SAMPLES) % MAX_SAMPLES;
                if (samples[idx] > maxFps) {
                    maxFps = samples[idx];
                }
            }
            // 上限を少し余裕のある値（60 / 90 / 120 / 144 ...）に揃える
            float ceilFps;
            if (maxFps <= 60) ceilFps = 65f;
            else if (maxFps <= 90) ceilFps = 95f;
            else if (maxFps <= 120) ceilFps = 128f;
            else ceilFps = maxFps * 1.1f;

            if (count == 1) {
                int v = samples[(head - 1 + MAX_SAMPLES) % MAX_SAMPLES];
                float y = padY + usableH * (1f - Math.min(1f, v / ceilFps));
                canvas.drawLine(0f, y, w, y, linePaint);
                return;
            }

            path.reset();
            int slots = MAX_SAMPLES - 1;
            int offset = MAX_SAMPLES - count;
            for (int i = 0; i < count; i++) {
                int idx = (head - count + i + MAX_SAMPLES) % MAX_SAMPLES;
                float x = (float) (offset + i) / slots * w;
                float norm = Math.max(0f, Math.min(1f, samples[idx] / ceilFps));
                float y = padY + usableH * (1f - norm);
                if (i == 0) {
                    path.moveTo(x, y);
                } else {
                    path.lineTo(x, y);
                }
            }
            canvas.drawPath(path, linePaint);
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        HudConfig.saveRunning(this, false);
        if (workerHandler != null) {
            workerHandler.removeCallbacks(sampleTask);
        }
        try {
            unregisterReceiver(screenReceiver);
        } catch (Throwable ignored) {
        }
        if (rootView != null && windowManager != null) {
            try {
                windowManager.removeView(rootView);
            } catch (Throwable ignored) {
            }
            rootView = null;
        }
        if (sampler != null) {
            final HudSampler s = sampler;
            sampler = null;
            new Thread(s::shutdown, "hud-shutdown").start();
        }
        if (workerThread != null) {
            workerThread.quitSafely();
            workerThread = null;
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
