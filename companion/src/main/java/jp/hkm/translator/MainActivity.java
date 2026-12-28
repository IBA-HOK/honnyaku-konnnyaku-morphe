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
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/**
 * Settings screen for the companion app: shows the model license, starts the
 * background download, shows progress and offers retry. No XML resources are
 * needed so the activity can be built with the minimal dependency-free APK build.
 */
public final class MainActivity extends Activity {
    private static final long POLL_MS = 500L;
    private static final int COLOR_TEXT = Color.parseColor("#1F1F1F");
    private static final int COLOR_MUTED = Color.parseColor("#49454F");
    private static final int COLOR_LINK = Color.parseColor("#0B57D0");
    private static final int COLOR_OK = Color.parseColor("#2E6B34");
    private static final int COLOR_ERROR = Color.parseColor("#B3261E");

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
    private Models.Status status;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("翻訳モデル");
        buildUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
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
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = dp(20);
        content.setPadding(padding, padding, padding, padding);
        scroll.addView(content);
        setContentView(scroll);

        TextView title = text("microPLaMo 翻訳モデル", 22, true, COLOR_TEXT);
        add(title, 0);

        TextView intro = text(
            "端末内で English ⇄ 日本語を翻訳するためのモデルです。\n"
                + "モデルサイズは約 480 MiB です。Wi-Fi 環境でのダウンロードを推奨します。",
            14, false, COLOR_MUTED);
        add(intro, 10);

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
        StringBuilder b = new StringBuilder("Release: ").append(s.tag);
        if (s.prerelease) {
            b.append(" (prerelease)");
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
                "PLaMo-3-Translate-0.8B モデル（約 480 MiB）を端末にダウンロードします。\n\n"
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
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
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
