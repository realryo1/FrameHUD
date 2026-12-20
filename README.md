# FrameHUD

GameHub / X Gravity 3.0 風の軽量なシステムパフォーマンスオーバーレイHUDを、端末を問わず使える単体 Android アプリとして実装したものです。

画面上部（または下部）に色分けテキスト＋半透明背景＋FPS折れ線グラフを重ねて表示します。Gradle を使用せず、`aapt2 → javac → d8 → zipalign → apksigner` の最小パイプラインでビルドするため、APK サイズは約 70 KB と非常に軽量です。

## 主な機能

- **常駐オーバーレイHUD**（`TYPE_APPLICATION_OVERLAY` / Foreground Service `specialUse`）
- **表示項目**（個別に ON/OFF 可能）
  - 任意ラベル（既定 OFF）
  - GPU名（`ro.hardware.egl` / システム情報）
  - GPU使用率（Adreno `kgsl` / Mali パスを自動探索）
  - CPU使用率（`/proc/stat` 差分）
  - メモリ使用率（`ActivityManager.MemoryInfo`）
  - 消費電力（バッテリー電流×電圧、充電中は `+` 表示、単位・符号の自動判定／手動指定対応）
  - プロセッサ温度（`thermal_zone*` の `cpu` 系センサー自動選択・トリップ点除外／手動選択対応）
  - バッテリー温度（`ACTION_BATTERY_CHANGED`）
  - フレームレート（`dumpsys SurfaceFlinger --latency` による前面アプリ／子孫 `SurfaceControl` レイヤー計測。0 / `--` も常時表示）
  - 右端 FPS 折れ線グラフ（緑、直近60サンプル）
- **レイアウトの自動最適化**
  - 横画面: 1行表示＋右端 FPS グラフ
  - 縦画面: コンパクト2行表示＋下段全幅 FPS グラフ
  - 固定幅スロットにより、桁数変化や充電マーク有無で区切り `|` やグラフ位置がブレません
- **バックエンド切替**（自動 / root (`su`) / Shizuku・Sui / 非root）
  - 常駐シェルプロセス1本に読み取りを集約
  - 非root時は取得可能な項目（GPU名、CPU、メモリ、バッテリー温度等）に自動縮退
- **省電力・カスタマイズ**
  - 更新間隔、文字サイズ、背景不透明度、表示位置（上/下）、コンパクト表記、FPS 対象パッケージ指定
  - 画面 OFF 時は自動でサンプリング停止

## 動作環境・権限

- Android 8.0（API 26）以上（targetSdk 34）
- 必須権限:
  - 他のアプリの上に重ねて表示（`SYSTEM_ALERT_WINDOW`）
  - 通知権限（Android 13+、`POST_NOTIFICATIONS`、Foreground Service 通知用）
- 任意（全項目取得用）:
  - root（KernelSU / Magisk 等）または **Shizuku / Sui**（`moe.shizuku.manager.permission.API_V23`）

### 実機検証済み環境
- NX809J（RedMagic 11 Pro / Android 17 / Adreno / KernelSU Next / Zygisk Sui）

## インストール

[Releases](../../releases) から最新の `FrameHUD.apk` をダウンロードしてインストールしてください。

> **注意**: GitHub Actions でビルドされたリリース APK は、`KEYSTORE_BASE64` 等の Secrets が未設定の場合は一時的なデバッグ鍵で署名されます。異なる鍵で署名された APK 間では上書き更新できないため、初回切替時はアンインストールしてから再インストールしてください。

## ビルド方法

Gradle は不要です。JDK 17 と Android SDK（`build-tools/34.0.0`, `platforms/android-34`）を用意してください。

### Windows (PowerShell)

```powershell
$env:JAVA_HOME = "C:\path\to\jdk-17"
$env:ANDROID_HOME = "C:\path\to\android-sdk"
.\build.ps1
```

クリーンビルド:

```powershell
.\build.ps1 -Clean
```

### Linux / macOS (Bash)

```bash
export JAVA_HOME=/path/to/jdk-17
export ANDROID_HOME=/path/to/android-sdk
./build.sh
```

クリーンビルド:

```bash
./build.sh --clean
```

出力先: `build/FrameHUD.apk`

## CI / リリース

GitHub Actions（`.github/workflows/build.yml`）で以下を自動実行します。

- `main` / `master` への push・PR・手動実行: APK をビルドして Artifacts にアップロード
- `v*` タグの push: APK をビルドして GitHub Release に自動添付

任意の Repository Secrets を設定すると、固定の署名鍵でリリース APK を署名できます。

| Secret 名 | 内容 |
|---|---|
| `KEYSTORE_BASE64` | キーストアファイルを Base64 エンコードした文字列 |
| `KEYSTORE_PASSWORD` | キーストアパスワード |
| `KEY_ALIAS` | キーエイリアス |
| `KEY_PASSWORD` | キーパスワード |

未設定時は `build.sh` がビルド時生成のデバッグキーストアで署名します。

## プロジェクト構成

```text
app/
  AndroidManifest.xml
  libs/                     # Shizuku / Sui API JARs (13.1.5)
  res/                      # アイコン・文字列・テーマ
  src/jp/realryo1/hud/
    HudApp.java             # Sui 初期化
    HudConfig.java          # SharedPreferences 設定管理
    HudMetrics.java         # メトリクス保持モデル
    HudSampler.java         # sysfs / proc / SurfaceFlinger 収集
    HudService.java         # オーバーレイ表示・固定幅スロット・FPSグラフ
    MainActivity.java       # 権限案内・設定UI
    RootClient.java         # root / Shizuku 常駐シェルクライアント
build.ps1                   # Windows 用手動ビルドスクリプト
build.sh                    # Linux / CI 用手動ビルドスクリプト
docs/
  PLAN.md                   # 計画書
  progress.md               # 進捗・タスクリスト
```

## 注意事項・免責

- **FPS 取得**: `dumpsys SurfaceFlinger --latency` の内部出力形式に依存するため、Android バージョンやカスタム ROM、対象アプリの描画方式によっては取得できない場合があります。
- **消費電力**: バッテリー電流ベースで算出しているため、バイパス充電中や外部給電時は実際の SoC / 端末全体の消費電力と乖離します。
- **アンチチート**: オーバーレイ表示や root 環境がゲーム側のアンチチートに検出される可能性はゼロではありません。ご利用は自己責任でお願いします。
