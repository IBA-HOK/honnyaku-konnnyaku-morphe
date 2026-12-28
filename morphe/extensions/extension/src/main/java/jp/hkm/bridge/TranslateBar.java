package jp.hkm.bridge;

import android.content.*;
import android.graphics.*;
import android.graphics.drawable.ColorDrawable;
import android.inputmethodservice.InputMethodService;
import android.os.*;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Log;
import android.view.*;
import android.view.ContextThemeWrapper;
import android.view.inputmethod.*;
import android.widget.*;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import jp.hkm.translator.LanguageSettings;
import jp.hkm.translator.Languages;
import jp.hkm.translator.MainActivity;
import jp.hkm.translator.TranslationService;
import jp.hkm.translator.UiText;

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
    private String hint() { return ui("タップで翻訳", "Tap to translate"); }
    private static final String TAG = "HkmBar";

    private static TranslateBar active;
    private static boolean dismissed;
    private static final Executor READS = Executors.newSingleThreadExecutor();

    private final InputMethodService ime;
    private final WindowManager wm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Messenger replies = new Messenger(new Handler(Looper.getMainLooper(), this::receive));
    private final LinearLayout row;
    private final PopupWindow popup;
    private PopupWindow langPopup;
    private final Switch toggle;
    private final TextView preview, original, srcBtn, tgtBtn;
    private final WindowManager.LayoutParams lp = new WindowManager.LayoutParams();
    private boolean added, enabled, bound, wantOverlay;
    private final Runnable pollRunnable = this::poll;
    private int appliedTop = -1, appliedWidth = -1;
    private int overlayTop, overlayWidth, overlayBarH;
    private int tickCount;
    private Messenger remote;
    private int revision;
    private String source = "", result = "";
    private InputConnection connection;

    private static boolean allowed(EditorInfo info) {
        return info != null && Source.isSupportedInputType(info.inputType, info.imeOptions);
    }

    /** Hooked into onStartInputView. A new field clears any manual dismissal. Never throws into the IME. */
    public static void onStartInput(InputMethodService ime) {
        try {
            dismissed = false;
            if (active != null) hide(active.ime);
            show(ime);
        } catch (Throwable t) {
            Log.w(TAG, "onStartInput failed", t);
            active = null;
        }
    }

    /** Hooked at every return of onComputeInsets: extend reported insets by bar height. No window ops here. */
    public static void onInsets(InputMethodService ime, InputMethodService.Insets insets) {
        try {
            TranslateBar bar = active;
            if (bar == null || bar.ime != ime || insets == null) return;
            if (Looper.myLooper() != Looper.getMainLooper()) return;
            bar.extendReportedInsets(insets);
        } catch (Throwable ignored) { }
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
            active.schedulePopupSync();
            Log.i(TAG, "bar instance created");
            if (active.prefs().getBoolean("enabled", false)) active.start();
        } catch (Throwable t) {
            Log.w(TAG, "show failed", t);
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
        } catch (Throwable t) {
            Log.w(TAG, "hide failed", t);
        }
    }

    private TranslateBar(InputMethodService ime) {
        this.ime = ime;
        this.wm = (WindowManager) ime.getSystemService(Context.WINDOW_SERVICE);



        row = new LinearLayout(ime);
        row.setBackgroundDrawable(new ColorDrawable(COLOR_BAR));
        row.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout leftCol = new LinearLayout(ime);
        leftCol.setOrientation(LinearLayout.VERTICAL);
        srcBtn = label("", COLOR_TEXT);
        tgtBtn = label("", COLOR_TEXT);
        srcBtn.setTextSize(11);
        tgtBtn.setTextSize(11);
        srcBtn.setGravity(Gravity.CENTER_VERTICAL);
        tgtBtn.setGravity(Gravity.CENTER_VERTICAL);
        leftCol.addView(srcBtn, new LinearLayout.LayoutParams(-1, 0, 1));
        leftCol.addView(tgtBtn, new LinearLayout.LayoutParams(-1, 0, 1));

        final TextView lbl = label(ui("翻訳", "Translate"), COLOR_TEXT);
        lbl.setTextSize(11);
        lbl.setGravity(Gravity.CENTER);
        toggle = new Switch(ime);
        toggle.setText("");
        toggle.setPadding(0, 0, 0, 0);
        toggle.setMinimumHeight(0);
        toggle.setMinimumWidth(0);
        android.content.res.ColorStateList thumbTint = new android.content.res.ColorStateList(
            new int[][]{ new int[]{android.R.attr.state_checked}, new int[0] },
            new int[]{ 0xff85ebdb, 0xffd0d5dd });
        android.content.res.ColorStateList trackTint = new android.content.res.ColorStateList(
            new int[][]{ new int[]{android.R.attr.state_checked}, new int[0] },
            new int[]{ 0xff2f7d78, 0xff596273 });
        toggle.setThumbTintList(thumbTint);
        toggle.setTrackTintList(trackTint);
        toggle.setChecked(false);
        android.widget.ImageView settings = new android.widget.ImageView(ime);
        settings.setImageDrawable(new GearIcon(ime, COLOR_TEXT));
        settings.setScaleType(android.widget.ImageView.ScaleType.CENTER_INSIDE);
        settings.setPadding(dp(3), 0, dp(3), 0);
        settings.setContentDescription(ui("設定", "Settings"));
        TextView close = label("×", COLOR_MUTED);
        close.setTextSize(15);
        original = label("", COLOR_MUTED);
        original.setTextSize(11);
        preview = label(hint(), COLOR_ACCENT);

        LinearLayout lines = new LinearLayout(ime);
        lines.setOrientation(LinearLayout.VERTICAL);
        lines.setGravity(Gravity.CENTER_VERTICAL);
        lines.addView(original, new LinearLayout.LayoutParams(-1, 0, 1));
        lines.addView(preview, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout toggleCol = new LinearLayout(ime);
        toggleCol.setOrientation(LinearLayout.VERTICAL);
        toggleCol.setGravity(Gravity.CENTER);
        toggleCol.setPadding(dp(6), 0, dp(6), 0);
        toggleCol.addView(lbl, new LinearLayout.LayoutParams(-2, -2));
        toggleCol.addView(toggle, new LinearLayout.LayoutParams(-2, -2));
        lbl.setOnClickListener(v -> toggle.toggle());
        toggleCol.setOnClickListener(v -> toggle.toggle());
        row.addView(leftCol, new LinearLayout.LayoutParams(dp(80), -1));
        row.addView(toggleCol, -2, -1);
        row.addView(lines, new LinearLayout.LayoutParams(0, -1, 1));
        row.addView(settings, new LinearLayout.LayoutParams(dp(30), -1));
        row.addView(close, new LinearLayout.LayoutParams(dp(26), -1));
        popup = new PopupWindow(row, ViewGroup.LayoutParams.MATCH_PARENT, dp(48), false);
        popup.setFocusable(false);
        popup.setTouchable(true);
        popup.setOutsideTouchable(false);
        popup.setClippingEnabled(false);
        popup.setBackgroundDrawable(new ColorDrawable(COLOR_BAR));

        toggle.setOnCheckedChangeListener((btn, checked) -> {
            lbl.setTextColor(checked ? COLOR_ACCENT : COLOR_TEXT);
            if (syncingSwitch) return;
            prefs().edit().putBoolean("enabled", checked).apply();
            if (checked != enabled) {
                if (checked) start(); else stop();
            }
        });
        preview.setOnClickListener(v -> { if (!enabled) start(); else apply(); });
        settings.setOnClickListener(v -> openSettings());
        close.setOnClickListener(v -> { dismissed = true; hide(ime); });
        srcBtn.setOnClickListener(v -> showLanguageMenu(true, v));
        tgtBtn.setOnClickListener(v -> showLanguageMenu(false, v));
        refreshLanguageButtons();
    }

    private void refreshLanguageButtons() {
        srcBtn.setText(ui("元:", "Src:") + Languages.displayLabel(LanguageSettings.source(ime), jaUi()) + "▾");
        tgtBtn.setText(ui("先:", "Tgt:") + Languages.displayLabel(LanguageSettings.target(ime), jaUi()) + "▾");
    }

    private void showLanguageMenu(final boolean sourceSelector, View anchor) {
        try {
            if (langPopup != null && langPopup.isShowing()) {
                langPopup.dismiss();
                langPopup = null;
                return;
            }
            final String[] codes = sourceSelector ? Languages.sourceCodes() : Languages.targetCodes();
            final String current = sourceSelector ? LanguageSettings.source(ime) : LanguageSettings.target(ime);
            ListView list = new ListView(ime);
            list.setDividerHeight(1);
            list.setBackgroundColor(COLOR_BAR);
            list.setCacheColorHint(COLOR_BAR);
            list.setFocusable(false);
            list.setItemsCanFocus(false);
            final int rowH = dp(42);
            list.setAdapter(new android.widget.BaseAdapter() {
                @Override public int getCount() { return codes.length; }
                @Override public Object getItem(int position) { return codes[position]; }
                @Override public long getItemId(int position) { return position; }
                @Override public View getView(int position, View convertView, ViewGroup parent) {
                    TextView tv = convertView instanceof TextView ? (TextView) convertView : label("", COLOR_TEXT);
                    String label = Languages.displayLabel(codes[position], jaUi());
                    boolean sel = codes[position].equals(current);
                    tv.setText(sel ? label + " ✓" : label);
                    tv.setTextColor(sel ? COLOR_ACCENT : COLOR_TEXT);
                    tv.setTextSize(14);
                    tv.setGravity(Gravity.CENTER_VERTICAL);
                    tv.setBackgroundColor(COLOR_BAR);
                    tv.setPadding(dp(14), 0, dp(14), 0);
                    android.view.ViewGroup.LayoutParams lpv = tv.getLayoutParams();
                    if (lpv == null) lpv = new android.view.ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, rowH);
                    lpv.height = rowH;
                    tv.setLayoutParams(lpv);
                    return tv;
                }
            });

            View decor = ime.getWindow() != null ? ime.getWindow().getWindow().getDecorView() : null;
            if (decor == null) return;
            int[] dScreen = new int[2], aScreen = new int[2], dWin = new int[2];
            decor.getLocationOnScreen(dScreen);
            anchor.getLocationOnScreen(aScreen);
            decor.getLocationInWindow(dWin);
            int barTopInWindow = (aScreen[1] - dScreen[1]) + dWin[1];
            int xWin = (aScreen[0] - dScreen[0]) + dWin[0];
            int maxH = dp(250);
            int availAbove = barTopInWindow - dp(48);
            int listH = Math.min(maxH, Math.max(dp(140), availAbove));
            int yWin = barTopInWindow - listH;
            if (yWin < dp(40)) { listH = Math.max(dp(120), barTopInWindow - dp(40)); yWin = barTopInWindow - listH; }

            final PopupWindow menu = new PopupWindow(list, dp(200), listH, false);
            menu.setFocusable(false);
            menu.setTouchable(true);
            menu.setOutsideTouchable(true);
            menu.setClippingEnabled(false);
            menu.setBackgroundDrawable(new ColorDrawable(COLOR_BAR));
            menu.setInputMethodMode(PopupWindow.INPUT_METHOD_NEEDED);
            langPopup = menu;

            list.setOnItemClickListener((parent, view, position, id) -> {
                try {
                    String src = sourceSelector ? codes[position] : LanguageSettings.source(ime);
                    String tgt = sourceSelector ? LanguageSettings.target(ime) : codes[position];
                    LanguageSettings.save(ime, src, tgt);
                    refreshLanguageButtons();
                    menu.dismiss();
                    if (langPopup == menu) langPopup = null;
                    if (enabled) {
                        revision++;
                        int rid = revision;
                        if (!source.trim().isEmpty()) main.postDelayed(() -> request(rid), 100);
                        else preview.setText(hint());
                    }
                } catch (Throwable ignored) { }
            });

            menu.showAtLocation(decor, Gravity.TOP | Gravity.START, xWin, yWin);
            Log.i(TAG, "lang popup shown non-focusable");
        } catch (Throwable t) {
            Log.w(TAG, "language menu failed", t);
        }
    }

    /** Vector-drawn gear icon; independent of font glyphs. */
    private static final class GearIcon extends android.graphics.drawable.Drawable {
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Paint holePaint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);

        GearIcon(android.content.Context ctx, int color) {
            paint.setColor(color);
            paint.setStyle(android.graphics.Paint.Style.FILL);
            holePaint.setColor(COLOR_BAR);
            holePaint.setStyle(android.graphics.Paint.Style.FILL);
        }

        @Override public void draw(android.graphics.Canvas canvas) {
            android.graphics.Rect b = getBounds();
            float cx = b.centerX();
            float cy = b.centerY();
            float size = Math.min(b.width(), b.height());
            float outerR = size * 0.42f;
            float bodyR = size * 0.29f;
            float holeR = size * 0.12f;
            float toothW = size * 0.09f;
            for (int i = 0; i < 8; i++) {
                canvas.save();
                canvas.rotate(i * 45f, cx, cy);
                canvas.drawRect(cx - toothW / 2f, cy - outerR, cx + toothW / 2f, cy - bodyR + 1f, paint);
                canvas.restore();
            }
            canvas.drawCircle(cx, cy, bodyR, paint);
            canvas.drawCircle(cx, cy, holeR, holePaint);
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(android.graphics.ColorFilter cf) { paint.setColorFilter(cf); }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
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

    private boolean jaUi() { return LanguageSettings.isJaUi(ime); }
    private String ui(String ja, String en) { return LanguageSettings.ui(ime, ja, en); }

    private int dp(float value) {
        return Math.round(value * ime.getResources().getDisplayMetrics().density);
    }

    private boolean popupShowing, measuringInsets, syncingSwitch;
    private int appliedPopupY = Integer.MIN_VALUE;
    private int targetPopupY = -1;
    private final InputMethodService.Insets tmpInsets = new InputMethodService.Insets();

    /** Runs inside onComputeInsets exit: only writes Insets fields, never touches windows. */
    private void extendReportedInsets(InputMethodService.Insets insets) {
        if (measuringInsets) return;
        View decor = ime.getWindow() != null ? ime.getWindow().getWindow().getDecorView() : null;
        EditorInfo info = ime.getCurrentInputEditorInfo();
        boolean safe = decor != null && ime.getWindow().isShowing() && decor.getWindowToken() != null
            && !ime.isFullscreenMode() && allowed(info);
        int kbTop = insets.contentTopInsets;
        if (kbTop <= 0 && !insets.touchableRegion.isEmpty()) kbTop = insets.touchableRegion.getBounds().top;
        int barH = dp(48);
        int top = kbTop - barH;
        if (!safe || kbTop <= 0 || top < dp(40)) {
            targetPopupY = -1;
            if (!allowed(info) && enabled) stop();
            schedulePopupSync();
            return;
        }
        targetPopupY = top;
        // Keep content, visible and touchable insets consistent so browsers (Chrome)
        // don't compute an extra blank band between layout and touchable insets.
        insets.contentTopInsets = top;
        insets.visibleTopInsets = insets.visibleTopInsets > 0 ? Math.min(insets.visibleTopInsets, top) : top;
        insets.touchableInsets = InputMethodService.Insets.TOUCHABLE_INSETS_REGION;
        insets.touchableRegion.union(new android.graphics.Rect(0, top, decor.getWidth(), kbTop));
        schedulePopupSync();
    }

    private void schedulePopupSync() {
        main.post(this::syncPopupPosition);
    }

    private void syncPopupPosition() {
        try {
            if (active != this) { dismissPopup(); return; }
            if (targetPopupY < 0) {
                View d0 = ime.getWindow() != null ? ime.getWindow().getWindow().getDecorView() : null;
                if (d0 == null || !ime.getWindow().isShowing() || ime.isFullscreenMode() || !allowed(ime.getCurrentInputEditorInfo())) {
                    dismissPopup();
                    return;
                }
                tmpInsets.contentTopInsets = 0;
                tmpInsets.visibleTopInsets = 0;
                tmpInsets.touchableInsets = InputMethodService.Insets.TOUCHABLE_INSETS_FRAME;
                tmpInsets.touchableRegion.setEmpty();
                measuringInsets = true;
                try { ime.onComputeInsets(tmpInsets); } catch (Throwable ignored) { } finally { measuringInsets = false; }
                int kbTop = tmpInsets.contentTopInsets > 0 ? tmpInsets.contentTopInsets
                    : (!tmpInsets.touchableRegion.isEmpty() ? tmpInsets.touchableRegion.getBounds().top : 0);
                int top = kbTop - dp(48);
                if (kbTop <= 0 || top < dp(40)) { dismissPopup(); return; }
                targetPopupY = top;
            }
            View decor = ime.getWindow().getWindow().getDecorView();
            if (decor == null || decor.getWindowToken() == null || !ime.getWindow().isShowing()) {
                dismissPopup();
                return;
            }
            int width = decor.getWidth() > 0 ? decor.getWidth() : ViewGroup.LayoutParams.MATCH_PARENT;
            int barH = dp(48);
            if (!popupShowing || !popup.isShowing()) {
                popup.setWidth(width);
                popup.setHeight(barH);
                popup.showAtLocation(decor, Gravity.TOP | Gravity.START, 0, targetPopupY);
                popupShowing = true;
                appliedPopupY = targetPopupY;
                decor.requestLayout();
            } else if (targetPopupY != appliedPopupY) {
                popup.update(0, targetPopupY, width, barH, true);
                appliedPopupY = targetPopupY;
                decor.requestLayout();
            }
        } catch (Throwable t) {
            Log.w(TAG, "syncPopupPosition failed", t);
            dismissPopup();
        }
    }

    private void dismissPopup() {
        try { if (popupShowing && popup.isShowing()) popup.dismiss(); } catch (Throwable ignored) { }
        popupShowing = false;
        appliedPopupY = Integer.MIN_VALUE;
    }

    private void dispose() {
        try { if (langPopup != null) { langPopup.dismiss(); langPopup = null; } } catch (Throwable ignored) { }
        stop();
        targetPopupY = -1;
        dismissPopup();
        try {
            if (ime.getWindow() != null && ime.getWindow().getWindow().getDecorView() != null) {
                ime.getWindow().getWindow().getDecorView().requestLayout();
            }
        } catch (Throwable ignored) { }
    }

    private android.content.SharedPreferences prefs() {
        return ime.getSharedPreferences("hkm_translate_prefs", Context.MODE_PRIVATE);
    }

    private void syncSwitch(boolean on) {
        syncingSwitch = true;
        try { toggle.setChecked(on); } catch (Throwable ignored) { } finally { syncingSwitch = false; }
    }

    private void start() {
        if (!isUserUnlocked(ime)) {
            preview.setText(ui("端末のロックを解除してください", "Please unlock the device"));
            return;
        }
        enabled = true;
        syncSwitch(true);
        preview.setText(ui("接続中…", "Connecting…"));
        Intent intent = new Intent(ime, TranslationService.class);
        try { bound = ime.bindService(intent, this, Context.BIND_AUTO_CREATE); }
        catch (SecurityException ignored) { bound = false; }
        if (!bound) {
            stop();
            preview.setText(ui("翻訳サービスを開始できませんでした", "Could not start translation"));
        }
    }

    private void stop() {
        enabled = false;
        main.removeCallbacks(pollRunnable);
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
        syncSwitch(false);
        preview.setText(hint());
    }

    @Override public void onServiceConnected(ComponentName name, IBinder binder) {
        if (!enabled || active != this) return;
        if (name == null || !ime.getPackageName().equals(name.getPackageName())) {
            stop();
            preview.setText(ui("翻訳を開始できませんでした", "Could not start translation"));
            return;
        }
        remote = new Messenger(binder);
        preview.setText(ui("入力して少し待つ • 訳をタップで置換", "Type and pause • Tap to apply"));
        poll();
    }

    private void openSettings() {
        if (!isUserUnlocked(ime)) {
            preview.setText(ui("端末のロックを解除してください", "Please unlock the device"));
            return;
        }
        hide(ime);
        Intent intent = new Intent(ime, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { ime.startActivity(intent); }
        catch (ActivityNotFoundException | SecurityException e) { preview.setText("設定を開けません"); }
    }

    private static boolean isUserUnlocked(Context context) {
        UserManager users = context.getSystemService(UserManager.class);
        return users == null || users.isUserUnlocked();
    }

    @Override public void onServiceDisconnected(ComponentName name) {
        if (active == this) { stop(); preview.setText(ui("切断 • タップで再接続", "Disconnected • Tap to retry")); }
    }

    private static String readLine(InputConnection ic) {
        CharSequence selected = ic.getSelectedText(0);
        if (selected != null && selected.length() > 0) return "";
        return Source.line(ic.getTextBeforeCursor(Source.LIMIT + 1, 0));
    }

    private void poll() {
        try {
            if (!enabled || active != this) return;
            InputConnection ic = ime.getCurrentInputConnection();
            if (ic == null || !allowed(ime.getCurrentInputEditorInfo())) {
                // Keep translation mode ON; just wait for an eligible field.
                connection = null;
                source = "";
                result = "";
                return;
            }
            final int generation = revision;
            final InputConnection icRef = ic;
            READS.execute(() -> {
                String next = "";
                try { next = readLine(icRef); } catch (Throwable ignored) { }
                final String line = next;
                main.post(() -> {
                    if (!enabled || active != this || generation != revision) return;
                    if (icRef != ime.getCurrentInputConnection() || !allowed(ime.getCurrentInputEditorInfo())) return;
                    update(icRef, line);
                });
            });
        } finally {
            if (enabled && active == this) main.postDelayed(pollRunnable, 200);
        }
    }

    private void update(InputConnection ic, String next) {
        if (connection != ic || !source.equals(next)) {
            connection = ic;
            source = next;
            result = "";
            int id = ++revision;
            original.setText(next);
            original.setVisibility(next.isEmpty() ? View.GONE : View.VISIBLE);
            preview.setText(next.isEmpty() ? ui("短い単語・文を入力してください", "Type a short phrase") : ui("翻訳中…", "Translating…"));
            if (!next.trim().isEmpty()) main.postDelayed(() -> request(id), 280);
        }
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
        if (m.what == 1 && text != null && !text.isEmpty()) {
            result = text;
            preview.setText(text);
        } else {
            result = "";
            preview.setText(text);
        }
        return true;
    }

    private void apply() {
        try {
            if (!result.isEmpty()) commitResult(result);
        } catch (Throwable ignored) {
            preview.setText(ui("この欄では置換できません", "Cannot replace here"));
        }
    }

    /** Commits translation directly into the input box while keeping translation mode ON. */
    private boolean commitResult(String translation) {
        try {
            InputConnection ic = ime.getCurrentInputConnection();
            if (translation == null || translation.isEmpty() || ic == null || ic != connection
                    || !allowed(ime.getCurrentInputEditorInfo())) return false;
            // Never overwrite text if the user typed something else while translation was running.
            if (!source.equals(readLine(ic))) return false;
            ExtractedTextRequest req = new ExtractedTextRequest();
            req.hintMaxChars = 256;
            ExtractedText e = ic.getExtractedText(req, 0);
            if (e == null || e.selectionStart != e.selectionEnd || e.selectionStart < 0) return false;
            int end = e.startOffset + e.selectionEnd;
            if (end < source.length()) return false;
            ic.beginBatchEdit();
            try {
                ic.finishComposingText();
                if (!ic.setSelection(end - source.length(), end)) return false;
                CharSequence sel = ic.getSelectedText(0);
                if (sel == null || !source.contentEquals(sel)) {
                    ic.setSelection(end, end);
                    return false;
                }
                String committed = Source.replace(source, translation);
                if (!ic.commitText(committed, 1)) {
                    ic.setSelection(end, end);
                    return false;
                }
                // Mark committed text as already processed so poll() does not re-translate it back.
                connection = ic;
                source = committed;
                result = "";
                original.setText(committed);
                original.setVisibility(committed.isEmpty() ? View.GONE : View.VISIBLE);
                preview.setText(translation);
                return true;
            } finally {
                ic.endBatchEdit();
            }
        } catch (Throwable ignored) {
            return false;
        }
    }
}
