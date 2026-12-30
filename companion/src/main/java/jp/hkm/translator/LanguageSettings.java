package jp.hkm.translator;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Persists the language pair used by {@link TranslationService}.
 *
 * <p>Defaults are Auto → English. Values are validated against
 * {@link Languages} on every read and write, so an older or corrupted
 * preference cannot pass an arbitrary string into the native prompt.
 */
public final class LanguageSettings {
    private static final String PREFS = "hkm_translation";
    private static final String KEY_SOURCE = "source_lang";
    private static final String KEY_TARGET = "target_lang";

    public static boolean isJaUi(Context context) {
        try {
            android.content.res.Configuration cfg = context.getResources().getConfiguration();
            String lang = !cfg.getLocales().isEmpty() ? cfg.getLocales().get(0).getLanguage() : null;
            return UiText.isJa(lang);
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    public static String ui(Context context, String ja, String en) {
        return isJaUi(context) ? ja : en;
    }

    private LanguageSettings() {}

    /** Current source code, or {@link Languages#AUTO} by default. */
    public static String source(Context context) {
        return Languages.normalizeSource(
            prefs(context).getString(KEY_SOURCE, Languages.DEFAULT_SOURCE));
    }

    /** Current target code, defaulting to English until the user selects one. */
    public static String target(Context context) {
        return Languages.normalizeTarget(
            prefs(context).getString(KEY_TARGET, Languages.DEFAULT_TARGET));
    }

    /** Persists a validated source/target pair. Unknown values fall back to defaults. */
    public static void save(Context context, String source, String target) {
        prefs(context).edit()
            .putString(KEY_SOURCE, Languages.normalizeSource(source))
            .putString(KEY_TARGET, Languages.normalizeTarget(target))
            .apply();
    }

    /** Persists only the source language, leaving the target untouched. */
    public static void saveSource(Context context, String source) {
        prefs(context).edit()
            .putString(KEY_SOURCE, Languages.normalizeSource(source))
            .apply();
    }

    /** Persists only the target language, leaving the source untouched. */
    public static void saveTarget(Context context, String target) {
        prefs(context).edit()
            .putString(KEY_TARGET, Languages.normalizeTarget(target))
            .apply();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
