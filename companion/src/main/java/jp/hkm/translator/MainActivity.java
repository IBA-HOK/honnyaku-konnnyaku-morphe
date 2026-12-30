package jp.hkm.translator;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * Settings screen embedded in the patched keyboard.
 *
 * <p>On first run it walks through four setup steps (model, language pair,
 * keyboard, sample input), each with a status badge. After setup it shows
 * grouped settings: model lifecycle, translation, per-app profiles,
 * appearance, privacy, power saving and keyboard controls.
 *
 * <p>All controls are built in code, so the screen needs no XML resources. HKM
 * preferences are read through {@link HkmPrefs}; the global language pair uses
 * {@link LanguageSettings}. Nothing here is read while credential-encrypted
 * storage is locked. The model stays managed by {@link Models}, which verifies
 * every download and only replaces an installed model atomically.
 */
public final class MainActivity extends Activity {
    private static final long POLL_MS = 500L;

    // Fixed light colors used only for the locked-device screen, where
    // credential-encrypted preferences must not be read.
    private static final int COLOR_TEXT = Color.parseColor("#1F1F1F");
    private static final int COLOR_MUTED = Color.parseColor("#49454F");
    private static final int COLOR_LINK = Color.parseColor("#0B57D0");
    private static final int COLOR_ERROR = Color.parseColor("#B3261E");
    private static final int COLOR_BACKGROUND = Color.WHITE;

    private static final String UI_PREFS = "hkm_settings_ui";
    private static final String K_SETUP_OPEN = "setup_open";
    private static final String K_SAMPLE_TRIED = "sample_tried";
    private static final String STATE_NAMES = "hkm.names";

    private static final String[] THEME_VALUES = {
        HkmPrefs.THEME_SYSTEM, HkmPrefs.THEME_LIGHT, HkmPrefs.THEME_DARK
    };
    private static final String[] SCOPE_VALUES = {
        HkmPrefs.SCOPE_FIELD, HkmPrefs.SCOPE_APP, HkmPrefs.SCOPE_GLOBAL
    };

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable poller = new Runnable() {
        @Override
        public void run() {
            refresh();
            if (uiBuilt && Models.isUserUnlocked(MainActivity.this)) {
                handler.postDelayed(this, POLL_MS);
            }
        }
    };

    private HkmPalette palette;
    private String builtTheme;
    private boolean darkBuilt;
    private LinearLayout content;
    private boolean setupMode;
    private boolean uiBuilt;
    private boolean statusRendered;
    private boolean renderedJaUi;
    private Models.Status status;
    private boolean updateCheckInFlight;
    private Models.UpdateCheck pendingUpdate;

    // Shared model controls (present in both setup and settings).
    private TextView statusView;
    private TextView detailView;
    private TextView modelInfoView;
    private TextView modelMessageView;
    private ProgressBar progress;
    private Button startButton;
    private Button retryButton;
    private Button checkButton;
    private Button updateButton;
    private Button reinstallButton;
    private Button deleteButton;
    private LinearLayout checkRow;
    private Switch wifiSwitch;

    // First-run setup.
    private TextView setupSummaryView;
    private TextView setupHintView;
    private Button setupActionButton;
    private TextView modelStepBadge;
    private TextView pairStepBadge;
    private TextView imeStepBadge;
    private TextView sampleStepBadge;
    private EditText sampleField;
    private boolean sampleTried;

    // Language spinners (global pair, used in setup and settings).
    private Spinner sourceSpinner;
    private Spinner targetSpinner;
    private int syncedSourceIndex;
    private int syncedTargetIndex;
    private boolean syncingLanguageSpinners;

    // Keyboard controls.
    private TextView imeStatusView;
    private boolean imeEnabled;
    private boolean imeSelected;

    // Grouped settings controls.
    private Switch compactSwitch;
    private Switch allowUrlsSwitch;
    private Switch autoClipboardSwitch;
    private Switch powerSaveSwitch;
    private Spinner themeSpinner;
    private Spinner scopeSpinner;
    private boolean syncingPrefs;

    // Protected names editor.
    private EditText protectedNamesInput;
    private TextView protectedNamesCountView;
    private TextView protectedNamesMessageView;
    private boolean namesDirty;
    private boolean syncingNames;
    private String pendingNamesDraft;

    // Per-app profiles.
    private EditText appPackageInput;
    private TextView appMessageView;
    private LinearLayout appEditor;
    private LinearLayout appListContainer;
    private TextView appEditorTitle;
    private Switch appBlocked;
    private Switch appAutoEnable;
    private Spinner appSourceSpinner;
    private Spinner appTargetSpinner;
    private boolean syncingAppEditor;
    private String editingApp;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        if (savedInstanceState != null) {
            pendingNamesDraft = savedInstanceState.getString(STATE_NAMES);
        }
        boolean unlocked;
        try {
            unlocked = Models.isUserUnlocked(this);
        } catch (RuntimeException ignored) {
            unlocked = true;
        }
        boolean dark = false;
        if (unlocked) {
            try {
                dark = HkmPrefs.isDark(this);
            } catch (RuntimeException ignored) {
                dark = false;
            }
        }
        darkBuilt = dark;
        setTheme(dark ? android.R.style.Theme_Material_NoActionBar
            : android.R.style.Theme_Material_Light_NoActionBar);
        super.onCreate(savedInstanceState);
        if (unlocked) {
            ensurePalette();
            try {
                builtTheme = HkmPrefs.theme(this);
            } catch (RuntimeException ignored) {
                builtTheme = HkmPrefs.THEME_SYSTEM;
            }
            buildUi();
        } else {
            showLockedUi();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (protectedNamesInput != null && namesDirty) {
            outState.putString(STATE_NAMES, protectedNamesInput.getText().toString());
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!Models.isUserUnlocked(this)) {
            if (uiBuilt) {
                showLockedUi();
            }
            return;
        }
        if (themeChangedSinceBuild()) {
            recreate();
            return;
        }
        if (!uiBuilt) {
            buildUi();
        }
        syncLanguageSpinners();
        syncPreferenceControls();
        updateImeStatus();
        Models.kick(this);
        handler.removeCallbacks(poller);
        handler.post(poller);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(poller);
        if (namesDirty) {
            saveProtectedNames();
        }
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private boolean jaUi() { return LanguageSettings.isJaUi(this); }
    private String ui(String ja, String en) { return LanguageSettings.ui(this, ja, en); }

    private SharedPreferences uiPrefs() {
        return getSharedPreferences(UI_PREFS, MODE_PRIVATE);
    }

    private void ensurePalette() {
        if (!Models.isUserUnlocked(this)) {
            return;
        }
        try {
            palette = HkmPalette.of(this);
        } catch (RuntimeException ignored) {
            // Keep the light fallback colors.
        }
    }

    private boolean themeChangedSinceBuild() {
        try {
            String theme = HkmPrefs.theme(this);
            boolean dark = HkmPrefs.isDark(this);
            if (builtTheme == null) {
                return dark != darkBuilt;
            }
            return !theme.equals(builtTheme) || dark != darkBuilt;
        } catch (RuntimeException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ theme colors

    private int colBg() { return palette == null ? COLOR_BACKGROUND : palette.bg; }
    private int colSurface() { return palette == null ? Color.WHITE : palette.surface; }
    private int colText() { return palette == null ? COLOR_TEXT : palette.text; }
    private int colMuted() { return palette == null ? COLOR_MUTED : palette.muted; }
    private int colAccent() { return palette == null ? COLOR_LINK : palette.accent; }
    private int colError() { return palette == null ? COLOR_ERROR : palette.error; }

    // ------------------------------------------------------------------ screen build

    private void buildUi() {
        uiBuilt = false;
        statusRendered = false;
        status = null;
        namesDirty = false;
        ensurePalette();
        try {
            builtTheme = HkmPrefs.theme(this);
            darkBuilt = HkmPrefs.isDark(this);
        } catch (RuntimeException ignored) {
            // Keep whatever was used to choose the Activity theme.
        }
        setupMode = readSetupMode();
        sampleTried = uiPrefs().getBoolean(K_SAMPLE_TRIED, false);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(colBg());
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = dp(20);
        content.setPadding(padding, padding, padding, padding + dp(24));
        scroll.addView(content);
        setContentView(scroll);

        if (setupMode) {
            buildSetupUi();
        } else {
            buildSettingsUi();
        }
        uiBuilt = true;
        updateImeStatus();
        syncPreferenceControls();
    }

    private boolean readSetupMode() {
        SharedPreferences prefs = uiPrefs();
        if (prefs.contains(K_SETUP_OPEN)) {
            return prefs.getBoolean(K_SETUP_OPEN, true);
        }
        return !(Models.installed(this).isFile() && computeImeState() == 2);
    }

    private void buildSetupUi() {
        setTitle(ui("HKM セットアップ", "HKM setup"));
        add(text("HKM KEYBOARD", 12, true, colAccent()), 0);
        add(text(ui("はじめのセットアップ", "Get set up"), 26, true, colText()), 6);
        add(text(
            ui("4つの手順で、端末内翻訳を使えるようにします。翻訳は端末内で行われ、入力した文章は送信されません。",
                "Four steps to on-device translation. Everything stays on this device; typed text is never sent."),
            13, false, colMuted()), 8);

        LinearLayout summary = card();
        setupSummaryView = text("", 15, true, colText());
        addTo(summary, setupSummaryView, 0);
        setupHintView = text("", 12, false, colMuted());
        addTo(summary, setupHintView, 4);
        setupActionButton = primaryButton(ui("設定を開く", "Open settings"));
        setupActionButton.setOnClickListener(v -> openSettingsView());
        addTo(summary, setupActionButton, 12);
        addCard(summary, 14);

        modelStepBadge = statusPill();
        LinearLayout modelStep = stepCard("1. " + ui("モデル", "Model"), modelStepBadge);
        addTo(modelStep, text(
            ui("翻訳に使う microPLaMo モデル（約 480 MiB）をダウンロードします。Wi-Fi 環境を推奨します。",
                "Download the microPLaMo model (~480 MiB). Wi-Fi is recommended."),
            12, false, colMuted()), 6);
        addModelControls(modelStep);
        addCard(modelStep, 14);

        pairStepBadge = statusPill();
        LinearLayout pairStep = stepCard("2. " + ui("言語ペア", "Language pair"), pairStepBadge);
        addTo(pairStep, text(
            ui("キーボードの翻訳元と翻訳先を選びます。あとから変更できます。",
                "Choose the keyboard's source and target languages. You can change these later."),
            12, false, colMuted()), 6);
        addLanguageControls(pairStep);
        addCard(pairStep, 14);

        imeStepBadge = statusPill();
        LinearLayout imeStep = stepCard("3. " + ui("キーボード", "Keyboard"), imeStepBadge);
        addTo(imeStep, text(
            ui("HKM Keyboard を有効にして、使用中のキーボードに設定します。入力方法は自動では切り替わりません。",
                "Enable HKM Keyboard and make it your active keyboard. The keyboard never switches automatically."),
            12, false, colMuted()), 6);
        addKeyboardControls(imeStep);
        addCard(imeStep, 14);

        sampleStepBadge = statusPill();
        LinearLayout sampleStep = stepCard("4. " + ui("サンプル入力", "Try it out"), sampleStepBadge);
        addSampleControls(sampleStep);
        addCard(sampleStep, 14);
    }

    private void buildSettingsUi() {
        setTitle(ui("翻訳設定", "HKM Keyboard Settings"));
        add(text("HKM KEYBOARD", 12, true, colAccent()), 0);
        add(text(ui("設定", "Settings"), 26, true, colText()), 6);
        add(text(ui("変更は自動的に保存されます。", "Changes are saved automatically."),
            13, false, colMuted()), 8);

        addSectionHeader(ui("モデル", "Model"));
        LinearLayout model = card();
        addModelControls(model);
        addCard(model, 8);

        addSectionHeader(ui("翻訳", "Translation"));
        LinearLayout translation = card();
        addLanguageControls(translation);
        addScopeControl(translation);
        addCard(translation, 8);

        addSectionHeader(ui("アプリ別プロファイル", "Per-app profiles"));
        LinearLayout apps = card();
        addPerAppControls(apps);
        addCard(apps, 8);

        addSectionHeader(ui("表示", "Appearance"));
        LinearLayout appearance = card();
        addAppearanceControls(appearance);
        addCard(appearance, 8);

        addSectionHeader(ui("プライバシー", "Privacy"));
        LinearLayout privacy = card();
        addPrivacyControls(privacy);
        addCard(privacy, 8);

        addSectionHeader(ui("省電力", "Power saving"));
        LinearLayout power = card();
        powerSaveSwitch = addSwitchRow(power, 0,
            ui("省電力モード", "Power saving"),
            ui("バーの更新間隔を延ばし、推論スレッド数を抑えます。翻訳が遅くなる場合があります。",
                "Slows bar polling and uses fewer inference threads. Translation may be slower."),
            HkmPrefs.powerSave(this),
            (button, checked) -> {
                if (!syncingPrefs) HkmPrefs.setPowerSave(this, checked);
            });
        addCard(power, 8);

        addSectionHeader(ui("キーボード", "Keyboard"));
        LinearLayout keyboard = card();
        addKeyboardControls(keyboard);
        addCard(keyboard, 8);

        TextView guide = linkText(ui("セットアップガイドをもう一度見る", "Show the setup guide again"));
        guide.setOnClickListener(v -> showSetupView());
        add(guide, 26);
    }

    private void openSettingsView() {
        uiPrefs().edit().putBoolean(K_SETUP_OPEN, false).apply();
        setupMode = false;
        rebuildUi();
    }

    private void showSetupView() {
        if (namesDirty && !saveProtectedNames()) {
            return;
        }
        uiPrefs().edit().putBoolean(K_SETUP_OPEN, true).apply();
        setupMode = true;
        rebuildUi();
    }

    private void rebuildUi() {
        handler.removeCallbacks(poller);
        buildUi();
        Models.kick(this);
        handler.removeCallbacks(poller);
        handler.post(poller);
    }

    // ------------------------------------------------------------------ model block

    private void addModelControls(LinearLayout parent) {
        statusView = text("", 15, true, colText());
        addTo(parent, statusView, 0);

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        addTo(parent, progress, 8);

        detailView = text("", 12, false, colMuted());
        addTo(parent, detailView, 6);

        modelInfoView = text("", 12, false, colText());
        addTo(parent, modelInfoView, 10);

        modelMessageView = text("", 12, true, colAccent());
        modelMessageView.setVisibility(View.GONE);
        addTo(parent, modelMessageView, 8);

        startButton = primaryButton(ui("モデルをダウンロード", "Download model"));
        startButton.setOnClickListener(v -> confirmDownload());
        startButton.setVisibility(View.GONE);
        addTo(parent, startButton, 12);

        retryButton = secondaryButton(ui("再試行", "Retry"));
        retryButton.setOnClickListener(v -> {
            Models.retry(this);
            refresh();
        });
        retryButton.setVisibility(View.GONE);
        addTo(parent, retryButton, 8);

        updateButton = primaryButton(ui("更新をインストール", "Install update"));
        updateButton.setOnClickListener(v -> confirmUpdate());
        updateButton.setVisibility(View.GONE);
        addTo(parent, updateButton, 10);

        checkButton = secondaryButton(ui("更新を確認", "Check for updates"));
        checkButton.setOnClickListener(v -> checkForUpdates());
        checkButton.setVisibility(View.GONE);
        reinstallButton = secondaryButton(ui("再インストール", "Reinstall"));
        reinstallButton.setOnClickListener(v -> confirmReinstall());
        reinstallButton.setVisibility(View.GONE);
        checkRow = addButtonRow(parent, checkButton, reinstallButton);

        deleteButton = dangerButton(ui("モデルを削除", "Delete model"));
        deleteButton.setOnClickListener(v -> confirmDelete());
        deleteButton.setVisibility(View.GONE);
        addTo(parent, deleteButton, 16);

        wifiSwitch = addSwitchRow(parent, 16,
            ui("Wi-Fi のみでダウンロード", "Download over Wi-Fi only"),
            ui("次回のダウンロードと再試行に適用されます。Wi-Fi に接続するまで待機します。",
                "Applies to the next download or retry. The download waits for Wi-Fi."),
            HkmPrefs.wifiOnly(this),
            (button, checked) -> {
                if (!syncingPrefs) HkmPrefs.setWifiOnly(this, checked);
            });

        addLicenseLink(parent);
    }

    private void addLicenseLink(LinearLayout parent) {
        TextView license = linkText(
            ui("ライセンス: PLaMo Community License（タップで表示）",
                "License: PLaMo Community License (tap to read)"));
        license.setOnClickListener(v -> openLicense());
        addTo(parent, license, 12);
    }

    // ------------------------------------------------------------------ language block

    private void addLanguageControls(LinearLayout parent) {
        addTo(parent, text(
            ui("キーボードで翻訳するときの入力言語と出力言語です。変更はすぐに保存され、次回起動時も引き継がれます。初期値は「自動検出」→「英語」です。",
                "Source and target languages used by the keyboard bar. Choices are saved immediately. Defaults: Auto → English."),
            12, false, colMuted()), 4);

        addTo(parent, text(ui("翻訳元（入力）", "Source (from)"), 12, false, colMuted()), 14);
        sourceSpinner = new Spinner(this);
        sourceSpinner.setPrompt(ui("翻訳元の言語", "Source language"));
        boolean japanese = jaUi();
        String[] sources = Languages.sourceCodes();
        for (int i = 0; i < sources.length; i++) {
            sources[i] = Languages.displayLabel(sources[i], japanese);
        }
        String[] targets = java.util.Arrays.copyOfRange(sources, 1, sources.length);
        setSpinnerAdapter(sourceSpinner, sources);
        addTo(parent, sourceSpinner, 4);

        addTo(parent, text(ui("翻訳先（出力）", "Target (to)"), 12, false, colMuted()), 12);
        targetSpinner = new Spinner(this);
        targetSpinner.setPrompt(ui("翻訳先の言語", "Target language"));
        setSpinnerAdapter(targetSpinner, targets);
        addTo(parent, targetSpinner, 4);

        syncedSourceIndex = Languages.sourceIndex(LanguageSettings.source(this));
        syncedTargetIndex = Languages.targetIndex(LanguageSettings.target(this));
        sourceSpinner.setSelection(syncedSourceIndex, false);
        targetSpinner.setSelection(syncedTargetIndex, false);

        sourceSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (syncingLanguageSpinners || position == syncedSourceIndex) {
                    return;
                }
                syncedSourceIndex = position;
                LanguageSettings.saveSource(MainActivity.this,
                    Languages.sourceCodeAt(position));
                if (setupMode) {
                    updateSetupStatuses();
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
                // Keep the persisted selection.
            }
        });
        targetSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (syncingLanguageSpinners || position == syncedTargetIndex) {
                    return;
                }
                syncedTargetIndex = position;
                LanguageSettings.saveTarget(MainActivity.this,
                    Languages.targetCodeAt(position));
                if (setupMode) {
                    updateSetupStatuses();
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
                // Keep the persisted selection.
            }
        });

        addTo(parent, text(
            ui("「自動検出」は入力された文字から翻訳元の言語を判定します。翻訳先に「自動」は選べません。",
                "\"Auto\" detects the source language from typed text. Target language cannot be \"Auto\"."),
            11, false, colMuted()), 6);
    }

    /** Re-reads both persisted languages into the spinners after a resume. */
    private void syncLanguageSpinners() {
        if (sourceSpinner == null || targetSpinner == null) {
            return;
        }
        syncingLanguageSpinners = true;
        try {
            syncedSourceIndex = Languages.sourceIndex(LanguageSettings.source(this));
            syncedTargetIndex = Languages.targetIndex(LanguageSettings.target(this));
            sourceSpinner.setSelection(syncedSourceIndex, false);
            targetSpinner.setSelection(syncedTargetIndex, false);
        } finally {
            syncingLanguageSpinners = false;
        }
    }

    private void addScopeControl(LinearLayout parent) {
        addTo(parent, text(ui("バーのON/OFFを覚える範囲", "Remember the bar's on/off"), 14, true, colText()), 18);
        addTo(parent, text(
            ui("バーの「翻訳」スイッチを、入力欄・アプリ・すべてのアプリのどれで記憶するか選びます。",
                "Choose whether the bar's Translate switch is remembered per field, per app, or for all apps."),
            12, false, colMuted()), 4);
        scopeSpinner = new Spinner(this);
        setSpinnerAdapter(scopeSpinner, new String[] {
            ui("この入力欄だけ", "This field only"),
            ui("このアプリだけ", "This app only"),
            ui("すべてのアプリ", "All apps")
        });
        scopeSpinner.setSelection(scopeIndex(HkmPrefs.scope(this)), false);
        scopeSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (syncingPrefs) {
                    return;
                }
                String value = SCOPE_VALUES[position];
                if (!value.equals(HkmPrefs.scope(MainActivity.this))) {
                    HkmPrefs.setScope(MainActivity.this, value);
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
                // Keep the persisted scope.
            }
        });
        addTo(parent, scopeSpinner, 6);
    }

    // ------------------------------------------------------------------ keyboard block

    private void addKeyboardControls(LinearLayout parent) {
        imeStatusView = text("", 13, false, colText());
        addTo(parent, imeStatusView, 4);

        Button settingsButton = secondaryButton(ui("Android の入力方法設定を開く", "Open Android keyboard settings"));
        settingsButton.setOnClickListener(v -> openInputMethodSettings());
        addTo(parent, settingsButton, 10);

        Button pickerButton = secondaryButton(ui("キーボードを選択", "Select keyboard"));
        pickerButton.setOnClickListener(v -> showInputMethodPicker());
        addTo(parent, pickerButton, 8);
    }

    private int computeImeState() {
        boolean enabled = false;
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) {
                String pkg = getPackageName();
                List<InputMethodInfo> list = imm.getEnabledInputMethodList();
                if (list != null) {
                    for (InputMethodInfo info : list) {
                        if (info != null && pkg.equals(info.getPackageName())) {
                            enabled = true;
                            break;
                        }
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // Treat an unreadable IME list as disabled.
        }
        if (!enabled) {
            return 0;
        }
        String current = null;
        boolean read = false;
        try {
            current = Settings.Secure.getString(
                getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
            read = true;
        } catch (RuntimeException ignored) {
            // Fall through: being unable to read the default must not block setup.
        }
        if (!read || current == null || current.isEmpty()) {
            return 2;
        }
        return current.startsWith(getPackageName() + "/") ? 2 : 1;
    }

    private void updateImeStatus() {
        int state = computeImeState();
        imeEnabled = state >= 1;
        imeSelected = state == 2;
        if (imeStatusView != null) {
            if (state == 2) {
                imeStatusView.setText(
                    ui("HKM Keyboard が使用中のキーボードになっています。",
                        "HKM Keyboard is the active keyboard."));
                imeStatusView.setTextColor(colAccent());
            } else if (state == 1) {
                imeStatusView.setText(
                    ui("HKM Keyboard は有効ですが、使用中のキーボードになっていません。",
                        "HKM Keyboard is enabled but not the active keyboard."));
                imeStatusView.setTextColor(colText());
            } else {
                imeStatusView.setText(
                    ui("HKM Keyboard は有効になっていません。",
                        "HKM Keyboard is not enabled yet."));
                imeStatusView.setTextColor(colError());
            }
        }
        updateSetupStatuses();
    }

    private void openInputMethodSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS));
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(this, ui("入力方法の設定を開けません", "Cannot open keyboard settings"),
                Toast.LENGTH_SHORT).show();
        }
    }

    private void showInputMethodPicker() {
        InputMethodManager imm =
            (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm == null) {
            Toast.makeText(this, ui("キーボードの選択を開けません", "Cannot open keyboard picker"),
                Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            imm.showInputMethodPicker();
            // The picker is a system overlay; refresh shortly after it closes.
            handler.postDelayed(() -> {
                if (!isFinishing() && !isDestroyed()
                    && uiBuilt && Models.isUserUnlocked(MainActivity.this)) {
                    updateImeStatus();
                }
            }, 600L);
        } catch (RuntimeException e) {
            Toast.makeText(this, ui("キーボードの選択を開けません", "Cannot open keyboard picker"),
                Toast.LENGTH_SHORT).show();
        }
    }

    // ------------------------------------------------------------------ sample input

    private void addSampleControls(LinearLayout parent) {
        addTo(parent, text(
            ui("HKM Keyboard を選択したら、この欄に文章を入力して試します。入力内容は保存・送信されません。",
                "Once HKM Keyboard is active, type here to try it. This sample is not saved or sent."),
            12, false, colMuted()), 6);

        sampleField = new EditText(this);
        sampleField.setHint(ui("ここに入力して試す（例: こんにちは）",
            "Type here to try it (e.g. こんにちは)"));
        sampleField.setTextColor(colText());
        sampleField.setHintTextColor(colMuted());
        sampleField.setBackgroundTintList(ColorStateList.valueOf(colAccent()));
        sampleField.setInputType(InputType.TYPE_CLASS_TEXT
            | InputType.TYPE_TEXT_FLAG_MULTI_LINE
            | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        sampleField.setSingleLine(false);
        sampleField.setMinLines(1);
        sampleField.setMaxLines(3);
        sampleField.setGravity(Gravity.TOP | Gravity.START);
        // Do not persist the sample in saved state, or truncate an expanded translation.
        sampleField.setSaveEnabled(false);
        sampleField.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                if (!sampleTried && s != null && s.length() > 0) {
                    sampleTried = true;
                    uiPrefs().edit().putBoolean(K_SAMPLE_TRIED, true).apply();
                    updateSetupStatuses();
                }
            }
        });
        addTo(parent, sampleField, 6);
    }

    // ------------------------------------------------------------------ appearance/privacy

    private void addAppearanceControls(LinearLayout parent) {
        addTo(parent, text(ui("テーマ", "Theme"), 14, true, colText()), 0);
        addTo(parent, text(
            ui("端末のダークモードに合わせるか、ライト／ダークを固定します。",
                "Follow the device's dark mode, or fix light or dark."),
            12, false, colMuted()), 4);
        themeSpinner = new Spinner(this);
        setSpinnerAdapter(themeSpinner, new String[] {
            ui("端末の設定に従う", "Follow system"),
            ui("ライト", "Light"),
            ui("ダーク", "Dark")
        });
        themeSpinner.setSelection(themeIndex(HkmPrefs.theme(this)), false);
        themeSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (syncingPrefs) {
                    return;
                }
                String value = THEME_VALUES[position];
                if (value.equals(HkmPrefs.theme(MainActivity.this))) {
                    return;
                }
                if (namesDirty && !saveProtectedNames()) {
                    syncPreferenceControls();
                    return;
                }
                HkmPrefs.setTheme(MainActivity.this, value);
                recreate();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
                // Keep the persisted theme.
            }
        });
        addTo(parent, themeSpinner, 6);

        compactSwitch = addSwitchRow(parent, 16,
            ui("コンパクト表示", "Compact layout"),
            ui("バーの高さや余白を詰めて表示します。", "Use a tighter bar layout."),
            HkmPrefs.compact(this),
            (button, checked) -> {
                if (!syncingPrefs) HkmPrefs.setCompact(this, checked);
            });
    }

    private void addPrivacyControls(LinearLayout parent) {
        allowUrlsSwitch = addSwitchRow(parent, 0,
            ui("URL・検索欄でも翻訳", "Translate in URL and search fields"),
            ui("URL や検索欄でもカーソル前の行を読み取って翻訳します。オフにすると対象外になります。",
                "Read and translate the line before the cursor in URL and search fields. Off skips them."),
            HkmPrefs.allowUrls(this),
            (button, checked) -> {
                if (!syncingPrefs) HkmPrefs.setAllowUrls(this, checked);
            });

        autoClipboardSwitch = addSwitchRow(parent, 16,
            ui("受信カードをクリップボードに追従", "Refresh the received card from the clipboard"),
            ui("受信カードを開いていて、ピン留めしていないときに、クリップボードの変更へ合わせて訳を更新します。カードを閉じると監視をやめます。",
                "While the received card is open and not pinned, refresh its translation when the clipboard changes. Monitoring stops when the card closes."),
            HkmPrefs.autoClipboard(this),
            (button, checked) -> {
                if (!syncingPrefs) HkmPrefs.setAutoClipboard(this, checked);
            });

        addProtectedNamesControls(parent);
    }

    private void addProtectedNamesControls(LinearLayout parent) {
        addTo(parent, text(ui("保護する名前", "Protected names"), 14, true, colText()), 18);
        addTo(parent, text(
            ui("1行に1つ、そのまま翻訳したくない名前（固有名詞や製品名など）を書きます。大文字・小文字は区別され、英字は単語単位、日本語の名前はそのまま一致します。空白行と重複は保存時に除かれます。",
                "One per line: literal names you never want translated (proper nouns, product names). Matching is case-sensitive; Latin-script terms match on word boundaries and CJK terms match literally. Blank lines and duplicates are removed on save."),
            12, false, colMuted()), 4);

        protectedNamesInput = new EditText(this);
        protectedNamesInput.setHint(ui("例: New York\n例: こんにゃく", "e.g. New York\ne.g. HKM"));
        protectedNamesInput.setTextColor(colText());
        protectedNamesInput.setHintTextColor(colMuted());
        protectedNamesInput.setBackgroundTintList(ColorStateList.valueOf(colAccent()));
        protectedNamesInput.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        protectedNamesInput.setInputType(InputType.TYPE_CLASS_TEXT
            | InputType.TYPE_TEXT_FLAG_MULTI_LINE
            | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        protectedNamesInput.setGravity(Gravity.TOP | Gravity.START);
        protectedNamesInput.setMinLines(4);
        protectedNamesInput.setMaxLines(8);
        if (pendingNamesDraft != null) {
            protectedNamesInput.setText(pendingNamesDraft);
            namesDirty = true;
            pendingNamesDraft = null;
        } else {
            protectedNamesInput.setText(HkmPrefs.protectedNames(this));
        }
        addTo(parent, protectedNamesInput, 6);

        protectedNamesCountView = text(
            protectedCountLabel(protectedNamesInput.getText().toString()), 11, false, colMuted());
        addTo(parent, protectedNamesCountView, 4);

        protectedNamesMessageView = text("", 12, false, colError());
        protectedNamesMessageView.setVisibility(View.GONE);
        addTo(parent, protectedNamesMessageView, 4);

        protectedNamesInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                if (syncingNames) {
                    return;
                }
                namesDirty = true;
                if (protectedNamesCountView != null) {
                    protectedNamesCountView.setText(protectedCountLabel(s == null ? "" : s.toString()));
                }
                if (protectedNamesMessageView != null) {
                    protectedNamesMessageView.setVisibility(View.GONE);
                }
            }
        });
        protectedNamesInput.setOnFocusChangeListener((v, hasFocus) -> {
            if (!hasFocus && namesDirty) {
                saveProtectedNames();
            }
        });

        Button save = secondaryButton(ui("名前を保存", "Save names"));
        save.setOnClickListener(v -> saveProtectedNames());
        addTo(parent, save, 8);
    }

    private String protectedCountLabel(String raw) {
        int count = 0;
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        for (String line : raw.split("\\r\\n|\\r|\\n", -1)) {
            String name = line.trim();
            if (!name.isEmpty()) {
                unique.add(name);
            }
        }
        count = unique.size();
        return ui("保護する名前: " + count + " 件（1行に1つ、最大 "
                + HkmPrefs.MAX_PROTECTED_NAMES + " 件）",
            "Protected names: " + count + " (one per line, max "
                + HkmPrefs.MAX_PROTECTED_NAMES + ")");
    }

    /** Saves the editor contents, rejecting over-long names or too many entries. */
    private boolean saveProtectedNames() {
        if (protectedNamesInput == null) {
            return true;
        }
        String raw = protectedNamesInput.getText().toString();
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        String problem = null;
        for (String line : raw.split("\\r\\n|\\r|\\n", -1)) {
            String name = line.trim();
            if (name.isEmpty()) {
                continue;
            }
            if (name.length() > HkmPrefs.MAX_PROTECTED_NAME_LENGTH) {
                problem = ui("1行が " + HkmPrefs.MAX_PROTECTED_NAME_LENGTH
                        + " 文字を超えています。短くしてください。",
                    "A line is longer than " + HkmPrefs.MAX_PROTECTED_NAME_LENGTH
                        + " characters. Please shorten it.");
                break;
            }
            if (unique.size() >= HkmPrefs.MAX_PROTECTED_NAMES && !unique.contains(name)) {
                problem = ui("名前は最大 " + HkmPrefs.MAX_PROTECTED_NAMES + " 件までです。",
                    "At most " + HkmPrefs.MAX_PROTECTED_NAMES + " names are allowed.");
                break;
            }
            unique.add(name);
        }
        if (problem != null) {
            showProtectedNamesMessage(problem, true);
            return false;
        }
        StringBuilder joined = new StringBuilder();
        for (String name : unique) {
            if (joined.length() > 0) {
                joined.append('\n');
            }
            joined.append(name);
        }
        String normalized = joined.toString();
        HkmPrefs.setProtectedNames(this, normalized);
        syncingNames = true;
        try {
            if (!normalized.equals(raw)) {
                protectedNamesInput.setText(normalized);
            }
        } finally {
            syncingNames = false;
        }
        namesDirty = false;
        if (protectedNamesCountView != null) {
            protectedNamesCountView.setText(protectedCountLabel(normalized));
        }
        showProtectedNamesMessage(ui("保存しました。", "Saved."), false);
        return true;
    }

    private void showProtectedNamesMessage(String message, boolean error) {
        if (protectedNamesMessageView == null) {
            return;
        }
        protectedNamesMessageView.setText(message);
        protectedNamesMessageView.setTextColor(error ? colError() : colAccent());
        protectedNamesMessageView.setVisibility(
            message == null || message.isEmpty() ? View.GONE : View.VISIBLE);
    }

    // ------------------------------------------------------------------ per-app profiles

    private void addPerAppControls(LinearLayout parent) {
        addTo(parent, text(
            ui("パッケージ名を手入力して、アプリごとの翻訳設定を作ります。ブロックしたアプリでは翻訳バーを表示しません。",
                "Enter a package name by hand to create a per-app translation profile. Blocked apps never show the translation bar."),
            12, false, colMuted()), 0);

        LinearLayout inputRow = new LinearLayout(this);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        appPackageInput = new EditText(this);
        appPackageInput.setHint(ui("パッケージ名（例: com.example.app）", "Package name (e.g. com.example.app)"));
        appPackageInput.setTextColor(colText());
        appPackageInput.setHintTextColor(colMuted());
        appPackageInput.setBackgroundTintList(ColorStateList.valueOf(colAccent()));
        appPackageInput.setSingleLine(true);
        appPackageInput.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        appPackageInput.setInputType(InputType.TYPE_CLASS_TEXT
            | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        inputRow.addView(appPackageInput,
            new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button load = secondaryButton(ui("編集", "Edit"));
        LinearLayout.LayoutParams loadParams =
            new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        loadParams.leftMargin = dp(8);
        load.setOnClickListener(v -> loadAppProfile(appPackageInput.getText().toString()));
        inputRow.addView(load, loadParams);
        addTo(parent, inputRow, 10);

        appMessageView = text("", 12, false, colError());
        appMessageView.setVisibility(View.GONE);
        addTo(parent, appMessageView, 6);

        appEditor = new LinearLayout(this);
        appEditor.setOrientation(LinearLayout.VERTICAL);
        appEditor.setBackground(rounded(colBg(), 12));
        int pad = dp(12);
        appEditor.setPadding(pad, pad, pad, pad);
        appEditorTitle = text("", 14, true, colText());
        addTo(appEditor, appEditorTitle, 0);

        appBlocked = addSwitchRow(appEditor, 8,
            ui("このアプリで翻訳をブロック", "Block translation in this app"),
            ui("ブロックしたアプリでは翻訳バーを一切表示しません。", "Blocked apps never show the translation bar."),
            false,
            (button, checked) -> {
                if (!syncingAppEditor) {
                    appAutoEnable.setEnabled(!checked);
                }
            });
        appAutoEnable = addSwitchRow(appEditor, 12,
            ui("このアプリで自動的にON", "Turn translation on automatically"),
            ui("このアプリを開いたときに翻訳スイッチをONにします。", "Turns the Translate switch on when this app opens."),
            false, null);

        addTo(appEditor, text(ui("言語ペア", "Language pair"), 12, true, colMuted()), 14);
        appSourceSpinner = new Spinner(this);
        setSpinnerAdapter(appSourceSpinner, appLanguageLabels(true));
        addTo(appEditor, appSourceSpinner, 4);
        appTargetSpinner = new Spinner(this);
        setSpinnerAdapter(appTargetSpinner, appLanguageLabels(false));
        addTo(appEditor, appTargetSpinner, 4);

        Button save = primaryButton(ui("プロファイルを保存", "Save profile"));
        save.setOnClickListener(v -> saveAppProfile());
        Button remove = dangerButton(ui("削除", "Remove"));
        remove.setOnClickListener(v -> confirmRemoveAppProfile(editingApp));
        addButtonRow(appEditor, save, remove);
        appEditor.setVisibility(View.GONE);
        addTo(parent, appEditor, 10);

        addTo(parent, text(ui("登録済みのアプリ", "Saved apps"), 12, true, colMuted()), 18);
        appListContainer = new LinearLayout(this);
        appListContainer.setOrientation(LinearLayout.VERTICAL);
        addTo(parent, appListContainer, 4);
        renderAppProfiles();
    }

    private String[] appLanguageLabels(boolean source) {
        boolean japanese = jaUi();
        String[] codes = source ? Languages.sourceCodes() : Languages.targetCodes();
        String[] labels = new String[codes.length + 1];
        labels[0] = ui("グローバル設定に従う", "Follow global");
        for (int i = 0; i < codes.length; i++) {
            labels[i + 1] = Languages.displayLabel(codes[i], japanese);
        }
        return labels;
    }

    private void loadAppProfile(String rawPackage) {
        String pkg = rawPackage == null ? "" : rawPackage.trim();
        if (!HkmPrefs.isValidAppId(pkg)) {
            showAppMessage(
                ui("パッケージ名の形式が正しくありません（例: com.example.app）。",
                    "That does not look like a package name (e.g. com.example.app)."),
                true);
            return;
        }
        editingApp = pkg;
        appEditorTitle.setText(pkg);
        boolean blocked = HkmPrefs.blocked(this, pkg);
        String source = HkmPrefs.source(this, pkg);
        String target = HkmPrefs.target(this, pkg);
        boolean hasPair = HkmPrefs.hasAppPair(this, pkg);

        syncingAppEditor = true;
        try {
            appBlocked.setChecked(blocked);
            appAutoEnable.setChecked(HkmPrefs.autoEnable(this, pkg));
            appAutoEnable.setEnabled(!blocked);
            appSourceSpinner.setSelection(
                hasPair ? Languages.sourceIndex(source) + 1 : 0, false);
            appTargetSpinner.setSelection(
                hasPair ? Languages.targetIndex(target) + 1 : 0, false);
        } finally {
            syncingAppEditor = false;
        }
        appEditor.setVisibility(View.VISIBLE);
        showAppMessage("", false);
    }

    private void saveAppProfile() {
        String pkg = editingApp;
        if (pkg == null || !HkmPrefs.isValidAppId(pkg)) {
            showAppMessage(ui("先に有効なパッケージ名を読み込んでください。",
                "Load a valid package name first."), true);
            return;
        }
        boolean blocked = appBlocked.isChecked();
        HkmPrefs.setBlocked(this, pkg, blocked);
        if (!blocked) {
            // While blocked the stored opt-in is kept so unblocking restores it.
            HkmPrefs.setAutoEnable(this, pkg, appAutoEnable.isChecked());
        }
        int sourcePos = appSourceSpinner.getSelectedItemPosition();
        int targetPos = appTargetSpinner.getSelectedItemPosition();
        if (sourcePos <= 0 && targetPos <= 0) {
            HkmPrefs.clearAppPair(this, pkg);
        } else {
            String source = sourcePos <= 0
                ? LanguageSettings.source(this) : Languages.sourceCodeAt(sourcePos - 1);
            String target = targetPos <= 0
                ? LanguageSettings.target(this) : Languages.targetCodeAt(targetPos - 1);
            HkmPrefs.setAppPair(this, pkg, source, target);
        }
        showAppMessage(ui("プロファイルを保存しました。", "Profile saved."), false);
        renderAppProfiles();
    }

    private void renderAppProfiles() {
        if (appListContainer == null) {
            return;
        }
        appListContainer.removeAllViews();
        String[] apps = HkmPrefs.appProfiles(this);
        if (apps.length == 0) {
            appListContainer.addView(text(
                ui("まだアプリ別の設定はありません。", "No per-app settings yet."),
                12, false, colMuted()));
            return;
        }
        for (final String app : apps) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setBackground(rounded(colBg(), 12));
            int pad = dp(10);
            row.setPadding(pad, pad, pad, pad);
            addTo(row, text(app, 13, true, colText()), 0);
            addTo(row, text(describeAppProfile(app), 12, false, colMuted()), 2);

            LinearLayout actions = new LinearLayout(this);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            Button edit = compactButton(ui("編集", "Edit"), false);
            edit.setOnClickListener(v -> {
                appPackageInput.setText(app);
                loadAppProfile(app);
            });
            Button remove = compactButton(ui("削除", "Remove"), true);
            remove.setOnClickListener(v -> confirmRemoveAppProfile(app));
            LinearLayout.LayoutParams editParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            editParams.rightMargin = dp(6);
            actions.addView(edit, editParams);
            actions.addView(remove, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            addTo(row, actions, 8);

            LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowParams.topMargin = dp(8);
            appListContainer.addView(row, rowParams);
        }
    }

    private String describeAppProfile(String app) {
        if (HkmPrefs.blocked(this, app)) {
            return ui("ブロック中 — 翻訳バーを表示しません", "Blocked — no translation bar");
        }
        StringBuilder b = new StringBuilder();
        String globalSource = LanguageSettings.source(this);
        String globalTarget = LanguageSettings.target(this);
        String source = HkmPrefs.source(this, app);
        String target = HkmPrefs.target(this, app);
        boolean japanese = jaUi();
        if (!source.equals(globalSource) || !target.equals(globalTarget)) {
            b.append(Languages.displayLabel(source, japanese))
                .append(" → ")
                .append(Languages.displayLabel(target, japanese));
        } else {
            b.append(ui("グローバル設定に従う", "Follows global"));
        }
        if (HkmPrefs.autoEnable(this, app)) {
            b.append(" ・ ").append(ui("自動ON", "Auto-on"));
        }
        return b.toString();
    }

    private void confirmRemoveAppProfile(String pkg) {
        if (pkg == null || pkg.isEmpty()) {
            return;
        }
        new AlertDialog.Builder(this)
            .setTitle(ui("プロファイルを削除", "Remove profile"))
            .setMessage(pkg + "\n\n"
                + ui("このアプリの言語ペア、ブロック、自動ONの設定をすべて削除します。",
                    "Removes this app's language pair, block and auto-enable settings."))
            .setNegativeButton(ui("キャンセル", "Cancel"), null)
            .setPositiveButton(ui("削除", "Remove"), (dialog, which) -> {
                HkmPrefs.removeApp(this, pkg);
                if (pkg.equals(editingApp)) {
                    editingApp = null;
                    appEditor.setVisibility(View.GONE);
                }
                showAppMessage(ui("プロファイルを削除しました。", "Profile removed."), false);
                renderAppProfiles();
            })
            .show();
    }

    private void showAppMessage(String message, boolean error) {
        if (appMessageView == null) {
            return;
        }
        appMessageView.setText(message);
        appMessageView.setTextColor(error ? colError() : colAccent());
        appMessageView.setVisibility(
            message == null || message.isEmpty() ? View.GONE : View.VISIBLE);
    }

    // ------------------------------------------------------------------ status and model actions

    private void refresh() {
        if (!Models.isUserUnlocked(this)) {
            showLockedUi();
            return;
        }
        Models.Status current;
        try {
            current = Models.status(this);
        } catch (RuntimeException e) {
            return;
        }
        Models.Status previous = status;
        status = current;
        boolean japanese = jaUi();
        if (!statusRendered || renderedJaUi != japanese
            || !current.sameDisplayAs(previous)) {
            render(current);
            renderedJaUi = japanese;
            statusRendered = true;
        }
        if (uiBuilt) {
            updateSetupStatuses();
        }
    }

    private void renderNow() {
        if (!uiBuilt) {
            return;
        }
        Models.Status current;
        try {
            current = Models.status(this);
        } catch (RuntimeException e) {
            return;
        }
        status = current;
        render(current);
        renderedJaUi = jaUi();
        statusRendered = true;
        updateSetupStatuses();
    }

    private void render(Models.Status s) {
        if (s == null || statusView == null) {
            return;
        }
        boolean active = s.state == Models.State.DISCOVERING
            || s.state == Models.State.DOWNLOADING
            || s.state == Models.State.VERIFYING;

        startButton.setVisibility(s.state == Models.State.IDLE ? View.VISIBLE : View.GONE);
        startButton.setText(ui("モデルをダウンロード", "Download model"));
        setButtonEnabled(startButton, !active && !updateCheckInFlight);

        retryButton.setVisibility(s.state == Models.State.FAILED ? View.VISIBLE : View.GONE);
        setButtonEnabled(retryButton, !active && !updateCheckInFlight);

        checkButton.setVisibility(s.state == Models.State.READY ? View.VISIBLE : View.GONE);
        checkButton.setText(updateCheckInFlight
            ? ui("更新を確認中…", "Checking…") : ui("更新を確認", "Check for updates"));
        setButtonEnabled(checkButton,
            s.state == Models.State.READY && !active && !updateCheckInFlight);

        reinstallButton.setVisibility(s.state == Models.State.READY ? View.VISIBLE : View.GONE);
        setButtonEnabled(reinstallButton,
            s.state == Models.State.READY && !active && !updateCheckInFlight);
        if (checkRow != null) {
            checkRow.setVisibility(s.state == Models.State.READY ? View.VISIBLE : View.GONE);
        }

        updateButton.setVisibility(
            s.state == Models.State.READY && pendingUpdate != null ? View.VISIBLE : View.GONE);
        updateButton.setText(pendingUpdate != null && !pendingUpdate.tag.isEmpty()
            ? ui("更新をインストール（", "Install update (") + pendingUpdate.tag + ")"
            : ui("更新をインストール", "Install update"));
        setButtonEnabled(updateButton,
            s.state == Models.State.READY && !active && !updateCheckInFlight);

        deleteButton.setVisibility(s.installed && !active ? View.VISIBLE : View.GONE);
        setButtonEnabled(deleteButton,
            s.installed && !active && !updateCheckInFlight);

        if (s.state == Models.State.DISCOVERING
            || s.state == Models.State.VERIFYING
            || (s.state == Models.State.DOWNLOADING && s.percent < 0)) {
            progress.setIndeterminate(true);
        } else {
            progress.setIndeterminate(false);
            progress.setProgress(s.state == Models.State.READY ? 100 : Math.max(0, s.percent));
        }
        boolean showProgress = s.state == Models.State.DISCOVERING
            || s.state == Models.State.DOWNLOADING
            || s.state == Models.State.VERIFYING;
        progress.setVisibility(showProgress ? View.VISIBLE : View.GONE);

        switch (s.state) {
            case DISCOVERING:
                statusView.setText(ui("配布情報を確認しています…", "Checking release metadata…"));
                statusView.setTextColor(colText());
                break;
            case DOWNLOADING:
                statusView.setText(s.percent >= 0
                    ? ui("モデルをダウンロード中 ", "Downloading model ") + s.percent + "%"
                    : ui("モデルをダウンロード中…", "Downloading model…"));
                statusView.setTextColor(colText());
                break;
            case VERIFYING:
                statusView.setText(ui("SHA-256 を検証してインストール中…", "Verifying SHA-256 and installing…"));
                statusView.setTextColor(colText());
                break;
            case READY:
                statusView.setText(ui("モデルはインストール済みです。", "Model is installed."));
                statusView.setTextColor(colAccent());
                break;
            case FAILED:
                statusView.setText(ui("ダウンロードに失敗しました。", "Download failed."));
                statusView.setTextColor(colError());
                break;
            default:
                statusView.setText(ui("モデルがインストールされていません。", "Model is not installed."));
                statusView.setTextColor(colText());
                break;
        }
        detailView.setText(detail(s));
        modelInfoView.setText(modelInfo(s));
    }

    private String detail(Models.Status s) {
        String release = releaseLabel(s);
        switch (s.state) {
            case DISCOVERING:
                return ui("最新の .p3q モデルと、それに対応する SHA-256 を確認しています。",
                    "Looking up the latest .p3q model and its SHA-256.");
            case DOWNLOADING: {
                StringBuilder b = new StringBuilder();
                b.append(formatBytes(s.downloaded));
                if (s.total > 0) {
                    b.append(" / ").append(formatBytes(s.total));
                }
                if (!release.isEmpty()) {
                    b.append('\n').append(release);
                }
                b.append('\n').append(ui("アプリを閉じてもダウンロードは継続します。",
                    "The download continues after you close the app."));
                if (HkmPrefs.wifiOnly(this)) {
                    b.append('\n').append(ui("Wi-Fi のみの設定が有効です。",
                        "Wi-Fi only is enabled."));
                }
                return b.toString();
            }
            case VERIFYING:
                return (release.isEmpty()
                    ? ui("ダウンロード完了", "Download complete") : release)
                    + '\n' + ui("SHA-256 を照合し、検証後にアトミックにインストールしています。",
                        "Checking SHA-256, then installing atomically after verification.");
            case READY:
                return ui("翻訳キーボードから利用できます。",
                    "Ready for the translation keyboard.");
            case FAILED: {
                StringBuilder b = new StringBuilder();
                if (s.error != null && !s.error.isEmpty()) {
                    b.append(s.error);
                }
                if (s.installed) {
                    b.append('\n').append(ui("既存のモデルは保持されています。",
                        "The existing model is kept."));
                }
                b.append('\n').append(ui("接続と空き容量を確認して再試行してください。",
                    "Check connectivity and free space, then retry."));
                return b.toString();
            }
            default:
                return ui("ダウンロードはバックグラウンドで継続し、完了後に SHA-256 を検証してからインストールします。",
                    "The download continues in the background and is installed after SHA-256 verification.");
        }
    }

    private String releaseLabel(Models.Status s) {
        if (s.tag == null || s.tag.isEmpty()) {
            return "";
        }
        StringBuilder b = new StringBuilder(ui("リリース: ", "Release: ")).append(s.tag);
        if (s.prerelease) {
            b.append(ui("（プレリリース）", " (prerelease)"));
        }
        if (s.asset != null && !s.asset.isEmpty()) {
            b.append('\n').append(s.asset);
        }
        return b.toString();
    }

    private String modelInfo(Models.Status s) {
        StringBuilder b = new StringBuilder(
            ui("モデル: PLaMo-3-Translate-0.8B", "Model: PLaMo-3-Translate-0.8B"));
        long size = s.installed ? Models.installed(this).length() : 0L;
        if (size <= 0L) {
            size = s.total;
        }
        if (s.tag != null && !s.tag.isEmpty()) {
            b.append('\n').append(ui("リリース: ", "Release: ")).append(s.tag);
            if (s.prerelease) {
                b.append(ui("（プレリリース）", " (prerelease)"));
            }
        }
        if (s.asset != null && !s.asset.isEmpty()) {
            b.append('\n').append(ui("アセット: ", "Asset: ")).append(s.asset);
        }
        if (size > 0L) {
            b.append('\n').append(ui("サイズ: ", "Size: ")).append(formatBytes(size));
        }
        if (s.sha256 != null && !s.sha256.isEmpty()) {
            b.append('\n').append("SHA-256: ").append(shortSha(s.sha256));
        }
        if (s.tag == null || s.tag.isEmpty()) {
            b.append('\n').append(ui("配布情報はまだ確認されていません。",
                "Release info has not been checked yet."));
        }
        return b.toString();
    }

    private static String shortSha(String sha) {
        if (sha.length() <= 20) {
            return sha;
        }
        return sha.substring(0, 12) + "…" + sha.substring(sha.length() - 6);
    }

    private void checkForUpdates() {
        if (updateCheckInFlight || !Models.isUserUnlocked(this)) {
            return;
        }
        if (status == null || status.state != Models.State.READY) {
            return;
        }
        updateCheckInFlight = true;
        pendingUpdate = null;
        showModelMessage("", false);
        renderNow();
        Models.checkForUpdate(this, result -> handler.post(() -> {
            if (isFinishing() || isDestroyed()) {
                return;
            }
            updateCheckInFlight = false;
            if (result.error != null && !result.error.isEmpty()) {
                pendingUpdate = null;
                showModelMessage(ui("更新を確認できませんでした: ", "Cannot check for updates: ")
                    + result.error, true);
            } else if (result.updateAvailable) {
                pendingUpdate = result;
                showModelMessage(ui("更新があります: ", "Update available: ")
                    + (result.tag.isEmpty() ? ui("最新リリース", "latest release") : result.tag)
                    + " (" + formatBytes(result.size) + ")", false);
            } else {
                pendingUpdate = null;
                showModelMessage(ui("最新のモデルがインストールされています。",
                    "You have the latest model."), false);
            }
            renderNow();
        }));
    }

    private void showModelMessage(String message, boolean error) {
        if (modelMessageView == null) {
            return;
        }
        modelMessageView.setText(message);
        modelMessageView.setTextColor(error ? colError() : colAccent());
        modelMessageView.setVisibility(
            message == null || message.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void confirmDownload() {
        boolean wifiOnly = HkmPrefs.wifiOnly(this);
        String message = ui(
            "PLaMo-3-Translate-0.8B モデル（約 480 MiB）を GitHub から端末にダウンロードします。\n\n本モデルは PLaMo Community License に従います。ダウンロードを続けると、ライセンスに同意したものとみなされます。\n\nダウンロードはアプリを閉じても継続し、完了後に SHA-256 を検証してからアトミックにインストールします。インストール中は約 1 GiB の空き容量が必要です。",
            "Download the PLaMo-3-Translate-0.8B model (~480 MiB) from GitHub.\n\nSubject to the PLaMo Community License. Continuing means you accept the license.\n\nThe download continues in the background, is verified with SHA-256, and is installed atomically. About 1 GiB of free space is needed for installation.");
        if (wifiOnly) {
            message += "\n\n" + ui("Wi-Fi のみの設定が有効です。Wi-Fi に接続するまで待機します。",
                "Wi-Fi only is enabled; the download waits for Wi-Fi.");
        }
        new AlertDialog.Builder(this)
            .setTitle(ui("モデルをダウンロード", "Download model"))
            .setMessage(message)
            .setNeutralButton(ui("ライセンスを読む", "Read license"),
                (dialog, which) -> openLicense())
            .setNegativeButton(ui("キャンセル", "Cancel"), null)
            .setPositiveButton(ui("同意してダウンロード", "Accept and download"),
                (dialog, which) -> {
                    Models.start(this);
                    refresh();
                })
            .show();
    }

    private void confirmUpdate() {
        Models.UpdateCheck update = pendingUpdate;
        if (update == null) {
            return;
        }
        boolean wifiOnly = HkmPrefs.wifiOnly(this);
        StringBuilder message = new StringBuilder();
        message.append(ui("最新の検証済みモデル", "The latest verified model"));
        if (!update.tag.isEmpty()) {
            message.append(" (").append(update.tag).append(")");
        }
        message.append(ui(" をダウンロードします。", " will be downloaded."));
        if (!update.asset.isEmpty() || update.size > 0L) {
            message.append("\n");
            if (!update.asset.isEmpty()) {
                message.append(update.asset);
            }
            if (update.size > 0L) {
                message.append(" ").append(formatBytes(update.size));
            }
        }
        message.append("\n\n").append(ui(
            "インストール済みのモデルは、新しいファイルのサイズと SHA-256 が一致してから置き換えます。ダウンロードや検証に失敗した場合、現在のモデルはそのまま残ります。",
            "The installed model is replaced only after the new file's size and SHA-256 match. If the download or verification fails, the current model stays in place."));
        if (wifiOnly) {
            message.append("\n\n").append(ui(
                "Wi-Fi のみの設定が有効です。Wi-Fi に接続するまで待機します。",
                "Wi-Fi only is enabled; the download waits for Wi-Fi."));
        }
        new AlertDialog.Builder(this)
            .setTitle(ui("モデルを更新", "Update model"))
            .setMessage(message.toString())
            .setNegativeButton(ui("キャンセル", "Cancel"), null)
            .setPositiveButton(ui("ダウンロードして更新", "Download and update"),
                (dialog, which) -> {
                    pendingUpdate = null;
                    showModelMessage("", false);
                    Models.start(this);
                    refresh();
                    renderNow();
                })
            .show();
    }

    private void confirmReinstall() {
        boolean wifiOnly = HkmPrefs.wifiOnly(this);
        String message = ui(
            "最新リリースのモデルをもう一度ダウンロードし、サイズと SHA-256 を検証してから現在のモデルと置き換えます。検証に失敗した場合、現在のモデルはそのまま残ります。",
            "Download the latest release again, verify its size and SHA-256, then replace the current model. If verification fails, the current model stays in place.");
        if (wifiOnly) {
            message += "\n\n" + ui("Wi-Fi のみの設定が有効です。Wi-Fi に接続するまで待機します。",
                "Wi-Fi only is enabled; the download waits for Wi-Fi.");
        }
        new AlertDialog.Builder(this)
            .setTitle(ui("モデルを再インストール", "Reinstall model"))
            .setMessage(message)
            .setNegativeButton(ui("キャンセル", "Cancel"), null)
            .setPositiveButton(ui("再インストール", "Reinstall"), (dialog, which) -> {
                pendingUpdate = null;
                showModelMessage("", false);
                Models.reinstall(this);
                refresh();
                renderNow();
            })
            .show();
    }

    private void confirmDelete() {
        if (!Models.isUserUnlocked(this)) {
            return;
        }
        File model = Models.installed(this);
        if (!model.isFile()) {
            refresh();
            return;
        }
        String message = ui(
            "インストール済みのモデル（" + formatBytes(model.length())
                + "）を削除します。\n\nすでに読み込まれている翻訳エンジンは、キーボードのプロセスが終了するまでメモリ内のモデルを使い続けることがあります。削除後は、次に翻訳する前に再ダウンロードが必要です。\n\nダウンロード・更新確認・検証の実行中は削除できません。",
            "Delete the installed model (" + formatBytes(model.length())
                + ").\n\nA translation engine that has already loaded the model may keep using it from memory until the keyboard process exits. After deletion, you must download it again before the next translation.\n\nDeletion is refused while a download, update check or install is running.");
        new AlertDialog.Builder(this)
            .setTitle(ui("モデルを削除", "Delete model"))
            .setMessage(message)
            .setNegativeButton(ui("キャンセル", "Cancel"), null)
            .setPositiveButton(ui("削除", "Delete"), (dialog, which) -> {
                boolean deleted = Models.deleteInstalled(this);
                if (deleted) {
                    pendingUpdate = null;
                    showModelMessage(ui("モデルを削除しました。", "Model deleted."), false);
                } else {
                    showModelMessage(ui(
                        "モデルを削除できませんでした。ダウンロードや検証の実行中でないか確認してください。",
                        "Could not delete the model. Make sure no download or check is running."), true);
                }
                renderNow();
            })
            .show();
    }

    private void openLicense() {
        String url = status != null && status.licenseUrl != null && !status.licenseUrl.isEmpty()
            ? status.licenseUrl : Models.LICENSE_URL;
        Uri uri = Uri.parse(url);
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            Toast.makeText(this, ui("ライセンスの URL を開けません", "Cannot open license URL"),
                Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, ui("ブラウザが見つかりません", "No browser found"),
                Toast.LENGTH_SHORT).show();
        }
    }

    // ------------------------------------------------------------------ setup status

    private void updateSetupStatuses() {
        if (!setupMode || !uiBuilt) {
            return;
        }
        Models.Status s = status;
        boolean modelInstalled = s != null && s.installed;
        boolean modelDone = modelInstalled;
        String modelLabel;
        int modelColor;
        if (s == null) {
            modelLabel = ui("確認中…", "Checking…");
            modelColor = colMuted();
        } else {
            switch (s.state) {
                case DISCOVERING:
                    modelLabel = ui("配布情報を確認中", "Checking release");
                    modelColor = colAccent();
                    break;
                case DOWNLOADING:
                    modelLabel = ui("ダウンロード中", "Downloading");
                    modelColor = colAccent();
                    break;
                case VERIFYING:
                    modelLabel = ui("検証中", "Verifying");
                    modelColor = colAccent();
                    break;
                case READY:
                    modelLabel = ui("完了", "Done");
                    modelColor = colAccent();
                    break;
                case FAILED:
                    if (modelInstalled) {
                        modelLabel = ui("旧モデルを保持", "Old model kept");
                        modelColor = colError();
                    } else {
                        modelLabel = ui("失敗", "Failed");
                        modelColor = colError();
                    }
                    break;
                default:
                    modelLabel = ui("未完了", "Not yet");
                    modelColor = colMuted();
                    break;
            }
        }
        setBadge(modelStepBadge, modelLabel, modelColor);

        setBadge(pairStepBadge, ui("完了", "Done"), colAccent());

        if (imeSelected) {
            setBadge(imeStepBadge, ui("完了", "Done"), colAccent());
        } else if (imeEnabled) {
            setBadge(imeStepBadge, ui("選択待ち", "Select it"), colAccent());
        } else {
            setBadge(imeStepBadge, ui("未完了", "Not yet"), colMuted());
        }

        if (sampleTried) {
            setBadge(sampleStepBadge, ui("完了", "Done"), colAccent());
        } else {
            setBadge(sampleStepBadge, ui("未完了", "Not yet"), colMuted());
        }

        int done = (modelDone ? 1 : 0) + 1 + (imeSelected ? 1 : 0) + (sampleTried ? 1 : 0);
        if (setupSummaryView != null) {
            setupSummaryView.setText(ui("セットアップ " + done + " / 4 完了",
                "Setup " + done + " of 4 done"));
            setupSummaryView.setTextColor(done == 4 ? colAccent() : colText());
        }
        if (setupHintView != null) {
            setupHintView.setText(done == 4
                ? ui("準備ができました。設定を開くか、このまま使い始められます。",
                    "You're all set. Open settings or start typing.")
                : ui("あとで続けることもできます。設定を先に開くことも可能です。",
                    "You can finish later; settings are available at any time."));
        }
        if (setupActionButton != null) {
            setupActionButton.setText(done == 4
                ? ui("設定を開く", "Open settings")
                : ui("設定を先に開く", "Open settings first"));
        }
    }

    // ------------------------------------------------------------------ locked screen

    private void showLockedUi() {
        uiBuilt = false;
        handler.removeCallbacks(poller);
        setTitle(ui("翻訳設定", "HKM Keyboard Settings"));
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(COLOR_BACKGROUND);
        int padding = dp(24);
        root.setPadding(padding, padding, padding, padding);

        TextView message = text(
            ui("端末のロックを解除してから設定を開いてください。",
                "Please unlock the device to open settings."),
            16, false, COLOR_TEXT);
        message.setGravity(Gravity.CENTER);
        root.addView(message, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        Button retry = new Button(this);
        retry.setAllCaps(false);
        retry.setText(ui("再読み込み", "Reload"));
        retry.setTextColor(COLOR_LINK);
        GradientDrawable outline = new GradientDrawable();
        outline.setColor(Color.WHITE);
        outline.setCornerRadius(dp(12));
        outline.setStroke(dp(1), COLOR_LINK);
        retry.setBackground(outline);
        retry.setOnClickListener(v -> reloadAfterUnlock());
        root.addView(retry, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(root);
    }

    private void reloadAfterUnlock() {
        if (!Models.isUserUnlocked(this)) {
            Toast.makeText(this,
                ui("端末のロックを解除してから再試行してください",
                    "Please unlock the device and try again"),
                Toast.LENGTH_SHORT).show();
            return;
        }
        if (themeChangedSinceBuild()) {
            recreate();
            return;
        }
        rebuildUi();
    }

    // ------------------------------------------------------------------ preference sync

    private void syncPreferenceControls() {
        if (!uiBuilt) {
            return;
        }
        syncingPrefs = true;
        try {
            if (wifiSwitch != null) wifiSwitch.setChecked(HkmPrefs.wifiOnly(this));
            if (compactSwitch != null) compactSwitch.setChecked(HkmPrefs.compact(this));
            if (allowUrlsSwitch != null) allowUrlsSwitch.setChecked(HkmPrefs.allowUrls(this));
            if (autoClipboardSwitch != null) {
                autoClipboardSwitch.setChecked(HkmPrefs.autoClipboard(this));
            }
            if (powerSaveSwitch != null) powerSaveSwitch.setChecked(HkmPrefs.powerSave(this));
            if (themeSpinner != null) {
                themeSpinner.setSelection(themeIndex(HkmPrefs.theme(this)), false);
            }
            if (scopeSpinner != null) {
                scopeSpinner.setSelection(scopeIndex(HkmPrefs.scope(this)), false);
            }
        } finally {
            syncingPrefs = false;
        }
    }

    private static int themeIndex(String theme) {
        for (int i = 0; i < THEME_VALUES.length; i++) {
            if (THEME_VALUES[i].equals(theme)) {
                return i;
            }
        }
        return 0;
    }

    private static int scopeIndex(String scope) {
        for (int i = 0; i < SCOPE_VALUES.length; i++) {
            if (SCOPE_VALUES[i].equals(scope)) {
                return i;
            }
        }
        return 2;
    }

    // ------------------------------------------------------------------ view helpers

    private TextView text(String value, float sizeSp, boolean bold, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(sizeSp);
        view.setTextColor(color);
        view.setLineSpacing(0f, 1.15f);
        if (bold) {
            view.setTypeface(Typeface.DEFAULT_BOLD);
        }
        return view;
    }

    private TextView linkText(String value) {
        TextView view = text(value, 13, false, colAccent());
        view.setPaintFlags(view.getPaintFlags() | Paint.UNDERLINE_TEXT_FLAG);
        view.setPadding(0, dp(6), 0, dp(6));
        return view;
    }

    private LinearLayout card() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(rounded(colSurface(), 16));
        int pad = dp(16);
        card.setPadding(pad, pad, pad, pad);
        return card;
    }

    private LinearLayout stepCard(String title, TextView badge) {
        LinearLayout card = card();
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView titleView = text(title, 17, true, colText());
        header.addView(titleView, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        header.addView(badge, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        addTo(card, header, 0);
        return card;
    }

    private TextView statusPill() {
        TextView pill = new TextView(this);
        pill.setTextSize(11);
        pill.setTypeface(Typeface.DEFAULT_BOLD);
        pill.setPadding(dp(8), dp(3), dp(8), dp(3));
        pill.setVisibility(View.GONE);
        return pill;
    }

    private void setBadge(TextView badge, String label, int color) {
        if (badge == null) {
            return;
        }
        if (label == null || label.isEmpty()) {
            badge.setVisibility(View.GONE);
            return;
        }
        badge.setText(label);
        badge.setTextColor(color);
        badge.setBackground(rounded(withAlpha(color, 32), 999));
        badge.setVisibility(View.VISIBLE);
    }

    private void addSectionHeader(String title) {
        TextView header = text(title, 13, true, colAccent());
        header.setLetterSpacing(0.02f);
        add(header, 26);
    }

    private void add(View view, int topDp) {
        addTo(content, view, topDp);
    }

    private void addTo(LinearLayout parent, View view, int topDp) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (topDp > 0) {
            params.topMargin = dp(topDp);
        }
        parent.addView(view, params);
    }

    private void addCard(LinearLayout card, int topDp) {
        addTo(content, card, topDp);
    }

    private LinearLayout addButtonRow(LinearLayout parent, Button... buttons) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < buttons.length; i++) {
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) {
                params.leftMargin = dp(8);
            }
            row.addView(buttons[i], params);
        }
        addTo(parent, row, 10);
        return row;
    }

    private Button primaryButton(String label) {
        Button button = styledButton(label);
        button.setBackground(rounded(colAccent(), 12));
        button.setTextColor(contrastOn(colAccent()));
        return button;
    }

    private Button secondaryButton(String label) {
        Button button = styledButton(label);
        button.setBackground(outlineButton(colAccent()));
        button.setTextColor(colAccent());
        return button;
    }

    private Button dangerButton(String label) {
        Button button = styledButton(label);
        button.setBackground(outlineButton(colError()));
        button.setTextColor(colError());
        return button;
    }

    private Button compactButton(String label, boolean danger) {
        Button button = styledButton(label);
        button.setTextSize(12);
        button.setMinimumHeight(dp(34));
        button.setMinHeight(dp(34));
        button.setPadding(dp(8), dp(4), dp(8), dp(4));
        button.setBackground(outlineButton(danger ? colError() : colAccent()));
        button.setTextColor(danger ? colError() : colAccent());
        return button;
    }

    private Button styledButton(String label) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(label);
        button.setTextSize(14);
        button.setGravity(Gravity.CENTER);
        button.setMinimumHeight(dp(42));
        button.setMinHeight(dp(42));
        button.setPadding(dp(12), dp(8), dp(12), dp(8));
        button.setStateListAnimator(null);
        return button;
    }

    private GradientDrawable outlineButton(int color) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(Color.TRANSPARENT);
        shape.setCornerRadius(dp(12));
        shape.setStroke(dp(1), color);
        return shape;
    }

    private void setButtonEnabled(Button button, boolean enabled) {
        if (button == null) {
            return;
        }
        button.setEnabled(enabled);
        button.setAlpha(enabled ? 1f : 0.38f);
    }

    private Switch addSwitchRow(
        LinearLayout parent, int topDp, String title, String description,
        boolean checked, CompoundButton.OnCheckedChangeListener listener
    ) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.addView(text(title, 14, true, colText()));
        labels.addView(text(description, 12, false, colMuted()));
        row.addView(labels, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Switch toggle = new Switch(this);
        toggle.setChecked(checked);
        toggle.setContentDescription(title);
        toggle.setThumbTintList(new ColorStateList(
            new int[][] { new int[] { android.R.attr.state_checked }, new int[] {} },
            new int[] { colAccent(), colMuted() }));
        toggle.setTrackTintList(new ColorStateList(
            new int[][] { new int[] { android.R.attr.state_checked }, new int[] {} },
            new int[] { withAlpha(colAccent(), 150), withAlpha(colMuted(), 64) }));
        if (listener != null) {
            toggle.setOnCheckedChangeListener(listener);
        }
        row.addView(toggle, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        addTo(parent, row, topDp);
        return toggle;
    }

    private void setSpinnerAdapter(Spinner spinner, String[] labels) {
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
            this, android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
    }

    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radiusDp));
        return shape;
    }

    private static int withAlpha(int color, int alpha) {
        int clamped = Math.max(0, Math.min(255, alpha));
        return (color & 0x00FFFFFF) | (clamped << 24);
    }

    private static int contrastOn(int background) {
        double luminance = (0.299 * Color.red(background)
            + 0.587 * Color.green(background)
            + 0.114 * Color.blue(background)) / 255.0;
        return luminance > 0.62 ? Color.BLACK : Color.WHITE;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static String formatBytes(long bytes) {
        if (bytes <= 0L) {
            return "0 B";
        }
        if (bytes < 1024L * 1024L) {
            return (bytes + 1023L) / 1024L + " KiB";
        }
        return String.format(Locale.US, "%.1f MiB", bytes / (1024.0 * 1024.0));
    }
}
