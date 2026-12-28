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
    private boolean uiBuilt;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        // Gboard's theme is not a contract for this screen; use the fixed light
        // palette this programmatic UI is designed for.
        setTheme(android.R.style.Theme_Material_Light_NoActionBar);
        super.onCreate(savedInstanceState);
        setTitle("翻訳設定");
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
        Models.kick(this);
        handler.removeCallbacks(poller);
        handler.post(poller);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(poller);
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(COLOR_BACKGROUND);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = dp(20);
        content.setPadding(padding, padding, padding, padding);
        scroll.addView(content);
        setContentView(scroll);

        TextView title = text("microPLaMo 翻訳モデル", 22, true, COLOR_TEXT);
        add(title, 0);

        TextView intro = text(
            "端末内で多言語翻訳（53言語＋やさしい日本語）を行うためのモデルです。\n"
                + "モデルサイズは約 480 MiB です。Wi-Fi 環境でのダウンロードを推奨します。\n"
                + "翻訳は端末内で行われ、入力した文章は送信しません。この画面は、"
                + "モデルの配布情報の確認とダウンロードのためにだけ GitHub へ接続します。",
            14, false, COLOR_MUTED);
        add(intro, 10);

        addLanguageSettings();
        addKeyboardSettings();

        TextView license = text(
            "ライセンス: PLaMo Community License（タップで表示）", 14, false, COLOR_LINK);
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
        startButton.setText("モデルをダウンロード");
        startButton.setOnClickListener(v -> confirmDownload());
        add(startButton, 18);

        retryButton = new Button(this);
        retryButton.setAllCaps(false);
        retryButton.setText("再試行");
        retryButton.setVisibility(View.GONE);
        retryButton.setOnClickListener(v -> {
            Models.retry(this);
            refresh();
        });
        add(retryButton, 8);
        uiBuilt = true;
    }

    private void addKeyboardSettings() {
        add(text("キーボード", 17, true, COLOR_TEXT), 24);
        add(text(
            "このキーボードを有効にして、使用中のキーボードに設定してください。"
                + "入力方法は自動では切り替わりません。",
            13, false, COLOR_MUTED), 6);

        Button settingsButton = new Button(this);
        settingsButton.setAllCaps(false);
        settingsButton.setText("Android の入力方法設定を開く");
        settingsButton.setOnClickListener(v -> openInputMethodSettings());
        add(settingsButton, 10);

        Button pickerButton = new Button(this);
        pickerButton.setAllCaps(false);
        pickerButton.setText("キーボードを選択");
        pickerButton.setOnClickListener(v -> showInputMethodPicker());
        add(pickerButton, 8);
    }

    private void openInputMethodSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS));
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(this, "入力方法の設定を開けません", Toast.LENGTH_SHORT).show();
        }
    }

    private void showInputMethodPicker() {
        InputMethodManager imm =
            (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm == null) {
            Toast.makeText(this, "キーボードの選択を開けません", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            imm.showInputMethodPicker();
        } catch (RuntimeException e) {
            Toast.makeText(this, "キーボードの選択を開けません", Toast.LENGTH_SHORT).show();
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
            "端末のロックを解除してから設定を開いてください。", 16, false, COLOR_TEXT);
        message.setGravity(Gravity.CENTER);
        root.addView(message, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        Button retry = new Button(this);
        retry.setAllCaps(false);
        retry.setText("再読み込み");
        retry.setOnClickListener(v -> reloadAfterUnlock());
        root.addView(retry, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(root);
    }

    private void reloadAfterUnlock() {
        if (!Models.isUserUnlocked(this)) {
            Toast.makeText(this, "端末のロックを解除してから再試行してください",
                Toast.LENGTH_SHORT).show();
            return;
        }
        buildUi();
        Models.kick(this);
        handler.removeCallbacks(poller);
        handler.post(poller);
    }

    private void addLanguageSettings() {
        add(text("翻訳の言語", 17, true, COLOR_TEXT), 24);
        add(text(
            "キーボードで翻訳するときの入力言語と出力言語です。"
                + "変更はすぐに保存され、次回起動時も引き継がれます。"
                + "初期値は「自動検出」→「英語」です。",
            13, false, COLOR_MUTED), 6);

        add(text("翻訳元（入力）", 13, false, COLOR_MUTED), 14);
        sourceSpinner = new Spinner(this);
        sourceSpinner.setPrompt("翻訳元の言語");
        ArrayAdapter<String> sourceAdapter = new ArrayAdapter<>(
            this, android.R.layout.simple_spinner_item, Languages.sourceLabels());
        sourceAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sourceSpinner.setAdapter(sourceAdapter);
        add(sourceSpinner, 4);

        add(text("翻訳先（出力）", 13, false, COLOR_MUTED), 12);
        targetSpinner = new Spinner(this);
        targetSpinner.setPrompt("翻訳先の言語");
        ArrayAdapter<String> targetAdapter = new ArrayAdapter<>(
            this, android.R.layout.simple_spinner_item, Languages.targetLabels());
        targetAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        targetSpinner.setAdapter(targetAdapter);
        add(targetSpinner, 4);

        sourceSpinner.setSelection(
            Languages.sourceIndex(LanguageSettings.source(this)), false);
        targetSpinner.setSelection(
            Languages.targetIndex(LanguageSettings.target(this)), false);

        AdapterView.OnItemSelectedListener listener = new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                saveLanguages();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
                // Keep the persisted selection.
            }
        };
        sourceSpinner.setOnItemSelectedListener(listener);
        targetSpinner.setOnItemSelectedListener(listener);

        add(text(
            "「自動検出」は入力された文字から翻訳元の言語を判定します。"
                + "翻訳先に「自動」は選べません。",
            12, false, COLOR_MUTED), 6);
    }

    private void saveLanguages() {
        if (sourceSpinner == null || targetSpinner == null) {
            return;
        }
        LanguageSettings.save(
            this,
            Languages.sourceCodeAt(sourceSpinner.getSelectedItemPosition()),
            Languages.targetCodeAt(targetSpinner.getSelectedItemPosition()));
    }

    private void refresh() {
        Models.Status current;
        try {
            current = Models.status(this);
        } catch (RuntimeException e) {
            return;
        }
        status = current;
        render(current);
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
                startButton.setText("配布情報を確認中…");
                break;
            case DOWNLOADING:
                startButton.setText("ダウンロード中…");
                break;
            case VERIFYING:
                startButton.setText("検証中…");
                break;
            case READY:
                startButton.setText("モデルを再取得（更新）");
                break;
            default:
                startButton.setText("モデルをダウンロード");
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
                statusView.setText("配布情報を確認しています…");
                statusView.setTextColor(COLOR_TEXT);
                break;
            case DOWNLOADING:
                statusView.setText(s.percent >= 0
                    ? "モデルをダウンロード中 " + s.percent + "%"
                    : "モデルをダウンロード中…");
                statusView.setTextColor(COLOR_TEXT);
                break;
            case VERIFYING:
                statusView.setText("SHA-256 を検証してインストール中…");
                statusView.setTextColor(COLOR_TEXT);
                break;
            case READY:
                statusView.setText("モデルはインストール済みです。");
                statusView.setTextColor(COLOR_OK);
                break;
            case FAILED:
                statusView.setText("ダウンロードに失敗しました。");
                statusView.setTextColor(COLOR_ERROR);
                break;
            default:
                statusView.setText("モデルがインストールされていません。");
                statusView.setTextColor(COLOR_TEXT);
                break;
        }
        detailView.setText(detail(s));
    }

    private String detail(Models.Status s) {
        String release = releaseLabel(s);
        switch (s.state) {
            case DISCOVERING:
                return "最新の .p3q モデルと、それに対応する SHA-256 を確認しています。";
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
                return (release.isEmpty() ? "ダウンロード完了" : release)
                    + "\nSHA-256 を照合し、検証後にアトミックにインストールしています。";
            case READY:
                return (release.isEmpty() ? "インストール済み" : release)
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
                return "ダウンロードはバックグラウンドで継続し、完了後に SHA-256 を検証してからインストールします。";
        }
    }

    private static String releaseLabel(Models.Status s) {
        if (s.tag == null || s.tag.isEmpty()) {
            return "";
        }
        StringBuilder b = new StringBuilder("リリース: ").append(s.tag);
        if (s.prerelease) {
            b.append("（プレリリース）");
        }
        if (s.asset != null && !s.asset.isEmpty()) {
            b.append('\n').append(s.asset);
        }
        return b.toString();
    }

    private void confirmDownload() {
        new AlertDialog.Builder(this)
            .setTitle("モデルをダウンロード")
            .setMessage(
                "PLaMo-3-Translate-0.8B モデル（約 480 MiB）を GitHub から端末にダウンロードします。\n\n"
                    + "本モデルは PLaMo Community License に従います。"
                    + "ダウンロードを続けると、ライセンスに同意したものとみなされます。\n\n"
                    + "ダウンロードはアプリを閉じても継続し、完了後に SHA-256 を検証してから"
                    + "インストールします。インストール中は約 1 GiB の空き容量が必要です。")
            .setNeutralButton("ライセンスを読む", (dialog, which) -> openLicense())
            .setNegativeButton("キャンセル", null)
            .setPositiveButton("同意してダウンロード", (dialog, which) -> {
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
            Toast.makeText(this, "ライセンスの URL を開けません", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "ブラウザが見つかりません", Toast.LENGTH_SHORT).show();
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
