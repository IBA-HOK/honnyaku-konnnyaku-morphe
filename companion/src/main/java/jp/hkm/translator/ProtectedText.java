package jp.hkm.translator;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.Function;

/**
 * Translates text while keeping mentions, URLs, inline code and user glossary
 * terms verbatim.
 *
 * <p>Built-in protected tokens are {@code @mentions}, URLs with a scheme
 * (for example {@code https://example.com/...}) or a {@code www.} prefix,
 * e-mail addresses, and {@code `inline code`} spans closed by a backtick run
 * of the same length on the same line. {@code names} adds literal glossary
 * terms separated by newlines. Names are case-sensitive and are not regular
 * expressions. Leading and trailing whitespace on each name is ignored and
 * empty or duplicate names are ignored. Boundary rules only apply to scripts
 * that normally separate words with spaces, so {@code AI} is not cut out of
 * {@code SAID}, while a Japanese name such as {@code 山田太郎} still matches
 * inside prose that has no spaces.
 *
 * <p>Protected spans are never sent to {@code translate}. The remaining text
 * is split into gaps; each gap with a letter is trimmed of its surrounding
 * whitespace and passed to {@code translate} exactly once, in text order. The
 * removed whitespace and all protected spans are then reattached unchanged, so
 * no placeholder can be translated, dropped or duplicated. Gaps without a
 * letter (punctuation, whitespace, digits only) are copied verbatim and do not
 * invoke the callback. Overlapping protected spans are kept as one verbatim
 * block.
 *
 * <p>At most {@link #MAX_INFERENCES} segments are translated per input. If
 * the input would need more calls, this method throws
 * {@link IllegalArgumentException} before invoking the callback, rather than
 * returning a partially translated string. A callback exception propagates
 * immediately and no further segments are translated; a null callback result
 * throws {@link NullPointerException}. This method never returns partial
 * output.
 */
public final class ProtectedText {
    /** Maximum number of callback invocations allowed for one input. */
    public static final int MAX_INFERENCES = 12;

    private ProtectedText() {}

    /**
     * Returns {@code text} with protected tokens unchanged and the remaining
     * segments translated by {@code translate}.
     *
     * @param text text to translate; null is treated as empty
     * @param names newline-separated literal glossary terms; null or empty
     *              protects only the built-in tokens
     * @param translate translates one unprotected segment; it is invoked in
     *                  text order, at most {@link #MAX_INFERENCES} times, and
     *                  must return a non-null string
     * @return the complete translated text, never partial output
     * @throws IllegalArgumentException if more than {@link #MAX_INFERENCES}
     *                                  segments would need translation
     * @throws NullPointerException if {@code translate} is null or returns
     *                              null
     */
    public static String translate(
        String text, String names, Function<String, String> translate
    ) {
        if (translate == null) {
            throw new NullPointerException("translate");
        }
        if (text == null || text.isEmpty()) {
            return "";
        }

        int length = text.length();
        boolean[] keep = new boolean[length];
        markInlineCode(text, keep);
        markUrls(text, keep);
        markEmails(text, keep);
        markMentions(text, keep);
        markNames(text, names, keep);

        int inferences = countInferences(text, keep);
        if (inferences > MAX_INFERENCES) {
            throw new IllegalArgumentException(
                "too many translation segments (" + inferences + " > "
                    + MAX_INFERENCES + ")");
        }

        StringBuilder out = new StringBuilder(length + 16);
        int index = 0;
        while (index < length) {
            if (keep[index]) {
                int end = index + 1;
                while (end < length && keep[end]) {
                    end++;
                }
                out.append(text, index, end);
                index = end;
                continue;
            }

            int end = index;
            while (end < length && !keep[end]) {
                end++;
            }
            int start = trimStart(text, index, end);
            int stop = trimEnd(text, start, end);
            if (hasLetter(text, start, stop)) {
                out.append(text, index, start);
                String translated = translate.apply(text.substring(start, stop));
                if (translated == null) {
                    throw new NullPointerException("translate returned null");
                }
                if (translated.trim().isEmpty()) {
                    throw new IllegalStateException("empty translation segment");
                }
                out.append(translated);
                out.append(text, stop, end);
            } else {
                out.append(text, index, end);
            }
            index = end;
        }
        return out.toString();
    }

    /** Counts the gaps that would invoke the callback. */
    private static int countInferences(String text, boolean[] keep) {
        int count = 0;
        int length = text.length();
        int index = 0;
        while (index < length) {
            if (keep[index]) {
                index++;
                continue;
            }
            int end = index;
            while (end < length && !keep[end]) {
                end++;
            }
            int start = trimStart(text, index, end);
            int stop = trimEnd(text, start, end);
            if (hasLetter(text, start, stop)) {
                count++;
            }
            index = end;
        }
        return count;
    }

    /** Marks same-line backtick spans with matching delimiter runs. */
    private static void markInlineCode(String text, boolean[] keep) {
        int length = text.length();
        int index = 0;
        while (index < length) {
            if (text.charAt(index) != '`') {
                index++;
                continue;
            }
            int run = runLength(text, index, '`');
            int close = findClosingBackticks(text, index + run, run);
            if (close < 0) {
                index += run;
                continue;
            }
            Arrays.fill(keep, index, close + run, true);
            index = close + run;
        }
    }

    private static int findClosingBackticks(String text, int from, int run) {
        int length = text.length();
        int index = from;
        while (index < length) {
            char c = text.charAt(index);
            if (c == '\n' || c == '\r') {
                return -1;
            }
            if (c != '`') {
                index++;
                continue;
            }
            int next = runLength(text, index, '`');
            if (next == run) {
                return index;
            }
            index += next;
        }
        return -1;
    }

    private static int runLength(String text, int from, char target) {
        int index = from;
        while (index < text.length() && text.charAt(index) == target) {
            index++;
        }
        return index - from;
    }

    /** Marks scheme URLs and www. URLs. Bare domains are deliberately not URLs. */
    private static void markUrls(String text, boolean[] keep) {
        int length = text.length();
        int index = 0;
        while (index < length) {
            int schemeEnd = schemeEnd(text, index);
            int bodyStart;
            if (schemeEnd >= 0) {
                bodyStart = schemeEnd;
            } else if (isWww(text, index)
                    && (index == 0 || !isAsciiWordChar(text.charAt(index - 1)))) {
                bodyStart = index + 4;
            } else {
                index++;
                continue;
            }
            int bodyEnd = scanUrlBody(text, bodyStart);
            int end = trimUrlEnd(text, bodyStart, bodyEnd);
            if (end > bodyStart) {
                Arrays.fill(keep, index, end, true);
                index = end;
            } else {
                index++;
            }
        }
    }

    /** Returns the index just past "://", or -1 when no scheme starts here. */
    private static int schemeEnd(String text, int start) {
        int length = text.length();
        if (!isAsciiLetter(text.charAt(start))) {
            return -1;
        }
        int index = start + 1;
        while (index < length && isSchemeChar(text.charAt(index))) {
            index++;
        }
        if (index + 2 < length
                && text.charAt(index) == ':'
                && text.charAt(index + 1) == '/'
                && text.charAt(index + 2) == '/') {
            return index + 3;
        }
        return -1;
    }

    private static boolean isWww(String text, int index) {
        return index + 4 <= text.length()
            && text.regionMatches(true, index, "www.", 0, 4);
    }

    private static int scanUrlBody(String text, int from) {
        int length = text.length();
        int index = from;
        while (index < length) {
            int codePoint = text.codePointAt(index);
            if (!isUrlBodyCodePoint(codePoint)) {
                break;
            }
            index += Character.charCount(codePoint);
        }
        return index;
    }

    private static boolean isUrlBodyCodePoint(int codePoint) {
        if (codePoint < 0x80) {
            return isAsciiUrlChar((char) codePoint);
        }
        if (Character.isLetterOrDigit(codePoint)) {
            return true;
        }
        int type = Character.getType(codePoint);
        return type == Character.NON_SPACING_MARK
            || type == Character.COMBINING_SPACING_MARK
            || type == Character.ENCLOSING_MARK;
    }

    /**
     * Drops sentence punctuation that follows a URL. Balanced parentheses and
     * brackets stay because they can be part of the address itself.
     */
    private static int trimUrlEnd(String text, int floor, int end) {
        while (end > floor) {
            char c = text.charAt(end - 1);
            if (c == '.' || c == ',' || c == ';' || c == ':' || c == '!'
                    || c == '?' || c == '\'' || c == '*') {
                end--;
                continue;
            }
            if (c == ')'
                    && countChar(text, floor, end, '(') < countChar(text, floor, end, ')')) {
                end--;
                continue;
            }
            if (c == ']'
                    && countChar(text, floor, end, '[') < countChar(text, floor, end, ']')) {
                end--;
                continue;
            }
            break;
        }
        return end;
    }

    private static int countChar(String text, int start, int end, char target) {
        int count = 0;
        for (int index = start; index < end; index++) {
            if (text.charAt(index) == target) {
                count++;
            }
        }
        return count;
    }

    /**
     * Marks ASCII e-mail addresses. Internationalized addresses are left to
     * URL/mention protection; requiring ASCII here keeps Japanese prose that
     * touches an address from being swallowed into it.
     */
    private static void markEmails(String text, boolean[] keep) {
        int length = text.length();
        for (int at = 0; at < length; at++) {
            if (text.charAt(at) != '@') {
                continue;
            }
            int start = at;
            while (start > 0 && isEmailLocalChar(text.charAt(start - 1))) {
                start--;
            }
            while (start < at && text.charAt(start) == '.') {
                start++;
            }
            if (start >= at) {
                continue;
            }
            int end = emailDomainEnd(text, at + 1);
            if (end < 0) {
                continue;
            }
            Arrays.fill(keep, start, end, true);
        }
    }

    /** Returns the end of a dotted domain, or -1 when it is not a domain. */
    private static int emailDomainEnd(String text, int from) {
        int length = text.length();
        int index = from;
        int labels = 0;
        int lastLabelStart = -1;
        while (index < length) {
            int labelStart = index;
            while (index < length && isEmailDomainChar(text.charAt(index))) {
                index++;
            }
            if (index == labelStart) {
                break;
            }
            if (text.charAt(labelStart) == '-' || text.charAt(index - 1) == '-') {
                return -1;
            }
            labels++;
            lastLabelStart = labelStart;
            if (index < length && text.charAt(index) == '.') {
                if (index + 1 < length && isEmailDomainChar(text.charAt(index + 1))) {
                    index++;
                    continue;
                }
            }
            break;
        }
        if (labels < 2 || index - lastLabelStart < 2) {
            return -1;
        }
        for (int p = lastLabelStart; p < index; p++) {
            if (isAsciiLetter(text.charAt(p))) {
                return index;
            }
        }
        return -1;
    }

    private static boolean isEmailLocalChar(char c) {
        return isAsciiLetter(c) || (c >= '0' && c <= '9') || c == '.'
            || c == '_' || c == '%' || c == '+' || c == '-';
    }

    private static boolean isEmailDomainChar(char c) {
        return isAsciiLetter(c) || (c >= '0' && c <= '9') || c == '-';
    }

    /**
     * Marks @mentions. A non-CJK handle stops before CJK prose so that
     * completes like {@code @aliceさん} keep the particle translatable. A
     * handle that starts in a CJK script is consumed as one mention.
     */
    private static void markMentions(String text, boolean[] keep) {
        int length = text.length();
        for (int at = 0; at < length; at++) {
            if (text.charAt(at) != '@') {
                continue;
            }
            if (at > 0 && isAsciiLetterOrDigit(text.charAt(at - 1))) {
                continue;
            }
            int start = at + 1;
            if (start >= length) {
                continue;
            }
            int first = text.codePointAt(start);
            if (!isMentionStart(first)) {
                continue;
            }
            boolean cjk = isCjk(first);
            int end = start;
            while (end < length) {
                int codePoint = text.codePointAt(end);
                if (!isMentionChar(codePoint)) {
                    break;
                }
                if (!cjk && isCjk(codePoint)) {
                    break;
                }
                end += Character.charCount(codePoint);
            }
            while (end > start) {
                char last = text.charAt(end - 1);
                if (last == '.' || last == '-') {
                    end--;
                } else {
                    break;
                }
            }
            if (end > start) {
                Arrays.fill(keep, at, end, true);
            }
        }
    }

    private static boolean isMentionStart(int codePoint) {
        return Character.isLetterOrDigit(codePoint) || codePoint == '_';
    }

    private static boolean isMentionChar(int codePoint) {
        return Character.isLetterOrDigit(codePoint) || codePoint == '_'
            || codePoint == '-' || codePoint == '.';
    }

    private static boolean isCjk(int codePoint) {
        if (codePoint < 0x2E80) {
            return false;
        }
        Character.UnicodeScript script = Character.UnicodeScript.of(codePoint);
        return script == Character.UnicodeScript.HAN
            || script == Character.UnicodeScript.HIRAGANA
            || script == Character.UnicodeScript.KATAKANA
            || script == Character.UnicodeScript.HANGUL;
    }

    /** Marks literal glossary occurrences, longest not required due to union. */
    private static void markNames(String text, String names, boolean[] keep) {
        if (names == null || names.isEmpty()) {
            return;
        }
        Set<String> terms = new LinkedHashSet<>();
        int length = names.length();
        int lineStart = 0;
        for (int index = 0; index <= length; index++) {
            if (index < length && names.charAt(index) != '\n') {
                continue;
            }
            int start = trimStart(names, lineStart, index);
            int end = trimEnd(names, start, index);
            if (start < end) {
                terms.add(names.substring(start, end));
            }
            lineStart = index + 1;
        }

        int textLength = text.length();
        for (String term : terms) {
            int termLength = term.length();
            int from = 0;
            while (from <= textLength) {
                int at = text.indexOf(term, from);
                if (at < 0) {
                    break;
                }
                int end = at + termLength;
                if (glossaryBoundaryOk(text, at, end, term)) {
                    Arrays.fill(keep, at, end, true);
                }
                from = at + 1;
            }
        }
    }

    private static boolean glossaryBoundaryOk(
        String text, int start, int end, String term
    ) {
        int first = term.codePointAt(0);
        if (isBoundaryWord(first) && start > 0
                && isBoundaryWord(text.codePointBefore(start))) {
            return false;
        }
        int last = term.codePointBefore(term.length());
        if (isBoundaryWord(last) && end < text.length()
                && isBoundaryWord(text.codePointAt(end))) {
            return false;
        }
        return true;
    }

    /**
     * True for word characters in scripts that separate words with spaces.
     * CJK and other unspaced scripts may appear inside running text, so a
     * glossary term ending or starting in them stays a literal substring.
     */
    private static boolean isBoundaryWord(int codePoint) {
        if (codePoint == '_') {
            return true;
        }
        if (!Character.isLetterOrDigit(codePoint)) {
            return false;
        }
        switch (Character.UnicodeScript.of(codePoint)) {
            case HAN:
            case HIRAGANA:
            case KATAKANA:
            case HANGUL:
            case THAI:
            case LAO:
            case KHMER:
            case MYANMAR:
            case TIBETAN:
            case BOPOMOFO:
                return false;
            default:
                return true;
        }
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
    }

    private static boolean isAsciiLetterOrDigit(char c) {
        return isAsciiLetter(c) || (c >= '0' && c <= '9');
    }

    private static boolean isAsciiWordChar(char c) {
        return isAsciiLetter(c) || (c >= '0' && c <= '9') || c == '_';
    }

    private static boolean isSchemeChar(char c) {
        return isAsciiLetter(c) || (c >= '0' && c <= '9')
            || c == '+' || c == '-' || c == '.';
    }

    private static boolean isAsciiUrlChar(char c) {
        if (isAsciiLetter(c) || (c >= '0' && c <= '9')) {
            return true;
        }
        switch (c) {
            case '-':
            case '.':
            case '_':
            case '~':
            case ':':
            case '/':
            case '?':
            case '#':
            case '[':
            case ']':
            case '@':
            case '!':
            case '$':
            case '&':
            case '\'':
            case '(':
            case ')':
            case '*':
            case '+':
            case ',':
            case ';':
            case '=':
            case '%':
                return true;
            default:
                return false;
        }
    }

    private static int trimStart(String text, int start, int end) {
        int index = start;
        while (index < end && isTrimmable(text.charAt(index))) {
            index++;
        }
        return index;
    }

    private static int trimEnd(String text, int start, int end) {
        int index = end;
        while (index > start && isTrimmable(text.charAt(index - 1))) {
            index--;
        }
        return index;
    }

    private static boolean isTrimmable(int codePoint) {
        return Character.isWhitespace(codePoint)
            || Character.isSpaceChar(codePoint);
    }

    private static boolean hasLetter(String text, int start, int end) {
        int index = start;
        while (index < end) {
            int codePoint = text.codePointAt(index);
            if (Character.isLetter(codePoint)) {
                return true;
            }
            index += Character.charCount(codePoint);
        }
        return false;
    }
}
