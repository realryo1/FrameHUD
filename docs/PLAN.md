# GameHub風HUDオーバーレイ 計画書

作成: 2026-12-21
きっかけ: RedMagic 12（X Gravity 3.0 = GameSir GameHub統合版）のWindowsゲームエミュレータ内蔵HUDを、端末を問わず使える単体オーバーレイとして再現したい。

## 目標

写真のHUDを単体Androidアプリとして再現する。

```
DXVK+ | Adreno 850 | GPU 79% | CPU 20% | Memory 63% | Power consumption 25.7W | Processor 65.6°C | Battery 44.0°C | Frame rate 122
```

- 画面上部に1行、色分けテキスト、半透明背景
- どのアプリの上にも重ねて表示（TYPE_APPLICATION_OVERLAY）
- root端末を主対象。非rootでは取れる項目だけに落とす
- NX809J（RedMagic 11 Pro / EvoX / KernelSU Next）を第一の実機検証対象にする

## 表示項目と取得方法

| 項目 | 取得元 | root要否 | 備考 |
|---|---|---|---|
| GPU名 | `ro.hardware.egl` / Vulkan `vkGetPhysicalDeviceProperties` | 不要 | 起動時に1回。Adreno 850等 |
| GPU使用率 | `/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage` | 要（機種依存） | Adreno系。Maliは別パス（後述） |
| CPU使用率 | `/proc/stat` 差分 | 不要* | Android 10以降は他プロセス分が制限されるが全体値は読める場合が多い。読めなければ自プロセス＋周波数表示に切替 |
| メモリ使用率 | `ActivityManager.MemoryInfo` | 不要 | totalMem / availMem |
| 消費電力 | `/sys/class/power_supply/battery/current_now` × `voltage_now` | 要（機種依存） | 符号と単位（µA/µVかmA/mVか）は機種ごとに要確認。充電中は表示を分ける |
| プロセッサ温度 | `/sys/class/thermal/thermal_zone*/temp` のうちcpu系ゾーン | 要（機種依存） | ゾーン名（type）で cpu / soc / apu 系を優先選択。単位はmilli℃前提で自動判定 |
| バッテリー温度 | `ACTION_BATTERY_CHANGED` の `EXTRA_TEMPERATURE` | 不要 | 0.1℃単位 |
| フレームレート | 前面アプリのレイヤーのfps | 要 | `dumpsys SurfaceFlinger --latency <layer>` をrootで定期取得し、present時刻差分から算出。レイヤー名は `dumpsys window windows` の前面ウィンドウから特定 |

左端の「DXVK+」はエミュレータ固有表示なので、クローンでは任意ラベル（設定で変更可、既定は空か端末名）に置き換える。

## 構成

- 言語: Java（既存の手動パイプライン資産を流用）
- ビルド: `~/workspace/appbuild/` の方式（javac → d8 → aapt2 → zipalign → apksigner）。Gradleは使わない
- 最小構成:
  - `MainActivity`: 権限案内（オーバーレイ許可、root確認）と開始/停止ボタン、項目ON/OFF
  - `HudService`: foreground service。WindowManagerに1行TextView（色分けはSpannableString）を追加
  - `Sampler`: 500ms〜1000ms間隔で各値を読み、UIスレッドへ渡す。ファイル読みは小さく保つ
  - root読み取りは常駐 `su` プロセス1本に集約し、コマンドを流して結果を受ける（毎回su起動しない）
- 設定はSharedPreferences。項目の表示/非表示、更新間隔、文字サイズ、位置（上/下）、任意ラベル

## 機種差の吸収

- GPU使用率パス候補を順に試す: kgsl（Adreno）→ `/sys/kernel/gpu/gpu_busy`（Mali系）→ 取れなければ項目を隠す
- thermal zoneは起動時に全ゾーンのtypeを列挙し、優先キーワードで1つ選ぶ。設定画面で手動選択も可能にする
- 電流の単位・符号は、バッテリー残量の増減と突き合わせて初回に自動判定し、設定に保存する
- fpsのレイヤー特定に失敗したら項目を隠す（誤表示しない）

## 段階計画

1. **P0 疎通**: NX809J実機で各sysfsパスと単位を確認する（adb shell su で読み取りのみ）。fps取得の可否もここで判定
2. **P1 最小HUD**: オーバーレイ表示＋GPU/CPU/メモリ/バッテリー温度。開始/停止と権限案内
3. **P2 全項目**: 消費電力、プロセッサ温度、fps、色分けと見た目の寄せ
4. **P3 設定と汎用化**: 項目ON/OFF、位置、間隔、ラベル。他端末（非root含む）での劣化表示確認
5. **P4 配布形**: 署名済みAPK、README（必要権限と機種差の注意）

## リスクと注意

- fps取得はSurfaceFlingerの内部仕様依存で、AndroidバージョンやROMで壊れやすい。失敗時は静かに隠す設計にする
- 消費電力はバッテリー電流ベースなので、バイパス充電中や外部給電時は実消費とずれる。その旨を設定画面に明記
- オーバーレイ常駐はバッテリー消費と引き換え。更新間隔の既定は1000ms、画面OFFで自動停止
- KernelSUのkernel_umountでモジュール系パスが見えない問題とは無関係（sysfs直読みのため）。ただしsu常駐プロセスの名前空間で読めることはP0で確認する
- ゲーム側のアンチチートにオーバーレイが検出される可能性はゼロではない。自己責任の注意書きを入れる

## 未決定事項

- アプリ名
- fpsを前面アプリ自動追従にするか、対象パッケージ指定にするか
- 非root対応をどこまでやるか（Shizuku経由のdumpsysは選択肢）
