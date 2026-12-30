package jp.hkm.bridge;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.inputmethodservice.InputMethodService;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.LocaleList;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.ExtractedText;
import android.view.inputmethod.ExtractedTextRequest;
import android.view.inputmethod.InputConnection;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.Objects;
import jp.hkm.translator.HkmPalette;
import jp.hkm.translator.LanguageSettings;
import jp.hkm.translator.Languages;
import jp.hkm.translator.TranslationService;

/**
 * Full translation preview and actions panel displayed above the HKM bar.
 *
 * <p>The bar's two-line preview is intentionally small. This non-focusable
 * {@link PopupWindow} shows the complete original and translation in a
 * scrollable surface, and offers explicit actions for the cases the normal
 * draft lane skips: translating selected text, translating a line longer than
 * 96 UTF-16 units, and reverse-translating the result for confirmation.
 *
 * <p>The panel owns a separate {@link ServiceConnection}. It sends
 * {@link TranslationService#MODE_REPLY} requests one chunk at a time and waits
 * for each reply before sending the next; the bar-side draft lane is expected
 * to be paused while the panel is open. Text is split by the pure
 * {@link DraftChunks} helper and joined with the original separators restored.
 * Nothing typed or translated here is logged, written to preferences, or
 * persisted in the view hierarchy.
 *
 * <p>Applying is explicit and verified: the live connection and editor field
 * must still be the ones captured when the panel opened, the selection or line
 * text must still match what was translated, and for a selection the original
 * selection offsets must be unchanged. Reverse translation is only a
 * confirmation view; applying always writes the forward translated result.
 */
final class DraftPanel implements ServiceConnection {
    private static final String TAG = "HkmDraftPanel";

    private static final int MIN_PANEL_HEIGHT_DP = 140;
    private static final int MAX_PANEL_HEIGHT_DP = 340;
    private static final int TOP_GAP_DP = 8;
    /** Upper bound for text read from the editor on the user's explicit request. */
    static final int MAX_SOURCE = 4096;

    private static final int KIND_NONE = 0;
    private static final int KIND_FORWARD = 1;
    private static final int KIND_REVERSE = 2;

    private final InputMethodService ime;
    private final Runnable onDismiss;
    private Runnable onApplied;
    private Runnable geometryListener;
    private final HkmPalette palette;

    private final PopupWindow popup;
    private final LinearLayout root;
    private final LinearLayout header;
    private final TextView titleView;
    private final TextView closeBtn;
    private final ScrollView scroll;
    private final LinearLayout body;
    private final TextView originalCaption;
    private final TextView originalView;
    private final TextView translationCaption;
    private final TextView translationView;
    private final TextView reverseCaption;
    private final TextView reverseView;
    private final TextView statusView;
    private final LinearLayout actions;
    private final TextView translateBtn;
    private final TextView reverseBtn;
    private final TextView applyBtn;
    private final TextView cancelBtn;

    private boolean visible;
    private boolean closeNotified;
    private int generation;
    private boolean layoutKnown;
    private int layoutX;
    private int layoutWidth;
    private int layoutBarTopWin;
    private int layoutMaxHeight;
    private int layoutHeight;
    private View anchor;
    private View watchedDecor;
    private View watchedAnchor;
    private final int[] dScreen = new int[2];
    private final int[] aScreen = new int[2];
    private final int[] dWin = new int[2];
    private final Rect visibleFrame = new Rect();

    // Editor field captured when the panel opened. Applying requires all of
    // these to still match the live connection and editor.
    private InputConnection connection;
    private String fieldPackage;
    private int fieldId;

    private String original = "";
    private String translation = "";
    private String reverseTranslation = "";
    private String from = Languages.AUTO;
    private String to = Languages.DEFAULT_TARGET;
    private boolean selectionMode;
    private int openSelectionStart = -1;
    private int openSelectionEnd = -1;
    private int openCursor = -1;
    private String statusText = "";
    private boolean statusError;

    private boolean bound;
    private Messenger remote;
    private final Messenger replies =
        new Messenger(new Handler(Looper.getMainLooper(), this::receive));

    private boolean busy;
    private int busyKind = KIND_NONE;
    private DraftChunks.Plan requestPlan;
    private String[] requestResults;
    private int requestIndex;
    private String requestFrom = "";
    private String requestTo = "";
    private int waitingId = -1;
    private int nextMessageId;
    private String livePartial = "";

    private final View.OnAttachStateChangeListener detachWatcher =
        new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) { }

            @Override public void onViewDetachedFromWindow(View v) {
                // The bar or IME window went away. Dismiss through the normal
                // path so the owner is told exactly once.
                dismiss();
            }
        };

    DraftPanel(InputMethodService ime, Runnable onDismiss) {
        this.ime = ime;
        this.onDismiss = onDismiss;
        this.palette = HkmPalette.of(ime);

        root = new LinearLayout(ime);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(palette.bg);
        root.setPadding(dp(12), dp(6), dp(12), dp(8));
        root.setSaveEnabled(false);
        root.setFocusable(false);
        root.setFocusableInTouchMode(false);
        root.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);

        header = new LinearLayout(ime);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setSaveEnabled(false);

        titleView = plainText();
        titleView.setTextSize(12);
        titleView.setTextColor(palette.text);
        titleView.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        header.addView(titleView, new LinearLayout.LayoutParams(
            0, dp(28), 1f));

        closeBtn = actionButton("×", palette.error, palette.error);
        closeBtn.setTextSize(17);
        closeBtn.setContentDescription(ui("閉じる", "Close"));
        closeBtn.setOnClickListener(v -> dismiss());
        header.addView(closeBtn, new LinearLayout.LayoutParams(dp(32), dp(28)));

        originalCaption = caption();
        originalView = contentText(palette.text, 13);
        translationCaption = caption();
        translationView = contentText(palette.accent, 15);
        reverseCaption = caption();
        reverseView = contentText(palette.text, 13);
        statusView = plainText();
        statusView.setTextSize(11);
        statusView.setTextColor(palette.muted);
        statusView.setGravity(Gravity.START);
        statusView.setSingleLine(false);
        statusView.setEllipsize(null);
        statusView.setHorizontallyScrolling(false);
        statusView.setFocusable(false);
        statusView.setFocusableInTouchMode(false);
        statusView.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        statusView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);

        translationView.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        reverseView.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);

        body = new LinearLayout(ime);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(2), dp(2), dp(2), dp(2));
        body.setSaveEnabled(false);
        body.addView(originalCaption, matchWrap());
        body.addView(originalView, matchWrap());
        body.addView(translationCaption, matchWrap());
        body.addView(translationView, matchWrap());
        body.addView(reverseCaption, matchWrap());
        body.addView(reverseView, matchWrap());

        scroll = new ScrollView(ime);
        scroll.setFillViewport(false);
        scroll.setVerticalScrollBarEnabled(true);
        scroll.setSaveEnabled(false);
        scroll.setFocusable(false);
        scroll.setFocusableInTouchMode(false);
        scroll.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        scroll.addView(body, new ScrollView.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        actions = new LinearLayout(ime);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setPadding(0, dp(4), 0, 0);
        actions.setSaveEnabled(false);

        translateBtn = actionButton(ui("翻訳", "Translate"), palette.accent, palette.accent);
        reverseBtn = actionButton(ui("逆翻訳", "Reverse"), palette.accent, palette.accent);
        applyBtn = actionButton(ui("反映", "Apply"), palette.accent, palette.accent);
        cancelBtn = actionButton(ui("中止", "Cancel"), palette.error, palette.error);
        translateBtn.setOnClickListener(v -> translateExplicit());
        reverseBtn.setOnClickListener(v -> reverseForConfirmation());
        applyBtn.setOnClickListener(v -> applyTranslation());
        cancelBtn.setOnClickListener(v -> cancelOperation());
        actions.addView(translateBtn, actionParams());
        actions.addView(reverseBtn, actionParams());
        actions.addView(applyBtn, actionParams());
        actions.addView(cancelBtn, actionParams());

        root.addView(header, matchWrap());
        root.addView(scroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(statusView, matchWrap());
        root.addView(actions, matchWrap());

        popup = new PopupWindow(root, ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT, false);
        popup.setFocusable(false);
        popup.setTouchable(true);
        popup.setOutsideTouchable(false);
        if (Build.VERSION.SDK_INT >= 29) popup.setTouchModal(false);
        popup.setClippingEnabled(false);
        popup.setInputMethodMode(PopupWindow.INPUT_METHOD_NEEDED);
        popup.setBackgroundDrawable(new ColorDrawable(palette.bg));

        render();
    }

    /**
     * Shows the panel directly above the bar.
     *
     * <p>When both preview strings are non-empty they are displayed as the
     * complete preview. When there is no preview text the panel reads the
     * current selection, else the current line, but never translates it until
     * the user presses the explicit Translate button. Text over
     * {@link #MAX_SOURCE} opens an informative refusal state instead of being
     * truncated.
     *
     * @param anchor the bar row the panel should cover horizontally
     * @param barTopWin top edge of the bar in the IME window's coordinates
     * @return false when the window or anchor is unusable, there is no text, or
     * there is not enough room above the bar. A failed show never invokes the
     * dismiss callback.
     */
    public boolean show(View anchor, int barTopWin, String original,
                        String translation, String from, String to) {
        try {
            if (visible && popup.isShowing()) return true;
            if (popup.isShowing()) {
                generation++;
                try { popup.dismiss(); } catch (Throwable ignored) { }
            }
            if (visible) handlePopupDismissed(generation);
            releaseSession();

            if (ime == null || anchor == null || ime.isFullscreenMode()) return false;
            if (ime.getWindow() == null || ime.getWindow().getWindow() == null
                    || !ime.getWindow().isShowing()) return false;
            final Window window = ime.getWindow().getWindow();
            final View decor = window.getDecorView();
            this.anchor = anchor;
            if (!readGeometry(decor, anchor, barTopWin)) return false;

            final InputConnection ic = ime.getCurrentInputConnection();
            final EditorInfo info = ime.getCurrentInputEditorInfo();
            final boolean readable = info != null
                && Source.isSupportedInputType(info.inputType, info.imeOptions);
            final String previewOriginal = original == null ? "" : original;
            String previewTranslation = translation == null ? "" : translation;

            String source = previewOriginal;
            String result = previewTranslation;
            String refusal = null;
            boolean selection = false;
            int selStart = -1;
            int selEnd = -1;
            int cursor = -1;

            if (source.isEmpty()) {
                result = "";
                if (!readable || ic == null) return false;
                final CharSequence liveSelection = selectedText(ic);
                if (liveSelection != null && liveSelection.length() > 0) {
                    if (liveSelection.length() > MAX_SOURCE) {
                        refusal = ui(
                            "選択したテキストが長すぎます（" + MAX_SOURCE
                                + " UTF-16単位まで）。短い範囲を選択してください。",
                            "Selected text is too long (up to " + MAX_SOURCE
                                + " UTF-16 units). Select a shorter range.");
                    } else {
                        source = liveSelection.toString();
                        selection = true;
                        int[] offsets = captureSelectionOffsets(ic, source.length());
                        if (offsets != null) {
                            selStart = offsets[0];
                            selEnd = offsets[1];
                        }
                    }
                } else {
                    LineRead line = readManualLine(ic);
                    if (line.tooLong) {
                        refusal = ui(
                            "現在の行が長すぎます（" + MAX_SOURCE
                                + " UTF-16単位まで）。短い範囲を選択してください。",
                            "The current line is too long (up to " + MAX_SOURCE
                                + " UTF-16 units). Select a shorter range.");
                    } else if (line.text == null) {
                        return false;
                    } else {
                        source = line.text;
                        cursor = cursorOffset(ic);
                    }
                }
            } else if (readable && ic != null) {
                final CharSequence liveSelection = selectedText(ic);
                if (liveSelection != null && liveSelection.length() > 0
                        && source.contentEquals(liveSelection)) {
                    selection = true;
                    int[] offsets = captureSelectionOffsets(ic, source.length());
                    if (offsets != null) {
                        selStart = offsets[0];
                        selEnd = offsets[1];
                    }
                } else {
                    cursor = cursorOffset(ic);
                }
            }

            if (refusal == null && source.trim().isEmpty()) return false;

            final String src = Languages.normalizeSource(
                from != null ? from : LanguageSettings.source(ime));
            final String tgt = Languages.normalizeTarget(
                to != null ? to : LanguageSettings.target(ime));

            this.connection = ic;
            this.fieldPackage = info == null ? null : info.packageName;
            this.fieldId = info == null ? Integer.MIN_VALUE : info.fieldId;
            this.original = refusal == null ? source : "";
            this.translation = refusal == null ? result : "";
            this.reverseTranslation = "";
            this.selectionMode = refusal == null && selection;
            this.openSelectionStart = selStart;
            this.openSelectionEnd = selEnd;
            this.openCursor = refusal == null ? cursor : -1;
            this.from = src;
            this.to = tgt;
            this.statusText = refusal == null ? "" : refusal;
            this.statusError = refusal != null;
            this.busy = false;
            this.busyKind = KIND_NONE;
            this.waitingId = -1;
            this.requestPlan = null;
            this.requestResults = null;
            this.requestIndex = 0;
            this.livePartial = "";

            render();
            final int height = contentHeight();
            final int gen = ++generation;
            closeNotified = false;
            popup.setWidth(layoutWidth);
            popup.setHeight(height);
            popup.setOnDismissListener(() -> handlePopupDismissed(gen));
            popup.showAtLocation(decor, Gravity.TOP | Gravity.LEFT,
                layoutX, layoutBarTopWin - height);
            layoutHeight = height;
            visible = true;
            watch(decor, anchor);
            notifyGeometryChanged();
            return true;
        } catch (Throwable t) {
            // A failed show must not report a dismiss. Invalidate any listener
            // from this attempt before cleaning up the window.
            generation++;
            visible = false;
            closeNotified = true;
            layoutKnown = false;
            unwatch();
            releaseSession();
            try {
                if (popup.isShowing()) popup.dismiss();
            } catch (Throwable ignored) { }
            Log.w(TAG, "show failed", t);
            return false;
        }
    }

    /** Explicitly closes the panel. The dismiss callback runs once, if showing. */
    public void dismiss() {
        final boolean notify = visible && !closeNotified;
        generation++;
        visible = false;
        closeNotified = true;
        layoutKnown = false;
        releaseSession();
        unwatch();
        try {
            if (popup.isShowing()) popup.dismiss();
        } catch (Throwable t) {
            Log.w(TAG, "dismiss failed", t);
        }
        if (notify) notifyDismissed();
        notifyGeometryChanged();
    }

    public boolean isShowing() {
        return visible && popup.isShowing();
    }

    /**
     * Top edge of the panel in the IME window's coordinate space. The bar uses
     * this to extend the IME's reported content/visible insets while the panel
     * is visible.
     */
    public int topInWindow() {
        if (!visible) return 0;
        return layoutBarTopWin - layoutHeight;
    }

    /** Follows the bar when the keyboard height or the bar's top edge changes. */
    public void reposition(int barTopWin) {
        if (!isShowing()) {
            layoutBarTopWin = barTopWin;
            return;
        }
        try {
            final View decor = ime.getWindow() != null
                ? ime.getWindow().getWindow().getDecorView() : null;
            final int oldX = layoutX;
            final int oldWidth = layoutWidth;
            final int oldBar = layoutBarTopWin;
            final int oldMax = layoutMaxHeight;
            if (decor == null || anchor == null || !readGeometry(decor, anchor, barTopWin)) {
                dismiss();
                return;
            }
            if (oldX != layoutX || oldWidth != layoutWidth
                    || oldBar != layoutBarTopWin || oldMax != layoutMaxHeight) {
                final int height = contentHeight();
                updateWindow(height);
            }
        } catch (Throwable t) {
            Log.w(TAG, "reposition failed", t);
        }
    }

    /** Called after the translation was written into the editor, before dismiss. */
    public void setOnApplied(Runnable listener) {
        this.onApplied = listener;
    }

    /** Invoked whenever the visible panel bounds change or it closes. */
    public void setGeometryListener(Runnable listener) {
        this.geometryListener = listener;
    }

    /**
     * The user explicitly asked to translate the text read by {@link #show}.
     * A line or selection longer than one request is sent as sequential chunks.
     */
    private void translateExplicit() {
        if (busy || original.trim().isEmpty()) return;
        startOperation(KIND_FORWARD);
    }

    /** Reverse-translates the forward result for confirmation only. */
    private void reverseForConfirmation() {
        if (busy || translation.trim().isEmpty()) return;
        startOperation(KIND_REVERSE);
    }

    private void startOperation(int kind) {
        if (busy) return;
        final String text;
        String reqFrom;
        String reqTo;
        if (kind == KIND_FORWARD) {
            text = original.trim();
            reqFrom = from;
            reqTo = to;
        } else {
            text = translation.trim();
            if (!Languages.isLanguage(to)) {
                setStatus(ui(
                    "逆翻訳できません。翻訳先の言語を指定してください。",
                    "Cannot reverse: select a target language."), true);
                return;
            }
            // The reverse target is the original source when it is concrete;
            // with auto source there is no stored detection result, so use the
            // device language, the same fallback used for received messages.
            reqFrom = to;
            reqTo = Languages.isLanguage(from)
                ? from : Languages.forLocale(deviceLocale());
        }
        if (text.isEmpty()) return;
        final DraftChunks.Plan plan = DraftChunks.split(text, TranslationService.REPLY_LIMIT);
        if (plan.isEmpty()) {
            setStatus(ui("翻訳できるテキストがありません", "No text to translate"), true);
            return;
        }

        busy = true;
        busyKind = kind;
        requestPlan = plan;
        requestResults = new String[plan.size()];
        requestIndex = 0;
        requestFrom = Languages.normalizeSource(reqFrom);
        requestTo = Languages.normalizeTarget(reqTo);
        waitingId = -1;
        livePartial = "";
        if (kind == KIND_FORWARD) {
            translation = "";
            reverseTranslation = "";
        } else {
            reverseTranslation = "";
        }
        statusError = false;
        statusText = progressText();
        render();
        resizeToContent();

        if (!ensureService()) {
            failOperation(ui("翻訳を開始できませんでした", "Could not start translation"));
            return;
        }
        if (remote != null && waitingId < 0) sendNextChunk();
        // Otherwise wait for onServiceConnected().
    }

    private boolean ensureService() {
        if (remote != null) return true;
        if (bound) return true;
        try {
            bound = ime.bindService(new Intent(ime, TranslationService.class),
                this, Context.BIND_AUTO_CREATE);
        } catch (SecurityException ignored) {
            bound = false;
        }
        return bound;
    }

    private void releaseService() {
        remote = null;
        if (bound) {
            try { ime.unbindService(this); } catch (RuntimeException ignored) { }
        }
        bound = false;
    }

    /** Stops any panel request and releases the panel's own binding. */
    private void releaseSession() {
        if (busy && remote != null) sendCancelRequest();
        busy = false;
        busyKind = KIND_NONE;
        waitingId = -1;
        requestPlan = null;
        requestResults = null;
        requestIndex = 0;
        livePartial = "";
        releaseService();
    }

    @Override public void onServiceConnected(ComponentName name, IBinder binder) {
        try {
            if (!bound || !visible) return;
            if (name == null || !ime.getPackageName().equals(name.getPackageName())) {
                onServiceDisconnected(name);
                return;
            }
            remote = new Messenger(binder);
            if (busy && waitingId < 0) sendNextChunk();
        } catch (Throwable t) {
            Log.w(TAG, "service connect failed", t);
        }
    }

    @Override public void onServiceDisconnected(ComponentName name) {
        remote = null;
        if (bound) {
            try { ime.unbindService(this); } catch (RuntimeException ignored) { }
        }
        bound = false;
        if (busy) {
            failOperation(ui(
                "翻訳サービスとの接続が切れました", "Translation service disconnected"));
        }
    }

    private void sendNextChunk() {
        if (!busy || remote == null || requestPlan == null) return;
        if (requestIndex >= requestPlan.size()) {
            finishOperation();
            return;
        }
        final int id = ++nextMessageId;
        waitingId = id;
        final Message m = Message.obtain(null, TranslationService.MESSAGE_TRANSLATE,
            id, busyKind);
        m.replyTo = replies;
        m.getData().putString("text", requestPlan.chunk(requestIndex));
        m.getData().putString(TranslationService.EXTRA_MODE, TranslationService.MODE_REPLY);
        m.getData().putString(TranslationService.EXTRA_SOURCE, requestFrom);
        m.getData().putString(TranslationService.EXTRA_TARGET, requestTo);
        try {
            remote.send(m);
        } catch (RemoteException e) {
            onServiceDisconnected(null);
        }
    }

    private boolean receive(Message m) {
        try {
            if (!visible || !busy || m == null) return true;
            if (m.arg1 != waitingId) return true; // cancelled or an older attempt
            waitingId = -1;
            final String text = m.getData().getString("text", "");
            final boolean success = m.what == TranslationService.MESSAGE_OK
                && text != null && !text.isEmpty();
            if (!success) {
                failOperation(text == null || text.isEmpty()
                    ? ui("翻訳できませんでした", "Translation failed") : text);
                return true;
            }
            if (requestResults == null || requestIndex >= requestResults.length) return true;
            requestResults[requestIndex++] = text;
            if (requestIndex >= requestPlan.size()) {
                finishOperation();
            } else {
                livePartial = requestPlan.joinPrefix(requestResults, requestIndex).trim();
                statusError = false;
                statusText = progressText();
                render();
                resizeToContent();
                sendNextChunk();
            }
        } catch (Throwable t) {
            Log.w(TAG, "reply failed", t);
        }
        return true;
    }

    private void finishOperation() {
        if (!busy) return;
        final int kind = busyKind;
        final String joined = requestPlan.join(requestResults).trim();
        busy = false;
        busyKind = KIND_NONE;
        waitingId = -1;
        requestPlan = null;
        requestResults = null;
        requestIndex = 0;
        livePartial = "";
        statusError = false;
        statusText = "";
        if (kind == KIND_FORWARD) {
            translation = joined;
            reverseTranslation = "";
        } else {
            reverseTranslation = joined;
        }
        render();
        resizeToContent();
    }

    private void failOperation(String message) {
        busy = false;
        busyKind = KIND_NONE;
        waitingId = -1;
        requestPlan = null;
        requestResults = null;
        requestIndex = 0;
        livePartial = "";
        statusError = true;
        statusText = message == null || message.isEmpty()
            ? ui("翻訳できませんでした", "Translation failed") : message;
        render();
        resizeToContent();
    }

    private void cancelOperation() {
        if (!busy) return;
        final int kind = busyKind;
        if (remote != null) sendCancelRequest();
        busy = false;
        busyKind = KIND_NONE;
        waitingId = -1;
        requestPlan = null;
        requestResults = null;
        requestIndex = 0;
        livePartial = "";
        if (kind == KIND_REVERSE) reverseTranslation = "";
        statusError = false;
        statusText = ui("中止しました", "Cancelled");
        render();
        resizeToContent();
    }

    /** Cancels only the draft lane; the panel only uses MODE_REPLY there. */
    private void sendCancelRequest() {
        final Messenger target = remote;
        if (target == null) return;
        try {
            final Message m = Message.obtain(null, TranslationService.MESSAGE_CANCEL);
            m.getData().putString(TranslationService.EXTRA_MODE, TranslationService.MODE_REPLY);
            target.send(m);
        } catch (RemoteException ignored) { }
    }

    /**
     * Applies the forward translation after re-verifying the connection, the
     * editor field, and the exact text (and, for a selection, the offsets) the
     * panel was opened on. On success the apply callback runs first, then the
     * panel dismisses.
     */
    private void applyTranslation() {
        if (busy || translation.trim().isEmpty() || original.isEmpty()) return;
        try {
            if (!sameEditor()) {
                failApply(ui(
                    "入力欄が変わったため反映できません",
                    "The input field changed; not applied"));
                refreshAfterApplyFailure();
                return;
            }
            final InputConnection ic = ime.getCurrentInputConnection();
            if (ic == null) {
                failApply(ui("この欄では反映できません", "Cannot apply here"));
                refreshAfterApplyFailure();
                return;
            }
            final boolean applied = selectionMode ? applySelection(ic) : applyLine(ic);
            if (!applied) {
                refreshAfterApplyFailure();
                return;
            }
            notifyApplied();
            dismiss();
        } catch (Throwable t) {
            Log.w(TAG, "apply failed", t);
            failApply(ui("この欄では反映できません", "Cannot apply here"));
            refreshAfterApplyFailure();
        }
    }

    /** Updates the panel outside an InputConnection batch edit. */
    private void refreshAfterApplyFailure() {
        render();
        resizeToContent();
    }

    private boolean sameEditor() {
        if (ime == null) return false;
        final InputConnection current = ime.getCurrentInputConnection();
        if (current == null || current != connection) return false;
        final EditorInfo info = ime.getCurrentInputEditorInfo();
        if (info == null) return false;
        return info.fieldId == fieldId
            && Objects.equals(info.packageName, fieldPackage)
            && Source.isSupportedInputType(info.inputType, info.imeOptions);
    }

    private boolean applySelection(InputConnection ic) {
        if (!readSelectionOffsetsKnown()) {
            failApply(ui("この欄では選択位置を確認できないため反映できません",
                "Cannot verify the selection position in this field; not applied"));
            return false;
        }
        final CharSequence liveSelection = selectedText(ic);
        final String live = liveSelection == null ? null : liveSelection.toString();
        if (live == null || live.isEmpty()) {
            failApply(ui("選択範囲が変わったため反映できません",
                "The selection changed; not applied"));
            return false;
        }
        if (!selectionOffsetsMatch(ic)) {
            failApply(ui("選択範囲が変わったため反映できません",
                "The selection changed; not applied"));
            return false;
        }
        if (DraftApply.selectionReplacement(live, original, translation) == null) {
            failApply(ui("選択範囲が変わったため反映できません",
                "The selection changed; not applied"));
            return false;
        }
        ic.beginBatchEdit();
        try {
            ic.finishComposingText();
            if (!sameEditor()) {
                failApply(ui("入力欄が変わったため反映できません",
                    "The input field changed; not applied"));
                return false;
            }
            final CharSequence again = selectedText(ic);
            final String liveAgain = again == null ? null : again.toString();
            final String replacement =
                DraftApply.selectionReplacement(liveAgain, original, translation);
            if (replacement == null || !selectionOffsetsMatch(ic)) {
                failApply(ui("選択範囲が変わったため反映できません",
                    "The selection changed; not applied"));
                return false;
            }
            if (!ic.commitText(replacement, 1)) {
                failApply(ui("この欄では反映できません", "Cannot apply here"));
                return false;
            }
            return true;
        } finally {
            ic.endBatchEdit();
        }
    }

    private boolean selectionOffsetsMatch(InputConnection ic) {
        final int[] offsets = selectionOffsets(ic);
        return offsets != null && DraftApply.sameSelectionOffsets(
            openSelectionStart, openSelectionEnd, offsets[0], offsets[1]);
    }

    private boolean applyLine(InputConnection ic) {
        if (hasSelection(ic)) {
            failApply(ui("選択中は行に反映できません", "Cannot apply to the line while text is selected"));
            return false;
        }
        if (openCursor < 0 || cursorOffset(ic) != openCursor) {
            failApply(ui("カーソル位置が変わったため反映できません",
                "The cursor moved; not applied"));
            return false;
        }
        if (!atLineEnd(ic)) {
            failApply(ui(
                "カーソルが行末にないため反映できません。範囲を選択するか、バーから反映してください",
                "The cursor is not at the end of the line; select the text or apply from the bar"));
            return false;
        }
        final String tail = textBefore(ic, original.length());
        if (DraftApply.lineReplacement(tail, true, false, original, translation) == null) {
            failApply(ui("行の内容が変わったため反映できません",
                "The line changed; not applied"));
            return false;
        }
        ic.beginBatchEdit();
        try {
            ic.finishComposingText();
            if (!sameEditor()) {
                failApply(ui("入力欄が変わったため反映できません",
                    "The input field changed; not applied"));
                return false;
            }
            if (hasSelection(ic)) {
                failApply(ui("選択中は行に反映できません",
                    "Cannot apply to the line while text is selected"));
                return false;
            }
            if (!atLineEnd(ic)) {
                failApply(ui(
                    "カーソルが行末にないため反映できません。範囲を選択するか、バーから反映してください",
                    "The cursor is not at the end of the line; select the text or apply from the bar"));
                return false;
            }
            final String liveTail = textBefore(ic, original.length());
            final String replacement = DraftApply.lineReplacement(
                liveTail, true, false, original, translation);
            if (replacement == null) {
                failApply(ui("行の内容が変わったため反映できません",
                    "The line changed; not applied"));
                return false;
            }
            final ExtractedTextRequest req = new ExtractedTextRequest();
            req.hintMaxChars = 256;
            final ExtractedText extracted = ic.getExtractedText(req, 0);
            if (extracted == null || extracted.selectionStart != extracted.selectionEnd
                    || extracted.selectionStart < 0) {
                failApply(ui("この欄では反映できません", "Cannot apply here"));
                return false;
            }
            final int end = extracted.startOffset + extracted.selectionEnd;
            if (end != openCursor) {
                failApply(ui("カーソル位置が変わったため反映できません",
                    "The cursor moved; not applied"));
                return false;
            }
            if (end < original.length()) {
                failApply(ui("この欄では反映できません", "Cannot apply here"));
                return false;
            }
            if (!ic.setSelection(end - original.length(), end)) {
                failApply(ui("この欄では反映できません", "Cannot apply here"));
                return false;
            }
            final CharSequence selected = selectedText(ic);
            if (selected == null || !original.contentEquals(selected)) {
                ic.setSelection(end, end);
                failApply(ui("行の内容が変わったため反映できません",
                    "The line changed; not applied"));
                return false;
            }
            if (!ic.commitText(replacement, 1)) {
                ic.setSelection(end, end);
                failApply(ui("この欄では反映できません", "Cannot apply here"));
                return false;
            }
            return true;
        } finally {
            ic.endBatchEdit();
        }
    }

    private void failApply(String message) {
        statusError = true;
        statusText = message;
    }

    private void notifyApplied() {
        if (onApplied == null) return;
        try {
            onApplied.run();
        } catch (Throwable t) {
            Log.w(TAG, "applied callback failed", t);
        }
    }

    private void setStatus(String message, boolean error) {
        statusText = message == null ? "" : message;
        statusError = error;
        render();
        resizeToContent();
    }

    private String progressText() {
        final int total = requestPlan == null ? 0 : requestPlan.size();
        final String count = Math.min(requestIndex, total) + "/" + total;
        return busyKind == KIND_REVERSE
            ? ui("逆翻訳中… ", "Reverse translating… ") + count
            : ui("翻訳中… ", "Translating… ") + count;
    }

    /**
     * Updates every visible label from the current state. The panel never
     * stores text outside its fields and view hierarchy, and no text is sent
     * anywhere except the local translation service.
     */
    private void render() {
        try {
            final boolean ja = LanguageSettings.isJaUi(ime);
            titleView.setText(languagePair(ja));
            titleView.setContentDescription(ui(ja,
                "翻訳パネル。翻訳元 " + Languages.displayLabel(from, ja)
                    + "、翻訳先 " + Languages.displayLabel(to, ja),
                "Translation panel. From " + Languages.displayLabel(from, ja)
                    + " to " + Languages.displayLabel(to, ja)));

            final boolean hasOriginal = !original.isEmpty();
            originalCaption.setVisibility(hasOriginal ? View.VISIBLE : View.GONE);
            originalView.setVisibility(hasOriginal ? View.VISIBLE : View.GONE);
            originalView.setText(original);
            originalView.setContentDescription(ui(ja, "原文: ", "Original: ") + original);
            originalCaption.setText(ui(ja, "原文", "Original"));

            final boolean forwardPartial =
                busy && busyKind == KIND_FORWARD && !livePartial.isEmpty();
            final boolean showTranslation = !translation.isEmpty() || forwardPartial;
            translationCaption.setVisibility(showTranslation ? View.VISIBLE : View.GONE);
            translationView.setVisibility(showTranslation ? View.VISIBLE : View.GONE);
            final String shownTranslation =
                !translation.isEmpty() ? translation : livePartial;
            translationView.setText(shownTranslation);
            translationView.setContentDescription(
                ui(ja, "訳文: ", "Translation: ") + shownTranslation);
            translationCaption.setText(ui(ja, "訳文", "Translation"));

            final boolean reversePartial =
                busy && busyKind == KIND_REVERSE && !livePartial.isEmpty();
            final boolean showReverse = !reverseTranslation.isEmpty() || reversePartial;
            reverseCaption.setVisibility(showReverse ? View.VISIBLE : View.GONE);
            reverseView.setVisibility(showReverse ? View.VISIBLE : View.GONE);
            final String shownReverse =
                !reverseTranslation.isEmpty() ? reverseTranslation : livePartial;
            reverseView.setText(shownReverse);
            reverseView.setContentDescription(
                ui(ja, "逆翻訳（確認用）: ", "Reverse translation (for checking): ")
                    + shownReverse);
            reverseCaption.setText(ui(ja, "逆翻訳（確認用）", "Reverse (for checking)"));

            statusView.setText(statusText);
            statusView.setTextColor(statusError ? palette.error : palette.muted);
            statusView.setVisibility(statusText.isEmpty() ? View.GONE : View.VISIBLE);
            statusView.setContentDescription(statusText);

            final boolean showTranslate =
                !busy && translation.isEmpty() && !original.trim().isEmpty();
            final boolean showReverseButton =
                !busy && !translation.isEmpty() && !translation.trim().isEmpty();
            final boolean showApply = showReverseButton;
            final boolean showCancel = busy;
            translateBtn.setVisibility(showTranslate ? View.VISIBLE : View.GONE);
            reverseBtn.setVisibility(showReverseButton ? View.VISIBLE : View.GONE);
            applyBtn.setVisibility(showApply ? View.VISIBLE : View.GONE);
            cancelBtn.setVisibility(showCancel ? View.VISIBLE : View.GONE);
            actions.setVisibility(showTranslate || showReverseButton || showApply || showCancel
                ? View.VISIBLE : View.GONE);

            translateBtn.setText(ui(ja, "翻訳", "Translate"));
            translateBtn.setContentDescription(ui(ja, "全文を翻訳", "Translate full text"));
            reverseBtn.setText(ui(ja, "逆翻訳", "Reverse"));
            reverseBtn.setContentDescription(ui(ja,
                "訳文を逆翻訳して確認", "Reverse the translation to check"));
            applyBtn.setText(ui(ja, "反映", "Apply"));
            applyBtn.setContentDescription(selectionMode
                ? ui(ja, "選択範囲を訳文に置き換える",
                    "Replace the selected text with the translation")
                : ui(ja, "カーソル前の行を訳文に置き換える",
                    "Replace the line before the cursor with the translation"));
            cancelBtn.setText(ui(ja, "中止", "Cancel"));
            cancelBtn.setContentDescription(ui(ja, "翻訳を中止", "Cancel translation"));
        } catch (Throwable t) {
            Log.w(TAG, "render failed", t);
        }
    }

    private String languagePair(boolean ja) {
        return Languages.displayLabel(from, ja) + " → " + Languages.displayLabel(to, ja);
    }

    private boolean readSelectionOffsetsKnown() {
        return openSelectionStart >= 0 && openSelectionEnd > openSelectionStart;
    }

    private int[] selectionOffsets(InputConnection ic) {
        try {
            final ExtractedTextRequest req = new ExtractedTextRequest();
            req.hintMaxChars = 256;
            final ExtractedText e = ic.getExtractedText(req, 0);
            if (e == null || e.selectionStart < 0 || e.selectionEnd < 0) return null;
            final int start = Math.min(e.selectionStart, e.selectionEnd);
            final int end = Math.max(e.selectionStart, e.selectionEnd);
            return new int[]{e.startOffset + start, e.startOffset + end};
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Captures the absolute selection offsets and only trusts them when they
     * span exactly the text that was read as that selection.
     */
    private int[] captureSelectionOffsets(InputConnection ic, int expectedLength) {
        final int[] offsets = selectionOffsets(ic);
        if (offsets == null || offsets[1] - offsets[0] != expectedLength) return null;
        return offsets;
    }

    /** Absolute collapsed-cursor offset, or -1 when a selection or the editor hides it. */
    private int cursorOffset(InputConnection ic) {
        try {
            final ExtractedTextRequest req = new ExtractedTextRequest();
            req.hintMaxChars = 256;
            final ExtractedText e = ic.getExtractedText(req, 0);
            if (e == null || e.selectionStart != e.selectionEnd || e.selectionStart < 0) {
                return -1;
            }
            return e.startOffset + e.selectionStart;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private CharSequence selectedText(InputConnection ic) {
        try {
            return ic.getSelectedText(0);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private boolean hasSelection(InputConnection ic) {
        final CharSequence sel = selectedText(ic);
        return sel != null && sel.length() > 0;
    }

    private String textBefore(InputConnection ic, int length) {
        if (length <= 0) return null;
        try {
            final CharSequence before = ic.getTextBeforeCursor(length, 0);
            return before != null && before.length() == length ? before.toString() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private boolean atLineEnd(InputConnection ic) {
        try {
            final CharSequence after = ic.getTextAfterCursor(1, 0);
            return after != null && (after.length() == 0
                || after.charAt(0) == '\n' || after.charAt(0) == '\r');
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static final class LineRead {
        final String text;
        final boolean tooLong;

        LineRead(String text, boolean tooLong) {
            this.text = text;
            this.tooLong = tooLong;
        }
    }

    private LineRead readManualLine(InputConnection ic) {
        try {
            final CharSequence before = ic.getTextBeforeCursor(MAX_SOURCE + 1, 0);
            if (before == null || before.length() == 0) return new LineRead(null, false);
            final String line = Source.lineWithin(before, MAX_SOURCE);
            if (line != null) return new LineRead(line, false);
            final String raw = before.toString();
            final int boundary = Math.max(raw.lastIndexOf('\n'), raw.lastIndexOf('\r'));
            final String tail = raw.substring(boundary + 1);
            if (tail.trim().isEmpty()) return new LineRead(null, false);
            return new LineRead(null, true);
        } catch (Throwable ignored) {
            return new LineRead(null, false);
        }
    }

    private java.util.Locale deviceLocale() {
        try {
            final LocaleList locales = ime.getResources().getConfiguration().getLocales();
            if (locales != null && !locales.isEmpty()) return locales.get(0);
        } catch (RuntimeException ignored) { }
        return java.util.Locale.getDefault();
    }

    private boolean readGeometry(View decor, View anchorView, int barTopWin) {
        if (decor == null || decor.getWindowToken() == null
                || !decor.isAttachedToWindow()) return false;
        if (decor.getWidth() <= 0 || decor.getHeight() <= 0) return false;
        if (anchorView.getWindowToken() == null || !anchorView.isAttachedToWindow()
                || anchorView.getWidth() <= 0 || anchorView.getHeight() <= 0) return false;

        decor.getLocationOnScreen(dScreen);
        anchorView.getLocationOnScreen(aScreen);
        decor.getLocationInWindow(dWin);

        visibleFrame.setEmpty();
        decor.getWindowVisibleDisplayFrame(visibleFrame);
        if (visibleFrame.isEmpty()) {
            visibleFrame.set(0, 0, ime.getResources().getDisplayMetrics().widthPixels,
                ime.getResources().getDisplayMetrics().heightPixels);
        }

        final int windowScreenY = dScreen[1] - dWin[1];
        final int barTopScreen = windowScreenY + barTopWin;
        final int available = barTopScreen - Math.max(0, visibleFrame.top) - dp(TOP_GAP_DP);
        final int maxHeight = Math.min(available, dp(MAX_PANEL_HEIGHT_DP));
        if (maxHeight < dp(MIN_PANEL_HEIGHT_DP)) return false;

        int width = Math.min(anchorView.getWidth(),
            Math.min(decor.getWidth(), visibleFrame.width()));
        if (width <= 0) return false;
        int xWin = aScreen[0] - dScreen[0] + dWin[0];
        final int visibleLeftWin = visibleFrame.left - dScreen[0] + dWin[0];
        final int visibleRightWin = visibleFrame.right - dScreen[0] + dWin[0];
        xWin = Math.max(visibleLeftWin, Math.min(xWin, visibleRightWin - width));

        layoutKnown = true;
        layoutX = xWin;
        layoutWidth = width;
        layoutBarTopWin = barTopWin;
        layoutMaxHeight = maxHeight;
        return true;
    }

    private void handlePopupDismissed(int gen) {
        if (gen != generation) return;
        final boolean notify = visible && !closeNotified;
        visible = false;
        closeNotified = true;
        layoutKnown = false;
        releaseSession();
        unwatch();
        if (notify) notifyDismissed();
        notifyGeometryChanged();
    }

    private void resizeToContent() {
        if (!layoutKnown || !visible || !popup.isShowing()) return;
        final int height = contentHeight();
        if (height != layoutHeight) updateWindow(height);
    }

    private int contentHeight() {
        final int contentWidth = Math.max(1,
            layoutWidth - root.getPaddingLeft() - root.getPaddingRight());
        final int desired = measureDesiredHeight(contentWidth)
            + root.getPaddingTop() + root.getPaddingBottom();
        return Math.min(layoutMaxHeight, Math.max(desired, dp(MIN_PANEL_HEIGHT_DP)));
    }

    private int measureDesiredHeight(int contentWidth) {
        final int widthSpec = View.MeasureSpec.makeMeasureSpec(
            contentWidth, View.MeasureSpec.EXACTLY);
        final int heightSpec = View.MeasureSpec.makeMeasureSpec(
            0, View.MeasureSpec.UNSPECIFIED);
        return measureHeight(header, widthSpec, heightSpec)
            + measureHeight(body, widthSpec, heightSpec)
            + measureHeight(statusView, widthSpec, heightSpec)
            + measureHeight(actions, widthSpec, heightSpec);
    }

    private int measureHeight(View view, int widthSpec, int heightSpec) {
        if (view.getVisibility() == View.GONE) return 0;
        view.measure(widthSpec, heightSpec);
        return view.getMeasuredHeight();
    }

    private void updateWindow(int height) {
        try {
            popup.update(layoutX, layoutBarTopWin - height, layoutWidth, height, true);
            layoutHeight = height;
            notifyGeometryChanged();
        } catch (Throwable t) {
            Log.w(TAG, "resize failed", t);
        }
    }

    private void notifyGeometryChanged() {
        if (geometryListener == null) return;
        try {
            geometryListener.run();
        } catch (Throwable ignored) { }
    }

    private void notifyDismissed() {
        if (onDismiss == null) return;
        try {
            onDismiss.run();
        } catch (Throwable t) {
            Log.w(TAG, "dismiss callback failed", t);
        }
    }

    private void watch(View decor, View anchorView) {
        unwatch();
        watchedDecor = decor;
        if (decor != null) decor.addOnAttachStateChangeListener(detachWatcher);
        if (anchorView != null && anchorView != decor) {
            watchedAnchor = anchorView;
            anchorView.addOnAttachStateChangeListener(detachWatcher);
        }
    }

    private void unwatch() {
        if (watchedDecor != null) {
            try { watchedDecor.removeOnAttachStateChangeListener(detachWatcher); }
            catch (Throwable ignored) { }
        }
        if (watchedAnchor != null) {
            try { watchedAnchor.removeOnAttachStateChangeListener(detachWatcher); }
            catch (Throwable ignored) { }
        }
        watchedDecor = null;
        watchedAnchor = null;
    }

    private TextView caption() {
        final TextView v = plainText();
        v.setTextSize(10);
        v.setTextColor(palette.muted);
        v.setGravity(Gravity.START);
        v.setSingleLine(true);
        v.setEllipsize(TextUtils.TruncateAt.END);
        v.setPadding(0, dp(6), 0, 0);
        v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return v;
    }

    private TextView contentText(int color, float size) {
        final TextView v = plainText();
        v.setTextSize(size);
        v.setTextColor(color);
        v.setGravity(Gravity.START | Gravity.TOP);
        v.setSingleLine(false);
        v.setEllipsize(null);
        v.setHorizontallyScrolling(false);
        v.setPadding(0, dp(2), 0, 0);
        v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        return v;
    }

    /** Plain, non-interactive, non-persisting TextView used for panel content. */
    private TextView plainText() {
        final TextView v = new TextView(ime);
        v.setSaveEnabled(false);
        v.setFreezesText(false);
        // Plain text only: never clickable links and never editable.
        v.setAutoLinkMask(0);
        v.setLinksClickable(false);
        v.setTextIsSelectable(false);
        v.setMovementMethod(null);
        v.setFocusable(false);
        v.setFocusableInTouchMode(false);
        v.setClickable(false);
        v.setLongClickable(false);
        return v;
    }

    private TextView actionButton(String text, int color, int strokeColor) {
        final TextView b = new TextView(ime);
        b.setText(text);
        b.setTextSize(12);
        b.setTextColor(color);
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setSaveEnabled(false);
        b.setFocusable(true);
        b.setFocusableInTouchMode(false);
        b.setClickable(true);
        b.setMinWidth(0);
        b.setMinHeight(0);
        b.setPadding(dp(6), 0, dp(6), 0);
        final GradientDrawable bg = new GradientDrawable();
        bg.setColor(palette.surface);
        bg.setCornerRadius(dp(8));
        bg.setStroke(dp(1), strokeColor);
        b.setBackground(bg);
        return b;
    }

    private LinearLayout.LayoutParams actionParams() {
        final LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            0, dp(34), 1f);
        lp.setMargins(dp(2), 0, dp(2), 0);
        return lp;
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private String ui(String ja, String en) {
        return LanguageSettings.isJaUi(ime) ? ja : en;
    }

    private String ui(boolean jaUi, String ja, String en) {
        return jaUi ? ja : en;
    }

    private int dp(float value) {
        return Math.round(value * ime.getResources().getDisplayMetrics().density);
    }
}
