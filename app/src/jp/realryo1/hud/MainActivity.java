package jp.realryo1.hud;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import rikka.shizuku.Shizuku;

/**
 * 権限案内・root確認・開始/停止・各設定を行うメイン画面（外部ライブラリ不使用）。
 */
public final class MainActivity extends Activity {
    private static final int REQ_OVERLAY = 100;
    private static final int REQ_NOTIFY = 101;
    private static final int REQ_SHIZUKU = 102;

    private static final int COLOR_BG = Color.parseColor("#121317");
    private static final int COLOR_CARD = Color.parseColor("#1C1F26");
    private static final int COLOR_TEXT = Color.parseColor("#ECEFF4");
    private static final int COLOR_MUTED = Color.parseColor("#9AA4B2");
    private static final int COLOR_ACCENT = Color.parseColor("#4BE05D");
    private static final int COLOR_DANGER = Color.parseColor("#E0566A");

    private SharedPreferences prefs;
    private HudConfig config;

    private TextView overlayStatusText;
    private TextView shizukuStatusText;
    private TextView rootStatusText;
    private Button toggleBtn;
    private Button overlayPermBtn;
    private Button shizukuPermBtn;
    private Spinner thermalSpinner;
    private final List<String> thermalZoneValues = new ArrayList<>();
    private final List<String> thermalZoneLabels = new ArrayList<>();
    private boolean updatingSpinner = false;

    private final Shizuku.OnRequestPermissionResultListener shizukuPermListener =
            (requestCode, grantResult) -> runOnUiThread(() -> {
                if (requestCode == REQ_SHIZUKU) {
                    refreshStatus();
                    if (grantResult == PackageManager.PERMISSION_GRANTED) {
                        Toast.makeText(this, "Shizuku / Sui 権限を許可しました", Toast.LENGTH_SHORT).show();
                        notifyServiceReload();
                    } else {
                        Toast.makeText(this, "Shizuku / Sui 権限が拒否されました", Toast.LENGTH_SHORT).show();
                    }
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = HudConfig.prefs(this);
        config = HudConfig.load(this);

        try {
            Shizuku.addRequestPermissionResultListener(shizukuPermListener);
        } catch (Throwable ignored) {
        }

        buildUi();
        refreshStatus();
    }

    @Override
    protected void onDestroy() {
        try {
            Shizuku.removeRequestPermissionResultListener(shizukuPermListener);
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatus();
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(COLOR_BG);

        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        container.setPadding(pad, dp(24), pad, dp(32));
        scroll.addView(container);

        // タイトル
        TextView title = new TextView(this);
        title.setText(R.string.app_name);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        title.setTextColor(COLOR_TEXT);
        container.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText("GameHub風 1行オーバーレイHUD");
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        subtitle.setTextColor(COLOR_MUTED);
        subtitle.setPadding(0, dp(2), 0, dp(12));
        container.addView(subtitle);

        // 操作カード
        LinearLayout ctrlCard = makeCard();
        overlayStatusText = makeBody("");
        ctrlCard.addView(overlayStatusText);

        overlayPermBtn = makeButton("オーバーレイ権限を許可", Color.parseColor("#2E3440"));
        overlayPermBtn.setOnClickListener(v -> requestOverlayPermission());
        ctrlCard.addView(overlayPermBtn, marginTop(8));

        if (Build.VERSION.SDK_INT >= 33) {
            Button notifyBtn = makeButton("通知権限を確認（常駐通知用）", Color.parseColor("#2E3440"));
            notifyBtn.setOnClickListener(v -> requestNotifyPermission());
            ctrlCard.addView(notifyBtn, marginTop(6));
        }

        toggleBtn = makeButton("HUDを開始", COLOR_ACCENT);
        toggleBtn.setTextColor(Color.BLACK);
        toggleBtn.setOnClickListener(v -> onToggleHud());
        ctrlCard.addView(toggleBtn, marginTop(12));
        container.addView(ctrlCard, marginBottom(12));

        // 権限モード・センサー診断カード
        LinearLayout rootCard = makeCard();
        rootCard.addView(makeSectionTitle("権限モード・センサー診断"));

        rootCard.addView(makeMuted("取得バックエンド"));
        RadioGroup modeGroup = new RadioGroup(this);
        modeGroup.setOrientation(RadioGroup.VERTICAL);
        RadioButton rbAuto = makeRadio("自動 (root → Shizuku/Sui)", config.backendMode == HudConfig.BACKEND_AUTO);
        RadioButton rbRoot = makeRadio("root (su) のみ", config.backendMode == HudConfig.BACKEND_ROOT);
        RadioButton rbShizuku = makeRadio("Shizuku / Sui のみ", config.backendMode == HudConfig.BACKEND_SHIZUKU);
        RadioButton rbNone = makeRadio("非 root のみ", config.backendMode == HudConfig.BACKEND_NONE);
        modeGroup.addView(rbAuto);
        modeGroup.addView(rbRoot);
        modeGroup.addView(rbShizuku);
        modeGroup.addView(rbNone);
        modeGroup.setOnCheckedChangeListener((g, id) -> {
            int mode = HudConfig.BACKEND_AUTO;
            if (id == rbRoot.getId()) mode = HudConfig.BACKEND_ROOT;
            else if (id == rbShizuku.getId()) mode = HudConfig.BACKEND_SHIZUKU;
            else if (id == rbNone.getId()) mode = HudConfig.BACKEND_NONE;
            config.backendMode = mode;
            config.useRoot = (mode != HudConfig.BACKEND_NONE);
            prefs.edit()
                    .putInt(HudConfig.KEY_BACKEND_MODE, mode)
                    .putBoolean(HudConfig.KEY_USE_ROOT, config.useRoot)
                    .apply();
            notifyServiceReload();
        });
        rootCard.addView(modeGroup);

        shizukuStatusText = makeBody("");
        rootCard.addView(shizukuStatusText, marginTop(8));

        shizukuPermBtn = makeButton("Shizuku / Sui 権限をリクエスト", Color.parseColor("#2E3440"));
        shizukuPermBtn.setOnClickListener(v -> requestShizukuPermission());
        rootCard.addView(shizukuPermBtn, marginTop(6));

        rootStatusText = makeBody("未診断（「センサーを確認」で sysfs / thermal_zone を検査します）");
        rootCard.addView(rootStatusText, marginTop(8));

        Button probeBtn = makeButton("センサーを確認", Color.parseColor("#2E3440"));
        probeBtn.setOnClickListener(v -> runRootProbe());
        rootCard.addView(probeBtn, marginTop(8));
        container.addView(rootCard, marginBottom(12));

        // 表示項目カード
        LinearLayout itemsCard = makeCard();
        itemsCard.addView(makeSectionTitle("表示項目"));

        itemsCard.addView(makePrefCheckBox("任意ラベルを表示（例: DXVK+）", HudConfig.KEY_SHOW_LABEL, config.showLabel));
        EditText labelEdit = makeEditText(config.labelText, "ラベル文字列（例: DXVK+）");
        itemsCard.addView(labelEdit, marginTop(4));

        itemsCard.addView(makePrefCheckBox("GPU名 (Adreno 850 など)", HudConfig.KEY_SHOW_GPU_NAME, config.showGpuName));
        itemsCard.addView(makePrefCheckBox("GPU使用率 (要root・機種依存)", HudConfig.KEY_SHOW_GPU_USAGE, config.showGpuUsage));
        itemsCard.addView(makePrefCheckBox("CPU使用率", HudConfig.KEY_SHOW_CPU_USAGE, config.showCpuUsage));
        itemsCard.addView(makePrefCheckBox("メモリ使用率", HudConfig.KEY_SHOW_MEMORY, config.showMemory));
        itemsCard.addView(makePrefCheckBox("消費電力 (W)", HudConfig.KEY_SHOW_POWER, config.showPower));
        itemsCard.addView(makePrefCheckBox("プロセッサ温度 (要root)", HudConfig.KEY_SHOW_PROCESSOR_TEMP, config.showProcessorTemp));
        itemsCard.addView(makePrefCheckBox("バッテリー温度", HudConfig.KEY_SHOW_BATTERY_TEMP, config.showBatteryTemp));
        itemsCard.addView(makePrefCheckBox("フレームレート (要root)", HudConfig.KEY_SHOW_FPS, config.showFps));
        itemsCard.addView(makePrefCheckBox("右端FPSグラフ（緑）", HudConfig.KEY_SHOW_ACCENT_BAR, config.showAccentBar));
        itemsCard.addView(makePrefCheckBox("コンパクト表記 (Mem / Pwr / Batt / FPS)", HudConfig.KEY_COMPACT_LABELS, config.compactLabels));
        container.addView(itemsCard, marginBottom(12));

        // 外観・動作カード
        LinearLayout lookCard = makeCard();
        lookCard.addView(makeSectionTitle("配置・更新・見た目"));

        lookCard.addView(makeMuted("表示位置"));
        RadioGroup posGroup = new RadioGroup(this);
        posGroup.setOrientation(RadioGroup.HORIZONTAL);
        RadioButton rbTop = makeRadio("画面上部", config.position == HudConfig.POS_TOP);
        RadioButton rbBot = makeRadio("画面下部", config.position == HudConfig.POS_BOTTOM);
        posGroup.addView(rbTop);
        posGroup.addView(rbBot);
        posGroup.setOnCheckedChangeListener((g, id) -> {
            config.position = (id == rbBot.getId()) ? HudConfig.POS_BOTTOM : HudConfig.POS_TOP;
            prefs.edit().putInt(HudConfig.KEY_POSITION, config.position).apply();
            notifyServiceReload();
        });
        lookCard.addView(posGroup);

        lookCard.addView(makeMuted("更新間隔"), marginTopView(8));
        RadioGroup intGroup = new RadioGroup(this);
        intGroup.setOrientation(RadioGroup.HORIZONTAL);
        RadioButton rb500 = makeRadio("500ms", config.intervalMs == 500);
        RadioButton rb1000 = makeRadio("1000ms", config.intervalMs == 1000);
        RadioButton rb2000 = makeRadio("2000ms", config.intervalMs == 2000);
        intGroup.addView(rb500);
        intGroup.addView(rb1000);
        intGroup.addView(rb2000);
        intGroup.setOnCheckedChangeListener((g, id) -> {
            int ms = 1000;
            if (id == rb500.getId()) ms = 500;
            else if (id == rb2000.getId()) ms = 2000;
            config.intervalMs = ms;
            prefs.edit().putInt(HudConfig.KEY_INTERVAL_MS, ms).apply();
            notifyServiceReload();
        });
        lookCard.addView(intGroup);

        TextView sizeLabel = makeMuted(String.format(Locale.US, "文字サイズ: %.1f sp", config.textSizeSp));
        lookCard.addView(sizeLabel, marginTopView(8));
        SeekBar sizeBar = new SeekBar(this);
        sizeBar.setMax(20); // 8.0 .. 18.0 (0.5刻み)
        sizeBar.setProgress(Math.round((config.textSizeSp - 8f) * 2f));
        sizeBar.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                float sp = 8f + progress * 0.5f;
                sizeLabel.setText(String.format(Locale.US, "文字サイズ: %.1f sp", sp));
                if (fromUser) {
                    config.textSizeSp = sp;
                    prefs.edit().putFloat(HudConfig.KEY_TEXT_SIZE_SP, sp).apply();
                    notifyServiceReload();
                }
            }
        });
        lookCard.addView(sizeBar);

        TextView alphaLabel = makeMuted(String.format(Locale.US, "背景の濃さ: %d / 255", config.bgAlpha));
        lookCard.addView(alphaLabel, marginTopView(8));
        SeekBar alphaBar = new SeekBar(this);
        alphaBar.setMax(255);
        alphaBar.setProgress(config.bgAlpha);
        alphaBar.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                alphaLabel.setText(String.format(Locale.US, "背景の濃さ: %d / 255", progress));
                if (fromUser) {
                    config.bgAlpha = progress;
                    prefs.edit().putInt(HudConfig.KEY_BG_ALPHA, progress).apply();
                    notifyServiceReload();
                }
            }
        });
        lookCard.addView(alphaBar);
        container.addView(lookCard, marginBottom(12));

        // 詳細設定カード
        LinearLayout advCard = makeCard();
        advCard.addView(makeSectionTitle("詳細設定（機種差調整）"));

        advCard.addView(makeMuted("Processor温度の thermal_zone"));
        thermalSpinner = new Spinner(this);
        thermalZoneValues.clear();
        thermalZoneLabels.clear();
        thermalZoneValues.add("");
        thermalZoneLabels.add("自動選択 (cpu / soc / apu)");
        if (!config.thermalZone.isEmpty()) {
            thermalZoneValues.add(config.thermalZone);
            thermalZoneLabels.add(config.thermalZone + " (保存済み)");
        }
        updateThermalSpinnerAdapter();
        thermalSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (updatingSpinner || position < 0 || position >= thermalZoneValues.size()) return;
                String val = thermalZoneValues.get(position);
                config.thermalZone = val;
                prefs.edit().putString(HudConfig.KEY_THERMAL_ZONE, val).apply();
                notifyServiceReload();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        advCard.addView(thermalSpinner, marginTop(4));

        advCard.addView(makeMuted("消費電力の単位"), marginTopView(8));
        Spinner powerUnitSpinner = new Spinner(this);
        String[] unitLabels = new String[] { "自動判定", "µA × µV", "mA × mV", "µA × mV" };
        ArrayAdapter<String> unitAdapter = new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_dropdown_item, unitLabels);
        powerUnitSpinner.setAdapter(unitAdapter);
        powerUnitSpinner.setSelection(Math.max(0, Math.min(3, config.powerUnitMode)));
        powerUnitSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (config.powerUnitMode != position) {
                    config.powerUnitMode = position;
                    prefs.edit().putInt(HudConfig.KEY_POWER_UNIT_MODE, position).apply();
                    notifyServiceReload();
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        advCard.addView(powerUnitSpinner, marginTop(4));

        advCard.addView(makeMuted("FPS対象パッケージ（空欄で前面アプリ自動追従）"), marginTopView(8));
        EditText fpsPkgEdit = makeEditText(config.fpsTargetPkg, "例: com.example.game");
        advCard.addView(fpsPkgEdit, marginTop(4));

        Button saveTextBtn = makeButton("ラベル・FPS対象を保存して反映", Color.parseColor("#2E3440"));
        saveTextBtn.setOnClickListener(v -> {
            config.labelText = labelEdit.getText().toString();
            config.fpsTargetPkg = fpsPkgEdit.getText().toString().trim();
            prefs.edit()
                    .putString(HudConfig.KEY_LABEL_TEXT, config.labelText)
                    .putString(HudConfig.KEY_FPS_TARGET_PKG, config.fpsTargetPkg)
                    .apply();
            notifyServiceReload();
            Toast.makeText(this, "保存しました", Toast.LENGTH_SHORT).show();
        });
        advCard.addView(saveTextBtn, marginTop(10));
        container.addView(advCard, marginBottom(12));

        // 注意事項
        LinearLayout noteCard = makeCard();
        noteCard.addView(makeSectionTitle("注意"));
        noteCard.addView(makeBody(
                "・消費電力はバッテリー電流ベースのため、バイパス充電中や外部給電時は実消費とずれます。\n"
                + "・フレームレート取得は SurfaceFlinger の内部仕様に依存し、端末・ROMによっては取得できない場合があります（取得不可時は自動で非表示）。\n"
                + "・画面OFF中はサンプリングを自動停止し、画面ONで再開します。\n"
                + "・ゲームのアンチチートにオーバーレイが検出される可能性はゼロではないため、自己責任でご使用ください。"
        ));
        container.addView(noteCard);

        setContentView(scroll);
    }

    private void refreshStatus() {
        boolean canOverlay = Settings.canDrawOverlays(this);
        overlayStatusText.setText(canOverlay
                ? "オーバーレイ権限: 許可済み"
                : "オーバーレイ権限: 未許可（下のボタンで許可してください）");
        overlayStatusText.setTextColor(canOverlay ? COLOR_ACCENT : COLOR_DANGER);
        overlayPermBtn.setVisibility(canOverlay ? View.GONE : View.VISIBLE);

        boolean shizukuAvail = RootClient.isShizukuAvailable();
        boolean shizukuGranted = RootClient.hasShizukuPermission();
        if (!shizukuAvail) {
            shizukuStatusText.setText("Shizuku / Sui: 未検出（起動していないか非導入）");
            shizukuStatusText.setTextColor(COLOR_MUTED);
            shizukuPermBtn.setVisibility(View.GONE);
        } else if (shizukuGranted) {
            shizukuStatusText.setText("Shizuku / Sui: 利用可能（権限許可済み）");
            shizukuStatusText.setTextColor(COLOR_ACCENT);
            shizukuPermBtn.setVisibility(View.GONE);
        } else {
            shizukuStatusText.setText("Shizuku / Sui: 検出済み（権限未許可）");
            shizukuStatusText.setTextColor(Color.parseColor("#FFB454"));
            shizukuPermBtn.setVisibility(View.VISIBLE);
        }

        boolean running = HudConfig.isRunning(this);
        toggleBtn.setText(running ? "HUDを停止" : "HUDを開始");
        toggleBtn.setBackgroundColor(running ? COLOR_DANGER : COLOR_ACCENT);
        toggleBtn.setTextColor(running ? Color.WHITE : Color.BLACK);
    }

    private void onToggleHud() {
        if (HudConfig.isRunning(this)) {
            Intent stop = new Intent(this, HudService.class).setAction(HudService.ACTION_STOP);
            startService(stop);
            HudConfig.saveRunning(this, false);
            refreshStatus();
            return;
        }
        if (!Settings.canDrawOverlays(this)) {
            requestOverlayPermission();
            return;
        }
        Intent start = new Intent(this, HudService.class).setAction(HudService.ACTION_START);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(start);
        } else {
            startService(start);
        }
        HudConfig.saveRunning(this, true);
        refreshStatus();
    }

    private void notifyServiceReload() {
        if (!HudConfig.isRunning(this)) {
            return;
        }
        Intent reload = new Intent(this, HudService.class).setAction(HudService.ACTION_RELOAD_CONFIG);
        startService(reload);
    }

    private void requestOverlayPermission() {
        try {
            Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivityForResult(intent, REQ_OVERLAY);
        } catch (Throwable t) {
            Toast.makeText(this, "設定画面を開けませんでした", Toast.LENGTH_SHORT).show();
        }
    }

    private void requestNotifyPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[] { Manifest.permission.POST_NOTIFICATIONS }, REQ_NOTIFY);
            } else {
                Toast.makeText(this, "通知権限は許可済みです", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void requestShizukuPermission() {
        try {
            if (!RootClient.isShizukuAvailable()) {
                Toast.makeText(this, "Shizuku / Sui が動作していません", Toast.LENGTH_SHORT).show();
                return;
            }
            if (RootClient.hasShizukuPermission()) {
                Toast.makeText(this, "すでに許可されています", Toast.LENGTH_SHORT).show();
                return;
            }
            Shizuku.requestPermission(REQ_SHIZUKU);
        } catch (Throwable t) {
            Toast.makeText(this, "権限リクエストに失敗: " + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void runRootProbe() {
        rootStatusText.setText("診断中...");
        final int mode = config.backendMode;
        new Thread(() -> {
            RootClient client = new RootClient();
            client.setRequestedMode(mode);
            RootClient.ProbeResult res = client.probe();
            client.close();
            runOnUiThread(() -> {
                if (!res.ok) {
                    rootStatusText.setText("接続不可: " + res.error + "\n非 root 項目のみで動作します。");
                    return;
                }
                StringBuilder sb = new StringBuilder();
                sb.append("接続: OK (").append(res.backend).append(")\n");
                if (!res.idLine.isEmpty()) {
                    sb.append("id: ").append(res.idLine).append('\n');
                }
                sb.append("GPU busy: ").append(res.gpuBusyPath != null ? res.gpuBusyPath : "未検出").append('\n');
                sb.append("Battery sysfs: current=").append(res.hasBatteryCurrent ? "OK" : "不可")
                        .append(", voltage=").append(res.hasBatteryVoltage ? "OK" : "不可").append('\n');
                sb.append("CPU thermal(自動): ")
                        .append(!res.autoCpuZoneLabel.isEmpty() ? res.autoCpuZoneLabel : "未検出");
                rootStatusText.setText(sb.toString());

                thermalZoneValues.clear();
                thermalZoneLabels.clear();
                thermalZoneValues.add("");
                thermalZoneLabels.add("自動選択" + (!res.autoCpuZoneLabel.isEmpty() ? " [" + res.autoCpuZoneLabel + "]" : ""));
                for (RootClient.ThermalZoneInfo info : res.thermalZones) {
                    thermalZoneValues.add(info.name);
                    thermalZoneLabels.add(info.toString());
                }
                updateThermalSpinnerAdapter();
            });
        }, "hud-probe").start();
    }

    private void updateThermalSpinnerAdapter() {
        updatingSpinner = true;
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_dropdown_item, thermalZoneLabels);
        thermalSpinner.setAdapter(adapter);
        int idx = thermalZoneValues.indexOf(config.thermalZone);
        thermalSpinner.setSelection(idx >= 0 ? idx : 0);
        updatingSpinner = false;
    }

    private CheckBox makePrefCheckBox(String label, String key, boolean initial) {
        CheckBox cb = makeCheckBox(label, initial);
        cb.setOnCheckedChangeListener((b, checked) -> {
            prefs.edit().putBoolean(key, checked).apply();
            config = HudConfig.load(this);
            notifyServiceReload();
        });
        return cb;
    }

    private CheckBox makeCheckBox(String label, boolean initial) {
        CheckBox cb = new CheckBox(this);
        cb.setText(label);
        cb.setTextColor(COLOR_TEXT);
        cb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        cb.setChecked(initial);
        return cb;
    }

    private RadioButton makeRadio(String label, boolean checked) {
        RadioButton rb = new RadioButton(this);
        rb.setId(View.generateViewId());
        rb.setText(label);
        rb.setTextColor(COLOR_TEXT);
        rb.setChecked(checked);
        return rb;
    }

    private EditText makeEditText(String text, String hint) {
        EditText et = new EditText(this);
        et.setText(text);
        et.setHint(hint);
        et.setTextColor(COLOR_TEXT);
        et.setHintTextColor(COLOR_MUTED);
        et.setSingleLine(true);
        return et;
    }

    private LinearLayout makeCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundColor(COLOR_CARD);
        int p = dp(14);
        card.setPadding(p, p, p, p);
        return card;
    }

    private TextView makeSectionTitle(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(COLOR_TEXT);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tv.setPadding(0, 0, 0, dp(6));
        return tv;
    }

    private TextView makeBody(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(COLOR_MUTED);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        return tv;
    }

    private TextView makeMuted(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(COLOR_MUTED);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        return tv;
    }

    private Button makeButton(String text, int bgColor) {
        Button btn = new Button(this);
        btn.setText(text);
        btn.setAllCaps(false);
        btn.setBackgroundColor(bgColor);
        btn.setTextColor(COLOR_TEXT);
        btn.setGravity(Gravity.CENTER);
        return btn;
    }

    private LinearLayout.LayoutParams marginTop(int dpVal) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(dpVal);
        return lp;
    }

    private LinearLayout.LayoutParams marginTopView(int dpVal) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(dpVal);
        return lp;
    }

    private LinearLayout.LayoutParams marginBottom(int dpVal) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(dpVal);
        return lp;
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private abstract static class SimpleSeekListener implements SeekBar.OnSeekBarChangeListener {
        @Override
        public void onStartTrackingTouch(SeekBar seekBar) {
        }

        @Override
        public void onStopTrackingTouch(SeekBar seekBar) {
        }
    }
}
