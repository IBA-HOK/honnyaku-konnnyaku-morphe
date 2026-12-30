package jp.hkm.translator;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/**
 * Settings screen embedded in the patched keyboard: shows the model license,
 * starts the background download, shows progress and offers retry, and opens
 * Android's input method settings or picker without switching the IME itself.
 * No XML resources are needed so the activity stays dependency-free.
 */
public final class MainActivity extends Activity {
    private static final long POLL_MS = 500L;
    private static final int COLOR_TEXT = Color.parseColor("#1F1F1F");
    private static final int COLOR_MUTED = Color.parseColor("#49454F");
    private static final int COLOR_LINK = Color.parseColor("#0B57D0");
    private static final int COLOR_OK = Color.parseColor("#2E6B34");
    private static final int COLOR_ERROR = Color.parseColor("#B3261E");
    private static final int COLOR_BACKGROUND = Color.WHITE;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable poller = new Runnable() {
        @Override
        public void run() {
            refresh();
            handler.postDelayed(this, POLL_MS);
        }
    };

    private LinearLayout content;
    private TextView statusView;
    private TextView detailView;
    private ProgressBar progress;
    private Button startButton;
    private Button retryButton;
    private Spinner sourceSpinner;
    private Spinner targetSpinner;
    private Models.Status status;
    private boolean statusRendered;
    private boolean renderedJaUi;
    private boolean uiBuilt;
    // Last position pushed into each spinner from LanguageSettings. Callbacks
    // reporting one of these positions are not user edits and must not save,
    // otherwise delayed callbacks could write values the keyboard bar has since
    // changed (the bar and this screen share the same preference file).
    private int syncedSourceIndex;
    private int syncedTargetIndex;
    private boolean syncingLanguageSpinners;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        // Gboard's theme is not a contract for this screen; use the fixed light
        // palette this programmatic UI is designed for.
        setTheme(android.R.style.Theme_Material_Light_NoActionBar);
        super.onCreate(savedInstanceState);
        setTitle(ui("翻訳設定", "HKM Keyboard Settings"));
        if (Models.isUserUnlocked(this)) {
            buildUi();
        } else {
            showLockedUi();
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
        if (!uiBuilt) {
            buildUi();
        }
        syncLanguageSpinners();
        Models.kick(this);
        handler.removeCallbacks(poller);
        handler.post(poller);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(poller);
    }

    private boolean jaUi() { return LanguageSettings.isJaUi(this); }
    private String ui(String ja, String en) { return LanguageSettings.ui(this, ja, en); }

    private void buildUi() {
        statusRendered = false;
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(COLOR_BACKGROUND);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = dp(20);
        content.setPadding(padding, padding, padding, padding);
        scroll.addView(content);
        setContentView(scroll);

        TextView title = text(ui("microPLaMo 翻訳モデル", "microPLaMo Translation Model"), 22, true, COLOR_TEXT);
        add(title, 0);

        TextView intro = text(
            ui("端末内で多言語翻訳（53言語＋やさしい日本語）を行うためのモデルです。\nモデルサイズは約 480 MiB です。Wi-Fi 環境でのダウンロードを推奨します。\n翻訳は端末内で行われ、入力した文章は送信しません。この画面は、モデルの配布情報の確認とダウンロードのためにだけ GitHub へ接続します。", "On-device multilingual translation (53 languages + Easy Japanese).\nModel size is ~480 MiB; Wi-Fi download is recommended.\nTranslations run locally and typed text is not sent. GitHub is contacted only to check and download the model."),
            14, false, COLOR_MUTED);
        add(intro, 10);

        addLanguageSettings();
        addKeyboardSettings();

        TextView license = text(
            ui("ライセンス: PLaMo Community License（タップで表示）", "License: PLaMo Community License (tap to read)"), 14, false, COLOR_LINK);
        license.setPaintFlags(license.getPaintFlags() | Paint.UNDERLINE_TEXT_FLAG);
        license.setOnClickListener(v -> openLicense());
        add(license, 12);

        statusView = text("", 17, true, COLOR_TEXT);
        add(statusView, 24);

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        add(progress, 8);

        detailView = text("", 13, false, COLOR_MUTED);
        add(detailView, 6);

        startButton = new Button(this);
        startButton.setAllCaps(false);
        startButton.setText(ui("モデルをダウンロード", "Download model"));
        startButton.setOnClickListener(v -> confirmDownload());
        add(startButton, 18);

        retryButton = new Button(this);
        retryButton.setAllCaps(false);
        retryButton.setText(ui("再試行", "Retry"));
        retryButton.setVisibility(View.GONE);
        retryButton.setOnClickListener(v -> {
            Models.retry(this);
            refresh();
        });
        add(retryButton, 8);
        uiBuilt = true;
    }

    private void addKeyboardSettings() {
        add(text(ui("キーボード", "Keyboard"), 17, true, COLOR_TEXT), 24);
        add(text(
            ui("このキーボードを有効にして、使用中のキーボードに設定してください。入力方法は自動では切り替わりません。", "Enable this keyboard and select it as your input method. The keyboard does not switch automatically."),
            13, false, COLOR_MUTED), 6);

        Button settingsButton = new Button(this);
        settingsButton.setAllCaps(false);
        settingsButton.setText(ui("Android の入力方法設定を開く", "Open Android keyboard settings"));
        settingsButton.setOnClickListener(v -> openInputMethodSettings());
        add(settingsButton, 10);

        Button pickerButton = new Button(this);
        pickerButton.setAllCaps(false);
        pickerButton.setText(ui("キーボードを選択", "Select keyboard"));
        pickerButton.setOnClickListener(v -> showInputMethodPicker());
        add(pickerButton, 8);
    }

    private void openInputMethodSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS));
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(this, ui("入力方法の設定を開けません", "Cannot open keyboard settings"), Toast.LENGTH_SHORT).show();
        }
    }

    private void showInputMethodPicker() {
        InputMethodManager imm =
            (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm == null) {
            Toast.makeText(this, ui("キーボードの選択を開けません", "Cannot open keyboard picker"), Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            imm.showInputMethodPicker();
        } catch (RuntimeException e) {
            Toast.makeText(this, ui("キーボードの選択を開けません", "Cannot open keyboard picker"), Toast.LENGTH_SHORT).show();
        }
    }

    private void showLockedUi() {
        uiBuilt = false;
        handler.removeCallbacks(poller);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(COLOR_BACKGROUND);
        int padding = dp(24);
        root.setPadding(padding, padding, padding, padding);

        TextView message = text(
            ui("端末のロックを解除してから設定を開いてください。", "Please unlock the device to open settings."), 16, false, COLOR_TEXT);
        message.setGravity(Gravity.CENTER);
        root.addView(message, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        Button retry = new Button(this);
        retry.setAllCaps(false);
        retry.setText(ui("再読み込み", "Reload"));
        retry.setOnClickListener(v -> reloadAfterUnlock());
        root.addView(retry, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(root);
    }

    private void reloadAfterUnlock() {
        if (!Models.isUserUnlocked(this)) {
            Toast.makeText(this, ui("端末のロックを解除してから再試行してください", "Please unlock the device and try again"),
                Toast.LENGTH_SHORT).show();
            return;
        }
        buildUi();
        Models.kick(this);
        handler.removeCallbacks(poller);
        handler.post(poller);
    }

    private void addLanguageSettings() {
        add(text(ui("翻訳の言語", "Languages"), 17, true, COLOR_TEXT), 24);
        add(text(
            ui("キーボードで翻訳するときの入力言語と出力言語です。変更はすぐに保存され、次回起動時も引き継がれます。初期値は「自動検出」→ 日本語環境なら「日本語」、それ以外は「英語」です。", "Source and target languages used by the keyboard bar. Choices are saved immediately. Defaults: Auto → English."),
            13, false, COLOR_MUTED), 6);

        add(text(ui("翻訳元（入力）", "Source (from)"), 13, false, COLOR_MUTED), 14);
        sourceSpinner = new Spinner(this);
        sourceSpinner.setPrompt(ui("翻訳元の言語", "Source language"));
        // Both lists have the same order; only the source includes Auto.
        boolean japanese = jaUi();
        String[] sources = Languages.sourceCodes();
        for (int i = 0; i < sources.length; i++) {
            sources[i] = Languages.displayLabel(sources[i], japanese);
        }
        String[] targets = java.util.Arrays.copyOfRange(sources, 1, sources.length);
        ArrayAdapter<String> sourceAdapter = new ArrayAdapter<>(
            this, android.R.layout.simple_spinner_item, sources);
        sourceAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sourceSpinner.setAdapter(sourceAdapter);
        add(sourceSpinner, 4);

        add(text(ui("翻訳先（出力）", "Target (to)"), 13, false, COLOR_MUTED), 12);
        targetSpinner = new Spinner(this);
        targetSpinner.setPrompt(ui("翻訳先の言語", "Target language"));
        ArrayAdapter<String> targetAdapter = new ArrayAdapter<>(
            this, android.R.layout.simple_spinner_item, targets);
        targetAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        targetSpinner.setAdapter(targetAdapter);
        add(targetSpinner, 4);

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
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
                // Keep the persisted selection.
            }
        });

        add(text(
            ui("「自動検出」は入力された文字から翻訳元の言語を判定します。翻訳先に「自動」は選べません。", "\"Auto\" detects the source language from typed text. Target language cannot be \"Auto\"."),
            12, false, COLOR_MUTED), 6);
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

    private void refresh() {
        Models.Status current;
        try {
            current = Models.status(this);
        } catch (RuntimeException e) {
            return;
        }
        Models.Status previous = status;
        status = current;
        boolean japanese = jaUi();
        if (statusRendered && renderedJaUi == japanese && current.sameDisplayAs(previous)) {
            return;
        }
        render(current);
        renderedJaUi = japanese;
        statusRendered = true;
    }

    private void render(Models.Status s) {
        boolean active = s.state == Models.State.DISCOVERING
            || s.state == Models.State.DOWNLOADING
            || s.state == Models.State.VERIFYING;

        startButton.setEnabled(!active);
        startButton.setVisibility(s.state == Models.State.FAILED ? View.GONE : View.VISIBLE);
        retryButton.setVisibility(s.state == Models.State.FAILED ? View.VISIBLE : View.GONE);
        retryButton.setEnabled(s.state == Models.State.FAILED);

        switch (s.state) {
            case DISCOVERING:
                startButton.setText(ui("配布情報を確認中…", "Checking…"));
                break;
            case DOWNLOADING:
                startButton.setText(ui("ダウンロード中…", "Downloading…"));
                break;
            case VERIFYING:
                startButton.setText(ui("検証中…", "Verifying…"));
                break;
            case READY:
                startButton.setText(ui("モデルを再取得（更新）", "Download again (update)"));
                break;
            default:
                startButton.setText(ui("モデルをダウンロード", "Download model"));
                break;
        }

        if (s.state == Models.State.DISCOVERING
            || s.state == Models.State.VERIFYING
            || (s.state == Models.State.DOWNLOADING && s.percent < 0)) {
            progress.setIndeterminate(true);
        } else {
            progress.setIndeterminate(false);
            progress.setProgress(s.state == Models.State.READY ? 100 : Math.max(0, s.percent));
        }

        switch (s.state) {
            case DISCOVERING:
                statusView.setText(ui("配布情報を確認しています…", "Checking release metadata…"));
                statusView.setTextColor(COLOR_TEXT);
                break;
            case DOWNLOADING:
                statusView.setText(s.percent >= 0
                    ? ui("モデルをダウンロード中 ", "Downloading model ") + s.percent + "%"
                    : ui("モデルをダウンロード中…", "Downloading model…"));
                statusView.setTextColor(COLOR_TEXT);
                break;
            case VERIFYING:
                statusView.setText(ui("SHA-256 を検証してインストール中…", "Verifying SHA-256 and installing…"));
                statusView.setTextColor(COLOR_TEXT);
                break;
            case READY:
                statusView.setText(ui("モデルはインストール済みです。", "Model is installed."));
                statusView.setTextColor(COLOR_OK);
                break;
            case FAILED:
                statusView.setText(ui("ダウンロードに失敗しました。", "Download failed."));
                statusView.setTextColor(COLOR_ERROR);
                break;
            default:
                statusView.setText(ui("モデルがインストールされていません。", "Model is not installed."));
                statusView.setTextColor(COLOR_TEXT);
                break;
        }
        detailView.setText(detail(s));
    }

    private String detail(Models.Status s) {
        String release = releaseLabel(s);
        switch (s.state) {
            case DISCOVERING:
                return ui("最新の .p3q モデルと、それに対応する SHA-256 を確認しています。", "Looking up the latest .p3q model and its SHA-256.");
            case DOWNLOADING: {
                StringBuilder b = new StringBuilder();
                b.append(formatBytes(s.downloaded));
                if (s.total > 0) {
                    b.append(" / ").append(formatBytes(s.total));
                }
                if (!release.isEmpty()) {
                    b.append('\n').append(release);
                }
                b.append("\nアプリを閉じてもダウンロードは継続します。");
                return b.toString();
            }
            case VERIFYING:
                return (release.isEmpty() ? ui("ダウンロード完了", "Download complete") : release)
                    + "\nSHA-256 を照合し、検証後にアトミックにインストールしています。";
            case READY:
                return (release.isEmpty() ? ui("インストール済み", "Installed") : release)
                    + "\n翻訳キーボードから利用できます。";
            case FAILED: {
                StringBuilder b = new StringBuilder();
                if (s.error != null && !s.error.isEmpty()) {
                    b.append(s.error);
                }
                if (s.installed) {
                    b.append("\n既存のモデルは保持されています。");
                }
                b.append("\n接続と空き容量を確認して再試行してください。");
                return b.toString();
            }
            default:
                return ui("ダウンロードはバックグラウンドで継続し、完了後に SHA-256 を検証してからインストールします。", "Download continues in the background and is installed after SHA-256 verification.");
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

    private void confirmDownload() {
        new AlertDialog.Builder(this)
            .setTitle(ui("モデルをダウンロード", "Download model"))
            .setMessage(
                ui("PLaMo-3-Translate-0.8B モデル（約 480 MiB）を GitHub から端末にダウンロードします。\n\n本モデルは PLaMo Community License に従います。ダウンロードを続けると、ライセンスに同意したものとみなされます。\n\nダウンロードはアプリを閉じても継続し、完了後に SHA-256 を検証してからインストールします。インストール中は約 1 GiB の空き容量が必要です。", "Download the PLaMo-3-Translate-0.8B model (~480 MiB) from GitHub.\n\nSubject to the PLaMo Community License. Continuing means you accept the license.\n\nThe download continues in the background, is verified with SHA-256, and takes about 1 GiB of free space to install."))
            .setNeutralButton(ui("ライセンスを読む", "Read license"), (dialog, which) -> openLicense())
            .setNegativeButton(ui("キャンセル", "Cancel"), null)
            .setPositiveButton(ui("同意してダウンロード", "Accept and download"), (dialog, which) -> {
                Models.start(this);
                refresh();
            })
            .show();
    }

    private void openLicense() {
        String url = status != null && status.licenseUrl != null && !status.licenseUrl.isEmpty()
            ? status.licenseUrl : Models.LICENSE_URL;
        Uri uri = Uri.parse(url);
        if (!"https".equalsIgnoreCase(uri.getScheme())) {
            Toast.makeText(this, ui("ライセンスの URL を開けません", "Cannot open license URL"), Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, ui("ブラウザが見つかりません", "No browser found"), Toast.LENGTH_SHORT).show();
        }
    }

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

    private void add(View view, int topDp) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (topDp > 0) {
            params.topMargin = dp(topDp);
        }
        content.addView(view, params);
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
