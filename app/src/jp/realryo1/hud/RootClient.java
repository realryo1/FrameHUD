package jp.realryo1.hud;

import android.content.pm.PackageManager;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import rikka.shizuku.Shizuku;

/**
 * 常駐シェルプロセスを1本だけ保持し、sysfs / /proc / dumpsys の読み取りを集約する。
 * root (su) および Shizuku / Sui (newProcess) の両バックエンドに対応する。
 */
public final class RootClient {
    public static final String BACKEND_NONE = "none";
    public static final String BACKEND_ROOT = "root";
    public static final String BACKEND_SHIZUKU = "shizuku";

    public static final class ThermalZoneInfo {
        public final String name; // 例: thermal_zone12
        public final String type; // 例: cpu-0-0-usr
        public final String tempPath;
        public final float tempC;

        public ThermalZoneInfo(String name, String type, String tempPath, float tempC) {
            this.name = name;
            this.type = type;
            this.tempPath = tempPath;
            this.tempC = tempC;
        }

        @Override
        public String toString() {
            if (tempC > -100f) {
                return String.format(Locale.US, "%s (%s) %.1f°C", name, type, tempC);
            }
            return name + " (" + type + ")";
        }
    }

    public static final class ProbeResult {
        public boolean ok;
        public String backend = BACKEND_NONE;
        public String idLine = "";
        public String gpuBusyPath;
        public String gpuNameProp;
        public boolean hasBatteryCurrent;
        public boolean hasBatteryVoltage;
        public List<ThermalZoneInfo> thermalZones = new ArrayList<>();
        public List<String> autoCpuZonePaths = new ArrayList<>();
        public String autoCpuZoneLabel = "";
        public String error = "";
    }

    private static final String[] GPU_BUSY_CANDIDATES = new String[] {
        "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage",
        "/sys/devices/platform/kgsl-3d0.0/kgsl/kgsl-3d0/gpu_busy_percentage",
        "/sys/kernel/gpu/gpu_busy",
        "/sys/class/misc/mali0/device/utilization"
    };

    private Process process;
    private BufferedWriter stdin;
    private BufferedReader stdout;
    private long seq = 0;
    private volatile boolean dead = false;
    private volatile String activeBackend = BACKEND_NONE;
    private int requestedMode = HudConfig.BACKEND_AUTO;

    public synchronized void setRequestedMode(int mode) {
        if (this.requestedMode != mode) {
            this.requestedMode = mode;
            close();
        }
    }

    public String getActiveBackend() {
        return activeBackend;
    }

    public static boolean isShizukuAvailable() {
        try {
            return Shizuku.pingBinder();
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean hasShizukuPermission() {
        try {
            return Shizuku.pingBinder()
                    && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    public synchronized boolean ensureStarted() {
        if (process != null && !dead) {
            return true;
        }
        close();
        if (requestedMode == HudConfig.BACKEND_NONE) {
            return false;
        }

        if (requestedMode == HudConfig.BACKEND_ROOT) {
            return tryStartSu();
        }
        if (requestedMode == HudConfig.BACKEND_SHIZUKU) {
            return tryStartShizuku();
        }
        // AUTO: root -> Shizuku/Sui
        if (tryStartSu()) {
            return true;
        }
        return tryStartShizuku();
    }

    private boolean tryStartSu() {
        try {
            ProcessBuilder pb = new ProcessBuilder("su");
            pb.redirectErrorStream(true);
            Process p = pb.start();
            if (attachAndVerify(p, BACKEND_ROOT)) {
                return true;
            }
            p.destroy();
            return false;
        } catch (Throwable e) {
            close();
            return false;
        }
    }

    private boolean tryStartShizuku() {
        if (!hasShizukuPermission()) {
            return false;
        }
        try {
            Method m = Shizuku.class.getDeclaredMethod(
                    "newProcess", String[].class, String[].class, String.class);
            m.setAccessible(true);
            Process p = (Process) m.invoke(null, new String[] { "sh" }, null, null);
            if (p != null && attachAndVerify(p, BACKEND_SHIZUKU)) {
                return true;
            }
            if (p != null) {
                p.destroy();
            }
            return false;
        } catch (Throwable e) {
            close();
            return false;
        }
    }

    private boolean attachAndVerify(Process p, String backendName) {
        process = p;
        stdin = new BufferedWriter(new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8));
        stdout = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
        dead = false;
        activeBackend = backendName;

        List<String> out = execLocked("echo __OK__", 20);
        if (out != null && out.contains("__OK__")) {
            return true;
        }
        close();
        return false;
    }

    public synchronized boolean isAlive() {
        return process != null && !dead;
    }

    public synchronized List<String> exec(String cmd) {
        if (!ensureStarted()) {
            return null;
        }
        return execLocked(cmd, 2000);
    }

    private List<String> execLocked(String cmd, int maxLines) {
        if (stdin == null || stdout == null || dead) {
            return null;
        }
        String marker = "__HUD_END_" + (++seq) + "__";
        try {
            stdin.write(cmd);
            stdin.write("\necho ");
            stdin.write(marker);
            stdin.write("\n");
            stdin.flush();

            List<String> lines = new ArrayList<>();
            String line;
            while ((line = stdout.readLine()) != null) {
                if (line.equals(marker)) {
                    return lines;
                }
                if (lines.size() < maxLines) {
                    lines.add(line);
                }
            }
            dead = true;
            return null;
        } catch (IOException e) {
            dead = true;
            return null;
        }
    }

    public synchronized void close() {
        dead = true;
        activeBackend = BACKEND_NONE;
        if (stdin != null) {
            try {
                stdin.write("exit\n");
                stdin.flush();
            } catch (IOException ignored) {
            }
            try {
                stdin.close();
            } catch (IOException ignored) {
            }
            stdin = null;
        }
        if (stdout != null) {
            try {
                stdout.close();
            } catch (IOException ignored) {
            }
            stdout = null;
        }
        if (process != null) {
            process.destroy();
            process = null;
        }
    }

    /**
     * 初回に GPU パス・thermal_zone 一覧・power_supply パスなどを一括確認する。
     */
    public ProbeResult probe() {
        ProbeResult res = new ProbeResult();
        if (requestedMode == HudConfig.BACKEND_NONE) {
            res.error = "非 root モードが選択されています";
            return res;
        }
        if (!ensureStarted()) {
            if (requestedMode == HudConfig.BACKEND_SHIZUKU) {
                res.error = isShizukuAvailable()
                        ? "Shizuku / Sui の権限が未許可です"
                        : "Shizuku / Sui が動作していません";
            } else if (requestedMode == HudConfig.BACKEND_ROOT) {
                res.error = "su を起動できませんでした（root 未許可または非 root 端末）";
            } else {
                res.error = "root / Shizuku どちらも利用できません（非 root 項目のみ表示）";
            }
            return res;
        }

        res.backend = activeBackend;

        StringBuilder sb = new StringBuilder();
        sb.append("echo \"ID|$(id 2>/dev/null)\"\n");
        sb.append("echo \"PROP|$(getprop ro.hardware.egl)\"\n");
        for (String p : GPU_BUSY_CANDIDATES) {
            sb.append("if [ -r ").append(p).append(" ]; then echo \"GPUPATH|").append(p).append("\"; fi\n");
        }
        sb.append("if [ -r /sys/class/power_supply/battery/current_now ]; then echo \"BATCUR|1\"; fi\n");
        sb.append("if [ -r /sys/class/power_supply/battery/voltage_now ]; then echo \"BATVOL|1\"; fi\n");
        sb.append("for z in /sys/class/thermal/thermal_zone*; do ");
        sb.append("if [ -r \"$z/type\" ]; then ");
        sb.append("echo \"TZ|${z##*/}|$(cat \"$z/type\" 2>/dev/null)|$(cat \"$z/temp\" 2>/dev/null)\"; ");
        sb.append("fi; done\n");

        List<String> lines = exec(sb.toString());
        if (lines == null) {
            res.error = "シェルからの応答がありません";
            return res;
        }

        res.ok = true;
        List<ThermalZoneInfo> cpuZones = new ArrayList<>();
        List<ThermalZoneInfo> socZones = new ArrayList<>();
        List<ThermalZoneInfo> apuZones = new ArrayList<>();

        for (String line : lines) {
            if (line.startsWith("ID|")) {
                res.idLine = line.substring(3).trim();
            } else if (line.startsWith("PROP|")) {
                res.gpuNameProp = line.substring(5).trim();
            } else if (line.startsWith("GPUPATH|") && res.gpuBusyPath == null) {
                res.gpuBusyPath = line.substring(8).trim();
            } else if (line.equals("BATCUR|1")) {
                res.hasBatteryCurrent = true;
            } else if (line.equals("BATVOL|1")) {
                res.hasBatteryVoltage = true;
            } else if (line.startsWith("TZ|")) {
                String[] parts = line.split("\\|", 4);
                if (parts.length >= 3) {
                    String name = parts[1].trim();
                    String type = parts[2].trim();
                    float tempC = -1000f;
                    if (parts.length >= 4) {
                        tempC = parseTempC(parts[3].trim());
                    }
                    ThermalZoneInfo info = new ThermalZoneInfo(
                            name, type, "/sys/class/thermal/" + name + "/temp", tempC);
                    res.thermalZones.add(info);

                    String lower = type.toLowerCase(Locale.US);
                    if (lower.contains("trip") || lower.contains("limit") || lower.contains("throt")
                            || lower.contains("step")) {
                        // ハードウェアトリップ点（例: cpu-hw-trip-0 = 105°C固定）は温度センサーではないので除外
                    } else if (lower.startsWith("cpu-") || lower.startsWith("cpu_") || lower.equals("cpu")
                            || lower.contains("cpuss") || lower.contains("cpu-therm")) {
                        cpuZones.add(info);
                    } else if (lower.contains("soc") || lower.contains("pkg") || lower.contains("big-core")
                            || lower.contains("prime")) {
                        socZones.add(info);
                    } else if (lower.contains("apu") || lower.contains("tsens")) {
                        apuZones.add(info);
                    }
                }
            }
        }

        List<ThermalZoneInfo> chosen = !cpuZones.isEmpty() ? cpuZones
                : (!socZones.isEmpty() ? socZones : apuZones);
        for (ThermalZoneInfo info : chosen) {
            res.autoCpuZonePaths.add(info.tempPath);
        }
        if (!chosen.isEmpty()) {
            if (chosen.size() == 1) {
                res.autoCpuZoneLabel = chosen.get(0).name + " (" + chosen.get(0).type + ")";
            } else {
                res.autoCpuZoneLabel = "auto max (" + chosen.size() + " zones: " + chosen.get(0).type + "...)";
            }
        }
        return res;
    }

    public static float parseTempC(String raw) {
        if (raw == null || raw.isEmpty()) {
            return -1000f;
        }
        try {
            double v = Double.parseDouble(raw.trim());
            if (Math.abs(v) > 200.0) {
                v /= 1000.0;
            }
            if (v < -40.0 || v > 150.0) {
                return -1000f;
            }
            return (float) v;
        } catch (NumberFormatException e) {
            return -1000f;
        }
    }
}
