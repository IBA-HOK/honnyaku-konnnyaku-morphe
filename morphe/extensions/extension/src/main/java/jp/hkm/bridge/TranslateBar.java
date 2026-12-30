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
import jp.hkm.translator.HkmPalette;
import jp.hkm.translator.HkmPrefs;
import android.view.inputmethod.*;
import android.widget.*;
import java.lang.ref.WeakReference;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import jp.hkm.translator.LanguageSettings;
import jp.hkm.translator.Languages;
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
    private final HkmPalette palette;
    private final BarView bar;
    private DraftPanel panel;
    private boolean manualApplied;
    private enum Phase { OFF, CONNECTING, IDLE, TYPING, TRANSLATING, READY, APPLIED, ERROR }
    private Phase phase = Phase.OFF;

    private void status(Phase next, String message) {
        phase = next;
        preview.setText(message);
        preview.setTextColor(next == Phase.ERROR ? palette.error
            : next == Phase.READY || next == Phase.APPLIED ? palette.accent : palette.muted);
        preview.setAccessibilityLiveRegion(next == Phase.READY || next == Phase.ERROR
            ? View.ACCESSIBILITY_LIVE_REGION_POLITE : View.ACCESSIBILITY_LIVE_REGION_NONE);
    }
    private static String enabledApp;
    private String hint() { return ui("タップで翻訳", "Tap to translate"); }
    private static final String TAG = "HkmBar";

    private static TranslateBar active;
    private static boolean dismissed;
    private static final Executor READS = Executors.newSingleThreadExecutor();

    private final InputMethodService ime;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Messenger replies = new Messenger(new Handler(Looper.getMainLooper(), this::receive));
    private final LinearLayout row;
    private final PopupWindow popup;
    private PopupWindow langPopup;
    private final Switch toggle;
    private final LinearLayout toggleCol;
    private final TextView preview, original, srcBtn, tgtBtn, receiveBtn, undoBtn;
    private boolean enabled, bound;
    private final Runnable pollRunnable = this::poll;
    private final Runnable checkConversation = this::checkConversationEditor;
    private Messenger remote;
    private volatile int revision;
    // READS is shared across bar instances, so the outstanding-read limit must be too.
    private static final AtomicBoolean readPending = new AtomicBoolean();
    private final String editorPackage;
    private final int editorField;
    private final InputConnection initialConnection;
    private final AtomicInteger readEpoch = new AtomicInteger();
    private String source = "", result = "", requestText = "";
    private InputConnection connection;
    // The connection whose text produced the committed anchor/undo history. A new
    // connection ends the session, so text from it must never be remembered.
    private InputConnection historyIn;
    private int historyStart = -1;
    private final EditorDraft editor = new EditorDraft();
    private ReceiveCard receiveCard;
    private String receivedTranslation;
    // Pin controls the UI across keyboard sessions, not the lifetime of copied text.
    private static boolean autoOpenReceive;
    private boolean autoOpenPending;

    static void setReceivePinned(boolean pinned) {
        autoOpenReceive = pinned;
        if (!pinned) pendingPin = null;
    }

    // The popup dies with the IME window. Keep only one field's contents, never its views.
    private static PinnedReceive pendingPin;

    static final class PinnedReceive {
        final WeakReference<Object> owner, connection;
        final int field;
        final String pkg, text, from, to, translation;

        PinnedReceive(Object ime, Object editor, int field, String pkg, String text,
                      String from, String to, String translation) {
            owner = new WeakReference<>(ime);
            connection = new WeakReference<>(editor);
            this.field = field;
            this.pkg = pkg;
            this.text = text;
            this.from = from;
            this.to = to;
            this.translation = translation;
        }

        boolean matches(Object ime, Object editor, int id, String app) {
            return owner.get() == ime && pkg != null && sameReceiveField(field, pkg, id, app,
                editor != null && connection.get() == editor);
        }
    }

    private static void validatePin(InputMethodService ime, EditorInfo info) {
        if (pendingPin != null && (!eligible(ime, info) || !pendingPin.matches(ime,
                ime.getCurrentInputConnection(), info.fieldId, info.packageName))) pendingPin = null;
    }
    private InputConnection receivedIn;
    private String receivedText = "", receivedFrom = Languages.AUTO, receivedTo = "ja";
    private android.content.ClipboardManager receiveClipboard;
    private final android.content.ClipboardManager.OnPrimaryClipChangedListener receiveClipListener =
        this::onReceiveClipChanged;
    private int pickerId;
    private int receiveRevision;
    private static final int ARG_DRAFT = 1, ARG_RECEIVE = 2;

    private static boolean eligible(InputMethodService ime, EditorInfo info) {
        if (info == null || !Source.isSupportedInputType(info.inputType, info.imeOptions)
                || !isUserUnlocked(ime) || HkmPrefs.blocked(ime, info.packageName)) return false;
        int variation = info.inputType & InputType.TYPE_MASK_VARIATION;
        return variation != InputType.TYPE_TEXT_VARIATION_URI || HkmPrefs.allowUrls(ime);
    }

    private boolean allowedHere() {
        EditorInfo info = ime.getCurrentInputEditorInfo();
        return info != null && info.fieldId == editorField
            && java.util.Objects.equals(editorPackage, info.packageName) && eligible(ime, info);
    }

    private boolean startEnabled() {
        if (HkmPrefs.autoEnable(ime, editorPackage)) return true;
        String scope = HkmPrefs.scope(ime);
        if ("field".equals(scope)) return false;
        if ("app".equals(scope)) return enabledApp != null && enabledApp.equals(editorPackage);
        return prefs().getBoolean("enabled", false);
    }

    private void userToggle(boolean checked) {
        String scope = HkmPrefs.scope(ime);
        enabledApp = checked && "app".equals(scope) ? editorPackage : null;
        prefs().edit().putBoolean("enabled", checked && "global".equals(scope)).apply();
        if (checked != enabled) {
            if (checked) start(); else stopDraft();
        }
    }

    /**
     * Hooked into onStartInputView. A new field clears any manual dismissal; a same-editor
     * restart keeps the bar, its dismissal state and any open receive card. Never throws into the IME.
     */
    public static void onStartInput(InputMethodService ime, EditorInfo info, boolean restarting) {
        try {
            if (ime == null) return;
            if (info == null || !java.util.Objects.equals(enabledApp, info.packageName)) enabledApp = null;
            // A restart on the same verified field (or a new connection wrapper
            // for that field) must not throw away a pinned receive card.
            if (active != null && active.ime == ime && eligible(ime, info)
                    && sameReceiveField(active.editorField, active.editorPackage,
                        info.fieldId, info.packageName,
                        active.initialConnection == ime.getCurrentInputConnection())) {
                active.receivedIn = ime.getCurrentInputConnection();
                active.readEpoch.incrementAndGet();
                return;
            }
            if (preserveOnRestart(restarting, active != null && active.ime == ime)) {
                // Same-editor restart: preserve the current bar and card. A new field arrives
                // with restarting=false, which disposes the old card before showing the new bar.
                if (eligible(ime, info) && active.editorField == info.fieldId
                        && active.initialConnection != null && active.initialConnection == ime.getCurrentInputConnection()
                        && java.util.Objects.equals(active.editorPackage, info.packageName)) {
                    active.readEpoch.incrementAndGet();
                    return;
                }
                hide(ime);
                validatePin(ime, info);
                if (eligible(ime, info)) show(ime);
                return;
            }
            if (restarting) {
                // Same-editor restart with no live bar: keep a manual dismissal intact.
                if (!dismissed) show(ime);
                return;
            }
            dismissed = false;
            if (active != null) hide(active.ime);
            // A new field starts a new input session; do not carry a saved card
            // across screens that happen to reuse the same view ID.
            pendingPin = null;
            validatePin(ime, info);
            show(ime);
        } catch (Throwable t) {
            Log.w(TAG, "onStartInput failed", t);
            if (active != null) hide(active.ime);
        }
    }

    /** A same-editor restart keeps state; a new field must dispose the old bar and card. */
    static boolean preserveOnRestart(boolean restarting, boolean sameImeActive) {
        return restarting && sameImeActive;
    }

    /**
     * True when a receive session belongs to this editor. Missing IDs are shared by
     * many web/app views, so it only matches when the connection itself matches.
     */
    static boolean sameReceiveField(int knownFieldId, String knownPackage, int newFieldId,
                                    String newPackage, boolean sameConnection) {
        if (!java.util.Objects.equals(knownPackage, newPackage) || knownFieldId != newFieldId) return false;
        return (knownFieldId != 0 && knownFieldId != View.NO_ID) || sameConnection;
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
            validatePin(ime, ime.getCurrentInputEditorInfo());
            if (!eligible(ime, ime.getCurrentInputEditorInfo())) return;
            active = new TranslateBar(ime);
            active.schedulePopupSync();
            Log.i(TAG, "bar instance created");
            if (active.startEnabled()) active.start();
        } catch (Throwable t) {
            Log.w(TAG, "show failed", t);
            if (active != null) hide(active.ime);
        }
    }

    /** Hooked into onWindowHidden / onFinishInputView. Keeps a pinned card for restoration. */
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

    /** Hooked into onFinishInput: the editor session ended, so discard the saved card. */
    public static void onFinishInput(InputMethodService ime) {
        try {
            if (ime != null) hide(ime);
        } finally {
            pendingPin = null;
        }
    }

    private TranslateBar(InputMethodService ime) {
        this.ime = ime;
        EditorInfo editor = ime.getCurrentInputEditorInfo();
        editorPackage = editor.packageName;
        editorField = editor.fieldId;
        initialConnection = ime.getCurrentInputConnection();
        palette = HkmPalette.of(ime);
        bar = new BarView(ime);
        row = bar.row;
        // ReceiveCard needs measured anchor bounds, not just a popup window token.
        row.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (autoOpenPending && r > l && b > t) row.post(this::restoreReceive);
        });
        toggle = bar.toggle;
        toggleCol = bar.toggleCol;
        original = bar.original;
        preview = bar.preview;
        srcBtn = bar.srcBtn;
        tgtBtn = bar.tgtBtn;
        receiveBtn = bar.receiveBtn;
        undoBtn = bar.undoBtn;
        status(Phase.OFF, hint());
        bar.render(false);
        popup = new PopupWindow(row, ViewGroup.LayoutParams.MATCH_PARENT, bar.heightPx(false), false);
        popup.setFocusable(false);
        popup.setTouchable(true);
        popup.setOutsideTouchable(false);
        popup.setClippingEnabled(false);
        popup.setBackgroundDrawable(new ColorDrawable(palette.bg));

        toggle.setOnCheckedChangeListener((btn, checked) -> {
            if (syncingSwitch) return;
            userToggle(checked);
        });
        toggleCol.setOnClickListener(v -> { if (toggle.isEnabled()) toggle.toggle(); });
        bar.previewArea.setOnClickListener(v -> {
            if (!enabled) userToggle(true);
            else if (phase == Phase.READY) apply();
            else if (phase == Phase.ERROR) { resetDraft(); resumeDraft(); }
        });
        receiveBtn.setOnClickListener(v -> {
            if (receiveCard != null) receiveCard.closeByUser();
            else openReceive(null);
        });
        undoBtn.setOnClickListener(v -> { if (panel == null) undoLastCommit(); });
        bar.more.setOnClickListener(v -> openPanel());
        bar.previewArea.setOnLongClickListener(v -> { openPanel(); return true; });
        bar.settings.setOnClickListener(v -> openSettings());
        bar.close.setOnClickListener(v -> { dismissed = true; setReceivePinned(false); hide(ime); });
        srcBtn.setOnClickListener(v -> showLanguageMenu(true, v));
        tgtBtn.setOnClickListener(v -> showLanguageMenu(false, v));
        refreshLanguageButtons();
        refreshUndoButton();
    }

    private String draftFrom() { return HkmPrefs.source(ime, editorPackage); }
    private String draftTo() { return HkmPrefs.target(ime, editorPackage); }

    /** The manual panel borrows the reply lane. Never compete with it for the editor. */
    private void openPanel() {
        if (panel != null) { panel.dismiss(); return; }
        if (active != this || !allowedHere() || targetPopupY <= 0) return;
        dismissLanguagePicker();
        if (receiveCard != null) receiveCard.dismiss();
        pendingPin = null;
        boolean current = false;
        if (phase == Phase.READY && connection != null && connection == ime.getCurrentInputConnection()) {
            try { current = source.equals(readLine(connection, readEpoch.get(), revision, editor.anchor())); }
            catch (RuntimeException unavailable) { /* read the live selection instead */ }
        }
        String text = current ? original.getText().toString() : "";
        String translated = current ? result : "";
        resetDraft();
        cancelTranslation(TranslationService.MODE_REPLY);
        manualApplied = false;
        panel = new DraftPanel(ime, this::closePanel);
        panel.setGeometryListener(this::requestInsetsRefresh);
        panel.setOnApplied(() -> {
            clearEditHistory();
            manualApplied = true;
        });
        try {
            if (panel.show(row, targetPopupY, text, translated, draftFrom(), draftTo())) {
                requestInsetsRefresh();
                return;
            }
        } catch (RuntimeException ignored) { }
        if (panel != null) { panel.dismiss(); closePanel(); }
        Toast.makeText(ime, ui("プレビューを開けません", "Preview unavailable"), Toast.LENGTH_SHORT).show();
    }

    private void closePanel() {
        if (panel == null) return;
        panel = null;
        requestInsetsRefresh();
        if (active != this || !enabled || !allowedHere()) return;
        if (manualApplied) {
            // Manual selections can span several lines. Do not automatically translate
            // the replacement or its surrounding paragraph on the next poll.
            manualApplied = false;
            connection = ime.getCurrentInputConnection();
            try {
                String line = readLine(connection, readEpoch.get(), revision, null);
                source = line == null ? "" : line;
            } catch (RuntimeException unavailable) { source = ""; }
            status(Phase.APPLIED, ui("反映しました", "Applied"));
        }
        resumeDraft();
    }

    private void refreshLanguageButtons() {
        boolean ja = jaUi();
        srcBtn.setText(shortCode(draftFrom()) + "▾");
        tgtBtn.setText(shortCode(draftTo()) + "▾");
        srcBtn.setContentDescription(ui("翻訳元: ", "From: ", ja) + Languages.displayLabel(draftFrom(), ja));
        tgtBtn.setContentDescription(ui("翻訳先: ", "To: ", ja) + Languages.displayLabel(draftTo(), ja));
    }

    private String shortCode(String code) {
        if (Languages.AUTO.equals(code)) return ui("自動", "Auto");
        if ("ja-easy".equals(code)) return ui("易日", "EZ");
        if ("zh-hans".equals(code)) return ui("簡中", "CN");
        if ("zh-hant".equals(code)) return ui("繁中", "TW");
        return code.toUpperCase(java.util.Locale.ROOT);
    }

    private void showLanguageMenu(final boolean sourceSelector, View anchor) {
        if (panel != null) panel.dismiss();
        String pair = draftFrom() + ":" + draftTo();
        java.util.Set<String> saved = new java.util.TreeSet<>(prefs().getStringSet("pairs", java.util.Collections.emptySet()));
        java.util.ArrayList<String> entries = new java.util.ArrayList<>();
        entries.add("swap");
        entries.add(saved.contains(pair) ? "remove" : "save");
        entries.addAll(saved);
        java.util.Collections.addAll(entries, sourceSelector ? Languages.sourceCodes() : Languages.targetCodes());
        showLanguagePicker(sourceSelector, sourceSelector ? 1 : 2, anchor,
            entries.toArray(new String[0]), sourceSelector ? draftFrom() : draftTo(), code -> {
                if ("swap".equals(code)) {
                    String[] reversed = Languages.receivePair(draftFrom(), draftTo(), ime.getResources().getConfiguration().getLocales().get(0));
                    setPair(reversed[0], reversed[1]);
                } else if ("save".equals(code) || "remove".equals(code)) {
                    if (!saved.remove(pair)) saved.add(pair);
                    prefs().edit().putStringSet("pairs", saved).apply();
                } else if (code.contains(":")) {
                    int i = code.indexOf(':');
                    setPair(code.substring(0, i), code.substring(i + 1));
                } else setPair(sourceSelector ? code : draftFrom(), sourceSelector ? draftTo() : code);
            });
    }

    private String pickerLabel(String code) {
        if ("swap".equals(code)) return ui("⇄ 言語を入れ替え", "⇄ Swap languages");
        if ("save".equals(code)) return ui("☆ ペアを保存", "☆ Save pair");
        if ("remove".equals(code)) return ui("★ ペアを解除", "★ Unsave pair");
        int i = code.indexOf(':');
        if (i > 0) return "★ " + shortCode(code.substring(0, i)) + " → " + shortCode(code.substring(i + 1));
        return Languages.displayLabel(code, jaUi());
    }

    private void setPair(String from, String to) {
        if (!Languages.isSource(from) || !Languages.isTarget(to) || !allowedHere()) return;
        if (from.equals(draftFrom()) && to.equals(draftTo())) return;
        HkmPrefs.savePair(ime, editorPackage, from, to);
        refreshLanguageButtons();
        if (enabled) {
            cancelTranslation(TranslationService.MODE_REPLY);
            resetDraft();
            resumeDraft();
        }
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
            list.setBackgroundColor(palette.bg);
            list.setCacheColorHint(palette.bg);
            list.setFocusable(false);
            list.setItemsCanFocus(false);
            final int rowH = dp(48);
            int selectedIndex = 0;
            for (int i = 0; i < codes.length; i++) {
                if (codes[i].equals(current)) { selectedIndex = i; break; }
            }
            final int initialScroll = tag <= 2 ? 0 : Math.max(0, selectedIndex - 2);
            list.setAdapter(new android.widget.BaseAdapter() {
                @Override public int getCount() { return codes.length; }
                @Override public Object getItem(int position) { return codes[position]; }
                @Override public long getItemId(int position) { return position; }
                @Override public View getView(int position, View convertView, ViewGroup parent) {
                    TextView tv = convertView instanceof TextView ? (TextView) convertView : label("", palette.text);
                    String label = pickerLabel(codes[position]);
                    boolean sel = codes[position].equals(current);
                    tv.setText(sel ? label + " ✓" : label);
                    tv.setTextColor(sel ? palette.accent : palette.text);
                    tv.setTextSize(14);
                    tv.setGravity(Gravity.CENTER_VERTICAL);
                    tv.setBackgroundColor(palette.bg);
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
                // Card header dropdown: open below that button and never over the
                // bottom Pin/Reply action row. If short on space, open above it.
                int anchorBottom = aScreen[1] + anchor.getHeight();
                int actionsTop = receiveCard != null ? receiveCard.actionsTopOnScreen() : 0;
                int lowerBound = actionsTop > aScreen[1] ? actionsTop : rScreen[1];
                int spaceBelowBtn = lowerBound - dp(4) - anchorBottom;
                if (spaceBelowBtn >= rowH * 2) {
                    listH = Math.min(dp(220), spaceBelowBtn);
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
                // While a card is open, never open the bar menu over Gboard keys;
                // open above the bar (over the card body, outside-tap dismisses).
                boolean openBelow = receiveCard != null ? false : (above < dp(140) && below > above);
                listH = Math.min(dp(280), openBelow ? below : above);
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
            // Outside taps dismiss this non-modal menu via ACTION_OUTSIDE while the
            // touch itself still reaches Pin/Reply or the underlying view.
            menu.setOutsideTouchable(true);
            if (Build.VERSION.SDK_INT >= 29) menu.setTouchModal(false);
            menu.setClippingEnabled(false);
            android.graphics.drawable.GradientDrawable menuBg = new android.graphics.drawable.GradientDrawable();
            menuBg.setColor(palette.bg);
            menuBg.setStroke(dp(1), palette.muted);
            menu.setBackgroundDrawable(menuBg);
            menu.setInputMethodMode(PopupWindow.INPUT_METHOD_NOT_NEEDED);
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
        boolean supported = allowedHere();
        boolean safe = decor != null && ime.getWindow().isShowing() && decor.getWindowToken() != null
            && !ime.isFullscreenMode() && supported;
        int kbTop = insets.contentTopInsets;
        if (kbTop <= 0 && !insets.touchableRegion.isEmpty()) kbTop = insets.touchableRegion.getBounds().top;
        int barH = bar.heightPx(enabled);
        int top = kbTop - barH;
        if (!safe || kbTop <= 0 || top < dp(40)) {
            targetPopupY = -1;
            if (!supported && (enabled || receiveCard != null || panel != null)) main.post(() -> { if (active == this && !allowedHere()) hide(ime); });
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
            // lifts its input area above the card as well as above the bar.
            reportTop = includeOverlay(reportTop, card.topInWindow());
        }
        if (panel != null && panel.isShowing()) {
            reportTop = includeOverlay(reportTop, panel.topInWindow());
        }
        insets.contentTopInsets = reportTop;
        insets.visibleTopInsets = insets.visibleTopInsets > 0 ? Math.min(insets.visibleTopInsets, reportTop) : reportTop;
        insets.touchableInsets = InputMethodService.Insets.TOUCHABLE_INSETS_REGION;
        touchRect.set(0, reportTop, decor.getWidth(), kbTop);
        insets.touchableRegion.union(touchRect);
        schedulePopupSync();
    }

    static int includeOverlay(int barTop, int overlayTop) {
        return overlayTop < 0 ? barTop : Math.min(barTop, overlayTop);
    }

    /** Triggers a public layout pass so onComputeInsets reports updated card insets. */
    private void requestInsetsRefresh() {
        try {
            View decor = ime.getWindow() != null ? ime.getWindow().getWindow().getDecorView() : null;
            if (decor != null && decor.getWindowToken() != null) decor.requestLayout();
        } catch (Throwable ignored) { }
    }

    private void schedulePopupSync() {
        main.removeCallbacks(popupSync);
        main.post(popupSync);
    }

    private void syncPopupPosition() {
        try {
            if (active != this) { dismissPopup(); return; }
            if (targetPopupY < 0) {
                View d0 = ime.getWindow() != null ? ime.getWindow().getWindow().getDecorView() : null;
                if (d0 == null || !ime.getWindow().isShowing() || ime.isFullscreenMode() || !allowedHere()) {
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
                int top = kbTop - bar.heightPx(enabled);
                if (kbTop <= 0 || top < dp(40)) { dismissPopup(); return; }
                targetPopupY = top;
            }
            View decor = ime.getWindow().getWindow().getDecorView();
            if (decor == null || decor.getWindowToken() == null || !ime.getWindow().isShowing()) {
                dismissPopup();
                return;
            }
            int width = decor.getWidth() > 0 ? decor.getWidth() : ViewGroup.LayoutParams.MATCH_PARENT;
            int barH = bar.heightPx(enabled);
            if (!popupShowing || !popup.isShowing()) {
                popup.setWidth(width);
                popup.setHeight(barH);
                popup.showAtLocation(decor, Gravity.TOP | Gravity.START, 0, targetPopupY);
                popupShowing = true;
                appliedPopupY = targetPopupY;
                autoOpenPending = autoOpenReceive;
                if (autoOpenPending && row.isLaidOut()) row.post(this::restoreReceive);
                decor.requestLayout();
                if (draftActive()) resumeDraft();
            } else if (targetPopupY != appliedPopupY || width != popup.getWidth() || barH != popup.getHeight()) {
                popup.update(0, targetPopupY, width, barH, true);
                appliedPopupY = targetPopupY;
                decor.requestLayout();
            }
            if (panel != null) panel.reposition(targetPopupY);
            if (receiveCard != null) receiveCard.followAnchor();
        } catch (Throwable t) {
            Log.w(TAG, "syncPopupPosition failed", t);
            dismissPopup();
        }
    }

    private void dismissPopup() {
        popupShowing = false;
        if (active == this && enabled && connection != null) {
            cancelTranslation(TranslationService.MODE_REPLY);
            resetDraft();
            clearEditHistory();
        }
        if (panel != null) panel.dismiss();
        dismissLanguagePicker();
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
        bar.render(on);
        targetPopupY = -1;
        requestInsetsRefresh();
        syncingSwitch = true;
        try { toggle.setChecked(on); } catch (Throwable ignored) { } finally { syncingSwitch = false; }
    }

    private void start() {
        if (!isUserUnlocked(ime)) {
            status(Phase.ERROR, ui("端末のロックを解除してください", "Please unlock the device"));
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
        if (panel != null) panel.dismiss();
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
        status(Phase.OFF, hint());
    }

    /** Turns off typing translation only; an open receive card keeps its own service and text. */
    private void stopDraft() {
        enabled = false;
        if (panel != null) panel.dismiss();
        resetDraft();
        clearEditHistory();
        if (receiveCard != null) cancelTranslation(TranslationService.MODE_REPLY);
        else {
            cancelTranslation(null);
            releaseService();
        }
        syncSwitch(false);
        status(Phase.OFF, hint());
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
        if (receiveCard != null && receivedTranslation == null) requestReceived();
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
        if (active != this || panel != null) return;
        if (!enabled) {
            if (receiveCard == null) releaseService();
            status(Phase.OFF, hint());
        } else if (remote == null) {
            if (ensureService()) {
                status(Phase.CONNECTING, ui("接続中…", "Connecting…"));
            } else {
                enabled = false;
                syncSwitch(false);
                status(Phase.ERROR, ui("翻訳を開始できませんでした", "Could not start translation"));
            }
        } else {
            if (source.isEmpty() && result.isEmpty() && phase != Phase.APPLIED) {
                status(Phase.IDLE, ui("入力して少し待つ • 訳をタップで置換", "Type and pause • Tap to apply"));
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

    private void restoreReceive() {
        if (active != this || !popupShowing || !autoOpenPending || !autoOpenReceive
                || receiveCard != null || panel != null) return;
        autoOpenPending = false;
        validatePin(ime, ime.getCurrentInputEditorInfo());
        PinnedReceive saved = pendingPin;
        // A fresh session opens exactly like tapping Translate received.
        pendingPin = null;
        openReceive(saved);
    }

    private void openReceive(PinnedReceive saved) {
        autoOpenPending = false;
        if (saved == null) pendingPin = null;
        if (active != this || !allowedHere() || !isUserUnlocked(ime)) return;
        if (panel != null) panel.dismiss();
        InputConnection editor = ime.getCurrentInputConnection();
        if (editor == null) return;
        dismissLanguagePicker();
        try {
            ReceiveCard card = new ReceiveCard(ime, row,
                v -> showReceiveLanguageMenu(true, v), v -> showReceiveLanguageMenu(false, v),
                this::closeReceive);
            if (autoOpenReceive) card.restorePin();
            card.setPreAction(this::dismissLanguagePicker);
            card.setActions(() -> {
                setReceivePinned(card.isPinned());
                Toast.makeText(ime, card.isPinned()
                    ? ui("次からキーボードと一緒に受信翻訳を開きます", "Translate received will open with the keyboard")
                    : ui("受信翻訳の自動表示を解除しました", "Automatic opening turned off"), Toast.LENGTH_SHORT).show();
            }, () -> applyClipboardToReceive(false), () -> {
                applyReplyFromCard();
            });
            if (!card.show()) {
                status(Phase.ERROR, ui("受信翻訳を表示する空きがありません", "Not enough room for received translation"));
                return;
            }
            receiveCard = card;
            pendingPin = null;
            card.setGeometryListener(this::requestInsetsRefresh);
            receivedIn = editor;
            LocaleList locales = ime.getResources().getConfiguration().getLocales();
            String[] pair = Languages.receivePair(draftFrom(), draftTo(),
                locales.isEmpty() ? null : locales.get(0));
            receivedFrom = saved == null ? pair[0] : saved.from;
            receivedTo = saved == null ? pair[1] : saved.to;
            refreshConversationControls();
            requestInsetsRefresh();
            if (draftActive()) { main.removeCallbacks(pollRunnable); main.post(pollRunnable); }
            main.postDelayed(checkConversation, 400);
            registerReceiveClipboard();
            if (saved != null) {
                receivedText = saved.text;
                // Catch up with copies made while the keyboard was hidden.
                if (receiveClipboard != null) applyClipboardToReceive(true);
                if (!saved.text.equals(receivedText)) return;
                if (saved.translation != null) renderReceive(saved.translation, true);
                else requestReceived();
                return;
            }
            applyClipboardToReceive(false);
        } catch (Throwable t) {
            Log.w(TAG, "openReceive failed", t);
            if (receiveCard != null) receiveCard.dismiss();
        }
    }

    private void registerReceiveClipboard() {
        unregisterReceiveClipboard();
        if (receiveCard == null || !HkmPrefs.autoClipboard(ime)) return;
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
        if (receiveCard == null || receiveClipboard == null) return;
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
        if (copied != null && copied.length() > TranslationService.RECEIVE_LIMIT) {
            receivedText = "";
            receiveRevision++;
            cancelTranslation(TranslationService.MODE_RECEIVE);
            renderReceive(ui("文が長すぎます。短い範囲をコピーしてください", "Message is too long. Copy a shorter excerpt."), false);
            return;
        }
        String text = copied == null ? "" : copied.toString();
        if (fromListener && text.equals(receivedText)) return;
        receivedText = text;
        if (text.isEmpty()) {
            receiveRevision++;
            cancelTranslation(TranslationService.MODE_RECEIVE);
            renderReceive(ui("メッセージをコピーしてから開いてください", "Copy a message before opening this card"), false);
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
        receivedTranslation = success ? translation : null;
        receiveCard.render(receivedText, translation, success);
    }

    private boolean sameReceiveEditor() {
        if (active != this || receiveCard == null || !allowedHere()) return false;
        InputConnection current = ime.getCurrentInputConnection();
        if (current == null || receivedIn == null) return false;
        if (current == receivedIn) return true;
        EditorInfo info = ime.getCurrentInputEditorInfo();
        if (info == null || !sameReceiveField(editorField, editorPackage, info.fieldId, info.packageName, false)) return false;
        receivedIn = current;
        return true;
    }

    private boolean sameEditor(InputConnection editor) {
        return active == this && editor != null && editor == ime.getCurrentInputConnection()
            && allowedHere();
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
        if (!receiveCard.isPinned()) setReceivePinned(false);
        if (!dismissed && receiveCard.isPinned() && !receivedText.trim().isEmpty()) {
            pendingPin = new PinnedReceive(ime, receivedIn, editorField, editorPackage,
                receivedText, receivedFrom, receivedTo, receivedTranslation);
        } else {
            pendingPin = null;
        }
        receivedTranslation = null;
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
            status(Phase.OFF, hint());
        }
    }

    /** Applies the reply pair from the receive card and makes the effect visible. */
    private void applyReplyFromCard() {
        if (receiveCard == null || !allowedHere()) {
            Toast.makeText(ime, ui("この入力欄では切り替えられません", "Cannot switch in this field"), Toast.LENGTH_SHORT).show();
            return;
        }
        LocaleList locales = ime.getResources().getConfiguration().getLocales();
        java.util.Locale locale = locales.isEmpty() ? java.util.Locale.getDefault() : locales.get(0);
        String[] pair = Languages.replyPair(receivedFrom, receivedTo, draftTo(), locale);
        HkmPrefs.savePair(ime, editorPackage, pair[0], pair[1]);
        refreshLanguageButtons();
        if (!enabled) {
            userToggle(true);
        } else {
            cancelTranslation(TranslationService.MODE_REPLY);
            resetDraft();
            resumeDraft();
        }
        String fromLabel = Languages.displayLabel(pair[0], jaUi());
        String toLabel = Languages.displayLabel(pair[1], jaUi());
        Toast.makeText(ime, ui("返信モード: ", "Reply: ") + fromLabel + " → " + toLabel + " "
            + ui("（入力して訳をタップ）", "(type, then tap translation)"), Toast.LENGTH_LONG).show();
    }

    private void cancelTranslation(String mode) {
        if (remote == null) return;
        Message m = Message.obtain(null, TranslationService.MESSAGE_CANCEL);
        if (mode != null) m.getData().putString(TranslationService.EXTRA_MODE, mode);
        try { remote.send(m); } catch (RemoteException ignored) { }
    }

    private void openSettings() {
        if (!isUserUnlocked(ime)) {
            status(Phase.ERROR, ui("端末のロックを解除してください", "Please unlock the device"));
            return;
        }
        hide(ime);
        pendingPin = null;
        Intent intent = new Intent(ime, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { ime.startActivity(intent); }
        catch (ActivityNotFoundException | SecurityException e) { status(Phase.ERROR, ui("設定を開けません", "Settings unavailable")); }
    }

    private static boolean isUserUnlocked(Context context) {
        UserManager users = context.getSystemService(UserManager.class);
        return users == null || users.isUserUnlocked();
    }

    @Override public void onServiceDisconnected(ComponentName name) {
        if (active != this) return;
        stop();
        pendingPin = null;
        status(Phase.ERROR, ui("切断 • タップで再接続", "Disconnected • Tap to retry"));
    }

    /**
     * Reads the complete line before the cursor, or null when a selection or a stale
     * read makes the line unavailable. When a committed prefix is being tracked it
     * must still start the line; only then may the short suffix limit apply.
     */
    private String readLine(InputConnection ic, int epoch, int generation, String anchor) {
        CharSequence selected = ic.getSelectedText(0);
        if ((selected != null && selected.length() > 0) || !readCurrent(epoch, generation)) return null;
        int max = Source.LIMIT + (anchor == null ? 0 : anchor.length());
        return Source.draftLine(ic.getTextBeforeCursor(max + 1, 0), anchor);
    }

    private void poll() {
        try {
            if (!draftActive()) return;
            InputConnection ic = ime.getCurrentInputConnection();
            if (ic == null || !allowedHere()) {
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
                            if (icRef != ime.getCurrentInputConnection() || !allowedHere()) return;
                            update(icRef, line);
                        });
                    } finally {
                        readPending.set(false);
                    }
                });
            }
        } finally {
            if (draftActive()) main.postDelayed(pollRunnable, HkmPrefs.powerSave(ime) ? 450 : 200);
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
        return active == this && enabled && popupShowing && panel == null && remote != null;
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
                status(Phase.IDLE, ui("長文・選択範囲は詳細から翻訳", "Open details for long text or a selection"));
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
        if (requestText.isEmpty()) {
            status(Phase.IDLE, ui("入力を待っています • 長文は詳細へ", "Type a phrase • Details for long text"));
        } else {
            status(Phase.TYPING, ui("入力中…", "Typing…"));
            main.postDelayed(() -> request(id), HkmPrefs.powerSave(ime) ? 550 : 280);
        }
    }

    private void request(int id) {
        if (!draftActive() || id != revision || connection != ime.getCurrentInputConnection()
                || !allowedHere() || requestText.isEmpty()) return;
        // Snapshot the language pair in the request so a later settings change cannot
        // change the meaning of an already queued translation.
        status(Phase.TRANSLATING, ui("翻訳中…", "Translating…"));
        send(id, requestText, TranslationService.MODE_REPLY,
            draftFrom(), draftTo(), ARG_DRAFT);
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
                || !allowedHere()) return true;
        if (success) {
            result = text;
            status(Phase.READY, text);
        } else {
            result = "";
            status(Phase.ERROR, text);
        }
        return true;
    }

    private void apply() {
        try {
            if (!result.isEmpty() && !commitResult(result)) {
                status(Phase.ERROR, ui("この欄では置換できません", "Cannot replace here"));
            }
        } catch (Throwable ignored) {
            status(Phase.ERROR, ui("この欄では置換できません", "Cannot replace here"));
        }
    }

    /** Commits translation directly into the input box while keeping translation mode ON. */
    private boolean commitResult(String translation) {
        try {
            InputConnection ic = ime.getCurrentInputConnection();
            if (translation == null || translation.isEmpty() || ic == null || ic != connection
                    || !allowedHere()) return false;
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
                status(Phase.APPLIED, translation);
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
                    || !allowedHere()) {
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
                status(Phase.APPLIED, ui("元に戻しました", "Undone"));
            } finally {
                ic.endBatchEdit();
            }
        } catch (Throwable ignored) {
            status(Phase.ERROR, ui("元に戻せません", "Cannot undo"));
        }
    }
}
