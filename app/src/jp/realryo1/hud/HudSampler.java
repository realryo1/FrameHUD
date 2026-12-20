package jp.realryo1.hud;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.os.BatteryManager;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 各センサー値・sysfs・/proc・SurfaceFlinger レイテンシから HUD メトリクスを収集する。
 */
public final class HudSampler {
    private static final String TAG = "FrameHUD";
    private final Context context;
    private final ActivityManager am;
    private final BatteryManager bm;
    private final double clockTick;
    private final int cpuCores;
    private final RootClient rootClient = new RootClient();

    private RootClient.ProbeResult probeResult;
    private boolean probeAttempted = false;
    private long lastProbeAttemptMs = 0L;
    private int currentBackendMode = HudConfig.BACKEND_AUTO;

    private String cachedGpuName = "";
    private long prevTotalCpu = -1;
    private long prevIdleCpu = -1;
    private long prevProcWallNs = 0;
    private long prevProcTicks = -1;

    private String cachedFocusPkg = "";
    private String cachedLayerName = null;
    private int layerRefreshCounter = 0;
    private int emptyLatencyStreak = 0;
    private int lastValidFps = -1;
    private long lastValidFpsMs = 0L;
    private long lastFrameTimestampNs = -1L;

    public HudSampler(Context context) {
        this.context = context.getApplicationContext();
        this.am = (ActivityManager) this.context.getSystemService(Context.ACTIVITY_SERVICE);
        this.bm = (BatteryManager) this.context.getSystemService(Context.BATTERY_SERVICE);
        long tck = 100L;
        try {
            tck = Os.sysconf(OsConstants._SC_CLK_TCK);
        } catch (Throwable ignored) {
        }
        this.clockTick = Math.max(1.0, tck);
        this.cpuCores = Math.max(1, Runtime.getRuntime().availableProcessors());
        this.cachedGpuName = queryGpuName();
    }

    public RootClient.ProbeResult getProbeResult() {
        return probeResult;
    }

    public void initBackend(int backendMode) {
        this.currentBackendMode = backendMode;
        this.lastProbeAttemptMs = SystemClock.elapsedRealtime();
        rootClient.setRequestedMode(backendMode);
        if (backendMode == HudConfig.BACKEND_NONE) {
            rootClient.close();
            probeResult = null;
            probeAttempted = false;
            return;
        }
        probeResult = rootClient.probe();
        probeAttempted = true;
        Log.d(TAG, "probe backend=" + probeResult.backend + " ok=" + probeResult.ok
                + " id=" + probeResult.idLine
                + " gpuPath=" + probeResult.gpuBusyPath
                + " tzAuto=" + probeResult.autoCpuZoneLabel + " err=" + probeResult.error);
        if (probeResult.ok && (cachedGpuName == null || cachedGpuName.isEmpty())) {
            cachedGpuName = formatGpuName(probeResult.gpuNameProp);
        }
    }

    public void shutdown() {
        rootClient.close();
    }

    public HudMetrics sample(HudConfig config) {
        long nowMs = SystemClock.elapsedRealtime();
        if (config.backendMode != currentBackendMode) {
            initBackend(config.backendMode);
        } else if (config.backendMode != HudConfig.BACKEND_NONE && (!probeAttempted
                || ((probeResult == null || !probeResult.ok || !rootClient.isAlive())
                    && nowMs - lastProbeAttemptMs >= 5000L))) {
            // root / Shizuku が後から許可された場合にも自動で再接続する
            initBackend(config.backendMode);
        }

        HudMetrics m = new HudMetrics();
        m.gpuName = cachedGpuName;
        m.rootActive = config.backendMode != HudConfig.BACKEND_NONE
                && probeResult != null && probeResult.ok && rootClient.isAlive();

        // 1. メモリ（root不要）
        try {
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            if (mi.totalMem > 0) {
                long used = mi.totalMem - mi.availMem;
                m.memUsagePct = clampPct((int) Math.round(used * 100.0 / mi.totalMem));
            }
        } catch (Throwable ignored) {
        }

        // 2. バッテリー温度・状態（root不要）
        int battStatus = BatteryManager.BATTERY_STATUS_UNKNOWN;
        int battVoltageMv = 0;
        int battPlugged = 0;
        try {
            Intent batt = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (batt != null) {
                int tempTenths = batt.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
                if (tempTenths != Integer.MIN_VALUE) {
                    m.battTempC = tempTenths / 10.0f;
                }
                battVoltageMv = batt.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0);
                battPlugged = batt.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
                battStatus = batt.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN);
            }
        } catch (Throwable ignored) {
        }
        m.charging = battPlugged != 0 || battStatus == BatteryManager.BATTERY_STATUS_CHARGING;

        // 3. rootありなら1回のコマンドで /proc/stat, gpu_busy, power, thermal をまとめて読む
        String rootCpuLine = null;
        String rootGpuLine = null;
        String rootBatCur = null;
        String rootBatVol = null;
        String rootBatStatus = null;
        float rootMaxProcTemp = -1000f;

        if (m.rootActive && probeResult != null) {
            StringBuilder cmd = new StringBuilder();
            if (config.showCpuUsage) {
                cmd.append("echo \"CPU|$(head -n 1 /proc/stat 2>/dev/null)\"\n");
            }
            if (config.showGpuUsage && probeResult.gpuBusyPath != null) {
                cmd.append("echo \"GPU|$(cat ").append(probeResult.gpuBusyPath).append(" 2>/dev/null)\"\n");
            }
            if (config.showPower && probeResult.hasBatteryCurrent && probeResult.hasBatteryVoltage) {
                cmd.append("echo \"BCUR|$(cat /sys/class/power_supply/battery/current_now 2>/dev/null)\"\n");
                cmd.append("echo \"BVOL|$(cat /sys/class/power_supply/battery/voltage_now 2>/dev/null)\"\n");
                cmd.append("echo \"BSTAT|$(cat /sys/class/power_supply/battery/status 2>/dev/null)\"\n");
            }
            if (config.showProcessorTemp) {
                List<String> zones = resolveThermalPaths(config);
                if (!zones.isEmpty()) {
                    for (String zp : zones) {
                        cmd.append("echo \"TEMP|$(cat ").append(zp).append(" 2>/dev/null)\"\n");
                    }
                }
            }

            if (cmd.length() > 0) {
                List<String> lines = rootClient.exec(cmd.toString());
                if (lines != null) {
                    for (String line : lines) {
                        if (line.startsWith("CPU|")) {
                            rootCpuLine = line.substring(4).trim();
                        } else if (line.startsWith("GPU|")) {
                            rootGpuLine = line.substring(4).trim();
                        } else if (line.startsWith("BCUR|")) {
                            rootBatCur = line.substring(5).trim();
                        } else if (line.startsWith("BVOL|")) {
                            rootBatVol = line.substring(5).trim();
                        } else if (line.startsWith("BSTAT|")) {
                            rootBatStatus = line.substring(6).trim();
                        } else if (line.startsWith("TEMP|")) {
                            float t = RootClient.parseTempC(line.substring(5).trim());
                            if (t > rootMaxProcTemp) {
                                rootMaxProcTemp = t;
                            }
                        }
                    }
                } else {
                    m.rootActive = false;
                }
            }
        }

        // 4. CPU使用率
        if (config.showCpuUsage) {
            String cpuLine = rootCpuLine;
            if (cpuLine == null || cpuLine.isEmpty()) {
                cpuLine = readFirstLine("/proc/stat");
            }
            int sysCpu = parseProcStatCpuPct(cpuLine);
            if (sysCpu >= 0) {
                m.cpuUsagePct = sysCpu;
                m.cpuIsProcess = false;
            } else {
                int procCpu = sampleProcessCpuPct();
                if (procCpu >= 0) {
                    m.cpuUsagePct = procCpu;
                    m.cpuIsProcess = true;
                }
            }
        }

        // 5. GPU使用率
        if (config.showGpuUsage) {
            String g = rootGpuLine;
            if (g == null || g.isEmpty()) {
                // 非rootでも読める機種がある場合に備える
                g = readFirstLine("/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage");
            }
            m.gpuUsagePct = parseGpuBusyPct(g);
        }

        // 6. 消費電力
        if (config.showPower) {
            long curRaw = parseLongSafe(rootBatCur, Long.MIN_VALUE);
            long volRaw = parseLongSafe(rootBatVol, Long.MIN_VALUE);
            if (rootBatStatus != null && !rootBatStatus.isEmpty()) {
                if ("Charging".equalsIgnoreCase(rootBatStatus)) {
                    m.charging = true;
                }
            }
            if (curRaw != Long.MIN_VALUE && volRaw != Long.MIN_VALUE) {
                m.powerWatts = computePowerWatts(curRaw, volRaw, config, battStatus);
            } else if (bm != null && battVoltageMv > 0) {
                try {
                    long curUa = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
                    if (curUa != Long.MIN_VALUE && curUa != Integer.MIN_VALUE) {
                        double w = Math.abs(curUa) / 1e6 * (battVoltageMv / 1e3);
                        if (w >= 0.0 && w < 200.0) {
                            m.powerWatts = (float) w;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }

        // 7. プロセッサ温度
        if (config.showProcessorTemp && rootMaxProcTemp > -100f) {
            m.procTempC = rootMaxProcTemp;
        }

        // 8. フレームレート（root + SurfaceFlinger）
        if (config.showFps && m.rootActive) {
            m.fps = sampleFps(config.fpsTargetPkg);
        }

        if (config.backendMode == HudConfig.BACKEND_NONE) {
            m.statusMessage = "非 root モード";
        } else if (m.rootActive) {
            m.statusMessage = rootClient.getActiveBackend() + " 接続中";
        } else if (probeResult != null && !probeResult.error.isEmpty()) {
            m.statusMessage = probeResult.error;
        } else {
            m.statusMessage = "非 root フォールバック中";
        }
        return m;
    }

    private List<String> resolveThermalPaths(HudConfig config) {
        if (config.thermalZone != null && !config.thermalZone.isEmpty()) {
            return Collections.singletonList("/sys/class/thermal/" + config.thermalZone + "/temp");
        }
        if (probeResult != null && !probeResult.autoCpuZonePaths.isEmpty()) {
            return probeResult.autoCpuZonePaths;
        }
        return Collections.emptyList();
    }

    private float computePowerWatts(long curRaw, long volRaw, HudConfig config, int battStatus) {
        int unitMode = config.powerUnitMode;
        if (unitMode == HudConfig.POWER_UNIT_AUTO) {
            unitMode = HudConfig.getAutoPowerUnit(context);
            if (unitMode == 0) {
                long av = Math.abs(volRaw);
                long ac = Math.abs(curRaw);
                if (av > 100000L) {
                    // voltage_now が µV
                    if (ac >= 20000L) {
                        unitMode = HudConfig.POWER_UNIT_UA_UV;
                    } else {
                        double wAsUaUv = (ac / 1e6) * (av / 1e6);
                        double wAsMaUv = (ac / 1e3) * (av / 1e6);
                        if (wAsUaUv >= 0.2) {
                            unitMode = HudConfig.POWER_UNIT_UA_UV;
                        } else if (wAsMaUv >= 0.2 && wAsMaUv <= 120.0) {
                            unitMode = HudConfig.POWER_UNIT_UA_MV; // 1e9 divisor equivalent
                        } else {
                            unitMode = HudConfig.POWER_UNIT_UA_UV;
                        }
                    }
                } else {
                    unitMode = HudConfig.POWER_UNIT_MA_MV;
                }
                if (ac > 0 && av > 0) {
                    HudConfig.saveAutoPowerCalibration(context, unitMode,
                            HudConfig.getAutoPowerSign(context));
                }
            }
        }

        double divisor;
        switch (unitMode) {
            case HudConfig.POWER_UNIT_MA_MV:
                divisor = 1e6; // mA * mV
                break;
            case HudConfig.POWER_UNIT_UA_MV:
                divisor = 1e9; // uA * mV (または mA * uV)
                break;
            case HudConfig.POWER_UNIT_UA_UV:
            default:
                divisor = 1e12; // uA * uV
                break;
        }

        int signMode = config.powerSignMode;
        if (signMode == 0) {
            signMode = HudConfig.getAutoPowerSign(context);
            if (signMode == 0 && curRaw != 0) {
                if (battStatus == BatteryManager.BATTERY_STATUS_DISCHARGING) {
                    signMode = (curRaw < 0) ? -1 : 1;
                    HudConfig.saveAutoPowerCalibration(context, unitMode, signMode);
                } else if (battStatus == BatteryManager.BATTERY_STATUS_CHARGING) {
                    signMode = (curRaw > 0) ? -1 : 1;
                    HudConfig.saveAutoPowerCalibration(context, unitMode, signMode);
                } else {
                    signMode = 1;
                }
            }
        }

        double w = Math.abs(curRaw * (double) volRaw / divisor);
        if (w > 200.0) {
            return -1f;
        }
        return (float) w;
    }

    private int parseProcStatCpuPct(String line) {
        if (line == null || !line.startsWith("cpu ")) {
            return -1;
        }
        String[] parts = line.trim().split("\\s+");
        if (parts.length < 5) {
            return -1;
        }
        try {
            long total = 0;
            for (int i = 1; i < parts.length; i++) {
                total += Long.parseLong(parts[i]);
            }
            long idle = Long.parseLong(parts[4]);
            if (parts.length > 5) {
                idle += Long.parseLong(parts[5]); // iowait
            }
            if (prevTotalCpu < 0 || total <= prevTotalCpu) {
                prevTotalCpu = total;
                prevIdleCpu = idle;
                return -1;
            }
            long dt = total - prevTotalCpu;
            long di = idle - prevIdleCpu;
            prevTotalCpu = total;
            prevIdleCpu = idle;
            if (dt <= 0) {
                return -1;
            }
            return clampPct((int) Math.round((dt - di) * 100.0 / dt));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private int sampleProcessCpuPct() {
        String s = readFirstLine("/proc/self/stat");
        if (s == null) {
            return -1;
        }
        int idx = s.lastIndexOf(')');
        if (idx < 0 || idx + 2 >= s.length()) {
            return -1;
        }
        String[] f = s.substring(idx + 2).split(" ");
        if (f.length < 13) {
            return -1;
        }
        try {
            long ticks = Long.parseLong(f[11]) + Long.parseLong(f[12]);
            long wall = System.nanoTime();
            if (prevProcWallNs == 0 || prevProcTicks < 0) {
                prevProcWallNs = wall;
                prevProcTicks = ticks;
                return -1;
            }
            double dt = Math.max(1L, wall - prevProcWallNs) / 1e9;
            long dTicks = ticks - prevProcTicks;
            prevProcWallNs = wall;
            prevProcTicks = ticks;
            double usedCores = (dTicks / clockTick) / dt;
            return clampPct((int) Math.round(usedCores * 100.0 / cpuCores));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private int parseGpuBusyPct(String raw) {
        if (raw == null) {
            return -1;
        }
        String s = raw.replace("%", "").trim();
        if (s.isEmpty()) {
            return -1;
        }
        // "12 34" のような出力に備えて先頭トークンを使う
        String first = s.split("\\s+")[0];
        try {
            double v = Double.parseDouble(first);
            return clampPct((int) Math.round(v));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private int sampleFps(String targetPkg) {
        long nowMs = SystemClock.elapsedRealtime();
        boolean needPkgCheck = (cachedLayerName == null) || (layerRefreshCounter++ % 5 == 0);
        if (needPkgCheck) {
            String focusPkg = (targetPkg != null && !targetPkg.isEmpty())
                    ? targetPkg
                    : queryForegroundPackage();
            if (focusPkg != null && !focusPkg.isEmpty()) {
                if (!focusPkg.equals(cachedFocusPkg) || cachedLayerName == null) {
                    cachedFocusPkg = focusPkg;
                    cachedLayerName = findLayerForPackage(focusPkg);
                    emptyLatencyStreak = 0;
                    lastFrameTimestampNs = -1L;
                }
            }
        }

        if (cachedLayerName == null || cachedLayerName.isEmpty()) {
            return holdRecentFps(nowMs);
        }

        String safeLayer = cachedLayerName.replace("\"", "\\\"");
        List<String> lines = rootClient.exec("dumpsys SurfaceFlinger --latency \"" + safeLayer + "\"");
        if (lines == null || lines.isEmpty()) {
            Log.d(TAG, "fps latency empty for layer=" + cachedLayerName);
            cachedLayerName = null;
            return holdRecentFps(nowMs);
        }

        // 先頭行は refreshPeriod (ns)、以降は desiredPresentTime \t actualPresentTime \t frameReadyTime
        List<Long> timestamps = new ArrayList<>();
        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (line.isEmpty()) {
                continue;
            }
            String[] cols = line.split("\\s+");
            if (cols.length < 2) {
                continue;
            }
            try {
                long t = Long.parseLong(cols[1]);
                if (t > 0 && t < Long.MAX_VALUE / 2) {
                    timestamps.add(t);
                }
            } catch (NumberFormatException ignored) {
            }
        }

        if (timestamps.size() < 2) {
            // 一時的な欠損ではすぐ消さず、連続して空ならレイヤーを再解決する
            if (++emptyLatencyStreak >= 4) {
                Log.d(TAG, "fps <2 frames on layer=" + cachedLayerName + " (resetting)");
                cachedLayerName = null;
                emptyLatencyStreak = 0;
            }
            return holdRecentFps(nowMs);
        }
        emptyLatencyStreak = 0;

        long latest = timestamps.get(timestamps.size() - 1);
        if (latest == lastFrameTimestampNs && lastValidFps >= 0 && (nowMs - lastValidFpsMs) < 3500L) {
            // まだ新しいフレームが来ていない間は直近値を維持（チラつき・消失防止）
            return lastValidFps;
        }
        lastFrameTimestampNs = latest;

        long windowStart = latest - 1_500_000_000L; // 直近1.5秒
        int count = 0;
        long oldest = latest;
        for (int i = timestamps.size() - 1; i >= 0; i--) {
            long t = timestamps.get(i);
            if (t >= windowStart) {
                count++;
                oldest = t;
            } else {
                break;
            }
        }
        int fps = -1;
        if (count < 2 || latest <= oldest) {
            // 直近2フレームから暫定算出
            long prev = timestamps.get(timestamps.size() - 2);
            double deltaSec = (latest - prev) / 1e9;
            if (deltaSec > 0.002 && deltaSec <= 2.0) {
                int candidate = (int) Math.round(1.0 / deltaSec);
                if (candidate >= 0 && candidate <= 480) {
                    fps = candidate;
                }
            }
        } else {
            double durationSec = (latest - oldest) / 1e9;
            if (durationSec > 0.05) {
                int candidate = (int) Math.round((count - 1) / durationSec);
                if (candidate >= 0 && candidate <= 480) {
                    fps = candidate;
                }
            }
        }

        if (fps >= 0) {
            lastValidFps = fps;
            lastValidFpsMs = nowMs;
            return fps;
        }
        return holdRecentFps(nowMs);
    }

    private int holdRecentFps(long nowMs) {
        if (lastValidFps >= 0 && (nowMs - lastValidFpsMs) < 4000L) {
            return lastValidFps;
        }
        return 0;
    }

    private String queryForegroundPackage() {
        List<String> lines = rootClient.exec(
                "dumpsys window displays 2>/dev/null | grep -E 'mCurrentFocus|mFocusedApp' | head -n 4");
        if (lines == null) {
            return null;
        }
        String fallbackPkg = null;
        for (String line : lines) {
            int slash = line.indexOf('/');
            if (slash > 0) {
                int start = slash - 1;
                while (start >= 0) {
                    char ch = line.charAt(start);
                    if (Character.isLetterOrDigit(ch) || ch == '.' || ch == '_') {
                        start--;
                    } else {
                        break;
                    }
                }
                String pkg = line.substring(start + 1, slash).trim();
                if (!pkg.isEmpty() && !pkg.equals("null")) {
                    if (line.contains("mFocusedApp")) {
                        return pkg;
                    }
                    if (fallbackPkg == null) {
                        fallbackPkg = pkg;
                    }
                }
            }
        }
        return fallbackPkg;
    }

    private String findLayerForPackage(String pkg) {
        List<String> rawLines = rootClient.exec("dumpsys SurfaceFlinger --list 2>/dev/null");
        if (rawLines == null || rawLines.isEmpty()) {
            return null;
        }

        List<LayerEntry> entries = new ArrayList<>();
        java.util.HashMap<Integer, LayerEntry> byId = new java.util.HashMap<>();
        java.util.HashSet<Integer> pkgIds = new java.util.HashSet<>();
        java.util.HashSet<Integer> surfaceViewIds = new java.util.HashSet<>();

        for (String raw : rawLines) {
            LayerEntry e = parseLayerEntry(raw);
            if (e == null || e.name.isEmpty()) {
                continue;
            }
            entries.add(e);
            if (e.id >= 0) {
                byId.put(e.id, e);
            }
            if (e.name.contains(pkg) && !isIgnoredLayerName(e.name)) {
                if (e.id >= 0) {
                    pkgIds.add(e.id);
                    if (e.name.contains("SurfaceView")) {
                        surfaceViewIds.add(e.id);
                    }
                }
            }
        }

        // 親子関係（parentId / relativeParentId）を辿り、対象パッケージ配下の独自SurfaceControl子レイヤーも拾う
        boolean changed = true;
        int depth = 0;
        while (changed && depth < 6) {
            changed = false;
            depth++;
            for (LayerEntry e : entries) {
                if (e.id < 0 || pkgIds.contains(e.id) || isIgnoredLayerName(e.name)) {
                    continue;
                }
                if ((e.parentId >= 0 && pkgIds.contains(e.parentId))
                        || (e.relativeParentId >= 0 && pkgIds.contains(e.relativeParentId))) {
                    pkgIds.add(e.id);
                    if ((e.parentId >= 0 && surfaceViewIds.contains(e.parentId))
                            || (e.relativeParentId >= 0 && surfaceViewIds.contains(e.relativeParentId))) {
                        e.childOfSurfaceView = true;
                        surfaceViewIds.add(e.id);
                    }
                    changed = true;
                }
            }
        }

        List<LayerCandidate> candidates = new ArrayList<>();
        for (LayerEntry e : entries) {
            if (isIgnoredLayerName(e.name)) {
                continue;
            }
            boolean belongs = e.name.contains(pkg) || (e.id >= 0 && pkgIds.contains(e.id));
            if (!belongs) {
                continue;
            }
            int score;
            if (e.childOfSurfaceView && !e.name.contains("SurfaceView")) {
                // DroidDeck の droiddeck_wayland_game#N 等、SurfaceView 配下の実描画 SurfaceControl を最優先
                score = 14;
            } else if (e.name.startsWith("SurfaceView[") || e.name.contains(" SurfaceView[")) {
                score = 10;
            } else if (e.name.contains("SurfaceView")) {
                score = 8;
            } else if (e.name.startsWith("VRI-" + pkg + "/")) {
                score = 7;
            } else if (e.name.startsWith(pkg + "/")) {
                score = 5;
            } else if (e.name.contains("/" + pkg)) {
                score = 4;
            } else if (e.childOfSurfaceView) {
                score = 9;
            } else {
                score = 2;
            }
            if (e.name.contains("BLAST")) {
                score += 1;
            }
            candidates.add(new LayerCandidate(e.name, score));
        }

        if (candidates.isEmpty()) {
            return null;
        }
        Collections.sort(candidates, (a, b) -> Integer.compare(b.score, a.score));

        // 上位候補から実際に --latency で 2 フレーム以上返るレイヤーを優先採用する
        int probeLimit = Math.min(candidates.size(), 6);
        for (int i = 0; i < probeLimit; i++) {
            String name = candidates.get(i).name;
            if (hasActiveFrames(name)) {
                Log.d(TAG, "selected active fps layer=" + name + " (score=" + candidates.get(i).score + ")");
                return name;
            }
        }
        return candidates.get(0).name;
    }

    private boolean hasActiveFrames(String layerName) {
        String safeLayer = layerName.replace("\"", "\\\"");
        List<String> lines = rootClient.exec("dumpsys SurfaceFlinger --latency \"" + safeLayer + "\"");
        if (lines == null || lines.size() < 3) {
            return false;
        }
        int valid = 0;
        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (line.isEmpty()) {
                continue;
            }
            String[] cols = line.split("\\s+");
            if (cols.length < 2) {
                continue;
            }
            try {
                long t = Long.parseLong(cols[1]);
                if (t > 0 && t < Long.MAX_VALUE / 2) {
                    if (++valid >= 2) {
                        return true;
                    }
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return false;
    }

    private static boolean isIgnoredLayerName(String name) {
        if (name == null || name.isEmpty()) {
            return true;
        }
        return name.startsWith("Background for ")
                || name.startsWith("Bounds for ")
                || name.contains("ActivityRecordInputSink")
                || name.startsWith("ImeContainer")
                || name.contains("InputMethod")
                || name.contains("jp.realryo1.hud");
    }

    private static final class LayerEntry {
        final String name;
        final int id;
        final int parentId;
        final int relativeParentId;
        boolean childOfSurfaceView;

        LayerEntry(String name, int id, int parentId, int relativeParentId) {
            this.name = name;
            this.id = id;
            this.parentId = parentId;
            this.relativeParentId = relativeParentId;
        }
    }

    private static final class LayerCandidate {
        final String name;
        final int score;

        LayerCandidate(String name, int score) {
            this.name = name;
            this.score = score;
        }
    }

    /**
     * Android 17 などの "RequestedLayerState{<name> parentId=... relativeParentId=...}" 形式から
     * レイヤー名・ID・親IDを抽出する。
     */
    private static LayerEntry parseLayerEntry(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim();
        if (s.isEmpty()) {
            return null;
        }
        int parentId = -1;
        int relParentId = -1;
        if (s.startsWith("RequestedLayerState{") && s.endsWith("}")) {
            String body = s.substring("RequestedLayerState{".length(), s.length() - 1).trim();
            parentId = extractIntAttr(body, " parentId=");
            relParentId = extractIntAttr(body, " relativeParentId=");
            int cut = body.length();
            for (String marker : new String[] { " parentId=", " relativeParentId=", " z=", " flags=", " !handle" }) {
                int idx = body.indexOf(marker);
                if (idx >= 0 && idx < cut) {
                    cut = idx;
                }
            }
            s = body.substring(0, cut).trim();
        }
        int id = extractLayerId(s);
        return new LayerEntry(s, id, parentId, relParentId);
    }

    private static int extractLayerId(String name) {
        int hash = name.lastIndexOf('#');
        if (hash < 0 || hash + 1 >= name.length()) {
            return -1;
        }
        try {
            return Integer.parseInt(name.substring(hash + 1).trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static int extractIntAttr(String body, String key) {
        int idx = body.indexOf(key);
        if (idx < 0) {
            return -1;
        }
        int start = idx + key.length();
        int end = start;
        while (end < body.length()) {
            char ch = body.charAt(end);
            if ((ch >= '0' && ch <= '9') || (ch == '-' && end == start)) {
                end++;
            } else {
                break;
            }
        }
        if (end <= start) {
            return -1;
        }
        try {
            return Integer.parseInt(body.substring(start, end));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static String queryGpuName() {
        EGLDisplay display = EGL14.EGL_NO_DISPLAY;
        EGLContext ctx = EGL14.EGL_NO_CONTEXT;
        EGLSurface surface = EGL14.EGL_NO_SURFACE;
        try {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            if (display == EGL14.EGL_NO_DISPLAY) {
                return "";
            }
            int[] version = new int[2];
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) {
                return "";
            }
            int[] attribList = {
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_NONE
            };
            EGLConfig[] configs = new EGLConfig[1];
            int[] numConfigs = new int[1];
            if (!EGL14.eglChooseConfig(display, attribList, 0, configs, 0, 1, numConfigs, 0)
                    || numConfigs[0] <= 0) {
                return "";
            }
            int[] ctxAttribs = { EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE };
            ctx = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, ctxAttribs, 0);
            int[] surfAttribs = { EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE };
            surface = EGL14.eglCreatePbufferSurface(display, configs[0], surfAttribs, 0);
            if (ctx == null || surface == null
                    || !EGL14.eglMakeCurrent(display, surface, surface, ctx)) {
                return "";
            }
            String renderer = GLES20.glGetString(GLES20.GL_RENDERER);
            return formatGpuName(renderer);
        } catch (Throwable t) {
            return "";
        } finally {
            try {
                if (display != EGL14.EGL_NO_DISPLAY) {
                    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                    if (surface != EGL14.EGL_NO_SURFACE) {
                        EGL14.eglDestroySurface(display, surface);
                    }
                    if (ctx != EGL14.EGL_NO_CONTEXT) {
                        EGL14.eglDestroyContext(display, ctx);
                    }
                    EGL14.eglTerminate(display);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static String formatGpuName(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim();
        if (s.isEmpty()) {
            return "";
        }
        // "Adreno (TM) 850" -> "Adreno 850"
        s = s.replace("(TM)", "").replace("(R)", "").replaceAll("\\s+", " ").trim();
        return s;
    }

    private static String readFirstLine(String path) {
        try (BufferedReader br = new BufferedReader(new FileReader(path))) {
            return br.readLine();
        } catch (IOException | SecurityException e) {
            return null;
        }
    }

    private static long parseLongSafe(String s, long fallback) {
        if (s == null || s.isEmpty()) {
            return fallback;
        }
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static int clampPct(int v) {
        if (v < 0) return 0;
        if (v > 100) return 100;
        return v;
    }
}
