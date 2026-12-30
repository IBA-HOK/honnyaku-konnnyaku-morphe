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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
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
    private final TextView preview, original, srcBtn, tgtBtn, receiveBtn, undoBtn;
    private final WindowManager.LayoutParams lp = new WindowManager.LayoutParams();
    private boolean added, enabled, bound, wantOverlay;
    private final Runnable pollRunnable = this::poll;
    private final Runnable checkConversation = this::checkConversationEditor;
    private int appliedTop = -1, appliedWidth = -1;
    private int overlayTop, overlayWidth, overlayBarH;
    private int tickCount;
    private Messenger remote;
    private volatile int revision;
    // READS is shared across bar instances, so the outstanding-read limit must be too.
    private static final AtomicBoolean readPending = new AtomicBoolean();
    private final String editorPackage;
    private final int editorField;
    private final AtomicInteger readEpoch = new AtomicInteger();
    private String source = "", result = "", requestText = "";
    private InputConnection connection;
    // The connection whose text produced the committed anchor/undo history. A new
    // connection ends the session, so text from it must never be remembered.
    private InputConnection historyIn;
    private int historyStart = -1;
    private final EditorDraft editor = new EditorDraft();
    private ReceiveCard receiveCard;
    private InputConnection receivedIn;
    private String receivedText = "", receivedFrom = Languages.AUTO, receivedTo = "ja";
    private android.content.ClipboardManager receiveClipboard;
    private final android.content.ClipboardManager.OnPrimaryClipChangedListener receiveClipListener =
        this::onReceiveClipChanged;
    private int pickerId;
    private int receiveRevision;
    private static final int ARG_DRAFT = 1, ARG_RECEIVE = 2;

    private static boolean allowed(EditorInfo info) {
        return info != null && Source.isSupportedInputType(info.inputType, info.imeOptions);
    }

    /**
     * Hooked into onStartInputView. A new field clears any manual dismissal; a same-editor
     * restart keeps the bar, its dismissal state and any open receive card. Never throws into the IME.
     */
    public static void onStartInput(InputMethodService ime, EditorInfo info, boolean restarting) {
        try {
            if (ime == null) return;
            if (preserveOnRestart(restarting, active != null && active.ime == ime)) {
                // Same-editor restart: preserve the current bar and card. A new field arrives
                // with restarting=false, which disposes the old card before showing the new bar.
                if (allowed(info) && active.editorField == info.fieldId
                        && java.util.Objects.equals(active.editorPackage, info.packageName)) {
                    active.readEpoch.incrementAndGet();
                    if (active.receiveCard != null) active.receivedIn = ime.getCurrentInputConnection();
                    return;
                }
                hide(ime);
                if (allowed(info)) show(ime);
                return;
            }
            if (restarting) {
                // Same-editor restart with no live bar: keep a manual dismissal intact.
                if (!dismissed) show(ime);
                return;
            }
            dismissed = false;
            if (active != null) hide(active.ime);
            show(ime);
        } catch (Throwable t) {
            Log.w(TAG, "onStartInput failed", t);
            active = null;
        }
    }

    /** A same-editor restart keeps state; a new field must dispose the old bar and card. */
    static boolean preserveOnRestart(boolean restarting, boolean sameImeActive) {
        return restarting && sameImeActive;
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
        EditorInfo editor = ime.getCurrentInputEditorInfo();
        editorPackage = editor.packageName;
        editorField = editor.fieldId;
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
        undoBtn = action(ui("元に戻す", "Undo"));
        undoBtn.setPadding(dp(4), 0, dp(4), 0);
        undoBtn.setVisibility(View.GONE);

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
        row.addView(undoBtn, new LinearLayout.LayoutParams(-2, -1));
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
                if (checked) start(); else stopDraft();
            }
        });
        preview.setOnClickListener(v -> {
            if (!enabled) start(); else apply();
        });
        receiveBtn.setOnClickListener(v -> {
            if (receiveCard != null) receiveCard.dismiss();
            else openReceive();
        });
        undoBtn.setOnClickListener(v -> undoLastCommit());
        settings.setOnClickListener(v -> openSettings());
        close.setOnClickListener(v -> { dismissed = true; hide(ime); });
        srcBtn.setOnClickListener(v -> showLanguageMenu(true, v));
        tgtBtn.setOnClickListener(v -> showLanguageMenu(false, v));
        refreshLanguageButtons();
        refreshUndoButton();
    }

    private void refreshLanguageButtons() {
        boolean ja = jaUi();
        srcBtn.setText(ui("元:", "Src:", ja) + Languages.displayLabel(LanguageSettings.source(ime), ja) + "▾");
        tgtBtn.setText(ui("先:", "Tgt:", ja) + Languages.displayLabel(LanguageSettings.target(ime), ja) + "▾");
    }

    private void showLanguageMenu(final boolean sourceSelector, View anchor) {
        showLanguagePicker(sourceSelector, sourceSelector ? 1 : 2, anchor,
            sourceSelector ? Languages.sourceCodes() : Languages.targetCodes(),
            sourceSelector ? LanguageSettings.source(ime) : LanguageSettings.target(ime), code -> {
                String source = LanguageSettings.source(ime);
                String target = LanguageSettings.target(ime);
                boolean changed = sourceSelector ? !code.equals(source) : !code.equals(target);
                LanguageSettings.save(ime, sourceSelector ? code : source,
                    sourceSelector ? target : code);
                refreshLanguageButtons();
                // Re-selecting the active language must not discard the draft. Only a
                // real language change cancels queued/in-flight work and retries.
                if (changed && enabled) {
                    cancelTranslation(TranslationService.MODE_REPLY);
                    resetDraft();
                    resumeDraft();
                }
            });
    }

    private void clearEditHistory() {
        editor.clear();
        historyIn = null;
        historyStart = -1;
        refreshUndoButton();
    }

    private void refreshUndoButton() {
        if (undoBtn == null) return;
        undoBtn.setVisibility(editor.canUndo() ? View.VISIBLE : View.GONE);
        undoBtn.setText(ui("元に戻す", "Undo"));
        undoBtn.setContentDescription(ui("翻訳を元に戻す", "Undo translation"));
    }

    private void showReceiveLanguageMenu(final boolean sourceSelector, View anchor) {
        if (receiveCard != null) {
            if (!sameReceiveEditor()) {
                receiveCard.dismiss();
                return;
            }
            showLanguagePicker(sourceSelector, sourceSelector ? 3 : 4, anchor,
                sourceSelector ? Languages.sourceCodes() : Languages.targetCodes(),
                sourceSelector ? receivedFrom : receivedTo, code -> {
                    if (receiveCard == null || !sameReceiveEditor()) return;
                    if (sourceSelector) receivedFrom = code; else receivedTo = code;
                    refreshReceiveButtons();
                    if (!receivedText.isEmpty()) requestReceived();
                });
        }
    }

    private void refreshReceiveButtons() {
        if (receiveCard != null) {
            boolean ja = jaUi();
            receiveCard.setLanguages(Languages.displayLabel(receivedFrom, ja),
                Languages.displayLabel(receivedTo, ja));
        }
    }

    private void showLanguagePicker(final boolean sourceSelector, final int tag, View anchor, String[] codes,
                                    String current, Consumer<String> onSelected) {
        try {
            if (langPopup != null && langPopup.isShowing()) {
                dismissLanguagePicker();
                if (tag == pickerId) return; // second tap on the same dropdown closes it
            }
            pickerId = tag;
            ListView list = new ListView(ime);
            list.setDividerHeight(1);
            list.setBackgroundColor(COLOR_BAR);
            list.setCacheColorHint(COLOR_BAR);
            list.setFocusable(false);
            list.setItemsCanFocus(false);
            final int rowH = dp(48);
            int selectedIndex = 0;
            for (int i = 0; i < codes.length; i++) {
                if (codes[i].equals(current)) { selectedIndex = i; break; }
            }
            final int initialScroll = Math.max(0, selectedIndex - 2);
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
            int[] dScreen = new int[2], aScreen = new int[2], rScreen = new int[2], dWin = new int[2];
            decor.getLocationOnScreen(dScreen);
            anchor.getLocationOnScreen(aScreen);
            row.getLocationOnScreen(rScreen);
            decor.getLocationInWindow(dWin);
            Rect frame = new Rect();
            decor.getWindowVisibleDisplayFrame(frame);
            int screenW = frame.width() > 0 ? frame.width()
                : ime.getResources().getDisplayMetrics().widthPixels;
            int screenH = Math.max(frame.bottom > 0 ? frame.bottom : 0,
                ime.getResources().getDisplayMetrics().heightPixels);
            int frameTop = Math.max(0, frame.top);
            int width = Math.min(dp(200), screenW);
            if (width <= 0) return;

            boolean barButton = anchor == srcBtn || anchor == tgtBtn;
            int listH, yScreen, xScreen;
            if (!barButton) {
                // Card header dropdown: open directly below that button, bounded by the bar top.
                int anchorBottom = aScreen[1] + anchor.getHeight();
                int spaceBelowBtn = rScreen[1] - dp(4) - anchorBottom;
                if (spaceBelowBtn >= rowH * 2) {
                    listH = Math.min(dp(240), spaceBelowBtn);
                    yScreen = anchorBottom;
                } else {
                    listH = Math.min(dp(200), aScreen[1] - frameTop - dp(4));
                    yScreen = aScreen[1] - listH;
                }
                xScreen = sourceSelector ? aScreen[0] : aScreen[0] + anchor.getWidth() - width;
            } else {
                int rowBottom = rScreen[1] + row.getHeight();
                int above = rScreen[1] - frameTop - dp(8);
                int below = screenH - rowBottom - dp(8);
                boolean openBelow = receiveCard != null ? below >= rowH * 2 : (above < dp(140) && below > above);
                listH = receiveCard != null && !openBelow
                    ? Math.min(dp(140), above) : Math.min(dp(280), openBelow ? below : above);
                yScreen = openBelow ? rowBottom : rScreen[1] - listH;
                xScreen = aScreen[0];
            }
            if (listH < rowH) return;
            xScreen = Math.max(frame.left, Math.min(xScreen, frame.left + screenW - width));
            int yWin = yScreen - dScreen[1] + dWin[1];
            int xWin = xScreen - dScreen[0] + dWin[0];

            final PopupWindow menu = new PopupWindow(list, width, listH, false);
            menu.setFocusable(false);
            menu.setTouchable(true);
            // Outside taps must not pre-dismiss a non-focusable popup, which would race
            // with the dropdown button's own click and immediately reopen the menu.
            menu.setOutsideTouchable(false);
            if (Build.VERSION.SDK_INT >= 29) menu.setTouchModal(false);
            menu.setClippingEnabled(false);
            android.graphics.drawable.GradientDrawable menuBg = new android.graphics.drawable.GradientDrawable();
            menuBg.setColor(COLOR_BAR);
            menuBg.setStroke(dp(1), COLOR_MUTED);
            menu.setBackgroundDrawable(menuBg);
            menu.setInputMethodMode(PopupWindow.INPUT_METHOD_NEEDED);
            langPopup = menu;
            menu.setOnDismissListener(() -> {
                if (langPopup == menu) langPopup = null;
            });

            list.setOnItemClickListener((parent, view, position, id) -> {
                try {
                    menu.dismiss();
                    if (langPopup == menu) langPopup = null;
                    onSelected.accept(codes[position]);
                } catch (Throwable ignored) { }
            });

            menu.showAtLocation(decor, Gravity.TOP | Gravity.LEFT, xWin, yWin);
            list.setSelection(initialScroll);
            list.post(() -> { if (menu.isShowing()) list.setSelection(initialScroll); });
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
    private String ui(String ja, String en, boolean jaUi) { return jaUi ? ja : en; }

    private int dp(float value) {
        return Math.round(value * ime.getResources().getDisplayMetrics().density);
    }

    private boolean popupShowing, measuringInsets, syncingSwitch;
    private int appliedPopupY = Integer.MIN_VALUE;
    private int targetPopupY = -1;
    private final InputMethodService.Insets tmpInsets = new InputMethodService.Insets();
    private final android.graphics.Rect touchRect = new android.graphics.Rect();
    private final Runnable popupSync = this::syncPopupPosition;

    /** Runs inside onComputeInsets exit: only writes Insets fields, never touches windows. */
    private void extendReportedInsets(InputMethodService.Insets insets) {
        if (measuringInsets) return;
        View decor = ime.getWindow() != null ? ime.getWindow().getWindow().getDecorView() : null;
        EditorInfo info = ime.getCurrentInputEditorInfo();
        boolean supported = allowed(info);
        boolean safe = decor != null && ime.getWindow().isShowing() && decor.getWindowToken() != null
            && !ime.isFullscreenMode() && supported;
        int kbTop = insets.contentTopInsets;
        if (kbTop <= 0 && !insets.touchableRegion.isEmpty()) kbTop = insets.touchableRegion.getBounds().top;
        int barH = dp(48);
        int top = kbTop - barH;
        if (!safe || kbTop <= 0 || top < dp(40)) {
            targetPopupY = -1;
            if (!supported && enabled) stop();
            schedulePopupSync();
            return;
        }
        targetPopupY = top;
        // Keep content, visible and touchable insets consistent so browsers (Chrome)
        // don't compute an extra blank band between layout and touchable insets.
        int reportTop = top;
        ReceiveCard card = receiveCard;
        if (card != null && card.isShowing()) {
            // Report the receive card's top edge as IME content top so the app above
            // lifts its input area above the card as well as above the 48dp bar.
            reportTop = Math.min(reportTop, Math.max(dp(40), card.topInWindow()));
        }
        insets.contentTopInsets = reportTop;
        insets.visibleTopInsets = insets.visibleTopInsets > 0 ? Math.min(insets.visibleTopInsets, reportTop) : reportTop;
        insets.touchableInsets = InputMethodService.Insets.TOUCHABLE_INSETS_REGION;
        touchRect.set(0, reportTop, decor.getWidth(), kbTop);
        insets.touchableRegion.union(touchRect);
        schedulePopupSync();
    }

    /** Triggers a public layout pass so onComputeInsets reports updated card insets. */
    private void requestInsetsRefresh() {
        try {
            View decor = ime.getWindow() != null ? ime.getWindow().getWindow().getDecorView() : null;
            if (decor != null && decor.getWindowToken() != null) decor.requestLayout();
        } catch (Throwable ignored) { }
    }

    private void schedulePopupSync() {
        main.post(popupSync);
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
        popupShowing = false;
        if (receiveCard != null) receiveCard.dismiss();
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
        if (receiveCard != null) receiveCard.dismiss(); // closeReceive() resets receive state
        unregisterReceiveClipboard();
        dismissLanguagePicker();
        receiveRevision++;
        receivedIn = null;
        receivedText = "";
        main.removeCallbacks(checkConversation);
        resetDraft();
        clearEditHistory();
        cancelTranslation(null);
        releaseService();
        syncSwitch(false);
        refreshConversationControls();
        preview.setText(hint());
    }

    /** Turns off typing translation only; an open receive card keeps its own service and text. */
    private void stopDraft() {
        enabled = false;
        resetDraft();
        clearEditHistory();
        if (receiveCard != null) cancelTranslation(TranslationService.MODE_REPLY);
        else {
            cancelTranslation(null);
            releaseService();
        }
        syncSwitch(false);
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
        if (enabled) resumeDraft();
        if (receiveCard != null) requestReceived();
    }

    private void refreshConversationControls() {
        boolean receiving = receiveCard != null;
        boolean ja = jaUi();
        toggle.setEnabled(true);
        toggleCol.setVisibility(View.VISIBLE);
        receiveBtn.setText(receiving ? ui("受信を\n閉じる", "Close\nreceived", ja)
            : ui("受信\nを翻訳", "Translate\nreceived", ja));
        receiveBtn.setContentDescription(receiving ? ui("受信を閉じる", "Close received translation", ja)
            : ui("受信を翻訳", "Translate received text", ja));
        refreshLanguageButtons();
        refreshReceiveButtons();
        refreshUndoButton();
    }

    private void resetDraft() {
        main.removeCallbacks(pollRunnable);
        readEpoch.incrementAndGet();
        revision++;
        connection = null;
        source = result = requestText = "";
        original.setText("");
        original.setVisibility(View.GONE);
    }

    private void resumeDraft() {
        if (active != this) return;
        if (!enabled) {
            if (receiveCard == null) releaseService();
            preview.setText(hint());
        } else if (remote == null) {
            if (ensureService()) {
                preview.setText(ui("接続中…", "Connecting…"));
            } else {
                enabled = false;
                syncSwitch(false);
                preview.setText(ui("翻訳を開始できませんでした", "Could not start translation"));
            }
        } else {
            if (source.isEmpty() && result.isEmpty()) {
                preview.setText(ui("入力して少し待つ • 訳をタップで置換", "Type and pause • Tap to apply"));
            }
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
        try {
            ReceiveCard card = new ReceiveCard(ime, row,
                v -> showReceiveLanguageMenu(true, v), v -> showReceiveLanguageMenu(false, v),
                this::closeReceive);
            if (!card.show()) {
                preview.setText(ui("受信翻訳を表示する空きがありません", "Not enough room for received translation"));
                return;
            }
            receiveCard = card;
            card.setGeometryListener(this::requestInsetsRefresh);
            receivedIn = editor;
            LocaleList locales = ime.getResources().getConfiguration().getLocales();
            String[] pair = Languages.receivePair(LanguageSettings.source(ime), LanguageSettings.target(ime),
                locales.isEmpty() ? null : locales.get(0));
            receivedFrom = pair[0];
            receivedTo = pair[1];
            refreshConversationControls();
            requestInsetsRefresh();
            if (enabled && draftActive() && !main.hasCallbacks(pollRunnable)) main.post(pollRunnable);
            main.postDelayed(checkConversation, 400);
            // Watch clipboard only while this receive card is open. Never write it or coerce URIs.
            registerReceiveClipboard();
            applyClipboardToReceive(false);
        } catch (Throwable t) {
            if (receiveCard != null) receiveCard.dismiss();
        }
    }

    private void registerReceiveClipboard() {
        unregisterReceiveClipboard();
        try {
            receiveClipboard = ime.getSystemService(android.content.ClipboardManager.class);
            if (receiveClipboard != null) {
                receiveClipboard.addPrimaryClipChangedListener(receiveClipListener);
            }
        } catch (RuntimeException ignored) {
            receiveClipboard = null;
        }
    }

    private void unregisterReceiveClipboard() {
        if (receiveClipboard != null) {
            try { receiveClipboard.removePrimaryClipChangedListener(receiveClipListener); }
            catch (RuntimeException ignored) { }
            receiveClipboard = null;
        }
    }

    private void onReceiveClipChanged() {
        if (receiveCard == null) return;
        applyClipboardToReceive(true);
    }

    private void applyClipboardToReceive(boolean fromListener) {
        if (receiveCard == null || !isUserUnlocked(ime)) return;
        if (!sameReceiveEditor()) {
            receiveCard.dismiss();
            return;
        }
        CharSequence copied = null;
        try {
            android.content.ClipboardManager clipboard = receiveClipboard != null ? receiveClipboard
                : ime.getSystemService(android.content.ClipboardManager.class);
            ClipData clip = clipboard == null ? null : clipboard.getPrimaryClip();
            if (clip != null && clip.getItemCount() > 0) copied = clip.getItemAt(0).getText();
        } catch (RuntimeException ignored) { }
        String text = copied == null ? "" : copied.toString();
        if (fromListener && text.equals(receivedText)) return;
        receivedText = text;
        if (text.isEmpty()) {
            receiveRevision++;
            cancelTranslation(TranslationService.MODE_RECEIVE);
            renderReceive(ui("メッセージをコピーしてから開いてください", "Copy a message before opening this card"), false);
        } else if (text.length() > TranslationService.RECEIVE_LIMIT) {
            receiveRevision++;
            cancelTranslation(TranslationService.MODE_RECEIVE);
            renderReceive(ui("文が長すぎます。短い範囲をコピーしてください", "Message is too long. Copy a shorter excerpt."), false);
        } else if (text.trim().isEmpty()) {
            receiveRevision++;
            cancelTranslation(TranslationService.MODE_RECEIVE);
            renderReceive(ui("翻訳できるテキストがありません", "No text to translate"), false);
        } else {
            requestReceived();
        }
    }

    private void requestReceived() {
        if (receiveCard == null || receivedText.trim().isEmpty()
                || receivedText.length() > TranslationService.RECEIVE_LIMIT) return;
        if (!sameReceiveEditor()) {
            receiveCard.dismiss();
            return;
        }
        renderReceive(ui("翻訳中…", "Translating…"), false);
        if (!ensureService()) {
            renderReceive(ui("翻訳を開始できませんでした", "Could not start translation"), false);
        } else if (remote != null) {
            send(++receiveRevision, receivedText, TranslationService.MODE_RECEIVE, receivedFrom, receivedTo, ARG_RECEIVE);
        }
    }

    private void renderReceive(String translation, boolean success) {
        if (receiveCard == null) return;
        receiveCard.render(receivedText, translation, success);
    }

    private boolean sameReceiveEditor() {
        return sameEditor(receivedIn);
    }

    private boolean sameEditor(InputConnection editor) {
        return active == this && editor != null && editor == ime.getCurrentInputConnection()
            && allowed(ime.getCurrentInputEditorInfo());
    }

    private void checkConversationEditor() {
        if (receiveCard == null) return;
        if (!sameReceiveEditor()) {
            receiveCard.dismiss();
            return;
        }
        receiveCard.followAnchor();
        // Only explicit buttons (× or Close received) dismiss a received translation,
        // and changing input fields also dismisses it so text never leaks across fields.
        main.postDelayed(checkConversation, 400);
    }

    private void closeReceive() {
        if (receiveCard == null) return;
        receiveCard = null;
        unregisterReceiveClipboard();
        receiveRevision++;
        dismissLanguagePicker();
        receivedIn = null;
        receivedText = "";
        main.removeCallbacks(checkConversation);
        cancelTranslation(TranslationService.MODE_RECEIVE);
        refreshConversationControls();
        requestInsetsRefresh();
        if (draftActive()) {
            main.removeCallbacks(pollRunnable);
            main.post(pollRunnable);
        } else if (!enabled) {
            releaseService();
            preview.setText(hint());
        }
    }

    private void cancelTranslation(String mode) {
        if (remote == null) return;
        Message m = Message.obtain(null, TranslationService.MESSAGE_CANCEL);
        if (mode != null) m.getData().putString(TranslationService.EXTRA_MODE, mode);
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
        stop();
        preview.setText(ui("切断 • タップで再接続", "Disconnected • Tap to retry"));
    }

    /**
     * Reads the complete line before the cursor, or null when a selection or a stale
     * read makes the line unavailable. When a committed prefix is being tracked it
     * must still start the line; only then may the short suffix limit apply.
     */
    private String readLine(InputConnection ic, int epoch, int generation, String anchor) {
        CharSequence selected = ic.getSelectedText(0);
        if ((selected != null && selected.length() > 0) || !readCurrent(epoch, generation)) return null;
        if (anchor != null && !anchor.isEmpty()) {
            int max = anchor.length() + Source.LIMIT;
            String line = Source.lineWithin(ic.getTextBeforeCursor(max + 1, 0), max);
            if (line != null && line.startsWith(anchor)) return line;
            // The prefix was edited or the line is too long to verify. Fall back to the
            // normal limit; update() drops the now-invalid anchor.
        }
        return Source.line(ic.getTextBeforeCursor(Source.LIMIT + 1, 0));
    }

    private void poll() {
        try {
            if (!draftActive()) return;
            InputConnection ic = ime.getCurrentInputConnection();
            if (ic == null || !allowed(ime.getCurrentInputEditorInfo())) {
                // Keep translation mode ON; just wait for an eligible field.
                if (historyIn != null) clearEditHistory();
                connection = null;
                source = "";
                result = "";
                requestText = "";
                return;
            }
            if (historyIn != null && historyIn != ic) {
                // A different field/connection means the remembered text belongs to a
                // session that ended. Never carry it into this editor.
                clearEditHistory();
                resetDraft();
            }
            final int generation = revision;
            final int epoch = readEpoch.get();
            final String anchor = editor.anchor();
            final InputConnection icRef = ic;
            // At most one read may be queued or running. Polls that arrive while a read is
            // outstanding are dropped instead of growing an unbounded work queue.
            if (readPending.compareAndSet(false, true)) {
                READS.execute(() -> {
                    try {
                        // A queued read must not touch the editor after stop/restart/supersession.
                        if (!readCurrent(epoch, generation)) return;
                        String next = null;
                        try { next = readLine(icRef, epoch, generation, anchor); } catch (Throwable ignored) { }
                        final String line = next;
                        main.post(() -> {
                            if (!draftActive() || !readCurrent(epoch, generation)) return;
                            if (icRef != ime.getCurrentInputConnection() || !allowed(ime.getCurrentInputEditorInfo())) return;
                            update(icRef, line);
                        });
                    } finally {
                        readPending.set(false);
                    }
                });
            }
        } finally {
            if (draftActive()) main.postDelayed(pollRunnable, 200);
        }
    }

    /** True while a read belongs to the live draft and no stop/restart/commit superseded it. */
    private boolean readCurrent(int epoch, int generation) {
        return readIsCurrent(epoch, generation, readEpoch.get(), revision);
    }

    static boolean readIsCurrent(int epoch, int generation, int currentEpoch, int currentRevision) {
        return epoch == currentEpoch && generation == currentRevision;
    }

    private boolean draftActive() {
        return active == this && enabled && remote != null;
    }

    private void update(InputConnection ic, String next) {
        if (next == null) {
            // A selection (or an unavailable read) pauses the draft. Drop the pending
            // preview/reply but keep the committed anchor for when the selection clears.
            if (connection != ic || !source.isEmpty() || !result.isEmpty() || !requestText.isEmpty()) {
                connection = ic;
                source = result = requestText = "";
                revision++;
                original.setText("");
                original.setVisibility(View.GONE);
                preview.setText(ui("短い単語・文を入力してください", "Type a short phrase"));
            }
            return;
        }
        if (editor.hasAnchor() && editor.suffix(next) == null) {
            // Normal editing changed the committed prefix. The field no longer matches
            // what was written, so history cannot be verified or undone safely.
            clearEditHistory();
        }
        if (connection == ic && source.equals(next)) return;
        connection = ic;
        source = next;
        result = "";
        boolean anchored = editor.hasAnchor();
        String active = anchored ? editor.suffix(next) : next;
        if (active == null) active = "";
        requestText = active.trim();
        int id = ++revision;
        original.setText(active);
        original.setVisibility(requestText.isEmpty() ? View.GONE : View.VISIBLE);
        preview.setText(requestText.isEmpty()
            ? ui("短い単語・文を入力してください", "Type a short phrase")
            : ui("翻訳中…", "Translating…"));
        if (!requestText.isEmpty()) main.postDelayed(() -> request(id), 280);
    }

    private void request(int id) {
        if (!draftActive() || id != revision || connection != ime.getCurrentInputConnection()
                || !allowed(ime.getCurrentInputEditorInfo()) || requestText.isEmpty()) return;
        // Snapshot the language pair in the request so a later settings change cannot
        // change the meaning of an already queued translation.
        send(id, requestText, TranslationService.MODE_REPLY,
            LanguageSettings.source(ime), LanguageSettings.target(ime), ARG_DRAFT);
    }

    private void send(int id, String text, String mode, String from, String to, int lane) {
        Message m = Message.obtain(null, TranslationService.MESSAGE_TRANSLATE, id, lane);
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
        if (active != this) return true;
        String text = m.getData().getString("text", "");
        boolean success = m.what == TranslationService.MESSAGE_OK && text != null && !text.isEmpty();
        if (m.arg2 == ARG_RECEIVE) {
            if (receiveCard == null || m.arg1 != receiveRevision) return true;
            if (!sameReceiveEditor()) receiveCard.dismiss();
            else renderReceive(text, success);
            return true;
        }
        if (!draftActive() || m.arg1 != revision || connection != ime.getCurrentInputConnection()
                || !allowed(ime.getCurrentInputEditorInfo())) return true;
        if (success) {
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
            String anchor = editor.anchor();
            if (anchor != null && historyIn != ic) {
                clearEditHistory();
                anchor = null;
            }
            if (anchor != null && !source.startsWith(anchor)) {
                clearEditHistory();
                anchor = null;
            }
            boolean suffixMode = anchor != null && !anchor.isEmpty();
            String target = suffixMode ? source.substring(anchor.length()) : source;
            if (target.isEmpty() || target.length() > Source.LIMIT) return false;
            // Never overwrite text if the user typed something else while translation was running.
            if (!source.equals(readLine(ic, readEpoch.get(), revision, anchor))) return false;
            // Remember the committed line only when the cursor is at the end of the
            // line; a mid-line replacement leaves untracked text on both sides.
            boolean lineEnd = atLineEnd(ic);
            ExtractedTextRequest req = new ExtractedTextRequest();
            req.hintMaxChars = 256;
            ExtractedText e = ic.getExtractedText(req, 0);
            if (e == null || e.selectionStart != e.selectionEnd || e.selectionStart < 0) return false;
            int end = e.startOffset + e.selectionEnd;
            if (end < source.length()) return false;
            if (suffixMode && end - source.length() != historyStart) {
                clearEditHistory();
                resetDraft();
                resumeDraft();
                return false;
            }
            ic.beginBatchEdit();
            try {
                ic.finishComposingText();
                if (!ic.setSelection(end - target.length(), end)) return false;
                CharSequence sel = ic.getSelectedText(0);
                if (sel == null || !target.contentEquals(sel)) {
                    ic.setSelection(end, end);
                    return false;
                }
                String replacement = Source.replace(target, translation);
                if (!ic.commitText(replacement, 1)) {
                    ic.setSelection(end, end);
                    return false;
                }
                // Mark committed text as already processed so poll() does not re-translate it back.
                connection = ic;
                source = suffixMode ? anchor + replacement : replacement;
                result = "";
                requestText = "";
                // Invalidate queued reads, delayed requests and in-flight replies from before
                // the commit so the committed text is never replaced or re-translated.
                readEpoch.incrementAndGet();
                revision++;
                if (lineEnd) {
                    if (!suffixMode) historyStart = end - target.length();
                    if (suffixMode) editor.commitSuffix(target, replacement);
                    else editor.commitWhole(target, replacement);
                    historyIn = editor.canUndo() ? ic : null;
                } else {
                    clearEditHistory();
                }
                refreshUndoButton();
                original.setText(source);
                original.setVisibility(source.isEmpty() ? View.GONE : View.VISIBLE);
                preview.setText(translation);
                return true;
            } finally {
                ic.endBatchEdit();
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean atLineEnd(InputConnection ic) {
        try {
            CharSequence after = ic.getTextAfterCursor(1, 0);
            return after != null && (after.length() == 0
                || after.charAt(0) == '\n' || after.charAt(0) == '\r');
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Undoes the newest commit only after verifying the same cursor, line end and
     * selected text that the commit would have written. Text typed after the anchor
     * is preserved. Any mismatch leaves the editor untouched.
     */
    private void undoLastCommit() {
        try {
            if (!editor.canUndo()) {
                refreshUndoButton();
                return;
            }
            InputConnection ic = ime.getCurrentInputConnection();
            if (ic == null || ic != connection || ic != historyIn
                    || !allowed(ime.getCurrentInputEditorInfo())) {
                refreshUndoButton();
                return;
            }
            String anchor = editor.anchor();
            if (anchor == null || anchor.isEmpty()) return;
            String line = readLine(ic, readEpoch.get(), revision, anchor);
            if (line == null) return; // selection in progress: keep the history
            if (!line.startsWith(anchor)) {
                clearEditHistory();
                return;
            }
            if (!atLineEnd(ic)) return;
            String restored = editor.undoLine(line);
            if (restored == null) return;

            ExtractedTextRequest req = new ExtractedTextRequest();
            req.hintMaxChars = 256;
            ExtractedText e = ic.getExtractedText(req, 0);
            if (e == null || e.selectionStart != e.selectionEnd || e.selectionStart < 0) return;
            int end = e.startOffset + e.selectionEnd;
            if (end < line.length() || end - line.length() != historyStart) {
                clearEditHistory();
                resetDraft();
                resumeDraft();
                return;
            }
            ic.beginBatchEdit();
            try {
                ic.finishComposingText();
                if (!ic.setSelection(end - line.length(), end)) return;
                CharSequence sel = ic.getSelectedText(0);
                if (sel == null || !line.contentEquals(sel)) {
                    ic.setSelection(end, end);
                    return;
                }
                if (!ic.commitText(restored, 1)) {
                    ic.setSelection(end, end);
                    return;
                }
                editor.completeUndo();
                historyIn = editor.hasAnchor() ? ic : null;
                connection = ic;
                source = restored;
                result = "";
                requestText = "";
                readEpoch.incrementAndGet();
                revision++;
                refreshUndoButton();
                original.setText(restored);
                original.setVisibility(restored.isEmpty() ? View.GONE : View.VISIBLE);
                preview.setText(ui("元に戻しました", "Undone"));
            } finally {
                ic.endBatchEdit();
            }
        } catch (Throwable ignored) {
            preview.setText(ui("元に戻せません", "Cannot undo"));
        }
    }
}
