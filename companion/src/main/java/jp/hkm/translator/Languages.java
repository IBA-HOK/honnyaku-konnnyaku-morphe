package jp.hkm.translator;

/**
 * Language catalog for the microPLaMo v2.0 Android engine.
 *
 * <p>The list mirrors the upstream microPLaMo app: all 53 official PLaMo 3
 * Translate languages plus {@code ja-easy} (Easy Japanese). The source language
 * additionally accepts {@link #AUTO}; upstream represents auto-detection by
 * omitting the source language key, which is why {@link #nativeSource(String)}
 * converts it to an empty string.
 *
 * <p>Only the target language code {@code ja} accepts the upstream
 * {@code form} option; see {@link #formForTarget(String)}. This class is pure
 * Java so the catalog and defaults can be checked without Android.
 */
public final class Languages {
    /** UI/persistence token for automatic source-language detection. */
    public static final String AUTO = "auto";
    /** Default source language: auto-detect. */
    public static final String DEFAULT_SOURCE = AUTO;
    /** Default target language: English. */
    public static final String DEFAULT_TARGET = "en";
    /** Upstream label for the auto source selection. */
    public static final String AUTO_LABEL = "自動検出";
    /** Upstream form value used for Japanese output. */
    private static final String JAPANESE_FORM_POLITE = "polite";

    /**
     * All upstream language codes and their Japanese display names. The order
     * follows upstream (frequently used languages first, then the rest).
     */
    private static final String[][] OPTIONS = {
        {"ja", "日本語"},
        {"en", "英語"},
        {"ja-easy", "やさしい日本語"},
        {"zh-hans", "中国語（簡体）"},
        {"zh-hant", "中国語（繁体）"},
        {"ko", "韓国語"},
        {"fr", "フランス語"},
        {"de", "ドイツ語"},
        {"es", "スペイン語"},
        {"it", "イタリア語"},
        {"ru", "ロシア語"},
        {"ar", "アラビア語"},
        {"id", "インドネシア語"},
        {"th", "タイ語"},
        {"vi", "ベトナム語"},
        {"nl", "オランダ語"},
        {"az", "アゼルバイジャン語"},
        {"be", "ベラルーシ語"},
        {"bg", "ブルガリア語"},
        {"bn", "ベンガル語"},
        {"ca", "カタルーニャ語"},
        {"ceb", "セブアノ語"},
        {"et", "エストニア語"},
        {"eu", "バスク語"},
        {"fa", "ペルシア語"},
        {"gu", "グジャラート語"},
        {"he", "ヘブライ語"},
        {"hi", "ヒンディー語"},
        {"hr", "クロアチア語"},
        {"hu", "ハンガリー語"},
        {"hy", "アルメニア語"},
        {"jv", "ジャワ語"},
        {"ka", "ジョージア語"},
        {"kk", "カザフ語"},
        {"km", "クメール語"},
        {"lt", "リトアニア語"},
        {"lv", "ラトビア語"},
        {"ml", "マラヤーラム語"},
        {"mr", "マラーティー語"},
        {"ms", "マレー語"},
        {"my", "ミャンマー語"},
        {"ne", "ネパール語"},
        {"pa", "パンジャブ語"},
        {"pl", "ポーランド語"},
        {"si", "シンハラ語"},
        {"sk", "スロバキア語"},
        {"sl", "スロベニア語"},
        {"sr", "セルビア語"},
        {"sw", "スワヒリ語"},
        {"ta", "タミル語"},
        {"te", "テルグ語"},
        {"tl", "タガログ語"},
        {"ur", "ウルドゥー語"},
        {"uz", "ウズベク語"}
    };

    /** Language display name in the UI language (English default, Japanese when UI is Japanese). */
    public static String displayLabel(String code, boolean jaUi) {
        if (code == null || code.isEmpty() || AUTO.equals(code)) return jaUi ? "自動検出" : "Auto";
        if ("ja-easy".equals(code)) return jaUi ? "やさしい日本語" : "Easy Japanese";
        if ("zh-hans".equals(code)) return jaUi ? "中国語（簡体）" : "Chinese (Simplified)";
        if ("zh-hant".equals(code)) return jaUi ? "中国語（繁体）" : "Chinese (Traditional)";
        String name = new java.util.Locale(code).getDisplayLanguage(
            jaUi ? java.util.Locale.JAPANESE : java.util.Locale.ENGLISH);
        return name.isEmpty() ? code : name;
    }

    /** Compact label for the keyboard bar dropdown buttons. */
    public static String shortLabel(String code) {
        if (code == null || code.isEmpty() || AUTO.equals(code)) return "自動";
        if ("zh-hans".equals(code)) return "中国(簡)";
        if ("zh-hant".equals(code)) return "中国(繁)";
        if ("ja-easy".equals(code)) return "日(易)";
        String label = label(code).replace("（簡体）", "").replace("（繁体）", "");
        return label.length() > 4 ? label.substring(0, 4) : label;
    }

    private Languages() {}

    /** Number of concrete languages (excluding auto). */
    public static int languageCount() {
        return OPTIONS.length;
    }

    /** Source codes including {@link #AUTO} at index 0. */
    public static String[] sourceCodes() {
        String[] codes = new String[OPTIONS.length + 1];
        codes[0] = AUTO;
        for (int i = 0; i < OPTIONS.length; i++) {
            codes[i + 1] = OPTIONS[i][0];
        }
        return codes;
    }

    /** Source labels including {@link #AUTO_LABEL} at index 0. */
    public static String[] sourceLabels() {
        String[] labels = new String[OPTIONS.length + 1];
        labels[0] = AUTO_LABEL;
        for (int i = 0; i < OPTIONS.length; i++) {
            labels[i + 1] = OPTIONS[i][1];
        }
        return labels;
    }

    /** Concrete target codes; auto is not a valid target. */
    public static String[] targetCodes() {
        String[] codes = new String[OPTIONS.length];
        for (int i = 0; i < OPTIONS.length; i++) {
            codes[i] = OPTIONS[i][0];
        }
        return codes;
    }

    /** Japanese labels for target codes in the same order as {@link #targetCodes()}. */
    public static String[] targetLabels() {
        String[] labels = new String[OPTIONS.length];
        for (int i = 0; i < OPTIONS.length; i++) {
            labels[i] = OPTIONS[i][1];
        }
        return labels;
    }

    /** Source code at a spinner position; position 0 is auto. */
    public static String sourceCodeAt(int position) {
        if (position <= 0) {
            return AUTO;
        }
        int index = position - 1;
        return index < OPTIONS.length ? OPTIONS[index][0] : AUTO;
    }

    /** Target code at a spinner position; out-of-range positions fall back to English. */
    public static String targetCodeAt(int position) {
        return position >= 0 && position < OPTIONS.length
            ? OPTIONS[position][0] : DEFAULT_TARGET;
    }

    /** True for one of the concrete engine language codes. */
    public static boolean isLanguage(String code) {
        return languageIndex(code) >= 0;
    }

    private static int languageIndex(String code) {
        if (code == null) return -1;
        for (int i = 0; i < OPTIONS.length; i++) {
            if (OPTIONS[i][0].equals(code)) return i;
        }
        return -1;
    }

    /**
     * True for auto (also spelled null or empty, matching the upstream engine)
     * or a supported concrete source language.
     */
    public static boolean isSource(String code) {
        return code == null || code.isEmpty() || AUTO.equals(code) || isLanguage(code);
    }

    /** True for a supported concrete target language. Auto is never a target. */
    public static boolean isTarget(String code) {
        return isLanguage(code);
    }

    /** Canonicalizes a source selection, falling back to auto for unknown values. */
    public static String normalizeSource(String code) {
        if (code == null || code.isEmpty() || AUTO.equals(code)) {
            return AUTO;
        }
        return isLanguage(code) ? code : AUTO;
    }

    /** Canonicalizes a target selection, falling back to English for unknown values. */
    public static String normalizeTarget(String code) {
        return isLanguage(code) ? code : DEFAULT_TARGET;
    }

    /** Maps the device's primary locale to the initial language for reading and writing. */
    public static String forLocale(java.util.Locale locale) {
        if (locale == null) return DEFAULT_TARGET;
        String language = locale.getLanguage();
        if ("zh".equals(language)) {
            String script = locale.getScript();
            String country = locale.getCountry();
            boolean traditional = "Hant".equals(script) || (script.isEmpty()
                && ("TW".equals(country) || "HK".equals(country) || "MO".equals(country)));
            return traditional ? "zh-hant" : "zh-hans";
        }
        if ("fil".equals(language)) return "tl";
        if ("in".equals(language)) return "id";
        if ("iw".equals(language)) return "he";
        return normalizeTarget(language);
    }

    /**
     * Default pair for reading a received message, inverted from the outgoing pair:
     * outgoing target (partner's language) to outgoing source (my language). When the
     * outgoing source is auto, my language comes from the device locale. If both ends
     * would be the same language, incoming source falls back to auto-detection.
     */
    public static String[] receivePair(String outgoingSource, String outgoingTarget,
                                       java.util.Locale deviceLocale) {
        String to = isLanguage(outgoingSource) ? outgoingSource : forLocale(deviceLocale);
        String from = isLanguage(outgoingTarget) ? outgoingTarget : DEFAULT_TARGET;
        if (from.equals(to)) from = AUTO;
        return new String[]{from, to};
    }

    /**
     * Outgoing pair for replying to a message shown in the receive card: from the
     * card's target (the language the user reads) back to the card's source. When
     * the card source is Auto or matches the user's language, a distinct concrete
     * target is chosen instead of leaving the pair unchanged or invalid.
     */
    public static String[] replyPair(String receivedFrom, String receivedTo, String currentTarget,
                                     java.util.Locale deviceLocale) {
        String from = isTarget(receivedTo) ? receivedTo : forLocale(deviceLocale);
        String to = isTarget(receivedFrom) ? receivedFrom : null;
        if (to == null || to.equals(from)) {
            if (isTarget(currentTarget) && !currentTarget.equals(from)) {
                to = currentTarget;
            } else {
                String localeTarget = forLocale(deviceLocale);
                to = !localeTarget.equals(from) ? localeTarget : ("ja".equals(from) ? DEFAULT_TARGET : "ja");
            }
        }
        return new String[]{from, to};
    }

    /**
     * Converts a source selection into the value passed to JNI. Upstream
     * microPLaMo treats an empty source string as auto-detect.
     */
    public static String nativeSource(String code) {
        String normalized = normalizeSource(code);
        return AUTO.equals(normalized) ? "" : normalized;
    }

    /** Spinner position for a source selection, defaulting to auto. */
    public static int sourceIndex(String code) {
        if (code == null || code.isEmpty() || AUTO.equals(code)) return 0;
        return languageIndex(code) + 1;
    }

    /** Spinner position for a target selection, defaulting to English. */
    public static int targetIndex(String code) {
        int index = languageIndex(code);
        return index >= 0 ? index : languageIndex(DEFAULT_TARGET);
    }

    /**
     * Returns the upstream {@code form} value for a target language. The native
     * engine only reads this for exactly {@code ja}; it is empty for all others.
     */
    public static String formForTarget(String targetLang) {
        return "ja".equals(targetLang) ? JAPANESE_FORM_POLITE : "";
    }

    /** Japanese display name for a code; unknown codes are returned as-is. */
    public static String label(String code) {
        if (AUTO.equals(code)) {
            return AUTO_LABEL;
        }
        for (String[] option : OPTIONS) {
            if (option[0].equals(code)) {
                return option[1];
            }
        }
        return code == null ? "" : code;
    }
}
