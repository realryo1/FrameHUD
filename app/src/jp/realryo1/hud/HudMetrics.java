package jp.realryo1.hud;

/**
 * 1回分のHUD計測スナップショット。取得不可の項目は負値または null。
 */
public final class HudMetrics {
    public String gpuName;          // 例: "Adreno 850"
    public int gpuUsagePct = -1;    // 0..100, 不可なら -1
    public int cpuUsagePct = -1;    // 0..100, 不可なら -1
    public boolean cpuIsProcess;    // true なら自プロセス基準のフォールバック値
    public int memUsagePct = -1;    // 0..100, 不可なら -1
    public float powerWatts = -1f;  // W, 不可なら -1f
    public boolean charging;        // 充電中 / 外部給電中
    public float procTempC = -1000f; // ℃, 不可なら -1000f
    public float battTempC = -1000f; // ℃, 不可なら -1000f
    public int fps = -1;            // 不可なら -1

    public boolean rootActive;
    public String statusMessage = "";
}
