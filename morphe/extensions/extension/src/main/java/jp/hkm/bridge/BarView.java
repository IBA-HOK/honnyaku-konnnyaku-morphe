package jp.hkm.bridge;

import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.inputmethodservice.InputMethodService;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import jp.hkm.translator.HkmPalette;
import jp.hkm.translator.HkmPrefs;
import jp.hkm.translator.LanguageSettings;

/**
 * Programmatic HKM bar surface above the IME.
 *
 * <p>Both text lines and their padding form one hit target. The language
 * pair and the other controls live in a separate horizontal strip below it.
 *
 * <p>The owner drives all interaction and data state. In particular this view
 * never binds click listeners, never changes the checked state of the toggle,
 * and {@link #render(boolean)} leaves the text/visibility of the preview,
 * original, receive and undo views alone. The owner also owns the explicit
 * "more" action (the {@link #more} button) that opens the full preview/actions
 * panel.
 */
public final class BarView {
    private static final int CONTROLS_DP = 32;
    private static final int PREVIEW_NORMAL_DP = 48;
    private static final int PREVIEW_COMPACT_DP = 24;
    static final int TOGGLE_WIDTH_DP = 48;
    static final int UNDO_WIDTH_DP = 48;
    static final int RECEIVE_WIDTH_DP = 50;
    static final int ICON_WIDTH_DP = 28;
    static final int LANG_MIN_WIDTH_DP = 90;

    private static final int PAD_HORIZONTAL_DP = 8;
    private final InputMethodService ime;
    final LinearLayout previewArea;
    private final LinearLayout controls;
    private final TextView direction;
    private HkmPalette palette;

    /** Root of the bar; use this as the PopupWindow content view. */
    public final LinearLayout row;
    /** Switch touch area. */
    public final LinearLayout toggleCol;
    public final TextView preview;
    public final TextView original;
    public final TextView srcBtn;
    public final TextView tgtBtn;
    public final TextView receiveBtn;
    public final TextView undoBtn;
    public final TextView settings;
    public final TextView close;
    /** Explicit entry point to the full preview/actions panel. */
    public final TextView more;
    public final Switch toggle;

    public BarView(InputMethodService ime) {
        this.ime = ime;
        palette = HkmPalette.of(ime);
        final boolean ja = LanguageSettings.isJaUi(ime);

        row = new LinearLayout(ime);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setSaveEnabled(false);
        row.setBackgroundColor(palette.bg);

        previewArea = new LinearLayout(ime);
        previewArea.setOrientation(LinearLayout.VERTICAL);
        previewArea.setGravity(Gravity.CENTER_VERTICAL);
        previewArea.setSaveEnabled(false);
        previewArea.setFocusable(true);
        previewArea.setPadding(dp(PAD_HORIZONTAL_DP), 0, dp(PAD_HORIZONTAL_DP), 0);

        original = makeText("", palette.muted, 11f);
        original.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        original.setClickable(false);
        original.setFocusable(false);
        original.setPadding(0, 0, 0, 0);
        original.setVisibility(View.GONE);

        preview = makeText("", palette.accent, 15f);
        // The parent owns tap and long press even when a gesture starts on text.
        preview.setClickable(false);
        preview.setFocusable(false);
        preview.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        preview.setPadding(dp(2), 0, dp(2), 0);
        // The preview is the most important changing text: let a screen reader
        // announce translations as they arrive without stealing focus.
        preview.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);

        previewArea.addView(original, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        previewArea.addView(preview, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        row.addView(previewArea, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(PREVIEW_NORMAL_DP)));

        controls = new LinearLayout(ime);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        controls.setSaveEnabled(false);
        controls.setPadding(dp(4), 0, dp(4), 0);
        controls.setBackground(rounded(palette.surface, 12));
        row.addView(controls, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(CONTROLS_DP)));

        LinearLayout languages = new LinearLayout(ime);
        languages.setOrientation(LinearLayout.HORIZONTAL);
        languages.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        languages.setSaveEnabled(false);
        srcBtn = makeText("", palette.text, 12f);
        tgtBtn = makeText("", palette.text, 12f);
        direction = makeText("→", palette.muted, 13f);
        direction.setClickable(false);
        direction.setFocusable(false);
        direction.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        languages.addView(srcBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        languages.addView(direction, new LinearLayout.LayoutParams(dp(14), ViewGroup.LayoutParams.MATCH_PARENT));
        languages.addView(tgtBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        toggleCol = new LinearLayout(ime);
        toggleCol.setOrientation(LinearLayout.VERTICAL);
        toggleCol.setGravity(Gravity.CENTER);
        toggleCol.setSaveEnabled(false);
        toggleCol.setPadding(dp(2), 0, dp(2), 0);

        toggle = new Switch(ime);
        toggle.setSaveEnabled(false);
        toggle.setText("");
        toggle.setShowText(false);
        toggle.setPadding(0, 0, 0, 0);
        toggle.setMinimumWidth(0);
        toggle.setMinimumHeight(0);
        toggle.setFocusable(true);
        toggle.setContentDescription(ui("翻訳のオン・オフ", "Turn translation on or off", ja));
        applyToggleTints(palette);

        toggleCol.addView(toggle, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        receiveBtn = makeText(ui("受信\nを翻訳", "Translate\nreceived", ja), palette.accent, 10f);
        receiveBtn.setSingleLine(false);
        receiveBtn.setMaxLines(2);
        receiveBtn.setGravity(Gravity.CENTER);
        receiveBtn.setContentDescription(ui("受信を翻訳", "Translate received text", ja));
        // Undo starts hidden; the owner shows it after a verified commit and may
        // replace its text/description for the current locale.
        undoBtn = makeText(ui("元に戻す", "Undo", ja), palette.accent, 9.5f);
        undoBtn.setGravity(Gravity.CENTER);
        undoBtn.setVisibility(View.GONE);
        undoBtn.setContentDescription(ui("翻訳を元に戻す", "Undo translation", ja));

        // Text presentation selector keeps the gear a tintable glyph instead of emoji.
        settings = makeText("⚙\uFE0E", palette.muted, 18f);
        settings.setContentDescription(ui("設定を開く", "Open settings", ja));
        more = makeText("⋯", palette.accent, 22f);
        more.setContentDescription(
            ui("全文と操作を表示", "Show full preview and actions", ja));
        close = makeText("×", palette.error, 20f);
        close.setContentDescription(ui("バーを閉じる", "Dismiss translation bar", ja));

        controls.addView(languages, new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        controls.addView(toggleCol, new LinearLayout.LayoutParams(
            dp(TOGGLE_WIDTH_DP), ViewGroup.LayoutParams.MATCH_PARENT));
        controls.addView(undoBtn, new LinearLayout.LayoutParams(
            dp(UNDO_WIDTH_DP), ViewGroup.LayoutParams.MATCH_PARENT));
        controls.addView(receiveBtn, new LinearLayout.LayoutParams(
            dp(RECEIVE_WIDTH_DP), ViewGroup.LayoutParams.MATCH_PARENT));
        controls.addView(settings, new LinearLayout.LayoutParams(
            dp(ICON_WIDTH_DP), ViewGroup.LayoutParams.MATCH_PARENT));
        controls.addView(more, new LinearLayout.LayoutParams(
            dp(ICON_WIDTH_DP), ViewGroup.LayoutParams.MATCH_PARENT));
        controls.addView(close, new LinearLayout.LayoutParams(
            dp(ICON_WIDTH_DP), ViewGroup.LayoutParams.MATCH_PARENT));

        controls.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            if (r - l == oldR - oldL) return;
            float density = ime.getResources().getDisplayMetrics().density;
            float scale = widthScale((r - l - v.getPaddingLeft() - v.getPaddingRight()) / density);
            fit(toggleCol, TOGGLE_WIDTH_DP, scale);
            fit(undoBtn, UNDO_WIDTH_DP, scale);
            fit(receiveBtn, RECEIVE_WIDTH_DP, scale);
            fit(settings, ICON_WIDTH_DP, scale);
            fit(more, ICON_WIDTH_DP, scale);
            fit(close, ICON_WIDTH_DP, scale);
        });
        render(false);
    }

    /**
     * Total bar height for the given translation state. The compact preference
     * is read at call time so the owner can call this from insets and popup
     * calculations without caching layout state.
     */
    public int heightPx(boolean enabled) {
        return dp(heightDp(enabled, compactPref()));
    }

    /** Pure height table, exposed for host-side tests. */
    static int heightDp(boolean enabled, boolean compact) {
        return CONTROLS_DP + previewHeightDp(enabled, compact);
    }

    static int previewHeightDp(boolean enabled, boolean compact) {
        return enabled ? (compact ? PREVIEW_COMPACT_DP : PREVIEW_NORMAL_DP) : 0;
    }

    /**
     * Applies palette, compact preference and the enabled/off layout.
     *
     * <p>Only chrome is touched. Preview/original text and visibility, the
     * receive button's label, and undo visibility are owned by the caller and
     * survive this call unchanged.
     */
    public void render(boolean enabled) {
        final boolean compact = compactPref();
        palette = HkmPalette.of(ime);
        final boolean ja = LanguageSettings.isJaUi(ime);

        row.setBackgroundColor(palette.bg);
        controls.setBackground(rounded(palette.surface, 12));
        applyToggleTints(palette);

        previewArea.setVisibility(enabled ? View.VISIBLE : View.GONE);
        previewArea.setOrientation(compact ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        // Subtract rounded pixel heights so both rows fit the reported IME inset.
        setHeight(previewArea, dp(heightDp(enabled, compact)) - dp(CONTROLS_DP));
        previewArea.setBackground(new android.graphics.drawable.RippleDrawable(
            ColorStateList.valueOf(withAlpha(palette.accent, 0x33)), null,
            new android.graphics.drawable.ColorDrawable(0xffffffff)));

        if (compact) {
            original.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            preview.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 2f));
            original.setPadding(0, 0, dp(6), 0);
        } else {
            original.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 2f));
            preview.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 3f));
            original.setPadding(0, 0, 0, 0);
        }
        preview.setTextSize(compact ? 13f : 15f);
        original.setTextSize(compact ? 10f : 11f);
        preview.setTextColor(palette.accent);
        original.setTextColor(palette.muted);

        direction.setTextColor(palette.muted);
        toggle.setContentDescription(ui("翻訳のオン・オフ", "Turn translation on or off", ja));

        settings.setTextColor(palette.muted);
        more.setTextColor(palette.accent);
        close.setTextColor(palette.error);
        settings.setVisibility(View.VISIBLE);
        settings.setContentDescription(ui("設定を開く", "Open settings", ja));
        more.setContentDescription(
            ui("全文と操作を表示", "Show full preview and actions", ja));
        close.setContentDescription(ui("バーを閉じる", "Dismiss translation bar", ja));

        // Source/target labels are owned by the caller (app-specific short labels
        // and pair-switch behavior); do not overwrite them here.
        row.requestLayout();
    }

    static float widthScale(float availableDp) {
        return Math.min(1f, availableDp / (LANG_MIN_WIDTH_DP + TOGGLE_WIDTH_DP + UNDO_WIDTH_DP
            + RECEIVE_WIDTH_DP + 3 * ICON_WIDTH_DP));
    }

    private void fit(View view, int width, float scale) {
        ViewGroup.LayoutParams params = view.getLayoutParams();
        int pixels = dp(width * scale);
        if (params.width != pixels) {
            params.width = pixels;
            view.setLayoutParams(params);
        }
    }

    private void applyToggleTints(HkmPalette p) {
        toggle.setThumbTintList(new ColorStateList(
            new int[][]{ new int[]{android.R.attr.state_checked}, new int[0] },
            new int[]{ p.accent, p.muted }));
        toggle.setTrackTintList(new ColorStateList(
            new int[][]{ new int[]{android.R.attr.state_checked}, new int[0] },
            new int[]{ withAlpha(p.accent, 0x66), withAlpha(p.muted, 0x44) }));
    }

    private TextView makeText(String text, int color, float sizeSp) {
        TextView v = new TextView(ime);
        v.setText(text);
        v.setTextColor(color);
        v.setTextSize(sizeSp);
        v.setGravity(Gravity.CENTER);
        v.setSaveEnabled(false);
        v.setSingleLine(true);
        v.setEllipsize(TextUtils.TruncateAt.END);
        v.setIncludeFontPadding(false);
        v.setMinWidth(0);
        v.setMinHeight(0);
        v.setPadding(0, 0, 0, 0);
        v.setClickable(true);
        v.setFocusable(true);
        return v;
    }

    private void setHeight(View view, int heightPx) {
        ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (lp instanceof LinearLayout.LayoutParams) {
            ((LinearLayout.LayoutParams) lp).height = heightPx;
            view.setLayoutParams(lp);
        }
    }

    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radiusDp));
        return drawable;
    }

    private boolean compactPref() {
        try {
            return HkmPrefs.compact(ime);
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private String ui(String ja, String en) { return LanguageSettings.ui(ime, ja, en); }
    private String ui(String ja, String en, boolean jaUi) { return jaUi ? ja : en; }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00ffffff) | ((alpha & 0xff) << 24);
    }

    private int dp(float value) {
        return Math.round(value * ime.getResources().getDisplayMetrics().density);
    }
}
