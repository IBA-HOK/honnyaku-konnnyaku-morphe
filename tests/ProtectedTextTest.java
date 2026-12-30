package jp.hkm.translator;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * Pure checks for ProtectedText: token boundaries, punctuation retention,
 * glossary matching, the inference cap and failure behaviour.
 */
public class ProtectedTextTest {
    private static final Function<String, String> UPPER =
        s -> s.toUpperCase(Locale.ROOT);
    private static final Function<String, String> BRACKETS =
        s -> "<" + s + ">";

    public static void main(String[] args) {
        emptyAndBlank();
        plainText();
        mentionsAndEmails();
        urls();
        inlineCode();
        glossary();
        preservesPunctuationAndWhitespace();
        inferenceCap();
        failures();
        System.out.println("ProtectedText tests passed");
    }

    private static void emptyAndBlank() {
        assert ProtectedText.translate(null, null, UPPER).isEmpty();
        assert ProtectedText.translate("", "Morphe", UPPER).isEmpty();

        AtomicInteger calls = new AtomicInteger();
        Function<String, String> count = s -> {
            calls.incrementAndGet();
            return "x";
        };
        String blanks = " \t\n";
        assert ProtectedText.translate(blanks, "", count).equals(blanks);
        assert ProtectedText.translate("12345", "", count).equals("12345");
        assert calls.get() == 0 : "whitespace and digits must not be translated";
    }

    private static void plainText() {
        List<String> seen = new ArrayList<>();
        String out = ProtectedText.translate("  hello \n  world  ", "", s -> {
            seen.add(s);
            return s.toUpperCase(Locale.ROOT);
        });
        assert out.equals("  HELLO \n  WORLD  ");
        assert seen.equals(Arrays.asList("hello \n  world"))
            : "only outer whitespace is removed and internal layout is kept";
        assert ProtectedText.translate("hello", "", UPPER).equals("HELLO");
    }

    private static void mentionsAndEmails() {
        assert ProtectedText.translate("@alice hello", "", BRACKETS)
            .equals("@alice <hello>");
        assert ProtectedText.translate("Hi @alice, are you there?", "", UPPER)
            .equals("HI @alice, ARE YOU THERE?");
        assert ProtectedText.translate("(@alice)", "", UPPER).equals("(@alice)");
        assert ProtectedText.translate("hello @alice.", "", BRACKETS)
            .equals("<hello> @alice.");
        assert ProtectedText.translate("@john.doe, hello", "", BRACKETS)
            .equals("@john.doe<, hello>");
        assert ProtectedText.translate("@a.b-c hello", "", BRACKETS)
            .equals("@a.b-c <hello>");
        assert ProtectedText.translate("@alice... hi", "", BRACKETS)
            .equals("@alice<... hi>");
        assert ProtectedText.translate("Hi.@alice", "", BRACKETS)
            .equals("<Hi.>@alice");
        assert ProtectedText.translate("-@alice hello", "", BRACKETS)
            .equals("-@alice <hello>");
        assert ProtectedText.translate("@alice hello", null, BRACKETS)
            .equals("@alice <hello>");

        // Unicode handles and particles next to a Latin handle.
        assert ProtectedText.translate("@山田さん こんにちは", "", BRACKETS)
            .equals("@山田さん <こんにちは>");
        assert ProtectedText.translate("@aliceさん、こんにちは", "", BRACKETS)
            .equals("@alice<さん、こんにちは>");
        assert ProtectedText.translate("連絡は@aliceへ", "", BRACKETS)
            .equals("<連絡は>@alice<へ>");

        // E-mail addresses are intact whole tokens; they do not count as mentions.
        assert ProtectedText.translate("mail bob@example.com now", "", BRACKETS)
            .equals("<mail> bob@example.com <now>");
        assert ProtectedText.translate("Contact alice.smith+tag@example.co.jp.", "", BRACKETS)
            .equals("<Contact> alice.smith+tag@example.co.jp.");
        assert ProtectedText.translate("連絡先bob@example.comです", "", BRACKETS)
            .equals("<連絡先>bob@example.com<です>");
        assert ProtectedText.translate("bob@example.com.", "", BRACKETS)
            .equals("bob@example.com.");
        assert ProtectedText.translate("a@b", "", BRACKETS).equals("<a@b>");
    }

    private static void urls() {
        assert ProtectedText.translate("see https://example.com/a?b=1 now", "", BRACKETS)
            .equals("<see> https://example.com/a?b=1 <now>");
        assert ProtectedText.translate("go https://example.com, ok", "", BRACKETS)
            .equals("<go> https://example.com<, ok>");
        assert ProtectedText.translate("go https://example.com. ok", "", BRACKETS)
            .equals("<go> https://example.com<. ok>");
        assert ProtectedText.translate("Is it https://example.com?", "", BRACKETS)
            .equals("<Is it> https://example.com?");
        assert ProtectedText.translate("see (https://example.com) now", "", BRACKETS)
            .equals("<see (>https://example.com<) now>");
        assert ProtectedText.translate(
                "go https://en.wikipedia.org/wiki/A_(b), ok", "", BRACKETS)
            .equals("<go> https://en.wikipedia.org/wiki/A_(b)<, ok>");
        assert ProtectedText.translate("go www.example.com now", "", BRACKETS)
            .equals("<go> www.example.com <now>");
        assert ProtectedText.translate("www.example.com, ok", "", BRACKETS)
            .equals("www.example.com<, ok>");
        assert ProtectedText.translate("get ftp://files.example.com/a now", "", BRACKETS)
            .equals("<get> ftp://files.example.com/a <now>");
        assert ProtectedText.translate("HTTPS://EXAMPLE.COM", "", BRACKETS)
            .equals("HTTPS://EXAMPLE.COM");
        assert ProtectedText.translate("go https://example.com/@alice now", "", BRACKETS)
            .equals("<go> https://example.com/@alice <now>");
        assert ProtectedText.translate(
                "see https://ja.wikipedia.org/wiki/日本語 now", "", BRACKETS)
            .equals("<see> https://ja.wikipedia.org/wiki/日本語 <now>");
        assert ProtectedText.translate("go https://example.com。次", "", BRACKETS)
            .equals("<go> https://example.com<。次>");
        assert ProtectedText.translate("go https://example.com👍 now", "", BRACKETS)
            .equals("<go> https://example.com<👍 now>");
        assert ProtectedText.translate("example.com", "", BRACKETS)
            .equals("<example.com>");
    }

    private static void inlineCode() {
        assert ProtectedText.translate("run `echo hi` now", "", BRACKETS)
            .equals("<run> `echo hi` <now>");
        assert ProtectedText.translate("`@alice https://x` hi", "", BRACKETS)
            .equals("`@alice https://x` <hi>");
        assert ProtectedText.translate("`code`, next", "", BRACKETS)
            .equals("`code`<, next>");
        assert ProtectedText.translate("use ``a ` b`` now", "", BRACKETS)
            .equals("<use> ``a ` b`` <now>");
        assert ProtectedText.translate("unclosed ` code here", "", BRACKETS)
            .equals("<unclosed ` code here>");
        assert ProtectedText.translate("a ` b\nc ` d", "", BRACKETS)
            .equals("<a ` b\nc ` d>");
    }

    private static void glossary() {
        String names = "\n  Morphe  \n\nMorphe\r\nYork\n";
        assert ProtectedText.translate("Morphe and York", names, BRACKETS)
            .equals("Morphe <and> York");
        assert ProtectedText.translate("morphe Morphe", "Morphe", UPPER)
            .equals("MORPHE Morphe");
        assert ProtectedText.translate("MorpheX and Morphe", "Morphe", BRACKETS)
            .equals("<MorpheX and> Morphe");
        assert ProtectedText.translate("山田太郎です", "山田太郎", BRACKETS)
            .equals("山田太郎<です>");
        assert ProtectedText.translate("Morpheの設定", "Morphe", BRACKETS)
            .equals("Morphe<の設定>");
        assert ProtectedText.translate("(a.b) a.b axb", "a.b", BRACKETS)
            .equals("(a.b) a.b <axb>");
        assert ProtectedText.translate("hello world", ".*", BRACKETS)
            .equals("<hello world>");
        assert ProtectedText.translate("New York is nice", "New York", BRACKETS)
            .equals("New York <is nice>");
        assert ProtectedText.translate("New York, York", "New York\nYork", BRACKETS)
            .equals("New York, York");
        assert ProtectedText.translate("C++ and C++11", "C++", BRACKETS)
            .equals("C++ <and> C++11");
        assert ProtectedText.translate("Morphe and York", "  \n \n", BRACKETS)
            .equals("<Morphe and York>");
    }

    private static void preservesPunctuationAndWhitespace() {
        String text = "  hello @alice, visit https://example.com/a?b=1! "
            + "run `x  y` about Morphe and 山田太郎です  ";
        String names = "Morphe\n山田太郎";
        assert ProtectedText.translate(text, names, UPPER).equals(
            "  HELLO @alice, VISIT https://example.com/a?b=1! "
                + "RUN `x  y` ABOUT Morphe AND 山田太郎です  ");
        assert ProtectedText.translate(text, names, s -> s).equals(text);
    }

    private static void inferenceCap() {
        StringBuilder allowed = new StringBuilder();
        for (int i = 0; i < ProtectedText.MAX_INFERENCES; i++) {
            if (i > 0) {
                allowed.append(" `x` ");
            }
            allowed.append("w").append(i);
        }
        AtomicInteger calls = new AtomicInteger();
        String translated = ProtectedText.translate(allowed.toString(), "", s -> {
            calls.incrementAndGet();
            return s;
        });
        assert translated.equals(allowed.toString());
        assert calls.get() == ProtectedText.MAX_INFERENCES;

        StringBuilder tooMany = new StringBuilder();
        for (int i = 0; i <= ProtectedText.MAX_INFERENCES; i++) {
            if (i > 0) {
                tooMany.append(" `x` ");
            }
            tooMany.append("w").append(i);
        }
        AtomicInteger none = new AtomicInteger();
        try {
            ProtectedText.translate(tooMany.toString(), "", s -> {
                none.incrementAndGet();
                return s;
            });
            assert false : "expected inference-cap failure";
        } catch (IllegalArgumentException expected) {
            assert expected.getMessage().contains(
                String.valueOf(ProtectedText.MAX_INFERENCES + 1));
        }
        assert none.get() == 0 : "the cap must be enforced before any inference";

        StringBuilder protectedOnly = new StringBuilder();
        for (int i = 0; i < 40; i++) {
            if (i > 0) {
                protectedOnly.append(' ');
            }
            protectedOnly.append("@m");
        }
        AtomicInteger noCalls = new AtomicInteger();
        String only = protectedOnly.toString();
        assert ProtectedText.translate(only, "", s -> {
            noCalls.incrementAndGet();
            return s;
        }).equals(only);
        assert noCalls.get() == 0 : "protected-only text needs no inference";
    }

    private static void failures() {
        final RuntimeException boom = new IllegalStateException("boom");
        AtomicInteger calls = new AtomicInteger();
        try {
            ProtectedText.translate("one @a two @b three", "", s -> {
                if (calls.incrementAndGet() == 1) {
                    throw boom;
                }
                return s;
            });
            assert false : "callback exceptions must propagate";
        } catch (RuntimeException e) {
            assert e == boom;
        }
        assert calls.get() == 1 : "translation must stop at the first failure";

        try {
            ProtectedText.translate("hello @alice world", "", s -> s.equals("world") ? " " : "Hi");
            assert false : "an empty translation must not silently drop part of the message";
        } catch (IllegalStateException expected) {
            assert expected.getMessage().contains("empty");
        }

        try {
            ProtectedText.translate("hello @alice world", "", s -> null);
            assert false : "a null callback result must fail";
        } catch (NullPointerException expected) {
            // Expected: no partial string is returned.
        }

        try {
            ProtectedText.translate("hello", "", null);
            assert false : "a null callback must fail";
        } catch (NullPointerException expected) {
            // Expected.
        }
    }
}
