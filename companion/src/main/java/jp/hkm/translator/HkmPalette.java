package jp.hkm.translator;

import android.content.Context;

/**
 * Colors for the HKM bar, receive card and settings screen.
 *
 * <p>The palette follows {@link HkmPrefs#theme(Context)}: the system choice
 * resolves through the device night mode at the time {@link #of(Context)} is
 * called. A caller that observes a config change can simply call it again.
 */
public final class HkmPalette {
    /** Background of the bar/card. */
    public final int bg;
    /** Raised surface, for cards and popups. */
    public final int surface;
    /** Primary text. */
    public final int text;
    /** Secondary text and captions. */
    public final int muted;
    /** Links, selection and primary actions. */
    public final int accent;
    /** Error and destructive actions. */
    public final int error;

    private static final HkmPalette LIGHT = new HkmPalette(
        0xFFFFFFFF, 0xFFF7F2FA, 0xFF1F1F1F, 0xFF49454F, 0xFF0B57D0, 0xFFB3261E
    );
    private static final HkmPalette DARK = new HkmPalette(
        0xFF131316, 0xFF1E1F22, 0xFFE6E1E5, 0xFFC4C7C5, 0xFFA8C7FA, 0xFFF2B8B5
    );

    private HkmPalette(
        int bg, int surface, int text, int muted, int accent, int error
    ) {
        this.bg = bg;
        this.surface = surface;
        this.text = text;
        this.muted = muted;
        this.accent = accent;
        this.error = error;
    }

    /** Palette for the current configuration and stored theme preference. */
    public static HkmPalette of(Context context) {
        return HkmPrefs.isDark(context) ? DARK : LIGHT;
    }

    /** Palette for an explicit light/dark choice, independent of preferences. */
    public static HkmPalette of(Context context, boolean dark) {
        return dark ? DARK : LIGHT;
    }
}
