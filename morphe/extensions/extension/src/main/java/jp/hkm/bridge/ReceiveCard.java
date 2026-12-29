package jp.hkm.bridge;

import android.content.res.ColorStateList;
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
import jp.hkm.translator.LanguageSettings;

/**
 * Non-focusable card displayed directly above the HKM IME bar.
 *
 * <p>Two modes share the same window geometry, scrollable body and dismiss
 * lifecycle:
 * <ul>
 *     <li>Receive mode shows the translation above the original, exposes a
 *     source-language selector and a reply action.</li>
 *     <li>Draft-preview mode shows a translated draft above the original draft
 *     and exposes an explicit apply action.</li>
 * </ul>
 *
 * <p>The card is a non-focusable {@link PopupWindow}, so the editor keeps focus
 * and its input connection. The original and translation are plain
 * {@link TextView}s: they are neither links nor editable. Nothing rendered here
 * is persisted.
 */
final class ReceiveCard {
    private static final String TAG = "HkmReceiveCard";

    // Palette copied from TranslateBar so both overlays stay visually identical.
    private static final int COLOR_BAR = 0xff172534;
    private static final int COLOR_TEXT = 0xffffffff;
    private static final int COLOR_MUTED = 0xffb9c9df;
    private static final int COLOR_ACCENT = 0xff85ebdb;
    private static final int COLOR_ACCENT_DARK = 0xff2f7d78;
    private static final int COLOR_DISABLED_BG = 0xff596273;

    private static final int MIN_CARD_HEIGHT_DP = 150;
    private static final int DEFAULT_CARD_HEIGHT_DP = 250;
    private static final int MAX_CARD_HEIGHT_DP = 300;
    private static final int TOP_GAP_DP = 8;

    private final InputMethodService ime;
    private final View anchor;
    private final Runnable pickSource;
    private final View.OnClickListener action;
    private final Runnable closed;
    private final boolean draftPreview;

    private final PopupWindow popup;
    private final LinearLayout root;
    private final LinearLayout header;
    private final LinearLayout body;
    private final LinearLayout footer;
    private final ScrollView scroll;
    /** Source-language button; null in draft-preview mode. */
    private final TextView sourceBtn;
    /** Title; only present in draft-preview mode. */
    private final TextView titleView;
    /** Language pair hint under the title; only present in draft-preview mode. */
    private final TextView pairView;
    private final TextView closeBtn;
    private final TextView translationCaption;
    private final TextView translationView;
    private final TextView originalCaption;
    private final TextView originalView;
    private final TextView replyBtn;

    private boolean visible;
    private boolean closeNotified;
    private boolean replyReady;
    private boolean hasRendered;
    private int generation;
    private boolean layoutKnown;
    private int layoutX;
    private int layoutWidth;
    private int layoutBarTopWin;
    private int layoutMaxHeight;
    private int layoutHeight;
    private View watchedDecor;
    private View watchedAnchor;
    private final View.OnAttachStateChangeListener detachWatcher =
        new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) { }

            @Override public void onViewDetachedFromWindow(View v) {
                // The bar or IME window went away. Dismiss through our normal path so
                // the owner is told exactly once.
                dismiss();
            }
        };

    /** Receive mode: source picker plus a reply action that receives its clicked view. */
    ReceiveCard(InputMethodService ime, View anchor, Runnable pickSource,
                View.OnClickListener reply, Runnable closed) {
        this(ime, anchor, pickSource, reply, closed, false);
    }

    /** Draft-preview mode: no source picker, applies the translated draft explicitly. */
    ReceiveCard(InputMethodService ime, View anchor, View.OnClickListener apply,
                Runnable closed) {
        this(ime, anchor, null, apply, closed, true);
    }

    private ReceiveCard(InputMethodService ime, View anchor, Runnable pickSource,
                        View.OnClickListener action, Runnable closed, boolean draftPreview) {
        this.ime = ime;
        this.anchor = anchor;
        this.pickSource = pickSource;
        this.action = action;
        this.closed = closed;
        this.draftPreview = draftPreview;

        root = new LinearLayout(ime);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(COLOR_BAR);
        root.setPadding(dp(14), dp(6), dp(14), dp(10));
        root.setSaveEnabled(false);
        root.setFocusable(false);
        root.setFocusableInTouchMode(false);

        header = new LinearLayout(ime);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        if (draftPreview) {
            LinearLayout titles = new LinearLayout(ime);
            titles.setOrientation(LinearLayout.VERTICAL);
            titles.setGravity(Gravity.CENTER_VERTICAL);

            titleView = new TextView(ime);
            titleView.setText(ui("翻訳した返信", "Translated reply"));
            titleView.setTextSize(14);
            titleView.setTextColor(COLOR_TEXT);
            titleView.setSingleLine(true);
            titleView.setEllipsize(TextUtils.TruncateAt.END);
            titleView.setSaveEnabled(false);
            titleView.setFocusable(false);
            titleView.setClickable(false);
            titleView.setLongClickable(false);

            pairView = caption();
            pairView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            pairView.setVisibility(View.GONE);

            titles.addView(titleView, matchWrap());
            titles.addView(pairView, matchWrap());
            header.addView(titles,
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            sourceBtn = null;
        } else {
            titleView = null;
            pairView = null;
            sourceBtn = new TextView(ime);
            sourceBtn.setTextSize(13);
            sourceBtn.setTextColor(stateColors(COLOR_TEXT, COLOR_ACCENT));
            sourceBtn.setSingleLine(true);
            sourceBtn.setEllipsize(TextUtils.TruncateAt.END);
            sourceBtn.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            sourceBtn.setMinHeight(dp(48));
            sourceBtn.setPadding(dp(10), 0, dp(10), 0);
            sourceBtn.setSaveEnabled(false);
            sourceBtn.setFocusable(false);
            sourceBtn.setFocusableInTouchMode(false);
            sourceBtn.setClickable(true);
            GradientDrawable sourceBackground = new GradientDrawable();
            sourceBackground.setCornerRadius(dp(8));
            sourceBackground.setStroke(dp(1), COLOR_ACCENT);
            sourceBackground.setColor(stateColors(COLOR_ACCENT_DARK, COLOR_BAR));
            sourceBtn.setBackground(sourceBackground);
            sourceBtn.setOnClickListener(v -> {
                if (pickSource != null) pickSource.run();
            });
            header.addView(sourceBtn,
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }

        closeBtn = new TextView(ime);
        closeBtn.setText("×");
        closeBtn.setTextSize(22);
        closeBtn.setGravity(Gravity.CENTER);
        closeBtn.setTextColor(stateColors(COLOR_ACCENT, COLOR_MUTED));
        closeBtn.setContentDescription(ui("閉じる", "Close"));
        closeBtn.setSaveEnabled(false);
        closeBtn.setFocusable(false);
        closeBtn.setFocusableInTouchMode(false);
        closeBtn.setClickable(true);
        closeBtn.setMinWidth(dp(48));
        closeBtn.setMinHeight(dp(48));
        closeBtn.setPadding(0, 0, 0, 0);
        GradientDrawable closeBackground = new GradientDrawable();
        closeBackground.setCornerRadius(dp(24));
        closeBackground.setColor(stateColors(COLOR_DISABLED_BG, 0x00000000));
        closeBtn.setBackground(closeBackground);
        closeBtn.setOnClickListener(v -> dismiss());
        header.addView(closeBtn, new LinearLayout.LayoutParams(dp(48), dp(48)));

        translationCaption = caption();
        translationCaption.setText(ui("訳文", "Translation"));
        translationView = contentText();
        translationView.setTextSize(16);
        translationView.setTextColor(COLOR_ACCENT);

        originalCaption = caption();
        originalCaption.setText(originalCaptionText());
        originalView = contentText();
        originalView.setTextSize(15);
        originalView.setTextColor(COLOR_MUTED);

        body = new LinearLayout(ime);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(2), dp(10), dp(2), dp(2));
        body.setSaveEnabled(false);
        body.addView(translationCaption, matchWrap());
        body.addView(translationView, matchWrap());
        LinearLayout.LayoutParams originalParams = matchWrap();
        originalParams.topMargin = dp(12);
        body.addView(originalCaption, originalParams);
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

        footer = new LinearLayout(ime);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setPadding(0, dp(8), 0, 0);

        replyBtn = new TextView(ime);
        replyBtn.setTextSize(14);
        replyBtn.setGravity(Gravity.CENTER);
        replyBtn.setMinHeight(dp(48));
        replyBtn.setPadding(dp(12), 0, dp(12), 0);
        replyBtn.setSaveEnabled(false);
        replyBtn.setFocusable(false);
        replyBtn.setFocusableInTouchMode(false);
        replyBtn.setClickable(true);
        replyBtn.setTextColor(new ColorStateList(
            new int[][] {
                new int[] { -android.R.attr.state_enabled },
                new int[] { android.R.attr.state_pressed },
                new int[0]
            },
            new int[] { COLOR_MUTED, COLOR_TEXT, COLOR_BAR }));
        GradientDrawable replyBackground = new GradientDrawable();
        replyBackground.setCornerRadius(dp(8));
        replyBackground.setColor(new ColorStateList(
            new int[][] {
                new int[] { -android.R.attr.state_enabled },
                new int[] { android.R.attr.state_pressed },
                new int[0]
            },
            new int[] { COLOR_DISABLED_BG, COLOR_ACCENT_DARK, COLOR_ACCENT }));
        replyBtn.setBackground(replyBackground);
        replyBtn.setEnabled(false);
        replyBtn.setOnClickListener(v -> {
            if (replyReady && action != null) action.onClick(v);
        });
        footer.addView(replyBtn,
            new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        root.addView(header, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(footer, new LinearLayout.LayoutParams(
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
        popup.setInputMethodMode(PopupWindow.INPUT_METHOD_NEEDED);
        popup.setBackgroundDrawable(new ColorDrawable(COLOR_BAR));

        if (sourceBtn != null) {
            String fallback = ui("原文の言語", "Original language");
            sourceBtn.setText(fallback + " ▾");
            sourceBtn.setContentDescription(
                ui("原文の言語を変更", "Change original language") + ": " + fallback);
        }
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

            layoutHeight = contentHeight();
            final int gen = ++generation;
            closeNotified = false;
            popup.setWidth(layoutWidth);
            popup.setHeight(layoutHeight);
            popup.setOnDismissListener(() -> handlePopupDismissed(gen));
            popup.showAtLocation(decor, Gravity.TOP | Gravity.LEFT, layoutX, layoutBarTopWin - layoutHeight);
            visible = true;
            watch(decor);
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

    private boolean readAnchorGeometry(View decor) {
        if (decor == null || decor.getWindowToken() == null
                || !decor.isAttachedToWindow()) return false;
        if (decor.getWidth() <= 0 || decor.getHeight() <= 0) return false;
        if (anchor.getWindowToken() == null || !anchor.isAttachedToWindow()
                || anchor.getWidth() <= 0 || anchor.getHeight() <= 0) return false;

        // The anchor is measured on screen, then expressed in the IME window we attach to.
        int[] dScreen = new int[2];
        int[] aScreen = new int[2];
        int[] dWin = new int[2];
        decor.getLocationOnScreen(dScreen);
        anchor.getLocationOnScreen(aScreen);
        decor.getLocationInWindow(dWin);

        int barTopWin = aScreen[1] - dScreen[1] + dWin[1];
        int xWin = aScreen[0] - dScreen[0] + dWin[0];

        Rect visibleFrame = new Rect();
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

    /** Keeps the card attached to the bar after insets or keyboard height change. */
    void followAnchor() {
        if (!isShowing()) return;
        int oldX = layoutX, oldTop = layoutBarTopWin, oldWidth = layoutWidth, oldMax = layoutMaxHeight;
        if (!readAnchorGeometry(watchedDecor)) {
            dismiss();
        } else if (oldX != layoutX || oldTop != layoutBarTopWin || oldWidth != layoutWidth || oldMax != layoutMaxHeight) {
            updateWindow(contentHeight());
        }
    }

    /**
     * Updates the card in place. Nothing is written to preferences; the caller's
     * strings live only in the view hierarchy for the life of this popup.
     */
    public void render(String pair, String original, String translationOrStatus,
                       boolean success, String replyLabel) {
        try {
            final String safePair = pair == null ? "" : pair;
            final String safeOriginal = original == null ? "" : original;
            final String safeTranslation = translationOrStatus == null ? "" : translationOrStatus;
            final String safeReply = replyLabel == null ? "" : replyLabel;

            if (sourceBtn != null) {
                final String pairText = safePair.isEmpty()
                    ? ui("原文の言語", "Original language") : safePair;
                sourceBtn.setText(pairText + " ▾");
                sourceBtn.setContentDescription(
                    ui("原文の言語を変更", "Change original language") + ": " + pairText);
            }
            if (pairView != null) {
                if (safePair.isEmpty()) {
                    pairView.setText("");
                    pairView.setVisibility(View.GONE);
                } else {
                    pairView.setText(safePair);
                    pairView.setVisibility(View.VISIBLE);
                }
            }

            final String translationLabel = success
                ? ui("訳文", "Translation") : ui("状態", "Status");
            translationCaption.setText(translationLabel);
            translationView.setText(safeTranslation);
            translationView.setTextColor(success ? COLOR_ACCENT : COLOR_MUTED);
            translationView.setContentDescription(translationLabel + ": " + safeTranslation);

            final String originalLabel = originalCaptionText();
            originalCaption.setText(originalLabel);
            originalView.setText(safeOriginal);
            originalView.setContentDescription(originalLabel + ": " + safeOriginal);

            final String fallbackAction = draftPreview
                ? ui("適用", "Apply") : ui("返信", "Reply");
            final String actionText = safeReply.isEmpty() ? fallbackAction : safeReply;
            replyBtn.setText(actionText);
            replyBtn.setContentDescription(actionText);
            replyReady = success;
            replyBtn.setEnabled(success);
            hasRendered = true;
            resizeToContent();
        } catch (Throwable t) {
            Log.w(TAG, "render failed", t);
        }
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
    }

    public boolean isShowing() {
        return visible && popup.isShowing();
    }

    /** The source selector button in receive mode, or null in draft-preview mode. */
    View sourceAnchor() {
        return sourceBtn;
    }

    private void handlePopupDismissed(int gen) {
        if (gen != generation) return;
        final boolean notify = visible && !closeNotified;
        visible = false;
        closeNotified = true;
        layoutKnown = false;
        unwatch();
        if (notify) notifyClosed();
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
        return Math.min(layoutMaxHeight, Math.max(desiredHeight,
            dp(hasRendered ? MIN_CARD_HEIGHT_DP : DEFAULT_CARD_HEIGHT_DP)));
    }

    private void updateWindow(int cardHeight) {
        try {
            popup.update(layoutX, layoutBarTopWin - cardHeight,
                layoutWidth, cardHeight, true);
            layoutHeight = cardHeight;
        } catch (Throwable t) {
            Log.w(TAG, "resize failed", t);
        }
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
        header.measure(widthSpec, heightSpec);
        body.measure(widthSpec, heightSpec);
        footer.measure(widthSpec, heightSpec);
        return header.getMeasuredHeight() + body.getMeasuredHeight() + footer.getMeasuredHeight();
    }

    private String originalCaptionText() {
        return draftPreview ? ui("返信原文", "Original draft") : ui("原文", "Original");
    }

    private TextView caption() {
        TextView v = new TextView(ime);
        v.setTextSize(11);
        v.setTextColor(COLOR_MUTED);
        v.setGravity(Gravity.START);
        v.setSingleLine(true);
        v.setEllipsize(TextUtils.TruncateAt.END);
        v.setSaveEnabled(false);
        v.setFocusable(false);
        v.setClickable(false);
        // Visual captions only; the text views below carry the accessible label.
        v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return v;
    }

    private TextView contentText() {
        TextView v = new TextView(ime);
        v.setTextColor(COLOR_TEXT);
        v.setGravity(Gravity.START | Gravity.TOP);
        v.setSingleLine(false);
        v.setEllipsize(null);
        v.setHorizontallyScrolling(false);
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
        v.setPadding(0, dp(2), 0, 0);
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

    private String ui(String ja, String en) {
        return LanguageSettings.ui(ime, ja, en);
    }

    private int dp(float value) {
        return Math.round(value * ime.getResources().getDisplayMetrics().density);
    }
}
