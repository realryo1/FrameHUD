# 進捗・タスクリスト

## 概要
`docs/PLAN.md` に基づき、GameHub風の上部1行オーバーレイHUD単体AndroidアプリをJava＋手動ビルドパイプライン（`javac → d8 → aapt2 → zipalign → apksigner`、Gradle不使用）で実装した。

## 環境確認結果
- JDK 17: `C:\Users\realryo1\Documents\dragonspeedXL\tools\jdk-17.0.20.1+1`
- Android SDK: `C:\Users\realryo1\Documents\dragonspeedXL\tools\sdk`（`build-tools/34.0.0`, `platforms/android-34`）
- 実機: `NX809J` (`9125340104EF`) / Android `17` / EGL `adreno` / KernelSU Next (`u:r:ksu:s0`) / Zygisk Sui 稼働中
- 参考実装: `C:\Users\realryo1\Documents\dragonspeedXL\android\app\src\main\`

## タスクリスト
- [x] `docs/PLAN.md` と `dragonspeedXL` 参考実装・SDK環境の調査
- [x] プロジェクト構成・設定管理・メトリクス収集・オーバーレイHUD・設定画面の実装
- [x] 手動ビルドスクリプト（`build.ps1`）の作成と署名済みAPKのビルド確認
- [x] 実機（NX809J）P0 確認（GPU busy・電池 µA×µV・thermal_zone `cpu-*`・Android 17 `RequestedLayerState{...}` 対応）
- [x] 実機上での root 再接続不具合修正（5秒間隔自動再試行・FPSウィンドウ1.5秒化）と FPS 表示目視確認
- [x] Shizuku / Sui 対応の実装（`dev.rikka.shizuku:api/provider/aidl/shared 13.1.5` を `app/libs/*.jar` に導入）
  - `HudApp.java` で起動時に `Sui.init()` を実行
  - `RootClient.java` で `root (su)` / `Shizuku / Sui (newProcess)` を統一的に扱うバックエンド切替を実装
  - `MainActivity.java` にバックエンド選択ラジオ（自動 / root / Shizuku・Sui / 非root）と権限リクエストボタンを追加
  - 再ビルド（`build/FrameHUD.apk`, 60.5 KB, v2/v3署名検証OK）・実機インストール
  - 実機 `logcat` で `Sui.init=true` と `probe backend=root ok=true` を確認済み
- [x] FPSの消失防止と右端FPS折れ線グラフ化
  - `HudSampler.java`: 前面パッケージ確認を5回に1回に緩和、一時的な `<2` フレーム欠損や未更新フレーム時に直近値を維持（3.5〜4秒）、連続4回空のときのみレイヤー再解決
  - `HudService.java`: 右端の単色グリーンバーを `FpsGraphView`（直近60サンプル、動的スケール上限、緑の折れ線＋薄いベースライン）に置換
  - `MainActivity.java`: チェックボックス表記を「右端FPSグラフ（緑）」に変更
  - 再ビルド（64.5 KB）・実機インストール・起動済み
- [x] 縦横画面に応じた自動複数段レイアウト化
  - `HudService.java`: `onConfigurationChanged` で縦横を検知し即時切替
  - 横画面: 1行テキスト＋右端FPS折れ線グラフ（`14dp`）
  - 縦画面: 自動コンパクト表記で2行テキスト（1行目: ラベル/GPU名/GPU%/CPU%/Mem%、2行目: Pwr/CPU温度/Batt温度/FPS）＋下段全幅FPS折れ線グラフ（`10dp`）
  - 再ビルド（64.5 KB）・実機インストール・起動済み
- [x] DroidDeck（`SurfaceControl` 子レイヤー描画）の FPS 取得対応 & CPU温度トリップ点除外
  - 原因: DroidDeck の実ゲーム映像は `SurfaceView[...](BLAST)#N` の子レイヤー `droiddeck_wayland_game#M`（`parentId=N`、名前にパッケージ名を含まない）に描画されており、パッケージ名一致のみでは親の空レイヤーを掴んでいた
  - `HudSampler.java`: `RequestedLayerState` の `parentId` / `relativeParentId` を辿って対象パッケージ配下の子孫 `SurfaceControl` レイヤーも候補に含め、上位候補から実際に `dumpsys SurfaceFlinger --latency` で 2 フレーム以上返るレイヤーを優先採用するよう修正
  - `RootClient.java`: 自動CPU温度ゾーン選択からハードウェアトリップ点（`cpu-hw-trip-0/1` = 105℃固定）を除外し、実センサー16ゾーンの最大値（例: 44.6℃）を取得するよう修正
  - 再ビルド（64.5 KB）・実機インストール・`HudService` 再起動し、`selected active fps layer=droiddeck_wayland_game#6853` と `Processor 44.6°C` 描画を確認済み
- [x] FPSが0・未取得時でも表示を消さず常時表示するよう修正
  - `HudService.java`: `c.showFps` が有効なら `m.fps < 0` でも項目を隠さず `FPS --` / `Frame rate --` を表示し、`fpsGraph` にも `Math.max(0, m.fps)` を追加するよう変更
  - `HudSampler.java`: `holdRecentFps` が直近値保持期間（4秒）を超えた際の戻り値を `-1` から `0` に変更（root計測中にフレームが途絶えた場合は `0` を返す）
  - 再ビルド（`build/FrameHUD.apk`, 64.5 KB, v2/v3署名検証OK）・実機 `100.112.61.7:5555` へ上書きインストール済み
- [x] 桁変化によるHUD区切り位置のブレ防止（固定幅スロット化）
  - `HudService.java`: 1本の `TextView`＋`SpannableStringBuilder` から、項目ごとの `HudSlot`（区切り `" | "` と値のペア）に変更
  - 各数値スロットを最大想定文字列（例: `GPU 888%`, `Pwr 88.8W+`, `Processor 88.8°C`, `Frame rate 888` 等）の `Paint.measureText()` 幅に固定し、桁数の増減や充電マーク `+` の有無で区切り `|` や右端FPSグラフの位置が動かないよう対応
  - 再ビルド（`build/FrameHUD.apk`, 68.5 KB, v2/v3署名検証OK）・実機 `100.112.61.7:5555` へ上書きインストール済み
- [x] README・CIビルド＆リリース準備（`.gitignore`, `build.sh`, `README.md`, `.github/workflows/build.yml`）
- [x] `AndroidManifest.xml` の `versionName` を整数バージョン `1` に統一（タグ運用: `v1`, `v2`, ...）
- [x] GitHubリポジトリ `FrameHUD`（Public）作成・push・`v1` リリースタグpush（https://github.com/realryo1/FrameHUD）
- [x] 固定リリース署名鍵（`release.keystore`, `.gitignore` 除外）を生成し、GitHub Secrets（`KEYSTORE_BASE64` / `KEYSTORE_PASSWORD` / `KEY_ALIAS` / `KEY_PASSWORD`）を登録
- [x] 固定署名鍵で `v1` タグと GitHub Release を再作成し、CI ビルド＆v2/v3 署名検証成功を確認
- [x] `README.md` にスクリーンショット（`docs/hud.png`）を追加し、使い手向けに簡潔化
- [x] `README.md` の主な特徴の下にバックエンド別の対応表を追加
- [x] 実機で縦横切替・FPS常時表示（0 / `--`）・区切り位置固定・右端グラフ描画を目視確認

## 成果物
- APK: `build/FrameHUD.apk` (68.5 KB)
- 依存JAR: `app/libs/{api,provider,aidl,shared}-13.1.5.jar`
- ビルドスクリプト: `build.ps1` (Windows) / `build.sh` (Linux・CI)
- CI / リリース: `.github/workflows/build.yml`
- ドキュメント: `README.md` / `docs/PLAN.md` / `docs/progress.md`
- ソース一式:
  - `app/AndroidManifest.xml`
  - `app/src/jp/realryo1/hud/HudApp.java`
  - `app/src/jp/realryo1/hud/HudConfig.java`
  - `app/src/jp/realryo1/hud/HudMetrics.java`
  - `app/src/jp/realryo1/hud/RootClient.java`
  - `app/src/jp/realryo1/hud/HudSampler.java`
  - `app/src/jp/realryo1/hud/HudService.java`
  - `app/src/jp/realryo1/hud/MainActivity.java`
