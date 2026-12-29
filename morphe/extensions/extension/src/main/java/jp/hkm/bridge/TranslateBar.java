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
import java.util.function.Consumer;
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
    private final LinearLayout toggleCol;
    private final TextView preview, original, srcBtn, tgtBtn, receiveBtn, applyBtn;
    private final WindowManager.LayoutParams lp = new WindowManager.LayoutParams();
    private boolean added, enabled, bound, wantOverlay;
    private final Runnable pollRunnable = this::poll;
    private final Runnable checkConversation = this::checkConversationEditor;
    private int appliedTop = -1, appliedWidth = -1;
    private int overlayTop, overlayWidth, overlayBarH;
    private int tickCount;
    private Messenger remote;
    private int revision;
    private String source = "", result = "";
    private InputConnection connection;
    private ReceiveCard receiveCard;
    private ReceiveCard replyPreview;
    private InputConnection receivedIn, replyIn;
    private String receivedText = "", receivedFrom = Languages.AUTO, ownLanguage, replyTarget;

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
        receiveBtn = action(ui("受信\nを翻訳", "Translate\nreceived"));
        applyBtn = action(ui("訳を\n確認", "Review\nreply"));
        applyBtn.setContentDescription(ui("返信の訳を確認する", "Review translated reply"));
        applyBtn.setVisibility(View.GONE);

        LinearLayout lines = new LinearLayout(ime);
        lines.setOrientation(LinearLayout.VERTICAL);
        lines.setGravity(Gravity.CENTER_VERTICAL);
        lines.addView(original, new LinearLayout.LayoutParams(-1, 0, 1));
        lines.addView(preview, new LinearLayout.LayoutParams(-1, 0, 1));
        toggleCol = new LinearLayout(ime);
        toggleCol.setOrientation(LinearLayout.VERTICAL);
        toggleCol.setGravity(Gravity.CENTER);
        toggleCol.setPadding(dp(6), 0, dp(6), 0);
        toggleCol.addView(lbl, new LinearLayout.LayoutParams(-2, -2));
        toggleCol.addView(toggle, new LinearLayout.LayoutParams(-2, -2));
        lbl.setOnClickListener(v -> { if (toggle.isEnabled()) toggle.toggle(); });
        toggleCol.setOnClickListener(v -> { if (toggle.isEnabled()) toggle.toggle(); });
        row.addView(leftCol, new LinearLayout.LayoutParams(dp(80), -1));
        row.addView(toggleCol, -2, -1);
        row.addView(lines, new LinearLayout.LayoutParams(0, -1, 1));
        row.addView(applyBtn, new LinearLayout.LayoutParams(dp(48), -1));
        row.addView(receiveBtn, new LinearLayout.LayoutParams(dp(64), -1));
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
        preview.setOnClickListener(v -> {
            if (receiveCard != null) return;
            if (replyTarget != null) reviewReply();
            else if (!enabled) start(); else apply();
        });
        applyBtn.setOnClickListener(v -> reviewReply());
        receiveBtn.setOnClickListener(v -> {
            if (receiveCard != null) receiveCard.dismiss();
            else if (replyTarget != null) endReply();
            else openReceive();
        });
        settings.setOnClickListener(v -> openSettings());
        close.setOnClickListener(v -> { dismissed = true; hide(ime); });
        srcBtn.setOnClickListener(v -> { if (receiveCard == null && replyTarget == null) showLanguageMenu(true, v); });
        tgtBtn.setOnClickListener(v -> { if (receiveCard == null && replyTarget == null) showLanguageMenu(false, v); });
        refreshLanguageButtons();
        refreshConversationControls();
    }

    private void refreshLanguageButtons() {
        srcBtn.setText(ui("元:", "Src:") + Languages.displayLabel(LanguageSettings.source(ime), jaUi()) + "▾");
        tgtBtn.setText(ui("先:", "Tgt:") + Languages.displayLabel(LanguageSettings.target(ime), jaUi()) + "▾");
    }

    private void showLanguageMenu(final boolean sourceSelector, View anchor) {
        showLanguagePicker(anchor, sourceSelector ? Languages.sourceCodes() : Languages.targetCodes(),
            sourceSelector ? LanguageSettings.source(ime) : LanguageSettings.target(ime), code -> {
                LanguageSettings.save(ime, sourceSelector ? code : LanguageSettings.source(ime),
                    sourceSelector ? LanguageSettings.target(ime) : code);
                refreshLanguageButtons();
                if (enabled) {
                    resetDraft();
                    resumeDraft();
                }
            });
    }

    private void showLanguagePicker(View anchor, String[] codes, String current, Consumer<String> onSelected) {
        try {
            if (langPopup != null && langPopup.isShowing()) {
                langPopup.dismiss();
                langPopup = null;
                return;
            }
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
            int[] rowScreen = new int[2];
            row.getLocationOnScreen(rowScreen);
            Rect frame = new Rect();
            decor.getWindowVisibleDisplayFrame(frame);
            int below = rowScreen[1] - aScreen[1] - anchor.getHeight();
            int above = aScreen[1] - frame.top - dp(8);
            boolean openBelow = above < dp(140) && below > above;
            int listH = Math.min(dp(250), openBelow ? below : above);
            if (listH < rowH) return;
            int yWin = aScreen[1] - dScreen[1] + dWin[1] + (openBelow ? anchor.getHeight() : -listH);
            int width = Math.min(dp(200), decor.getWidth());
            if (width <= 0) return;
            int xWin = Math.max(0, Math.min(aScreen[0] - dScreen[0], decor.getWidth() - width)) + dWin[0];

            final PopupWindow menu = new PopupWindow(list, width, listH, false);
            menu.setFocusable(false);
            menu.setTouchable(true);
            menu.setOutsideTouchable(true);
            menu.setClippingEnabled(false);
            menu.setBackgroundDrawable(new ColorDrawable(COLOR_BAR));
            menu.setInputMethodMode(PopupWindow.INPUT_METHOD_NEEDED);
            langPopup = menu;

            list.setOnItemClickListener((parent, view, position, id) -> {
                try {
                    menu.dismiss();
                    if (langPopup == menu) langPopup = null;
                    onSelected.accept(codes[position]);
                } catch (Throwable ignored) { }
            });

            menu.showAtLocation(decor, Gravity.TOP | Gravity.LEFT, xWin, yWin);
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

    private TextView action(String text) {
        TextView button = label(text, COLOR_ACCENT);
        button.setSingleLine(false);
        button.setMaxLines(2);
        button.setTextSize(11);
        button.setFocusable(true);
        return button;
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
                if (replyTarget != null) resumeDraft();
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
        boolean wasShowing = popupShowing;
        popupShowing = false;
        if (receiveCard != null) receiveCard.dismiss();
        if (replyTarget != null) {
            if (!sameEditor(replyIn)) endReply();
            else if (wasShowing) {
                resetDraft();
                cancelTranslation();
            }
        }
        try { if (popup.isShowing()) popup.dismiss(); } catch (Throwable ignored) { }
        appliedPopupY = Integer.MIN_VALUE;
    }

    private void dispose() {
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
        resumeDraft();
    }

    private boolean ensureService() {
        if (bound) return true;
        Intent intent = new Intent(ime, TranslationService.class);
        try { bound = ime.bindService(intent, this, Context.BIND_AUTO_CREATE); }
        catch (SecurityException ignored) { bound = false; }
        return bound;
    }

    private void stop() {
        enabled = false;
        ReceiveCard card = receiveCard;
        receiveCard = null;
        if (card != null) card.dismiss();
        dismissLanguagePicker();
        receivedIn = null;
        replyIn = null;
        receivedText = "";
        replyTarget = null;
        ownLanguage = null;
        main.removeCallbacks(checkConversation);
        resetDraft();
        cancelTranslation();
        releaseService();
        syncSwitch(false);
        refreshConversationControls();
        preview.setText(hint());
    }

    private void releaseService() {
        remote = null;
        if (bound) {
            try { ime.unbindService(this); } catch (RuntimeException ignored) { }
        }
        bound = false;
    }

    @Override public void onServiceConnected(ComponentName name, IBinder binder) {
        if (!bound || active != this) return;
        if (name == null || !ime.getPackageName().equals(name.getPackageName())) {
            onServiceDisconnected(name);
            return;
        }
        remote = new Messenger(binder);
        if (receiveCard != null) requestReceived();
        else resumeDraft();
    }

    private void refreshConversationControls() {
        boolean receiving = receiveCard != null;
        boolean replying = replyTarget != null;
        toggle.setEnabled(!receiving && !replying);
        toggleCol.setVisibility(replying ? View.GONE : View.VISIBLE);
        receiveBtn.setText(receiving ? ui("受信を\n閉じる", "Close\nreceived")
            : replying ? ui("返信を\n終了", "Exit\nreply") : ui("受信\nを翻訳", "Translate\nreceived"));
        receiveBtn.setContentDescription(receiving ? ui("受信を閉じる", "Close received translation")
            : replying ? ui("返信を終了", "Exit reply translation") : ui("受信を翻訳", "Translate received text"));
        applyBtn.setVisibility(replying ? View.VISIBLE : View.GONE);
        setApplyAvailable(false);
        if (replying) {
            srcBtn.setText(ui("返信", "Reply"));
            tgtBtn.setText("→ " + Languages.displayLabel(replyTarget, jaUi()));
        } else refreshLanguageButtons();
    }

    private void setApplyAvailable(boolean available) {
        applyBtn.setEnabled(available);
        applyBtn.setAlpha(available ? 1f : 0.5f);
    }

    private void resetDraft() {
        dismissReplyPreview();
        main.removeCallbacks(pollRunnable);
        revision++;
        connection = null;
        source = result = "";
        original.setText("");
        original.setVisibility(View.GONE);
        setApplyAvailable(false);
    }

    private void resumeDraft() {
        if (active != this || receiveCard != null) return;
        if (!enabled && replyTarget == null) {
            releaseService();
            preview.setText(hint());
        } else if (remote == null) {
            if (ensureService()) {
                preview.setText(ui("接続中…", "Connecting…"));
            } else {
                if (replyTarget == null) {
                    enabled = false;
                    syncSwitch(false);
                }
                preview.setText(ui("翻訳を開始できませんでした", "Could not start translation"));
            }
        } else {
            preview.setText(replyTarget != null ? ui("返信を入力", "Type your reply")
                : ui("入力して少し待つ • 訳をタップで置換", "Type and pause • Tap to apply"));
            main.removeCallbacks(pollRunnable);
            poll();
        }
    }

    private void dismissLanguagePicker() {
        PopupWindow menu = langPopup;
        langPopup = null;
        try { if (menu != null) menu.dismiss(); } catch (RuntimeException ignored) { }
    }

    private void openReceive() {
        if (active != this || !allowed(ime.getCurrentInputEditorInfo()) || !isUserUnlocked(ime)) return;
        InputConnection editor = ime.getCurrentInputConnection();
        if (editor == null) return;
        dismissLanguagePicker();
        ReceiveCard card = new ReceiveCard(ime, row, this::pickReceiveSource, v -> chooseReply(), this::closeReceive);
        if (!card.show()) {
            preview.setText(ui("受信翻訳を表示する空きがありません", "Not enough room for received translation"));
            return;
        }
        resetDraft();
        cancelTranslation();
        receiveCard = card;
        receivedIn = editor;
        main.postDelayed(checkConversation, 200);
        receivedFrom = Languages.AUTO;
        LocaleList locales = ime.getResources().getConfiguration().getLocales();
        ownLanguage = Languages.forLocale(locales.isEmpty() ? null : locales.get(0));
        refreshConversationControls();
        preview.setText(ui("受信翻訳を表示中", "Showing received translation"));
        // Read only on this explicit tap. Never coerce content URIs, watch updates, or write the clipboard.
        CharSequence copied = null;
        try {
            android.content.ClipboardManager clipboard = ime.getSystemService(android.content.ClipboardManager.class);
            ClipData clip = clipboard == null ? null : clipboard.getPrimaryClip();
            if (clip != null && clip.getItemCount() > 0) copied = clip.getItemAt(0).getText();
        } catch (RuntimeException ignored) { }
        if (copied == null || copied.length() == 0) {
            renderReceive(ui("メッセージをコピーしてから開いてください", "Copy a message before opening this card"), false);
        } else if (copied.length() > TranslationService.RECEIVE_LIMIT) {
            renderReceive(ui("文が長すぎます。短い範囲をコピーしてください", "Message is too long. Copy a shorter excerpt."), false);
        } else if (copied.toString().trim().isEmpty()) {
            renderReceive(ui("翻訳できるテキストがありません", "No text to translate"), false);
        } else {
            receivedText = copied.toString();
            requestReceived();
        }
    }

    private void requestReceived() {
        if (receiveCard == null || receivedText.isEmpty()) return;
        if (!sameReceiveEditor()) {
            receiveCard.dismiss();
            return;
        }
        renderReceive(ui("翻訳中…", "Translating…"), false);
        if (!ensureService()) {
            renderReceive(ui("翻訳を開始できませんでした", "Could not start translation"), false);
        } else if (remote != null) {
            send(++revision, receivedText, TranslationService.MODE_RECEIVE, receivedFrom, ownLanguage);
        }
    }

    private void renderReceive(String translation, boolean success) {
        if (receiveCard == null) return;
        receiveCard.render(Languages.displayLabel(receivedFrom, jaUi()) + " → " + Languages.displayLabel(ownLanguage, jaUi()),
            receivedText, translation, success, Languages.AUTO.equals(receivedFrom)
                ? ui("返信言語を選ぶ", "Choose reply language")
                : ui(Languages.displayLabel(receivedFrom, true) + "で返信", "Reply in " + Languages.displayLabel(receivedFrom, false)));
    }

    private boolean sameReceiveEditor() {
        return sameEditor(receivedIn);
    }

    private boolean sameEditor(InputConnection editor) {
        return active == this && editor != null && editor == ime.getCurrentInputConnection()
            && allowed(ime.getCurrentInputEditorInfo());
    }

    private void checkConversationEditor() {
        if (receiveCard != null) {
            if (!sameReceiveEditor()) {
                receiveCard.dismiss();
                return;
            }
            receiveCard.followAnchor();
        } else if (replyTarget != null) {
            if (!sameEditor(replyIn)) {
                endReply();
                return;
            }
            if (replyPreview != null) replyPreview.followAnchor();
        } else return;
        if (receiveCard != null || replyTarget != null) main.postDelayed(checkConversation, 200);
    }

    private void pickReceiveSource() {
        if (receiveCard == null || !sameReceiveEditor() || receivedText.isEmpty()) return;
        showLanguagePicker(receiveCard.sourceAnchor(), Languages.sourceCodes(), receivedFrom, code -> {
            if (receiveCard == null || !sameReceiveEditor() || code.equals(receivedFrom)) return;
            receivedFrom = code;
            requestReceived();
        });
    }

    private void chooseReply() {
        if (receiveCard == null || !sameReceiveEditor()) return;
        if (Languages.AUTO.equals(receivedFrom)) {
            showLanguagePicker(row, Languages.targetCodes(), null, this::beginReply);
        } else beginReply(receivedFrom);
    }

    private void beginReply(String language) {
        if (receiveCard == null || !sameReceiveEditor()) return;
        replyTarget = language;
        replyIn = receivedIn;
        receiveCard.dismiss();
    }

    private void closeReceive() {
        if (receiveCard == null) return;
        receiveCard = null;
        dismissLanguagePicker();
        receivedIn = null;
        receivedText = "";
        receivedFrom = Languages.AUTO;
        if (replyTarget == null) {
            ownLanguage = null;
            main.removeCallbacks(checkConversation);
        }
        resetDraft();
        cancelTranslation();
        refreshConversationControls();
        resumeDraft();
    }

    private void endReply() {
        replyTarget = null;
        replyIn = null;
        main.removeCallbacks(checkConversation);
        ownLanguage = null;
        resetDraft();
        cancelTranslation();
        refreshConversationControls();
        resumeDraft();
    }

    private void reviewReply() {
        if (!draftActive() || replyTarget == null || result.isEmpty()) return;
        if (replyPreview != null) {
            dismissReplyPreview();
            return;
        }
        final int draft = revision;
        ReceiveCard card = new ReceiveCard(ime, row, v -> {
            if (replyPreview == null || draft != revision || !draftActive()) return;
            dismissReplyPreview();
            apply();
        }, () -> replyPreview = null);
        card.render(Languages.displayLabel(ownLanguage, jaUi()) + " → " + Languages.displayLabel(replyTarget, jaUi()),
            source, result, true, ui("訳を入力欄に入れる", "Apply translation"));
        if (!card.show()) {
            preview.setText(ui("返信の訳を表示する空きがありません", "Not enough room to review the reply"));
            return;
        }
        replyPreview = card;
    }

    private void dismissReplyPreview() {
        ReceiveCard card = replyPreview;
        replyPreview = null;
        if (card != null) card.dismiss();
    }

    private void cancelTranslation() {
        if (remote == null) return;
        Message m = Message.obtain(null, TranslationService.MESSAGE_CANCEL);
        try { remote.send(m); } catch (RemoteException ignored) { }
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
        if (active != this) return;
        if (receiveCard != null) {
            revision++;
            releaseService();
            renderReceive(ui("切断されました。閉じてからやり直してください", "Disconnected. Close and try again."), false);
        } else {
            stop();
            preview.setText(ui("切断 • タップで再接続", "Disconnected • Tap to retry"));
        }
    }

    private static String readLine(InputConnection ic) {
        CharSequence selected = ic.getSelectedText(0);
        if (selected != null && selected.length() > 0) return "";
        return Source.line(ic.getTextBeforeCursor(Source.LIMIT + 1, 0));
    }

    private void poll() {
        try {
            if (!draftActive()) return;
            InputConnection ic = ime.getCurrentInputConnection();
            if (ic == null || !allowed(ime.getCurrentInputEditorInfo())) {
                // Keep translation mode ON; just wait for an eligible field.
                dismissReplyPreview();
                connection = null;
                source = "";
                result = "";
                setApplyAvailable(false);
                return;
            }
            final int generation = revision;
            final InputConnection icRef = ic;
            READS.execute(() -> {
                String next = "";
                try { next = readLine(icRef); } catch (Throwable ignored) { }
                final String line = next;
                main.post(() -> {
                    if (!draftActive() || generation != revision) return;
                    if (icRef != ime.getCurrentInputConnection() || !allowed(ime.getCurrentInputEditorInfo())) return;
                    update(icRef, line);
                });
            });
        } finally {
            if (draftActive()) main.postDelayed(pollRunnable, 200);
        }
    }

    private boolean draftActive() {
        return active == this && receiveCard == null && remote != null
            && (replyTarget == null ? enabled : popupShowing && sameEditor(replyIn));
    }

    private void update(InputConnection ic, String next) {
        if (connection != ic || !source.equals(next)) {
            dismissReplyPreview();
            connection = ic;
            source = next;
            result = "";
            setApplyAvailable(false);
            int id = ++revision;
            original.setText(next);
            original.setVisibility(next.isEmpty() ? View.GONE : View.VISIBLE);
            preview.setText(next.trim().isEmpty() ? ui("短い単語・文を入力してください", "Type a short phrase") : ui("翻訳中…", "Translating…"));
            if (!next.trim().isEmpty()) main.postDelayed(() -> request(id), 280);
        }
    }

    private void request(int id) {
        if (!draftActive() || id != revision || connection != ime.getCurrentInputConnection()
                || !allowed(ime.getCurrentInputEditorInfo())) return;
        send(id, source.trim(), replyTarget == null ? null : TranslationService.MODE_REPLY, ownLanguage, replyTarget);
    }

    private void send(int id, String text, String mode, String from, String to) {
        Message m = Message.obtain(null, TranslationService.MESSAGE_TRANSLATE, id, 0);
        m.replyTo = replies;
        Bundle data = m.getData();
        data.putString("text", text);
        if (mode != null) {
            data.putString(TranslationService.EXTRA_MODE, mode);
            data.putString(TranslationService.EXTRA_SOURCE, from);
            data.putString(TranslationService.EXTRA_TARGET, to);
        }
        try { remote.send(m); } catch (RemoteException e) { onServiceDisconnected(null); }
    }

    private boolean receive(Message m) {
        if (active != this || m.arg1 != revision || !allowed(ime.getCurrentInputEditorInfo())) return true;
        String text = m.getData().getString("text", "");
        boolean success = m.what == TranslationService.MESSAGE_OK && text != null && !text.isEmpty();
        if (receiveCard != null) {
            if (sameReceiveEditor()) renderReceive(text, success);
            else receiveCard.dismiss();
            return true;
        }
        if (!draftActive() || connection != ime.getCurrentInputConnection()) return true;
        if (success) {
            result = text;
            preview.setText(text);
        } else {
            result = "";
            preview.setText(text);
        }
        setApplyAvailable(success && replyTarget != null);
        return true;
    }

    private void apply() {
        try {
            if (!result.isEmpty() && !commitResult(result)) {
                preview.setText(ui("この欄では置換できません", "Cannot replace here"));
            }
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
                setApplyAvailable(false);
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
