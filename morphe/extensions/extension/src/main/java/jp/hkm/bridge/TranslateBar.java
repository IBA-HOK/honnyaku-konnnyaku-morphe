package jp.hkm.bridge;

import android.content.*;
import android.inputmethodservice.InputMethodService;
import android.os.*;
import android.text.InputType;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import jp.hkm.translator.MainActivity;
import jp.hkm.translator.TranslationService;

/**
 * Runs in the IME. The translation runtime and settings are part of this same
 * APK; this class only reads the current line up to the cursor and exchanges it
 * over a local, explicitly bound Messenger. No network, storage or model code
 * lives here, and typed text is never logged.
 */
public final class TranslateBar implements ServiceConnection {
    private static final int COLOR_BAR = 0xff172534;
    private static final int COLOR_TEXT = 0xffffffff;
    private static final int COLOR_ACCENT = 0xff85ebdb;
    private static final String HINT = "タップで翻訳を開始 • 設定で言語を選択";
    private static TranslateBar active;
    private static InputMethodService pending;
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final Executor READS = Executors.newSingleThreadExecutor();
    private final InputMethodService ime;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Messenger replies = new Messenger(new Handler(Looper.getMainLooper(), this::receive));
    private final LinearLayout row;
    private final TextView toggle, settings, original, preview;
    private final HorizontalScrollView translationScroll;
    private final View keyboard;
    private final int oldMargin;
    private boolean enabled, bound;
    private Messenger remote;
    private int revision;
    private String source = "", result = "";
    private InputConnection connection;

    private static boolean allowed(EditorInfo info) {
        if (info == null || (info.imeOptions & EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0) return false;
        int type = info.inputType;
        if ((type & InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT) return false;
        switch (type & InputType.TYPE_MASK_VARIATION) {
            case InputType.TYPE_TEXT_VARIATION_NORMAL:
            case InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE:
            case InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE:
            case InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT:
            case InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT:
                return true;
            default: return false;
        }
    }

    public static void show(InputMethodService ime) {
        if (active != null) hide(active.ime);
        pending = ime;
        // The injected callback runs at method entry, before Gboard finishes creating its view.
        UI.post(() -> {
            if (pending != ime) return;
            pending = null;
            attach(ime);
        });
    }

    private static void attach(InputMethodService ime) {
        if (!allowed(ime.getCurrentInputEditorInfo())) return;
        View decor = ime.getWindow().getWindow().getDecorView();
        View area = decor.findViewById(android.R.id.inputArea);
        if (!(area instanceof FrameLayout)) return;
        FrameLayout frame = (FrameLayout) area;
        if (frame.getChildCount() != 1) return;
        active = new TranslateBar(ime, frame);
    }

    public static void hide(InputMethodService ime) {
        if (pending == ime) pending = null;
        TranslateBar bar = active;
        if (bar == null || bar.ime != ime) return;
        active = null;
        bar.stop();
        if (bar.row.getParent() instanceof ViewGroup) ((ViewGroup) bar.row.getParent()).removeView(bar.row);
        if (bar.keyboard.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) bar.keyboard.getLayoutParams();
            lp.topMargin = bar.oldMargin;
            bar.keyboard.setLayoutParams(lp);
        }
    }

    private TranslateBar(InputMethodService ime, FrameLayout frame) {
        this.ime = ime;
        keyboard = frame.getChildAt(0);
        int height = Math.round(54 * ime.getResources().getDisplayMetrics().density);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) keyboard.getLayoutParams();
        oldMargin = lp.topMargin;
        lp.topMargin += height;
        keyboard.setLayoutParams(lp);
        row = new LinearLayout(ime);
        row.setBackgroundColor(COLOR_BAR);
        toggle = label(" 翻訳 OFF ");
        settings = label(" 設定 ");
        original = label("");
        original.setTextSize(13);
        original.setSingleLine();
        original.setEllipsize(android.text.TextUtils.TruncateAt.START);
        original.setVisibility(View.GONE);
        preview = label(HINT);
        preview.setTextColor(COLOR_ACCENT);
        preview.setSingleLine();
        translationScroll = new HorizontalScrollView(ime);
        translationScroll.setFillViewport(true);
        translationScroll.addView(preview, -2, -1);
        LinearLayout lines = new LinearLayout(ime);
        lines.setOrientation(LinearLayout.VERTICAL);
        lines.addView(original, new LinearLayout.LayoutParams(-1, 0, 1));
        lines.addView(translationScroll, new LinearLayout.LayoutParams(-1, 0, 1));
        row.addView(toggle, -2, -1);
        row.addView(lines, new LinearLayout.LayoutParams(0, -1, 1));
        row.addView(settings, -2, -1);
        frame.addView(row, new FrameLayout.LayoutParams(-1, height, Gravity.TOP));
        row.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {}
            @Override public void onViewDetachedFromWindow(View v) {
                if (active == TranslateBar.this) {
                    stop();
                    UI.post(() -> {
                        if (active == TranslateBar.this && !v.isAttachedToWindow()) hide(ime);
                    });
                }
            }
        });
        toggle.setOnClickListener(v -> { if (enabled) stop(); else start(); });
        settings.setOnClickListener(v -> openSettings());
        preview.setOnClickListener(v -> { if (!enabled) start(); else apply(); });
    }

    private TextView label(String text) {
        TextView v = new TextView(ime);
        v.setTextColor(COLOR_TEXT);
        v.setGravity(Gravity.CENTER);
        v.setTextSize(15);
        v.setSaveEnabled(false);
        v.setText(text);
        return v;
    }

    private void start() {
        if (!isUserUnlocked(ime)) {
            stop();
            preview.setText("端末のロックを解除してから翻訳してください");
            return;
        }
        enabled = true;
        toggle.setText(" 翻訳 ON ");
        preview.setText("接続中…");
        // Same-APK component: the service is declared non-exported and checks
        // Message.sendingUid against this app's UID on every request.
        Intent intent = new Intent(ime, TranslationService.class);
        try { bound = ime.bindService(intent, this, Context.BIND_AUTO_CREATE); }
        catch (SecurityException ignored) { bound = false; }
        if (!bound) {
            stop();
            preview.setText("翻訳を開始できませんでした");
        }
    }

    private void stop() {
        enabled = false;
        main.removeCallbacksAndMessages(null);
        revision++;
        remote = null;
        connection = null;
        source = result = "";
        original.setText("");
        original.setVisibility(View.GONE);
        if (bound) ime.unbindService(this);
        bound = false;
        toggle.setText(" 翻訳 OFF ");
        preview.setText(HINT);
    }

    @Override public void onServiceConnected(ComponentName name, IBinder binder) {
        if (!enabled || active != this) return;
        if (name == null || !ime.getPackageName().equals(name.getPackageName())) {
            stop();
            preview.setText("翻訳を開始できませんでした");
            return;
        }
        remote = new Messenger(binder);
        preview.setText("入力すると翻訳 • 訳をタップで置換");
        poll();
    }

    private void openSettings() {
        if (!isUserUnlocked(ime)) {
            preview.setText("端末のロックを解除してから設定を開いてください");
            return;
        }
        Intent intent = new Intent(ime, MainActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            ime.startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException e) {
            preview.setText("設定を開けませんでした");
        }
    }

    private static boolean isUserUnlocked(Context context) {
        UserManager users = context.getSystemService(UserManager.class);
        return users == null || users.isUserUnlocked();
    }

    @Override public void onServiceDisconnected(ComponentName name) {
        if (active == this) { stop(); preview.setText("切断 • タップで再接続"); }
    }

    private static String readLine(InputConnection ic) {
        CharSequence selected = ic.getSelectedText(0);
        if (selected != null && selected.length() > 0) return "";
        return Source.line(ic.getTextBeforeCursor(Source.LIMIT + 1, 0));
    }

    private void poll() {
        if (!enabled || active != this) return;
        InputConnection ic = ime.getCurrentInputConnection();
        if (ic == null || !allowed(ime.getCurrentInputEditorInfo())) { stop(); return; }
        // A remote editor can block for seconds. Never poll it on the keyboard UI thread.
        int generation = revision;
        READS.execute(() -> {
            String next = readLine(ic);
            main.post(() -> {
                if (!enabled || active != this || generation != revision) return;
                if (ic != ime.getCurrentInputConnection() || !allowed(ime.getCurrentInputEditorInfo())) {
                    stop();
                    return;
                }
                update(ic, next);
            });
        });
    }

    private void update(InputConnection ic, String next) {
        if (connection != ic || !source.equals(next)) {
            connection = ic;
            source = next;
            result = "";
            int id = ++revision;
            original.setText(next);
            original.setVisibility(next.isEmpty() ? View.GONE : View.VISIBLE);
            translationScroll.scrollTo(0, 0);
            preview.setText(next.isEmpty() ? "短い文を入力してください" : "翻訳中…");
            if (!next.isEmpty()) main.postDelayed(() -> request(id), 260);
        }
        main.postDelayed(this::poll, 160);
    }

    private void request(int id) {
        if (id != revision || remote == null || connection != ime.getCurrentInputConnection()
                || !allowed(ime.getCurrentInputEditorInfo())) return;
        Message m = Message.obtain(null, 1, id, 0);
        m.replyTo = replies;
        m.getData().putString("text", source.trim());
        try { remote.send(m); } catch (RemoteException e) { onServiceDisconnected(null); }
    }

    private boolean receive(Message m) {
        if (active != this || !enabled || m.arg1 != revision || connection != ime.getCurrentInputConnection()
                || !allowed(ime.getCurrentInputEditorInfo())) return true;
        String text = m.getData().getString("text", "");
        result = m.what == 1 ? text : "";
        preview.setText(text);
        return true;
    }

    private void apply() {
        InputConnection ic = ime.getCurrentInputConnection();
        if (result.isEmpty() || ic == null || ic != connection || !allowed(ime.getCurrentInputEditorInfo())
                || !source.equals(readLine(ic))) return;
        // Select and verify the exact range first. Never delete text to simulate replacement.
        ExtractedTextRequest req = new ExtractedTextRequest();
        req.hintMaxChars = 256;
        ExtractedText e = ic.getExtractedText(req, 0);
        if (e == null || e.selectionStart != e.selectionEnd || e.selectionStart < 0) {
            preview.setText("この欄では置換できません"); return;
        }
        int end = e.startOffset + e.selectionEnd;
        if (end < source.length()) return;
        ic.beginBatchEdit();
        try {
            ic.finishComposingText();
            if (!ic.setSelection(end - source.length(), end)) return;
            CharSequence selected = ic.getSelectedText(0);
            if (selected != null && source.contentEquals(selected)) {
                if (ic.commitText(Source.replace(source, result), 1)) stop();
                else ic.setSelection(end, end);
            } else ic.setSelection(end, end);
        } finally { ic.endBatchEdit(); }
    }
}
