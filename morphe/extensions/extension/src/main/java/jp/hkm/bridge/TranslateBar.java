package jp.hkm.bridge;

import android.content.*;
import android.graphics.*;
import android.graphics.drawable.ColorDrawable;
import android.inputmethodservice.InputMethodService;
import android.os.*;
import android.text.InputType;
import android.text.TextUtils;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import jp.hkm.translator.MainActivity;
import jp.hkm.translator.TranslationService;

/**
 * Standalone overlay above the keyboard, driven by Gboard's own computed insets.
 *
 * Gboard's onComputeInsets limits touches to its internal keyboard rectangle.
 * A child added into Gboard's view tree receives no touches and shifting margins
 * breaks its layout. Instead this class never modifies Gboard's views. It adds a
 * separate WindowManager view on the IME window token at contentTopInsets and
 * unions that rectangle into Insets.touchableRegion after Gboard computes it.
 */
public final class TranslateBar implements ServiceConnection {
    private static final int COLOR_BAR = 0xff172534;
    private static final int COLOR_TEXT = 0xffffffff;
    private static final int COLOR_MUTED = 0xffb9c9df;
    private static final int COLOR_ACCENT = 0xff85ebdb;
    private static final String HINT = "タップで翻訳 • 設定で言語変更";

    private static TranslateBar active;
    private static boolean dismissed;
    private static final Executor READS = Executors.newSingleThreadExecutor();

    private final InputMethodService ime;
    private final WindowManager wm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Messenger replies = new Messenger(new Handler(Looper.getMainLooper(), this::receive));
    private final LinearLayout row;
    private final TextView toggle, preview, original;
    private final WindowManager.LayoutParams lp = new WindowManager.LayoutParams();
    private boolean added, enabled, bound;
    private boolean overlaySyncQueued, wantOverlay;
    private int appliedTop = -1, appliedWidth = -1;
    private int overlayTop, overlayWidth, overlayBarH;
    private final Runnable overlaySyncRunnable = this::applyOverlayState;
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

    /** Hooked into onStartInputView. A new field clears any manual dismissal. Never throws into the IME. */
    public static void onStartInput(InputMethodService ime) {
        try {
            dismissed = false;
            show(ime);
        } catch (Throwable ignored) {
            active = null;
        }
    }

    /** Hooked into onWindowShown. Idempotent while already attached. */
    public static void show(InputMethodService ime) {
        try {
            if (ime == null || dismissed) return;
            if (active != null) {
                if (active.ime == ime) return;
                hide(active.ime);
            }
            if (!allowed(ime.getCurrentInputEditorInfo())) return;
            active = new TranslateBar(ime);
        } catch (Throwable ignored) {
            active = null;
        }
    }

    /** Hooked into onWindowHidden / onFinishInputView / onFinishInput. */
    public static void hide(InputMethodService ime) {
        try {
            TranslateBar bar = active;
            if (bar == null || bar.ime != ime) return;
            active = null;
            bar.dispose();
        } catch (Throwable ignored) { }
    }

    /** Hooked at every return of onComputeInsets, after Gboard's own computation. */
    public static void onInsets(InputMethodService ime, InputMethodService.Insets insets) {
        try {
            TranslateBar bar = active;
            if (bar == null || bar.ime != ime || insets == null) return;
            if (Looper.myLooper() != Looper.getMainLooper()) return;
            bar.computeInsetsOnly(insets);
        } catch (Throwable ignored) { }
    }

    private TranslateBar(InputMethodService ime) {
        this.ime = ime;
        this.wm = (WindowManager) ime.getSystemService(Context.WINDOW_SERVICE);

        lp.type = WindowManager.LayoutParams.TYPE_APPLICATION_PANEL;
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.format = PixelFormat.TRANSLUCENT;
        lp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;

        row = new LinearLayout(ime);
        row.setBackgroundDrawable(new ColorDrawable(COLOR_BAR));
        row.setGravity(Gravity.CENTER_VERTICAL);
        toggle = label(" 翻訳OFF ", COLOR_TEXT);
        TextView settings = label(" 設定 ", COLOR_TEXT);
        TextView close = label(" × ", COLOR_MUTED);
        original = label("", COLOR_MUTED);
        original.setTextSize(11);
        preview = label(HINT, COLOR_ACCENT);

        LinearLayout lines = new LinearLayout(ime);
        lines.setOrientation(LinearLayout.VERTICAL);
        lines.setGravity(Gravity.CENTER_VERTICAL);
        lines.addView(original, new LinearLayout.LayoutParams(-1, 0, 1));
        lines.addView(preview, new LinearLayout.LayoutParams(-1, 0, 1));
        row.addView(toggle, -2, -1);
        row.addView(lines, new LinearLayout.LayoutParams(0, -1, 1));
        row.addView(settings, -2, -1);
        row.addView(close, -2, -1);

        toggle.setOnClickListener(v -> { if (enabled) stop(); else start(); });
        preview.setOnClickListener(v -> { if (!enabled) start(); else apply(); });
        settings.setOnClickListener(v -> openSettings());
        close.setOnClickListener(v -> { dismissed = true; hide(ime); });
    }

    private TextView label(String text, int color) {
        TextView v = new TextView(ime);
        v.setTextColor(color);
        v.setGravity(Gravity.CENTER);
        v.setTextSize(14);
        v.setSaveEnabled(false);
        v.setSingleLine(true);
        v.setEllipsize(TextUtils.TruncateAt.END);
        v.setText(text);
        return v;
    }

    private int dp(float value) {
        return Math.round(value * ime.getResources().getDisplayMetrics().density);
    }

    /**
     * Runs inside onComputeInsets during the window's traversal. Only Insets fields
     * are written here; WindowManager view operations are deferred via Handler.post
     * so no re-entrant window relayout or traversal exception can occur.
     */
    private void computeInsetsOnly(InputMethodService.Insets insets) {
        try {
            View decor = ime.getWindow() != null ? ime.getWindow().getWindow().getDecorView() : null;
            boolean safeWindow = decor != null
                && ime.getWindow().isShowing()
                && decor.getWindowToken() != null
                && !ime.isFullscreenMode()
                && allowed(ime.getCurrentInputEditorInfo());

            int barH = dp(44);
            int keyboardTop = insets.contentTopInsets;
            if (keyboardTop <= 0 && !insets.touchableRegion.isEmpty()) {
                keyboardTop = insets.touchableRegion.getBounds().top;
            }
            int width = decor != null && decor.getWidth() > 0 ? decor.getWidth() : row.getResources().getDisplayMetrics().widthPixels;
            int top = keyboardTop - barH;
            if (!safeWindow || keyboardTop <= 0 || top < dp(48) || barH <= 0) {
                wantOverlay = false;
                scheduleOverlaySync();
                if (!allowed(ime.getCurrentInputEditorInfo()) && enabled) stop();
                return;
            }

            wantOverlay = true;
            overlayTop = top;
            overlayWidth = width;
            overlayBarH = barH;

            insets.touchableInsets = InputMethodService.Insets.TOUCHABLE_INSETS_REGION;
            insets.touchableRegion.union(new Rect(0, top, width, keyboardTop));
            insets.contentTopInsets = top;
            insets.visibleTopInsets = Math.min(insets.visibleTopInsets > 0 ? insets.visibleTopInsets : top, top);
            scheduleOverlaySync();
        } catch (Throwable t) {
            wantOverlay = false;
            scheduleOverlaySync();
        }
    }

    private void scheduleOverlaySync() {
        if (overlaySyncQueued) return;
        overlaySyncQueued = true;
        main.post(overlaySyncRunnable);
    }

    /** Runs outside traversal. Coalesced to at most one pending task. */
    private void applyOverlayState() {
        overlaySyncQueued = false;
        try {
            if (active != this) {
                removeOverlayNow();
                return;
            }
            if (!wantOverlay) {
                removeOverlaySafe();
                return;
            }
            View decor = ime.getWindow() != null ? ime.getWindow().getWindow().getDecorView() : null;
            if (decor == null || decor.getWindowToken() == null || !ime.getWindow().isShowing()) {
                removeOverlayNow();
                return;
            }
            lp.token = decor.getWindowToken();
            lp.width = overlayWidth;
            lp.height = overlayBarH;
            lp.x = 0;
            lp.y = overlayTop;
            if (!added || row.getParent() == null) {
                row.setVisibility(View.VISIBLE);
                wm.addView(row, lp);
                added = true;
            } else if (overlayTop != appliedTop || overlayWidth != appliedWidth || row.getVisibility() != View.VISIBLE) {
                row.setVisibility(View.VISIBLE);
                wm.updateViewLayout(row, lp);
            }
            appliedTop = overlayTop;
            appliedWidth = overlayWidth;
        } catch (Throwable t) {
            removeOverlaySafe();
        }
    }

    private void removeOverlayNow() {
        try {
            if (row.getParent() != null) wm.removeViewImmediate(row);
        } catch (Throwable ignored) { }
        added = false;
        appliedTop = -1;
        appliedWidth = -1;
    }

    private void removeOverlaySafe() {
        try { row.setVisibility(View.GONE); } catch (Throwable ignored) { }
        removeOverlayNow();
    }

    private void dispose() {
        stop();
        wantOverlay = false;
        main.removeCallbacks(overlaySyncRunnable);
        overlaySyncQueued = false;
        removeOverlaySafe();
    }

    private void start() {
        if (!isUserUnlocked(ime)) {
            stop();
            preview.setText("端末のロックを解除してください");
            return;
        }
        enabled = true;
        toggle.setText(" 翻訳ON ");
        toggle.setTextColor(COLOR_ACCENT);
        preview.setText("接続中…");
        Intent intent = new Intent(ime, TranslationService.class);
        try { bound = ime.bindService(intent, this, Context.BIND_AUTO_CREATE); }
        catch (SecurityException ignored) { bound = false; }
        if (!bound) {
            stop();
            preview.setText("翻訳サービスを開始できませんでした");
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
        if (bound) {
            try { ime.unbindService(this); } catch (RuntimeException ignored) { }
        }
        bound = false;
        toggle.setText(" 翻訳OFF ");
        toggle.setTextColor(COLOR_TEXT);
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
        preview.setText("入力して少し待つ • 訳をタップで置換");
        poll();
    }

    private void openSettings() {
        if (!isUserUnlocked(ime)) {
            preview.setText("端末のロックを解除してください");
            return;
        }
        Intent intent = new Intent(ime, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { ime.startActivity(intent); }
        catch (ActivityNotFoundException | SecurityException e) { preview.setText("設定を開けません"); }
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
        int generation = revision;
        READS.execute(() -> {
            String next = "";
            try { next = readLine(ic); } catch (Throwable ignored) { }
            final String line = next;
            main.post(() -> {
                if (!enabled || active != this || generation != revision) return;
                if (ic != ime.getCurrentInputConnection() || !allowed(ime.getCurrentInputEditorInfo())) {
                    stop();
                    return;
                }
                update(ic, line);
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
            preview.setText(next.isEmpty() ? "短い単語・文を入力してください" : "翻訳中…");
            if (!next.isEmpty()) main.postDelayed(() -> request(id), 300);
        }
        main.postDelayed(this::poll, 180);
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
        try {
            applyInternal();
        } catch (Throwable ignored) {
            preview.setText("この欄では置換できません");
        }
    }

    private void applyInternal() {
        InputConnection ic = ime.getCurrentInputConnection();
        if (result.isEmpty() || ic == null || ic != connection || !allowed(ime.getCurrentInputEditorInfo())
                || !source.equals(readLine(ic))) return;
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
