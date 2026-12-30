package jp.hkm.bridge;

import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.inputmethodservice.InputMethodService;
import android.os.Build;
import android.text.TextUtils;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.ToggleButton;
import jp.hkm.translator.HkmPalette;
import jp.hkm.translator.LanguageSettings;

/**
 * Non-focusable card displayed directly above the HKM IME bar.
 *
 * <p>A slim header row holds the source dropdown on the left and the target
 * dropdown on the right. Below it, an accessible action row can pin the current
 * message, collapse or re-expand the reading area, refresh from the owner's
 * source, and reuse the received pair as the reply target. The card measures its
 * own header, action row and visible body instead of using a fixed height. The
 * main bar below handles normal outgoing translation.
 *
 * <p>The card is a non-focusable {@link PopupWindow}, so the editor keeps focus
 * and its input connection. The original and translation are plain
 * {@link TextView}s: they are neither links nor editable. Nothing rendered here
 * is persisted.
 */
final class ReceiveCard {
    private static final String TAG = "HkmReceiveCard";

    private static final int MIN_CARD_HEIGHT_DP = 96;
    private static final int MAX_CARD_HEIGHT_DP = 300;
    private static final int TOP_GAP_DP = 8;

    private final InputMethodService ime;
    private final View anchor;
    private final View.OnClickListener pickSource, pickTarget;
    private final Runnable closed;
    private final HkmPalette palette;
    private Runnable geometryListener;
    private Runnable pinChangedAction;
    private Runnable refreshAction;
    private Runnable usePairAction;
    private Runnable preAction;

    private final PopupWindow popup;
    private final LinearLayout root;
    private final LinearLayout header;
    private final LinearLayout actionsRow;
    private final TextView sourceBtn, targetBtn;
    private final LinearLayout body;
    private final ScrollView scroll;
    private final TextView closeBtn;
    private final TextView pinBtn;
    private final TextView collapseBtn;
    private final TextView refreshBtn;
    private final TextView usePairBtn;
    private final TextView translationCaption;
    private final TextView translationView;
    private final TextView originalCaption;
    private final TextView originalView;

    private boolean visible;
    private boolean closeNotified;
    private boolean pinned;
    private boolean collapsed;
    private int generation;
    private boolean layoutKnown;
    private int layoutX;
    private int layoutWidth;
    private int layoutBarTopWin;
    private int layoutMaxHeight;
    private int layoutHeight;
    private View watchedDecor;
    private View watchedAnchor;
    private final int[] dScreen = new int[2];
    private final int[] aScreen = new int[2];
    private final int[] dWin = new int[2];
    private final Rect visibleFrame = new Rect();
    private final View.OnAttachStateChangeListener detachWatcher =
        new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) { }

            @Override public void onViewDetachedFromWindow(View v) {
                // The bar or IME window went away. Dismiss through our normal path so
                // the owner is told exactly once.
                dismiss();
            }
        };

    ReceiveCard(InputMethodService ime, View anchor, View.OnClickListener pickSource,
                View.OnClickListener pickTarget, Runnable closed) {
        this.ime = ime;
        this.anchor = anchor;
        this.pickSource = pickSource;
        this.pickTarget = pickTarget;
        this.closed = closed;
        final boolean ja = LanguageSettings.isJaUi(ime);
        palette = HkmPalette.of(ime);

        root = new LinearLayout(ime);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(palette.bg);
        root.setPadding(dp(12), dp(4), dp(12), dp(8));
        root.setSaveEnabled(false);
        root.setFocusable(false);
        root.setFocusableInTouchMode(false);

        header = new LinearLayout(ime);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        sourceBtn = dropdownButton(ui("翻訳元の言語を変更", "Change source language", ja), pickSource);
        sourceBtn.setText(ui("元: ▾", "Src: ▾", ja));
        header.addView(sourceBtn, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView arrow = new TextView(ime);
        arrow.setText("→");
        arrow.setTextSize(11);
        arrow.setTextColor(palette.muted);
        arrow.setGravity(Gravity.CENTER);
        arrow.setMinHeight(dp(26));
        arrow.setSaveEnabled(false);
        arrow.setFocusable(false);
        arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        header.addView(arrow, new LinearLayout.LayoutParams(
            dp(20), ViewGroup.LayoutParams.WRAP_CONTENT));

        targetBtn = dropdownButton(ui("翻訳先の言語を変更", "Change target language", ja), pickTarget);
        targetBtn.setText(ui("先: ▾", "Tgt: ▾", ja));
        header.addView(targetBtn, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView gap = new TextView(ime);
        gap.setFocusable(false);
        header.addView(gap, new LinearLayout.LayoutParams(dp(4), dp(26)));

        closeBtn = new TextView(ime);
        closeBtn.setText("×");
        closeBtn.setTextSize(16);
        closeBtn.setGravity(Gravity.CENTER);
        closeBtn.setTextColor(stateColors(palette.accent, palette.muted));
        closeBtn.setContentDescription(ui("閉じる", "Close", ja));
        closeBtn.setSaveEnabled(false);
        closeBtn.setFocusable(false);
        closeBtn.setFocusableInTouchMode(false);
        closeBtn.setClickable(true);
        closeBtn.setMinWidth(0);
        closeBtn.setMinHeight(dp(26));
        closeBtn.setPadding(0, 0, 0, 0);
        GradientDrawable closeBackground = new GradientDrawable();
        closeBackground.setCornerRadius(dp(14));
        closeBackground.setColor(stateColors(withAlpha(palette.accent, 0x33),
            Color.TRANSPARENT));
        closeBtn.setBackground(closeBackground);
        closeBtn.setOnClickListener(v -> closeByUser());
        header.addView(closeBtn, new LinearLayout.LayoutParams(
            dp(28), ViewGroup.LayoutParams.WRAP_CONTENT));

        translationCaption = plainText();
        translationCaption.setTextSize(11);
        translationCaption.setTextColor(palette.muted);
        translationCaption.setGravity(Gravity.START);
        translationCaption.setSingleLine(true);
        translationCaption.setEllipsize(TextUtils.TruncateAt.END);
        // Visual captions only; the text views below carry the accessible label.
        translationCaption.setImportantForAccessibility(
            View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        translationCaption.setText(ui("訳文", "Translation", ja));

        translationView = contentText();
        translationView.setTextSize(16);
        translationView.setTextColor(palette.accent);

        originalCaption = plainText();
        originalCaption.setTextSize(10);
        originalCaption.setTextColor(palette.muted);
        originalCaption.setGravity(Gravity.START);
        originalCaption.setSingleLine(true);
        originalCaption.setEllipsize(TextUtils.TruncateAt.END);
        originalCaption.setImportantForAccessibility(
            View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        originalCaption.setText(ui("原文", "Original", ja));
        originalCaption.setPadding(0, dp(6), 0, 0);

        originalView = contentText();
        originalView.setTextSize(12);
        originalView.setTextColor(palette.muted);

        body = new LinearLayout(ime);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(2), dp(6), dp(2), dp(2));
        body.setSaveEnabled(false);
        body.addView(translationCaption, matchWrap());
        body.addView(translationView, matchWrap());
        body.addView(originalCaption, matchWrap());
        body.addView(originalView, matchWrap());

        scroll = new ScrollView(ime);
        scroll.setFillViewport(false);
        scroll.setVerticalScrollBarEnabled(true);
        scroll.setSaveEnabled(false);
        scroll.setFocusable(false);
        scroll.setFocusableInTouchMode(false);
        scroll.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        scroll.addView(body, new ScrollView.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        actionsRow = new LinearLayout(ime);
        actionsRow.setOrientation(LinearLayout.HORIZONTAL);
        actionsRow.setGravity(Gravity.CENTER_VERTICAL);
        actionsRow.setPadding(dp(2), dp(4), dp(2), 0);
        actionsRow.setSaveEnabled(false);
        actionsRow.setFocusable(false);
        actionsRow.setFocusableInTouchMode(false);

        pinBtn = actionButton();
        pinBtn.setOnClickListener(v -> {
            pre();
            pinned = !pinned;
            applyPinStyle();
            try {
                if (pinChangedAction != null) pinChangedAction.run();
            } catch (Throwable t) {
                Log.w(TAG, "pin action failed", t);
                actionErrorToast();
            }
        });
        actionsRow.addView(pinBtn, actionParams());

        collapseBtn = actionButton();
        collapseBtn.setOnClickListener(v -> toggleCollapse());
        actionsRow.addView(collapseBtn, actionParams());

        refreshBtn = actionButton();
        refreshBtn.setOnClickListener(v -> runAction(refreshAction));
        actionsRow.addView(refreshBtn, actionParams());

        usePairBtn = actionButton();
        usePairBtn.setOnClickListener(v -> runAction(usePairAction));
        actionsRow.addView(usePairBtn, actionParams());

        root.addView(header, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(actionsRow, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        popup = new PopupWindow(root, ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT, false);
        popup.setFocusable(false);
        popup.setTouchable(true);
        popup.setOutsideTouchable(false);
        if (Build.VERSION.SDK_INT >= 29) {
            popup.setTouchModal(false);
        }
        popup.setClippingEnabled(false);
        popup.setInputMethodMode(PopupWindow.INPUT_METHOD_NOT_NEEDED);
        popup.setBackgroundDrawable(new ColorDrawable(palette.bg));
        applyPinStyle();
        labels(ja);

    }

    /**
     * Shows the card directly above the anchor row.
     *
     * @return false when the IME window or anchor is unusable or when there is
     * not enough visible height above the bar. A failed show never invokes the
     * close callback.
     */
    public boolean show() {
        try {
            if (visible && popup.isShowing()) return true;
            if (popup.isShowing()) {
                // Stale window from an unsuccessful attempt: clear it silently.
                generation++;
                try { popup.dismiss(); } catch (Throwable ignored) { }
            }
            if (visible) handlePopupDismissed(generation);

            if (ime == null || anchor == null || ime.isFullscreenMode()) return false;
            if (ime.getWindow() == null || ime.getWindow().getWindow() == null
                    || !ime.getWindow().isShowing()) return false;
            Window window = ime.getWindow().getWindow();
            final View decor = window.getDecorView();
            if (!readAnchorGeometry(decor)) return false;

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
            watch(decor);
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
            try {
                if (popup.isShowing()) popup.dismiss();
            } catch (Throwable ignored) { }
            Log.w(TAG, "show failed", t);
            return false;
        }
    }

    /**
     * Registers the card's optional actions. The owner keeps the clipboard
     * listener and decides what pinning means; the card only reports its state.
     */
    public void setActions(Runnable pinChanged, Runnable refresh, Runnable usePair) {
        pinChangedAction = pinChanged;
        refreshAction = refresh;
        usePairAction = usePair;
    }

    /** Runs before card action buttons (not dropdowns) so open menus can close. */
    void setPreAction(Runnable before) {
        this.preAction = before;
    }

    /** Top edge of the bottom action row in screen coordinates, 0 when unknown. */
    int actionsTopOnScreen() {
        if (actionsRow.getWidth() <= 0 && actionsRow.getHeight() <= 0) return 0;
        int[] loc = new int[2];
        actionsRow.getLocationOnScreen(loc);
        return loc[1];
    }

    /** True when the card should open automatically with the keyboard. */
    public boolean isPinned() {
        return pinned;
    }

    void restorePin() {
        pinned = true;
        applyPinStyle();
    }

    void closeByUser() {
        pinned = false;
        dismiss();
    }

    /**
     * Updates the two dropdown labels in the card header.
     */
    public void setLanguages(String sourceLabel, String targetLabel) {
        String from = sourceLabel == null ? "" : sourceLabel;
        String to = targetLabel == null ? "" : targetLabel;
        boolean ja = LanguageSettings.isJaUi(ime);
        sourceBtn.setText(ui("元:", "Src:", ja) + from + " ▾");
        targetBtn.setText(ui("先:", "Tgt:", ja) + to + " ▾");
        sourceBtn.setContentDescription(ui("翻訳元の言語を変更", "Change source language", ja) + ": " + from);
        targetBtn.setContentDescription(ui("翻訳先の言語を変更", "Change target language", ja) + ": " + to);
        labels(ja);
        resizeToContent();
    }

    /**
     * Updates the card content. Nothing is written to preferences or disk; the
     * caller's strings live only in the view hierarchy for the life of this
     * popup.
     */
    public void render(String original, String translationOrStatus, boolean success) {
        try {
            final String safeOriginal = original == null ? "" : original;
            final String safeTranslation = translationOrStatus == null ? "" : translationOrStatus;
            final boolean ja = LanguageSettings.isJaUi(ime);

            final String translationLabel = success
                ? ui("訳文", "Translation", ja) : ui("状態", "Status", ja);
            translationCaption.setText(translationLabel);
            translationView.setText(safeTranslation);
            translationView.setTextColor(success ? palette.accent : palette.muted);
            translationView.setContentDescription(translationLabel + ": " + safeTranslation);

            final String originalLabel = ui("原文", "Original", ja);
            originalCaption.setText(originalLabel);
            originalView.setText(safeOriginal);
            originalView.setContentDescription(originalLabel + ": " + safeOriginal);

            resizeToContent();
        } catch (Throwable t) {
            Log.w(TAG, "render failed", t);
        }
    }

    private TextView dropdownButton(String description, View.OnClickListener listener) {
        TextView b = new TextView(ime);
        b.setTextSize(12);
        b.setTextColor(palette.accent);
        b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setMinHeight(dp(26));
        b.setSaveEnabled(false);
        b.setFocusable(false);
        b.setFocusableInTouchMode(false);
        b.setClickable(true);
        b.setPadding(dp(8), 0, dp(4), 0);
        b.setContentDescription(description);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(6));
        bg.setStroke(dp(1), withAlpha(palette.accent, 0x99));
        bg.setColor(palette.surface);
        b.setBackground(bg);
        if (listener != null) b.setOnClickListener(listener);
        return b;
    }

    /** Explicitly closes the card. The close callback runs once, if it was showing. */
    public void dismiss() {
        final boolean notify = visible && !closeNotified;
        generation++;
        visible = false;
        closeNotified = true;
        layoutKnown = false;
        unwatch();
        try {
            if (popup.isShowing()) popup.dismiss();
        } catch (Throwable t) {
            Log.w(TAG, "dismiss failed", t);
        }
        if (notify) notifyClosed();
        notifyGeometryChanged();
    }

    public boolean isShowing() {
        return visible && popup.isShowing();
    }

    /** Top edge of the card in the IME window's coordinate space. */
    int topInWindow() {
        return layoutBarTopWin - layoutHeight;
    }

    /** Listener invoked whenever the visible card bounds change or it closes. */
    void setGeometryListener(Runnable listener) {
        this.geometryListener = listener;
    }

    /** Follows the bar when insets, keyboard height or the anchor position change. */
    void followAnchor() {
        if (!isShowing()) return;
        int oldX = layoutX, oldTop = layoutBarTopWin, oldWidth = layoutWidth, oldMax = layoutMaxHeight;
        if (!readAnchorGeometry(watchedDecor)) {
            dismiss();
        } else if (oldX != layoutX || oldTop != layoutBarTopWin
                || oldWidth != layoutWidth || oldMax != layoutMaxHeight) {
            updateWindow(contentHeight());
        }
    }

    private boolean readAnchorGeometry(View decor) {
        if (decor == null || decor.getWindowToken() == null
                || !decor.isAttachedToWindow()) return false;
        if (decor.getWidth() <= 0 || decor.getHeight() <= 0) return false;
        if (anchor.getWindowToken() == null || !anchor.isAttachedToWindow()
                || anchor.getWidth() <= 0 || anchor.getHeight() <= 0) return false;

        // The anchor is measured on screen, then expressed in the IME window we attach to.
        decor.getLocationOnScreen(dScreen);
        anchor.getLocationOnScreen(aScreen);
        decor.getLocationInWindow(dWin);

        int barTopWin = aScreen[1] - dScreen[1] + dWin[1];
        int xWin = aScreen[0] - dScreen[0] + dWin[0];

        visibleFrame.setEmpty();
        decor.getWindowVisibleDisplayFrame(visibleFrame);
        if (visibleFrame.isEmpty()) {
            visibleFrame.set(0, 0, ime.getResources().getDisplayMetrics().widthPixels,
                ime.getResources().getDisplayMetrics().heightPixels);
        }

        int available = aScreen[1] - Math.max(0, visibleFrame.top) - dp(TOP_GAP_DP);
        int maxHeight = Math.min(available, dp(MAX_CARD_HEIGHT_DP));
        if (maxHeight < dp(MIN_CARD_HEIGHT_DP)) return false;

        int width = Math.min(anchor.getWidth(), Math.min(decor.getWidth(), visibleFrame.width()));
        if (width <= 0) return false;
        int visibleLeftWin = visibleFrame.left - dScreen[0] + dWin[0];
        int visibleRightWin = visibleFrame.right - dScreen[0] + dWin[0];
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
        unwatch();
        if (notify) notifyClosed();
        notifyGeometryChanged();
    }

    /**
     * Resizes the already-visible card after render() so the viewport follows
     * the content (up to the available, capped height). The bottom edge stays
     * attached to the bar.
     */
    private void resizeToContent() {
        if (!layoutKnown || !visible || !popup.isShowing()) return;
        int height = contentHeight();
        if (height != layoutHeight) updateWindow(height);
    }

    private int contentHeight() {
        final int contentWidth = Math.max(1,
            layoutWidth - root.getPaddingLeft() - root.getPaddingRight());
        final int desiredHeight = measureDesiredHeight(contentWidth)
            + root.getPaddingTop() + root.getPaddingBottom();
        // A collapsed card only shows the header and actions, so its natural
        // height may be below the minimum used for the expanded reading area.
        final int minimum = collapsed ? 0 : dp(MIN_CARD_HEIGHT_DP);
        return Math.min(layoutMaxHeight, Math.max(desiredHeight, minimum));
    }

    private void updateWindow(int cardHeight) {
        try {
            popup.update(layoutX, layoutBarTopWin - cardHeight,
                layoutWidth, cardHeight, true);
            layoutHeight = cardHeight;
            notifyGeometryChanged();
        } catch (Throwable t) {
            Log.w(TAG, "resize failed", t);
        }
    }

    private void notifyGeometryChanged() {
        if (geometryListener == null) return;
        try { geometryListener.run(); } catch (Throwable ignored) { }
    }

    private void notifyClosed() {
        if (closed == null) return;
        try {
            closed.run();
        } catch (Throwable t) {
            Log.w(TAG, "close callback failed", t);
        }
    }

    private void watch(View decor) {
        unwatch();
        watchedDecor = decor;
        if (decor != null) decor.addOnAttachStateChangeListener(detachWatcher);
        if (anchor != null && anchor != decor) {
            watchedAnchor = anchor;
            anchor.addOnAttachStateChangeListener(detachWatcher);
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

    private int measureDesiredHeight(int contentWidth) {
        final int widthSpec = View.MeasureSpec.makeMeasureSpec(
            contentWidth, View.MeasureSpec.EXACTLY);
        final int heightSpec = View.MeasureSpec.makeMeasureSpec(
            0, View.MeasureSpec.UNSPECIFIED);
        int height = 0;
        if (header.getVisibility() != View.GONE) {
            header.measure(widthSpec, heightSpec);
            height += header.getMeasuredHeight();
        }
        if (actionsRow.getVisibility() != View.GONE) {
            actionsRow.measure(widthSpec, heightSpec);
            height += actionsRow.getMeasuredHeight();
        }
        if (!collapsed && scroll.getVisibility() != View.GONE) {
            body.measure(widthSpec, heightSpec);
            height += body.getMeasuredHeight()
                + scroll.getPaddingTop() + scroll.getPaddingBottom();
        }
        return height;
    }

    private TextView contentText() {
        TextView v = plainText();
        v.setTextColor(palette.text);
        v.setGravity(Gravity.START | Gravity.TOP);
        v.setSingleLine(false);
        v.setEllipsize(null);
        v.setHorizontallyScrolling(false);
        v.setPadding(0, dp(2), 0, 0);
        return v;
    }

    /**
     * Hides the reading area without relaxing pin state or dropping content;
     * the header and action row stay available so the card can be expanded.
     */
    private void toggleCollapse() {
        pre();
        collapsed = !collapsed;
        scroll.setVisibility(collapsed ? View.GONE : View.VISIBLE);
        labels(LanguageSettings.isJaUi(ime));
        resizeToContent();
    }

    /** Applies current language labels and accessibility state to card controls. */
    private void labels(boolean ja) {
        closeBtn.setContentDescription(ui("閉じる", "Close", ja));

        applyPinStyle();

        collapseBtn.setText(collapsed
            ? ui("ひらく", "Expand", ja) : ui("たたむ", "Collapse", ja));
        collapseBtn.setContentDescription(collapsed
            ? ui("カードを展開", "Expand card", ja)
            : ui("カードを折りたたむ", "Collapse card", ja));

        refreshBtn.setText(ui("更新", "Refresh", ja));
        refreshBtn.setContentDescription(
            ui("クリップボードから再読み込み", "Refresh from clipboard", ja));

        usePairBtn.setText(ui("返信先", "Reply", ja));
        usePairBtn.setContentDescription(ui(
            "受信した原文を返信の訳先に使う",
            "Use received source as reply target", ja));
    }

    private TextView actionButton() {
        TextView b = plainText();
        b.setTextSize(11);
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setAllCaps(false);
        b.setClickable(true);
        b.setFocusable(false);
        b.setMinWidth(0);
        b.setMinHeight(dp(36));
        b.setPadding(dp(3), 0, dp(3), 0);
        b.setTextColor(stateColors(palette.accent, palette.text));
        b.setBackground(roundedStates(false));
        return b;
    }

    private LinearLayout.LayoutParams actionParams() {
        return new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    }

    /** Rounded action background; pinned/checked state uses the same accent wash. */
    private GradientDrawable roundedStates(boolean checkable) {
        final GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(6));
        final int active = withAlpha(palette.accent, 0x33);
        if (checkable) {
            bg.setColor(new ColorStateList(
                new int[][] {
                    new int[] { android.R.attr.state_checked },
                    new int[] { android.R.attr.state_pressed },
                    new int[0]
                },
                new int[] { active, active, Color.TRANSPARENT }));
        } else {
            bg.setColor(stateColors(active, Color.TRANSPARENT));
        }
        return bg;
    }

    private void runAction(Runnable action) {
        if (action == null) return;
        pre();
        try {
            action.run();
        } catch (Throwable t) {
            Log.w(TAG, "card action failed", t);
            actionErrorToast();
        }
    }

    private void pre() {
        if (preAction != null) {
            try { preAction.run(); } catch (Throwable ignored) { }
        }
    }

    private void actionErrorToast() {
        try {
            android.widget.Toast.makeText(ime,
                ui("操作を実行できませんでした", "Could not complete action"),
                android.widget.Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) { }
    }

    /** Solid accent fill when pinned so the state is unmistakable at a glance. */
    private void applyPinStyle() {
        boolean ja = LanguageSettings.isJaUi(ime);
        pinBtn.setText(pinned ? ("✓ " + ui("固定中", "Pinned", ja)) : ui("固定", "Pin", ja));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(6));
        bg.setStroke(dp(1), pinned ? palette.accent : palette.muted);
        bg.setColor(pinned ? withAlpha(palette.accent, 0xE6) : Color.TRANSPARENT);
        pinBtn.setBackground(bg);
        pinBtn.setTextColor(pinned ? palette.bg : palette.accent);
        pinBtn.setContentDescription(pinned
            ? ui("受信翻訳を自動表示中（タップで解除）", "Open with keyboard (tap to unpin)", ja)
            : ui("キーボードを開くたびに受信翻訳を表示", "Pin to open Translate received with the keyboard", ja));
    }

    /** Plain, non-interactive, non-persisting TextView used for card content. */
    private TextView plainText() {
        TextView v = new TextView(ime);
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

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private ColorStateList stateColors(int pressed, int normal) {
        return new ColorStateList(
            new int[][] {
                new int[] { android.R.attr.state_pressed },
                new int[0]
            },
            new int[] { pressed, normal });
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
    }

    private String ui(String ja, String en) { return ui(ja, en, LanguageSettings.isJaUi(ime)); }

    private static String ui(String ja, String en, boolean jaUi) {
        return jaUi ? ja : en;
    }

    private int dp(float value) {
        return Math.round(value * ime.getResources().getDisplayMetrics().density);
    }
}
