package jp.hkm.bridge;

/**
 * Host-side tests for the pure DraftPanel helpers. No Android classes are
 * needed, so these run with the JDK alone:
 *
 * <pre>
 * javac -encoding UTF-8 -d /tmp/hkm-draft \
 *   tests/DraftPanelTest.java \
 *   morphe/extensions/extension/src/main/java/jp/hkm/bridge/DraftChunks.java \
 *   morphe/extensions/extension/src/main/java/jp/hkm/bridge/DraftApply.java \
 *   morphe/extensions/extension/src/main/java/jp/hkm/bridge/Source.java
 * java -ea -cp /tmp/hkm-draft jp.hkm.bridge.DraftPanelTest
 * </pre>
 */
public final class DraftPanelTest {
    private DraftPanelTest() {}

    public static void main(String[] args) {
        checkPlanBasics();
        checkPackingAndGaps();
        checkHardLineBreaks();
        checkSurrogateSafeCuts();
        checkRoundTripSamples();
        checkPrefixJoin();
        checkApplyHelpers();
        System.out.println("DraftPanel helper tests passed");
    }

    private static void checkPlanBasics() {
        assert DraftChunks.split(null, 96).isEmpty();
        DraftChunks.Plan blank = DraftChunks.split(" \t\n ", 96);
        assert blank.isEmpty();
        assert blank.gaps.length == 1;
        assert blank.gaps[0].equals(" \t\n ");

        DraftChunks.Plan single = DraftChunks.split("hello", 96);
        assert single.size() == 1;
        assert single.chunk(0).equals("hello");
        assert single.gap(0).isEmpty() && single.gap(1).isEmpty();
        assert single.join(new String[]{"こんにちは"}).equals("こんにちは");
        assert single.join(new String[0]).equals("hello"); // missing result falls back

        boolean threw = false;
        try {
            DraftChunks.split("abc", DraftChunks.MIN_LIMIT - 1);
        } catch (IllegalArgumentException expected) {
            threw = true;
        }
        assert threw;
    }

    private static void checkPackingAndGaps() {
        DraftChunks.Plan p = DraftChunks.split("one two three", 7);
        assert p.size() == 2;
        assert p.chunk(0).equals("one two");
        assert p.chunk(1).equals("three");
        assert p.gap(0).isEmpty();
        assert p.gap(1).equals(" ");
        assert p.gap(2).isEmpty();
        assert p.join(new String[]{"X", "Y"}).equals("X Y");

        // The exact whitespace run at a split is restored, not collapsed.
        DraftChunks.Plan spaced = DraftChunks.split("  aa   bb  ", 4);
        assert spaced.size() == 2;
        assert spaced.chunk(0).equals("aa");
        assert spaced.chunk(1).equals("bb");
        assert spaced.gap(0).equals("  ");
        assert spaced.gap(1).equals("   ");
        assert spaced.gap(2).equals("  ");
        assert spaced.join(new String[]{"T1", "T2"}).equals("  T1   T2  ");

        // A separator that fits stays inside a chunk.
        DraftChunks.Plan fits = DraftChunks.split("aa   bb", 8);
        assert fits.size() == 1;
        assert fits.chunk(0).equals("aa   bb");
        assert fits.gaps.length == 2;
    }

    private static void checkHardLineBreaks() {
        DraftChunks.Plan p = DraftChunks.split("hello\nworld", 96);
        assert p.size() == 2;
        assert p.chunk(0).equals("hello");
        assert p.chunk(1).equals("world");
        assert p.gap(1).equals("\n");
        assert p.join(new String[]{"こんにちは", "世界"}).equals("こんにちは\n世界");

        DraftChunks.Plan crlf = DraftChunks.split("a \r\n b\n\nc", 96);
        assert crlf.size() == 3;
        assert crlf.gap(1).equals(" \r\n ");
        assert crlf.gap(2).equals("\n\n");
        assert crlf.join(new String[]{"A", "B", "C"}).equals("A \r\n B\n\nC");

        // No chunk may carry a line break, because the service trims replies.
        for (String chunk : crlf.chunks) {
            assert chunk.indexOf('\n') < 0 && chunk.indexOf('\r') < 0;
        }
    }

    private static void checkSurrogateSafeCuts() {
        String emoji = "\uD83D\uDE00"; // two UTF-16 units, one code point
        String word = "a".repeat(95) + emoji + "b";
        DraftChunks.Plan p = DraftChunks.split(word, 96);
        assert p.size() == 2;
        assert p.chunk(0).equals("a".repeat(95));
        assert p.chunk(1).equals(emoji + "b");
        for (String chunk : p.chunks) {
            assert wellFormed(chunk);
            assert chunk.length() <= 96;
        }
        assert p.join(new String[]{"X", "Y"}).equals("XY");

        // With the smallest legal limit, a supplementary code point is still
        // kept together rather than split into two lone surrogates.
        DraftChunks.Plan tiny = DraftChunks.split("a" + emoji + "b", 2);
        assert tiny.size() == 3;
        assert tiny.chunk(0).equals("a");
        assert tiny.chunk(1).equals(emoji);
        assert tiny.chunk(2).equals("b");
        for (String chunk : tiny.chunks) {
            assert wellFormed(chunk);
            assert chunk.length() <= 2;
        }
    }

    private static void checkRoundTripSamples() {
        String[] samples = {
            "",
            "hello",
            "  hello  ",
            "one two three four five",
            "a\nb\r\nc\nd",
            "   leading and trailing   ",
            "日本語の長い文章を翻訳します。句読点もあります。",
            "mixed 日本語 and English\nsecond line",
            "x".repeat(300),
            "😀".repeat(100) + "tail",
            "tabs\tand\u3000ideographic\u00a0spaces",
            "word" + "a".repeat(200) + " end",
            "line 1\n\n\nline 2 with trailing spaces   \n"
        };
        for (String sample : samples) {
            for (int limit : new int[]{2, 3, 5, 16, 96}) {
                DraftChunks.Plan p = DraftChunks.split(sample, limit);
                assert p.gaps.length == p.chunks.length + 1;
                for (String chunk : p.chunks) {
                    assert !chunk.isEmpty();
                    assert chunk.length() <= limit;
                    assert !chunk.trim().isEmpty();
                    assert wellFormed(chunk);
                }
                // With no translations, joining must reproduce the exact input.
                assert p.join(new String[0]).equals(sample);
                // Translation separators are also restored exactly.
                String[] translations = new String[p.size()];
                for (int i = 0; i < translations.length; i++) translations[i] = "T" + i;
                String joined = p.join(translations);
                for (String gap : p.gaps) assert joined.contains(gap) || gap.isEmpty();
            }
        }
    }

    private static void checkPrefixJoin() {
        DraftChunks.Plan p = DraftChunks.split("alpha beta gamma", 6);
        // chunks: "alpha" | "beta" | "gamma" separated by spaces.
        assert p.size() == 3;
        String[] results = new String[]{"A", "B", "C"};
        assert p.joinPrefix(results, 0).equals("");
        assert p.joinPrefix(results, 1).equals("A ");
        assert p.joinPrefix(results, 2).equals("A B ");
        assert p.joinPrefix(results, 3).equals("A B C");
        assert p.joinPrefix(results, 99).equals("A B C");
    }

    private static void checkApplyHelpers() {
        // Selection replacement preserves the selection's own whitespace.
        assert DraftApply.selectionReplacement("  hello ", "  hello ", "こんにちは")
            .equals("  こんにちは ");
        assert DraftApply.selectionReplacement("hello", "hello", "こんにちは")
            .equals("こんにちは");
        assert DraftApply.selectionReplacement("hello", "hello", "  ") == null;
        assert DraftApply.selectionReplacement("other", "hello", "こんにちは") == null;
        assert DraftApply.selectionReplacement(null, "hello", "こんにちは") == null;

        // The line helper only accepts the exact text before the cursor, at
        // the line end, with no live selection.
        assert DraftApply.lineReplacement("hello", true, false, "hello", "こんにちは")
            .equals("こんにちは");
        assert DraftApply.lineReplacement(" hello ", true, false, " hello ", " こんにちは ")
            .equals(" こんにちは ");
        assert DraftApply.lineReplacement("hello", false, false, "hello", "こんにちは") == null;
        assert DraftApply.lineReplacement("hello", true, true, "hello", "こんにちは") == null;
        assert DraftApply.lineReplacement("hello!", true, false, "hello", "こんにちは") == null;
        assert DraftApply.lineReplacement("hello", true, false, "hello", " ") == null;
        // A suffix of a committed line is replaced on its own; callers keep
        // everything before the verified tail.
        String committed = "prefix ";
        assert (committed + DraftApply.lineReplacement("hello", true, false, "hello", "H"))
            .equals("prefix H");

        assert DraftApply.sameSelectionOffsets(10, 16, 10, 16);
        assert !DraftApply.sameSelectionOffsets(10, 16, 11, 17);
        assert !DraftApply.sameSelectionOffsets(10, 16, 10, 15);
        assert !DraftApply.sameSelectionOffsets(-1, -1, -1, -1);
        assert !DraftApply.sameSelectionOffsets(5, 5, 5, 5);
    }

    /** True when every surrogate in the string belongs to a valid pair. */
    private static boolean wellFormed(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= value.length() || !Character.isLowSurrogate(value.charAt(i + 1))) {
                    return false;
                }
                i++;
            } else if (Character.isLowSurrogate(c)) {
                return false;
            }
        }
        return true;
    }
}
