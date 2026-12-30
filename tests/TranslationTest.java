package jp.hkm.bridge;

import jp.hkm.translator.Languages;
import jp.hkm.translator.UiText;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

public class TranslationTest {
    /** All 53 official PLaMo 3 Translate languages plus Easy Japanese. */
    private static final String[] EXPECTED_LANGUAGES = {
        "ja", "en", "ja-easy", "zh-hans", "zh-hant", "ko", "fr", "de", "es", "it", "ru", "ar",
        "id", "th", "vi", "nl", "az", "be", "bg", "bn", "ca", "ceb", "et", "eu", "fa", "gu",
        "he", "hi", "hr", "hu", "hy", "jv", "ka", "kk", "km", "lt", "lv", "ml", "mr", "ms", "my",
        "ne", "pa", "pl", "si", "sk", "sl", "sr", "sw", "ta", "te", "tl", "ur", "uz"
    };

    public static void main(String[] args) {
        checkSourceSafety();
        checkCommitEditing();
        checkLanguageCatalog();
        checkDefaultsAndValidation();
        checkSelectionMapping();
        checkReadingLanguage();
        System.out.println("Translation tests passed");
    }

    private static void checkSourceSafety() {
        assert Source.line(null).isEmpty();
        assert Source.line("old\r\n  hello ").equals("  hello ");
        assert Source.line("x\n").isEmpty();
        assert Source.line("x".repeat(96)).length() == 96;
        assert Source.line("x".repeat(97)).isEmpty();
        assert Source.line("\udc00abc").isEmpty();
        assert Source.replace("  hello \t", " こんにちは ").equals("  こんにちは \t");

        // Complete-line reads distinguish an exact-length line from a truncated one.
        assert Source.lineWithin("x".repeat(96), 96).equals("x".repeat(96));
        assert Source.lineWithin("x".repeat(97), 96) == null;
        assert Source.lineWithin("old\n  hello ", 96).equals("  hello ");
        assert Source.lineWithin("a".repeat(20) + "\n" + "b".repeat(3), 3).equals("bbb");
        assert Source.lineWithin("a\n" + "b".repeat(4), 3) == null;
        assert Source.lineWithin("abc", 2) == null;
        assert Source.lineWithin("", 3) == null;

        // Chrome URL bar (URI), web inputs and app filter boxes must be allowed; passwords must not.
        assert Source.isSupportedInputType(1 | 16, 0); // TYPE_CLASS_TEXT | URI
        assert Source.isSupportedInputType(1 | 160, 0); // WEB_EDIT_TEXT
        assert Source.isSupportedInputType(1 | 176, 0); // FILTER
        assert Source.isSupportedInputType(1, 0); // NORMAL
        assert !Source.isSupportedInputType(1 | 128, 0); // PASSWORD
        assert !Source.isSupportedInputType(1 | 144, 0); // VISIBLE_PASSWORD
        assert !Source.isSupportedInputType(1 | 224, 0); // WEB_PASSWORD
        assert !Source.isSupportedInputType(2, 0); // NUMBER
        assert !Source.isSupportedInputType(1, 0x1000000); // NO_PERSONALIZED_LEARNING
    }

    private static void checkCommitEditing() {
        EditorDraft draft = new EditorDraft();
        assert draft.anchor() == null;
        assert !draft.hasAnchor();
        assert !draft.canUndo();
        assert draft.suffix("text") == null;
        assert draft.undoLine("text") == null;
        assert !draft.completeUndo();

        draft.commitWhole("こんにちは", "Hello");
        assert draft.hasAnchor();
        assert draft.anchor().equals("Hello");
        assert draft.canUndo();
        assert draft.suffix("Hello").isEmpty();
        assert draft.suffix("Hello world").equals(" world");
        assert Source.draftLine("Hello" + "x".repeat(97), draft.anchor()) == null;
        assert Source.draftLine("Hello" + "x".repeat(96), draft.anchor()) != null;
        assert Source.draftLine("Hello\n", draft.anchor()).isEmpty();
        assert Source.draftLine(null, draft.anchor()) == null;
        assert Source.draftLine("updated", draft.anchor()).equals("updated");
        assert draft.suffix("hello") == null; // committed prefix was edited

        // Undo previews preserve text typed after the committed anchor.
        assert draft.undoLine("Hello world").equals("こんにちは world");
        assert draft.undoLine("Hello").equals("こんにちは");
        assert draft.undoLine("Other") == null;
        // History changes only after the caller confirms the write.
        assert draft.completeUndo();
        assert draft.anchor() == null;
        assert !draft.hasAnchor();
        assert !draft.canUndo();
        assert !draft.completeUndo();

        // A suffix commit replaces only the newly typed part; undo steps back
        // through both commits while keeping later typing.
        draft.commitWhole("a", "A");
        draft.commitSuffix("b", "B");
        assert draft.anchor().equals("AB");
        assert draft.suffix("AB").isEmpty();
        assert draft.suffix("ABC").equals("C");
        assert draft.undoDepth() == 2;
        assert draft.undoLine("ABc").equals("Abc");
        assert draft.completeUndo();
        assert draft.anchor().equals("A");
        assert draft.suffix("Abc").equals("bc");
        assert draft.undoLine("Abc").equals("abc");
        assert draft.completeUndo();
        assert draft.anchor() == null;
        assert draft.undoDepth() == 0;

        // Normal editing inside the committed prefix stops suffix translation
        // rather than guessing where the committed text went.
        draft.commitWhole("x", "X");
        draft.commitSuffix("y", "Y");
        assert draft.anchor().equals("XY");
        assert draft.suffix("XY").isEmpty();
        assert draft.suffix("ZXY") == null;
        draft.clear();
        assert !draft.hasAnchor();
        assert !draft.canUndo();

        // A suffix commit without a live anchor, and an over-long anchor, drop
        // tracking instead of retaining unbounded text.
        EditorDraft noAnchor = new EditorDraft();
        noAnchor.commitSuffix("x", "y");
        assert !noAnchor.hasAnchor();
        assert !noAnchor.canUndo();

        EditorDraft capped = new EditorDraft();
        capped.commitWhole("short", "x".repeat(EditorDraft.MAX_ANCHOR));
        assert capped.hasAnchor();
        capped.commitSuffix("suffix", "more");
        assert !capped.hasAnchor();
        assert !capped.canUndo();

        EditorDraft deep = new EditorDraft();
        deep.commitWhole("start", "start");
        for (int i = 0; i < EditorDraft.MAX_UNDO + 3; i++) {
            deep.commitSuffix("s", "S");
        }
        assert deep.undoDepth() == EditorDraft.MAX_UNDO;
        assert deep.anchor().length() == "start".length() + EditorDraft.MAX_UNDO + 3;
    }

    private static void checkLanguageCatalog() {
        assert Languages.languageCount() == EXPECTED_LANGUAGES.length;

        Set<String> expected = new HashSet<>(Arrays.asList(EXPECTED_LANGUAGES));
        assert expected.size() == EXPECTED_LANGUAGES.length;

        String[] targets = Languages.targetCodes();
        Set<String> actualTargets = new HashSet<>(Arrays.asList(targets));
        assert targets.length == EXPECTED_LANGUAGES.length;
        assert actualTargets.size() == targets.length;
        assert actualTargets.equals(expected);
        assert !actualTargets.contains(Languages.AUTO);

        String[] sources = Languages.sourceCodes();
        assert sources.length == EXPECTED_LANGUAGES.length + 1;
        assert sources[0].equals(Languages.AUTO);
        assert new HashSet<>(Arrays.asList(sources)).containsAll(expected);

        String[] sourceLabels = Languages.sourceLabels();
        String[] targetLabels = Languages.targetLabels();
        assert sourceLabels.length == sources.length;
        assert targetLabels.length == targets.length;
        assert sourceLabels[0].equals("自動検出");
        for (int i = 0; i < sourceLabels.length; i++) {
            assert sourceLabels[i] != null && !sourceLabels[i].isEmpty();
        }
        for (int i = 0; i < targetLabels.length; i++) {
            assert targetLabels[i] != null && !targetLabels[i].isEmpty();
        }
        assert Languages.label("auto").equals("自動検出");
        assert Languages.label("ja").equals("日本語");
        assert Languages.label("en").equals("英語");
        assert Languages.label("ja-easy").equals("やさしい日本語");
    }

    private static void checkDefaultsAndValidation() {
        // Default semantics: Auto -> English.
        assert Languages.DEFAULT_SOURCE.equals(Languages.AUTO);
        assert Languages.DEFAULT_SOURCE.equals("auto");
        assert Languages.DEFAULT_TARGET.equals("en");
        assert UiText.isJa("ja");
        assert !UiText.isJa("en");
        assert !UiText.isJa(null);
        assert Languages.displayLabel("auto", false).equals("Auto");
        assert Languages.displayLabel("auto", true).equals("自動検出");
        assert Languages.displayLabel("en", false).equals("English");
        assert Languages.shortLabel("auto").equals("自動");
        assert Languages.shortLabel("en").equals("英語");
        assert Languages.shortLabel("zh-hans").equals("中国(簡)");
        assert Languages.sourceIndex(Languages.DEFAULT_SOURCE) == 0;
        assert Languages.targetIndex(Languages.DEFAULT_TARGET) == 1;

        // Upstream JNI v2.0 expects an empty source for auto-detect.
        assert Languages.nativeSource("auto").isEmpty();
        assert Languages.nativeSource("").isEmpty();
        assert Languages.nativeSource(null).isEmpty();
        assert Languages.nativeSource("ja").equals("ja");
        assert Languages.nativeSource("ja-easy").equals("ja-easy");

        assert Languages.isSource("auto");
        assert Languages.isSource("");
        assert Languages.isSource(null);
        assert Languages.isSource("en");
        assert !Languages.isSource("xx");
        assert Languages.isTarget("en");
        assert Languages.isTarget("ja-easy");
        assert !Languages.isTarget("auto");
        assert !Languages.isTarget("");
        assert !Languages.isTarget(null);
        assert !Languages.isTarget("xx");

        assert Languages.normalizeSource(null).equals("auto");
        assert Languages.normalizeSource("xx").equals("auto");
        assert Languages.normalizeSource("auto").equals("auto");
        assert Languages.normalizeSource("fr").equals("fr");
        assert Languages.normalizeTarget("xx").equals("en");
        assert Languages.normalizeTarget("auto").equals("en");
        assert Languages.normalizeTarget("ja-easy").equals("ja-easy");

        // The upstream prompt only accepts a Japanese form for target "ja".
        assert Languages.formForTarget("ja").equals("polite");
        assert Languages.formForTarget("en").isEmpty();
        assert Languages.formForTarget("ja-easy").isEmpty();
    }

    private static void checkReadingLanguage() {
        assert Languages.forLocale(Locale.JAPAN).equals("ja");
        assert Languages.forLocale(Locale.CANADA_FRENCH).equals("fr");
        assert Languages.forLocale(Locale.forLanguageTag("zh-Hant")).equals("zh-hant");
        assert Languages.forLocale(Locale.forLanguageTag("zh-TW")).equals("zh-hant");
        assert Languages.forLocale(Locale.forLanguageTag("zh-Hans-HK")).equals("zh-hans");
        assert Languages.forLocale(Locale.forLanguageTag("zh-CN")).equals("zh-hans");
        assert Languages.forLocale(Locale.forLanguageTag("fil-PH")).equals("tl");
        assert Languages.forLocale(Locale.forLanguageTag("pt-BR")).equals("en");
        assert Languages.forLocale(null).equals("en");

        assert java.util.Arrays.equals(Languages.receivePair("ja", "en", Locale.JAPAN), new String[]{"en", "ja"});
        assert java.util.Arrays.equals(Languages.receivePair("auto", "en", Locale.JAPAN), new String[]{"en", "ja"});
        assert java.util.Arrays.equals(Languages.receivePair("auto", "en", Locale.US), new String[]{"auto", "en"});
        assert java.util.Arrays.equals(Languages.receivePair("fr", "de", Locale.JAPAN), new String[]{"de", "fr"});
        assert java.util.Arrays.equals(Languages.receivePair("en", "en", Locale.JAPAN), new String[]{"auto", "en"});
        assert java.util.Arrays.equals(Languages.receivePair("xx", null, Locale.FRANCE), new String[]{"en", "fr"});
        assert java.util.Arrays.equals(Languages.replyPair("en", "ja", "en", Locale.JAPAN), new String[]{"ja", "en"});
        assert java.util.Arrays.equals(Languages.replyPair("auto", "ja", "en", Locale.JAPAN), new String[]{"ja", "en"});
        String[] autoSame = Languages.replyPair("auto", "en", "en", Locale.US);
        assert Languages.isSource(autoSame[0]) && !Languages.AUTO.equals(autoSame[0]);
        assert Languages.isTarget(autoSame[1]) && !autoSame[0].equals(autoSame[1]);
    }

    private static void checkSelectionMapping() {
        String[] sources = Languages.sourceCodes();
        for (int i = 0; i < sources.length; i++) {
            assert Languages.sourceCodeAt(i).equals(sources[i]);
            assert Languages.sourceIndex(sources[i]) == i;
        }
        String[] targets = Languages.targetCodes();
        for (int i = 0; i < targets.length; i++) {
            assert sources[i + 1].equals(targets[i]); // Settings reuses source labels after Auto.
            assert Languages.targetCodeAt(i).equals(targets[i]);
            assert Languages.targetIndex(targets[i]) == i;
        }
        assert Languages.sourceCodeAt(-1).equals("auto");
        assert Languages.sourceCodeAt(999).equals("auto");
        assert Languages.targetCodeAt(-1).equals("en");
        assert Languages.targetCodeAt(999).equals("en");
        for (String code : new String[]{null, "", "auto", "bogus"}) {
            assert Languages.sourceIndex(code) == 0;
            assert Languages.targetIndex(code) == 1;
        }
    }
}
