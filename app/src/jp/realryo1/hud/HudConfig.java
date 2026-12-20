package jp.realryo1.hud;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * SharedPreferences で管理するHUD設定。
 */
public final class HudConfig {
    public static final String PREFS_NAME = "hud_prefs";

    public static final String KEY_SHOW_LABEL = "show_label";
    public static final String KEY_LABEL_TEXT = "label_text";
    public static final String KEY_SHOW_GPU_NAME = "show_gpu_name";
    public static final String KEY_SHOW_GPU_USAGE = "show_gpu_usage";
    public static final String KEY_SHOW_CPU_USAGE = "show_cpu_usage";
    public static final String KEY_SHOW_MEMORY = "show_memory";
    public static final String KEY_SHOW_POWER = "show_power";
    public static final String KEY_SHOW_PROCESSOR_TEMP = "show_processor_temp";
    public static final String KEY_SHOW_BATTERY_TEMP = "show_battery_temp";
    public static final String KEY_SHOW_FPS = "show_fps";
    public static final String KEY_SHOW_ACCENT_BAR = "show_accent_bar";

    public static final String KEY_POSITION = "position"; // 0=TOP, 1=BOTTOM
    public static final String KEY_INTERVAL_MS = "interval_ms";
    public static final String KEY_TEXT_SIZE_SP = "text_size_sp";
    public static final String KEY_BG_ALPHA = "bg_alpha";
    public static final String KEY_COMPACT_LABELS = "compact_labels";
    public static final String KEY_USE_ROOT = "use_root";
    public static final String KEY_BACKEND_MODE = "backend_mode"; // 0=auto, 1=root, 2=shizuku, 3=none
    public static final String KEY_THERMAL_ZONE = "thermal_zone"; // ""=auto
    public static final String KEY_FPS_TARGET_PKG = "fps_target_pkg"; // ""=foreground auto
    public static final String KEY_POWER_UNIT_MODE = "power_unit_mode"; // 0=auto, 1=uA*uV, 2=mA*mV, 3=uA*mV
    public static final String KEY_POWER_SIGN_MODE = "power_sign_mode"; // 0=auto, 1=normal, -1=invert
    public static final String KEY_AUTO_POWER_UNIT = "auto_power_unit";
    public static final String KEY_AUTO_POWER_SIGN = "auto_power_sign";
    public static final String KEY_HUD_RUNNING = "hud_running";

    public static final int POS_TOP = 0;
    public static final int POS_BOTTOM = 1;

    public static final int BACKEND_AUTO = 0;
    public static final int BACKEND_ROOT = 1;
    public static final int BACKEND_SHIZUKU = 2;
    public static final int BACKEND_NONE = 3;

    public static final int POWER_UNIT_AUTO = 0;
    public static final int POWER_UNIT_UA_UV = 1;
    public static final int POWER_UNIT_MA_MV = 2;
    public static final int POWER_UNIT_UA_MV = 3;

    public boolean showLabel;
    public String labelText;
    public boolean showGpuName;
    public boolean showGpuUsage;
    public boolean showCpuUsage;
    public boolean showMemory;
    public boolean showPower;
    public boolean showProcessorTemp;
    public boolean showBatteryTemp;
    public boolean showFps;
    public boolean showAccentBar;

    public int position;
    public int intervalMs;
    public float textSizeSp;
    public int bgAlpha;
    public boolean compactLabels;
    public boolean useRoot;
    public int backendMode;
    public String thermalZone;
    public String fpsTargetPkg;
    public int powerUnitMode;
    public int powerSignMode;

    public static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static HudConfig load(Context context) {
        SharedPreferences p = prefs(context);
        HudConfig c = new HudConfig();
        c.showLabel = p.getBoolean(KEY_SHOW_LABEL, false);
        c.labelText = p.getString(KEY_LABEL_TEXT, "");
        c.showGpuName = p.getBoolean(KEY_SHOW_GPU_NAME, true);
        c.showGpuUsage = p.getBoolean(KEY_SHOW_GPU_USAGE, true);
        c.showCpuUsage = p.getBoolean(KEY_SHOW_CPU_USAGE, true);
        c.showMemory = p.getBoolean(KEY_SHOW_MEMORY, true);
        c.showPower = p.getBoolean(KEY_SHOW_POWER, true);
        c.showProcessorTemp = p.getBoolean(KEY_SHOW_PROCESSOR_TEMP, true);
        c.showBatteryTemp = p.getBoolean(KEY_SHOW_BATTERY_TEMP, true);
        c.showFps = p.getBoolean(KEY_SHOW_FPS, true);
        c.showAccentBar = p.getBoolean(KEY_SHOW_ACCENT_BAR, true);

        c.position = p.getInt(KEY_POSITION, POS_TOP);
        c.intervalMs = p.getInt(KEY_INTERVAL_MS, 1000);
        c.textSizeSp = p.getFloat(KEY_TEXT_SIZE_SP, 11.0f);
        c.bgAlpha = p.getInt(KEY_BG_ALPHA, 180);
        c.compactLabels = p.getBoolean(KEY_COMPACT_LABELS, false);
        c.useRoot = p.getBoolean(KEY_USE_ROOT, true);
        int defaultBackend = c.useRoot ? BACKEND_AUTO : BACKEND_NONE;
        c.backendMode = p.getInt(KEY_BACKEND_MODE, defaultBackend);
        c.thermalZone = p.getString(KEY_THERMAL_ZONE, "");
        c.fpsTargetPkg = p.getString(KEY_FPS_TARGET_PKG, "");
        c.powerUnitMode = p.getInt(KEY_POWER_UNIT_MODE, POWER_UNIT_AUTO);
        c.powerSignMode = p.getInt(KEY_POWER_SIGN_MODE, 0);
        return c;
    }

    public static void saveRunning(Context context, boolean running) {
        prefs(context).edit().putBoolean(KEY_HUD_RUNNING, running).apply();
    }

    public static boolean isRunning(Context context) {
        return prefs(context).getBoolean(KEY_HUD_RUNNING, false);
    }

    public static void saveAutoPowerCalibration(Context context, int unitMode, int signMode) {
        prefs(context).edit()
                .putInt(KEY_AUTO_POWER_UNIT, unitMode)
                .putInt(KEY_AUTO_POWER_SIGN, signMode)
                .apply();
    }

    public static int getAutoPowerUnit(Context context) {
        return prefs(context).getInt(KEY_AUTO_POWER_UNIT, 0);
    }

    public static int getAutoPowerSign(Context context) {
        return prefs(context).getInt(KEY_AUTO_POWER_SIGN, 0);
    }
}
