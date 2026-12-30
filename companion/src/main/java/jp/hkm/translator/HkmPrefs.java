package jp.hkm.translator;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Preferences for the HKM-specific features layered on top of the language pair.
 *
 * <p>Everything here is user configuration. Typed text, received text and clipboard
 * contents are never written to these preferences. The file is shared with the
 * translation bar, which already stores its own {@code enabled} flag there, so the
 * settings screen, service and IME see the same values without extra processes.
 *
 * <p>Malformed or out-of-range values are ignored on read and replaced by defaults.
 * Setters validate their input so a corrupted preference can never inject an
 * arbitrary package or language into the app-specific lookups.
 */
public final class HkmPrefs {
    public static final String THEME_SYSTEM = "system";
    public static final String THEME_LIGHT = "light";
    public static final String THEME_DARK = "dark";

    public static final String SCOPE_FIELD = "field";
    public static final String SCOPE_APP = "app";
    public static final String SCOPE_GLOBAL = "global";

    /** Upper bounds for the protected-name list. */
    public static final int MAX_PROTECTED_NAMES = 200;
    public static final int MAX_PROTECTED_NAME_LENGTH = 64;

    private static final String PREFS = "hkm_translate_prefs";
    private static final String KEY_COMPACT = "compact";
    private static final String KEY_AUTO_CLIPBOARD = "auto_clipboard";
    private static final String KEY_ALLOW_URLS = "allow_urls";
    private static final String KEY_POWER_SAVE = "power_save";
    private static final String KEY_WIFI_ONLY = "wifi_only";
    private static final String KEY_SCOPE = "scope";
    private static final String KEY_THEME = "theme";
    private static final String KEY_PROTECTED_NAMES = "protected_names";
    private static final String KEY_BLOCKED_APPS = "blocked_apps";
    private static final String KEY_AUTO_ENABLE_APPS = "auto_enable_apps";
    private static final String KEY_APP_SOURCE = "app_source_";
    private static final String KEY_APP_TARGET = "app_target_";

    /**
     * Android application ids have at least two dot-separated segments. The first
     * segment starts with a letter; later segments may start with a digit so
     * preinstalled packages that predate the stricter rule still match.
     */
    private static final Pattern APP_ID =
        Pattern.compile("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+");
    private static final int MAX_APP_ID_LENGTH = 255;

    private HkmPrefs() {}

    // ---------------------------------------------------------------- required getters

    /** Whether the bar and card use the compact layout. Off by default. */
    public static boolean compact(Context context) {
        return getBoolean(context, KEY_COMPACT, false);
    }

    /**
     * Whether the receive card follows automatic clipboard updates while it
     * stays open. Defaults to on; this is the privacy opt-out. It does not
     * cover the first read when the card opens or an explicit refresh, which
     * remain explicit user actions.
     */
    public static boolean autoClipboard(Context context) {
        return getBoolean(context, KEY_AUTO_CLIPBOARD, true);
    }

    /** Whether translation is offered in this application. */
    public static boolean blocked(Context context, String app) {
        return isValidAppId(app) && appSet(context, KEY_BLOCKED_APPS).contains(app);
    }

    /**
     * Source language for {@code app}: the app-specific pair when one is stored,
     * otherwise the global {@link LanguageSettings} source.
     */
    public static String source(Context context, String app) {
        if (isValidAppId(app)) {
            String stored = getString(context, KEY_APP_SOURCE + app, null);
            if (stored != null) {
                return Languages.normalizeSource(stored);
            }
        }
        return LanguageSettings.source(context);
    }

    /** Target language for {@code app}, with the same fallback as {@link #source}. */
    public static String target(Context context, String app) {
        if (isValidAppId(app)) {
            String stored = getString(context, KEY_APP_TARGET + app, null);
            if (stored != null) {
                return Languages.normalizeTarget(stored);
            }
        }
        return LanguageSettings.target(context);
    }

    /**
     * True when {@code app} has its own stored pair, even if it currently equals
     * the global pair. Lets the settings screen distinguish "explicitly set"
     * from "falling back" without comparing values.
     */
    public static boolean hasAppPair(Context context, String app) {
        return isValidAppId(app)
            && (getString(context, KEY_APP_SOURCE + app, null) != null
                || getString(context, KEY_APP_TARGET + app, null) != null);
    }

    /** Persistence scope of the bar's enabled switch: field, app or global. */
    public static String scope(Context context) {
        String value = getString(context, KEY_SCOPE, SCOPE_GLOBAL);
        if (SCOPE_FIELD.equals(value) || SCOPE_APP.equals(value) || SCOPE_GLOBAL.equals(value)) {
            return value;
        }
        return SCOPE_GLOBAL;
    }

    /**
     * Whether the bar enables itself automatically in {@code app}. This is an
     * explicit opt-in and is always false for a blocked application.
     */
    public static boolean autoEnable(Context context, String app) {
        return isValidAppId(app)
            && !blocked(context, app)
            && appSet(context, KEY_AUTO_ENABLE_APPS).contains(app);
    }

    /**
     * Whether translation is allowed in URI editor fields (for example a
     * browser address or search bar). Defaults to on; this is the privacy
     * opt-out. No component fetches a URL from the network.
     */
    public static boolean allowUrls(Context context) {
        return getBoolean(context, KEY_ALLOW_URLS, true);
    }

    /**
     * Protected names as newline-separated literals, in user order. Blank lines
     * and duplicates are removed on write; an absent value is the empty string.
     */
    public static String protectedNames(Context context) {
        return normalizeProtectedNames(getString(context, KEY_PROTECTED_NAMES, ""));
    }

    /** The protected names split into an array; empty when none are configured. */
    public static String[] protectedNameList(Context context) {
        String names = protectedNames(context);
        return names.isEmpty() ? new String[0] : names.split("\n");
    }

    /** System, light or dark. The system choice follows the device night mode. */
    public static String theme(Context context) {
        String value = getString(context, KEY_THEME, THEME_SYSTEM);
        if (THEME_LIGHT.equals(value) || THEME_DARK.equals(value)) {
            return value;
        }
        return THEME_SYSTEM;
    }

    /** True when the current theme resolves to a dark palette. */
    public static boolean isDark(Context context) {
        String value = theme(context);
        if (THEME_DARK.equals(value)) return true;
        if (THEME_LIGHT.equals(value)) return false;
        try {
            Configuration cfg = context.getResources().getConfiguration();
            return (cfg.uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    /** Whether the next model open should use the reduced inference thread count. */
    public static boolean powerSave(Context context) {
        return getBoolean(context, KEY_POWER_SAVE, false);
    }

    /** Whether model downloads and retries must wait for a Wi-Fi network. */
    public static boolean wifiOnly(Context context) {
        return getBoolean(context, KEY_WIFI_ONLY, false);
    }

    // ---------------------------------------------------------------------- setters

    public static void setCompact(Context context, boolean compact) {
        putBoolean(context, KEY_COMPACT, compact);
    }

    public static void setAutoClipboard(Context context, boolean enabled) {
        putBoolean(context, KEY_AUTO_CLIPBOARD, enabled);
    }

    public static void setPowerSave(Context context, boolean enabled) {
        putBoolean(context, KEY_POWER_SAVE, enabled);
    }

    public static void setWifiOnly(Context context, boolean enabled) {
        putBoolean(context, KEY_WIFI_ONLY, enabled);
    }

    public static void setAllowUrls(Context context, boolean enabled) {
        putBoolean(context, KEY_ALLOW_URLS, enabled);
    }

    /** Unknown values fall back to {@link #THEME_SYSTEM}. */
    public static void setTheme(Context context, String theme) {
        String value = THEME_LIGHT.equals(theme) || THEME_DARK.equals(theme)
            ? theme : THEME_SYSTEM;
        putString(context, KEY_THEME, value);
    }

    /** Unknown values fall back to {@link #SCOPE_GLOBAL}. */
    public static void setScope(Context context, String scope) {
        String value = SCOPE_FIELD.equals(scope) || SCOPE_APP.equals(scope)
            ? scope : SCOPE_GLOBAL;
        putString(context, KEY_SCOPE, value);
    }

    /**
     * Replaces the protected-name list. Each line is trimmed; blank lines and
     * duplicates are dropped, entries longer than {@link #MAX_PROTECTED_NAME_LENGTH}
     * are skipped, and at most {@link #MAX_PROTECTED_NAMES} entries are kept.
     */
    public static void setProtectedNames(Context context, String names) {
        putString(context, KEY_PROTECTED_NAMES, normalizeProtectedNames(names));
    }

    /** Adds or removes an application from the blocked list. Invalid ids are ignored. */
    public static void setBlocked(Context context, String app, boolean blocked) {
        putAppInSet(context, KEY_BLOCKED_APPS, app, blocked);
    }

    /**
     * Opts an application in or out of automatic enabling. Blocking an app takes
     * precedence in {@link #autoEnable}; the stored choice stays so unblocking
     * restores it. Invalid ids are ignored.
     */
    public static void setAutoEnable(Context context, String app, boolean enabled) {
        putAppInSet(context, KEY_AUTO_ENABLE_APPS, app, enabled);
    }

    /**
     * Explicitly opts {@code app} in with its own language pair. The global pair
     * is not touched. Both values are validated with {@link Languages}.
     */
    public static void setAppPair(
        Context context, String app, String source, String target
    ) {
        if (!isValidAppId(app)) return;
        SharedPreferences prefs = prefs(context);
        if (prefs == null) return;
        try {
            prefs.edit()
                .putString(KEY_APP_SOURCE + app, Languages.normalizeSource(source))
                .putString(KEY_APP_TARGET + app, Languages.normalizeTarget(target))
                .apply();
        } catch (RuntimeException ignored) {
            // Storage unavailable while the device is locked.
        }
    }

    /**
     * Saves the pair selected by the user in the current application. A package
     * that already has a profile gets its own pair; every other package changes
     * the global {@link LanguageSettings} pair, which keeps the pre-Phase-4
     * behavior for applications the user has not opted in.
     */
    public static void savePair(
        Context context, String app, String source, String target
    ) {
        if (isValidAppId(app) && hasProfile(context, app)) {
            setAppPair(context, app, source, target);
        } else {
            LanguageSettings.save(context, source, target);
        }
    }

    /** Removes only the app's own language pair, keeping blocked/auto-enable flags. */
    public static void clearAppPair(Context context, String app) {
        if (!isValidAppId(app)) return;
        SharedPreferences prefs = prefs(context);
        if (prefs == null) return;
        try {
            prefs.edit()
                .remove(KEY_APP_SOURCE + app)
                .remove(KEY_APP_TARGET + app)
                .apply();
        } catch (RuntimeException ignored) {
            // Storage unavailable while the device is locked.
        }
    }

    /** Removes every per-app setting (pair, blocked and auto-enable) for {@code app}. */
    public static void removeApp(Context context, String app) {
        if (!isValidAppId(app)) return;
        SharedPreferences prefs = prefs(context);
        if (prefs == null) return;
        try {
            Set<String> blocked = appSet(context, KEY_BLOCKED_APPS);
            Set<String> autoEnable = appSet(context, KEY_AUTO_ENABLE_APPS);
            blocked.remove(app);
            autoEnable.remove(app);
            prefs.edit()
                .remove(KEY_APP_SOURCE + app)
                .remove(KEY_APP_TARGET + app)
                .putStringSet(KEY_BLOCKED_APPS, blocked)
                .putStringSet(KEY_AUTO_ENABLE_APPS, autoEnable)
                .apply();
        } catch (RuntimeException ignored) {
            // Storage unavailable while the device is locked.
        }
    }

    /**
     * Sorted package ids that have any app-specific setting: a pair, a blocked
     * flag or an automatic-enable choice.
     */
    public static String[] appProfiles(Context context) {
        Set<String> apps = new HashSet<>();
        SharedPreferences prefs = prefs(context);
        if (prefs == null) return new String[0];
        try {
            apps.addAll(appSet(context, KEY_BLOCKED_APPS));
            apps.addAll(appSet(context, KEY_AUTO_ENABLE_APPS));
            for (String key : prefs.getAll().keySet()) {
                if (key.startsWith(KEY_APP_SOURCE) || key.startsWith(KEY_APP_TARGET)) {
                    int prefix = key.startsWith(KEY_APP_SOURCE)
                        ? KEY_APP_SOURCE.length() : KEY_APP_TARGET.length();
                    if (key.length() > prefix) {
                        apps.add(key.substring(prefix));
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // Fall through with what is available.
        }
        List<String> sorted = new ArrayList<>();
        for (String app : apps) {
            if (isValidAppId(app)) sorted.add(app);
        }
        Collections.sort(sorted);
        return sorted.toArray(new String[0]);
    }

    /** True when {@code app} looks like an Android application id. */
    public static boolean isValidAppId(String app) {
        return app != null
            && app.length() <= MAX_APP_ID_LENGTH
            && APP_ID.matcher(app).matches();
    }

    // ---------------------------------------------------------------------- internals

    /** True when the package has a pair, a blocked flag or an auto-enable choice. */
    private static boolean hasProfile(Context context, String app) {
        if (appSet(context, KEY_BLOCKED_APPS).contains(app)) return true;
        if (appSet(context, KEY_AUTO_ENABLE_APPS).contains(app)) return true;
        return getString(context, KEY_APP_SOURCE + app, null) != null
            || getString(context, KEY_APP_TARGET + app, null) != null;
    }

    /**
     * Trims, de-duplicates and bounds the protected-name list while preserving the
     * order the user entered. The result is newline separated and never null.
     */
    static String normalizeProtectedNames(String names) {
        if (names == null || names.isEmpty()) return "";
        Set<String> unique = new LinkedHashSet<>();
        for (String line : names.split("\\r\\n|\\r|\\n", -1)) {
            String name = line.trim();
            if (name.isEmpty()) continue;
            if (name.length() > MAX_PROTECTED_NAME_LENGTH) continue;
            unique.add(name);
            if (unique.size() >= MAX_PROTECTED_NAMES) break;
        }
        StringBuilder joined = new StringBuilder();
        for (String name : unique) {
            if (joined.length() > 0) joined.append('\n');
            joined.append(name);
        }
        return joined.toString();
    }

    private static SharedPreferences prefs(Context context) {
        if (context == null) return null;
        try {
            return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private static boolean getBoolean(Context context, String key, boolean fallback) {
        SharedPreferences prefs = prefs(context);
        if (prefs == null) return fallback;
        try {
            return prefs.getBoolean(key, fallback);
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }

    private static String getString(Context context, String key, String fallback) {
        SharedPreferences prefs = prefs(context);
        if (prefs == null) return fallback;
        try {
            return prefs.getString(key, fallback);
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }

    private static void putBoolean(Context context, String key, boolean value) {
        SharedPreferences prefs = prefs(context);
        if (prefs == null) return;
        try {
            prefs.edit().putBoolean(key, value).apply();
        } catch (RuntimeException ignored) {
            // Storage unavailable while the device is locked.
        }
    }

    private static void putString(Context context, String key, String value) {
        SharedPreferences prefs = prefs(context);
        if (prefs == null) return;
        try {
            prefs.edit().putString(key, value).apply();
        } catch (RuntimeException ignored) {
            // Storage unavailable while the device is locked.
        }
    }

    private static Set<String> appSet(Context context, String key) {
        SharedPreferences prefs = prefs(context);
        if (prefs == null) return new HashSet<>();
        try {
            Set<String> stored = prefs.getStringSet(key, null);
            return stored == null ? new HashSet<>() : new HashSet<>(stored);
        } catch (RuntimeException ignored) {
            return new HashSet<>();
        }
    }

    private static void putAppInSet(
        Context context, String key, String app, boolean present
    ) {
        if (!isValidAppId(app)) return;
        SharedPreferences prefs = prefs(context);
        if (prefs == null) return;
        try {
            Set<String> apps = appSet(context, key);
            if (present) {
                apps.add(app);
            } else {
                apps.remove(app);
            }
            prefs.edit().putStringSet(key, apps).apply();
        } catch (RuntimeException ignored) {
            // Storage unavailable while the device is locked.
        }
    }
}
