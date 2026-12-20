# FrameHUD

Android 向けの軽量なオーバーレイ HUD アプリです。ゲームやアプリの上に、GPU・CPU・メモリ・消費電力・温度・FPS を色分けして常駐表示できます。APK サイズは約 70 KB です。

![FrameHUD スクリーンショット](docs/hud.png)

## インストール

[Releases](https://github.com/realryo1/FrameHUD/releases/latest) から最新の `FrameHUD.apk` をダウンロードしてインストールしてください。

## 主な特徴

- **表示項目（個別に ON/OFF 可）**
  - 任意ラベル / GPU名 / GPU使用率 / CPU使用率 / メモリ使用率
  - 消費電力（充電中は `+` 表示） / プロセッサ温度 / バッテリー温度
  - FPS・右端の緑の折れ線グラフ（0 や未取得時も常時表示）
- **見やすいレイアウト**
  - 横画面は 1 行、縦画面はコンパクトな 2 行＋全幅グラフに自動切替
  - 桁数が変わっても区切り `|` やグラフ位置がズレない固定幅表示
- **権限に合わせた自動動作**
  - バックエンドは **自動 / root (`su`) / Shizuku・Sui / 非root** から選択可能
  - 非root でも、GPU名・CPU・メモリ・バッテリー温度などの取得できる項目を表示
- **カスタマイズ & 省電力**
  - 表示位置（上/下）、更新間隔、文字サイズ、背景の透明度、FPS 対象パッケージなどを設定可能
  - 画面 OFF 中は自動でサンプリングを停止

## 動作環境・権限

- **対応 OS**: Android 8.0（API 26）以上
- **必須権限**: 他のアプリの上に重ねて表示、通知（Android 13+）
- **任意（全項目を取得するため）**: root（KernelSU / Magisk 等）または Shizuku / Sui

※ NX809J（RedMagic 11 Pro / Android 17 / KernelSU Next・Zygisk Sui）で動作確認済み。

## 自分でビルドする場合

JDK 17 と Android SDK（`build-tools/34.0.0`, `platforms/android-34`）があればビルドできます（Gradle 不要）。

```powershell
# Windows (PowerShell)
.\build.ps1
```

```bash
# Linux / macOS
./build.sh
```

出力先: `build/FrameHUD.apk`（`JAVA_HOME` / `ANDROID_HOME` を環境変数に設定してください）

## 注意事項

- **FPS**: `SurfaceFlinger` の出力形式に依存するため、端末やアプリによっては取得できない場合があります。
- **消費電力**: バッテリー電流からの算出値のため、バイパス充電中や外部給電時は実消費電力とずれることがあります。
- **アンチチート**: オーバーレイや root 環境がゲーム側のアンチチートに検出される可能性はゼロではありません。自己責任でご利用ください。
