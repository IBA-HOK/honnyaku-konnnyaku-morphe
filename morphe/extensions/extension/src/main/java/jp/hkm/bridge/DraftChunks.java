package jp.hkm.bridge;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure (Android-free) planner that splits long text into translation chunks.
 *
 * <p>The translation service accepts at most 96 UTF-16 units per reply
 * request, and trims every reply. Sending a longer text therefore means
 * splitting it by hand and putting the pieces back together. Everything that
 * is removed to make the chunks request-sized is kept as a separator
 * ({@link Plan#gaps}) and restored verbatim when the translated chunks are
 * joined. Line breaks are hard boundaries so they are never sent through the
 * model; a plain space stays inside a chunk while words are packed up to the
 * limit.
 *
 * <p>Chunks never contain an unpaired surrogate: a cut inside a UTF-16
 * surrogate pair is moved back one unit. Long runs without spaces (for example
 * CJK text or URLs) are split at code-point boundaries and joined again with
 * no separator between the pieces.
 *
 * <p>This class holds no text and performs no I/O. Callers keep the returned
 * plan only for the current translation and discard it afterwards.
 */
final class DraftChunks {
    /**
     * Smallest limit that can carry one supplementary code point (two UTF-16
     * units) without splitting it.
     */
    static final int MIN_LIMIT = 2;

    private DraftChunks() {}

    /**
     * Split result. {@code gaps.length == chunks.length + 1}; {@code gaps[0]}
     * is the text before the first chunk, {@code gaps[i]} the text between
     * chunk {@code i - 1} and chunk {@code i}, and the last gap trails the
     * final chunk.
     */
    static final class Plan {
        final String[] chunks;
        final String[] gaps;

        Plan(String[] chunks, String[] gaps) {
            this.chunks = chunks;
            this.gaps = gaps;
        }

        int size() {
            return chunks.length;
        }

        boolean isEmpty() {
            return chunks.length == 0;
        }

        String chunk(int index) {
            return chunks[index];
        }

        /** Gap before {@code index}; {@code index == size()} is the trailing gap. */
        String gap(int index) {
            return gaps[index];
        }

        /**
         * Joins a complete set of translations with every original separator.
         * A missing (null) entry falls back to the untranslated chunk so the
         * result always remains readable.
         */
        String join(String[] translated) {
            StringBuilder out = new StringBuilder();
            out.append(gaps[0]);
            for (int i = 0; i < chunks.length; i++) {
                String result = translated != null && i < translated.length
                    ? translated[i] : null;
                out.append(result == null ? chunks[i] : result);
                out.append(gaps[i + 1]);
            }
            return out.toString();
        }

        /**
         * Prefix of {@link #join(String[])} with only the first
         * {@code completed} chunks translated. Used for progressive display
         * while the remaining chunks are still running.
         */
        String joinPrefix(String[] translated, int completed) {
            int count = Math.max(0, Math.min(completed, chunks.length));
            StringBuilder out = new StringBuilder();
            out.append(gaps[0]);
            for (int i = 0; i < count; i++) {
                String result = translated != null && i < translated.length
                    ? translated[i] : null;
                out.append(result == null ? chunks[i] : result);
                out.append(gaps[i + 1]);
            }
            return out.toString();
        }
    }

    /**
     * Plans chunks of at most {@code limit} UTF-16 units.
     *
     * <p>Only text that contains at least one non-whitespace code point yields
     * chunks. A whitespace-only input yields a plan with no chunks whose single
     * gap is the whole input, so joining preserves it.
     *
     * @throws IllegalArgumentException when {@code limit < 2}
     */
    static Plan split(String text, int limit) {
        if (limit < MIN_LIMIT) {
            throw new IllegalArgumentException("limit must be at least " + MIN_LIMIT);
        }
        if (text == null) text = "";

        // Tokenize into words and the exact whitespace run in front of each word.
        final List<String> words = new ArrayList<>();
        final List<String> separators = new ArrayList<>();
        StringBuilder pendingSeparator = new StringBuilder();
        StringBuilder word = null;
        for (int i = 0; i < text.length(); ) {
            final int codePoint = text.codePointAt(i);
            final int width = Character.charCount(codePoint);
            if (isSeparator(codePoint)) {
                if (word != null) {
                    words.add(word.toString());
                    separators.add(pendingSeparator.toString());
                    pendingSeparator.setLength(0);
                    word = null;
                }
                pendingSeparator.appendCodePoint(codePoint);
            } else {
                if (word == null) word = new StringBuilder();
                word.appendCodePoint(codePoint);
            }
            i += width;
        }
        final String trailing;
        if (word != null) {
            words.add(word.toString());
            separators.add(pendingSeparator.toString());
            trailing = "";
        } else {
            trailing = pendingSeparator.toString();
        }

        // Break words that alone exceed the limit at code-point boundaries.
        final List<String> pieces = new ArrayList<>();
        final List<String> pieceGaps = new ArrayList<>();
        for (int i = 0; i < words.size(); i++) {
            final String value = words.get(i);
            final String before = separators.get(i);
            if (value.length() <= limit) {
                pieces.add(value);
                pieceGaps.add(before);
                continue;
            }
            int at = 0;
            boolean first = true;
            while (at < value.length()) {
                int end = safeCut(value, at, limit);
                pieces.add(value.substring(at, end));
                pieceGaps.add(first ? before : "");
                first = false;
                at = end;
            }
        }

        // Greedily pack words into chunks. A hard line break always closes the
        // chunk so it can be restored between translated chunks instead of
        // being handed to the model.
        final List<String> chunkList = new ArrayList<>();
        final List<String> gapList = new ArrayList<>();
        final StringBuilder current = new StringBuilder();
        for (int i = 0; i < pieces.size(); i++) {
            final String piece = pieces.get(i);
            final String before = pieceGaps.get(i);
            if (current.length() == 0) {
                gapList.add(before);
                current.append(piece);
            } else if (containsHardBreak(before)) {
                chunkList.add(current.toString());
                current.setLength(0);
                gapList.add(before);
                current.append(piece);
            } else if (current.length() + before.length() + piece.length() <= limit) {
                current.append(before).append(piece);
            } else {
                chunkList.add(current.toString());
                current.setLength(0);
                gapList.add(before);
                current.append(piece);
            }
        }
        if (current.length() > 0) chunkList.add(current.toString());
        gapList.add(trailing);

        return new Plan(
            chunkList.toArray(new String[0]),
            gapList.toArray(new String[0]));
    }

    /**
     * End offset of the next chunk starting at {@code start}, at most
     * {@code limit} units later and never inside a surrogate pair.
     */
    private static int safeCut(String value, int start, int limit) {
        int end = Math.min(value.length(), start + limit);
        if (end < value.length()
                && Character.isHighSurrogate(value.charAt(end - 1))
                && Character.isLowSurrogate(value.charAt(end))) {
            end--;
        }
        if (end <= start) {
            // Only malformed text (a lone leading surrogate followed by a low
            // surrogate at the limit) can reach this; make progress anyway.
            end = Math.min(value.length(), start + 1);
        }
        return end;
    }

    private static boolean isSeparator(int codePoint) {
        return Character.isWhitespace(codePoint)
            || Character.isSpaceChar(codePoint)
            || codePoint == 0x0085
            || codePoint == 0x2028
            || codePoint == 0x2029;
    }

    private static boolean isHardBreak(int codePoint) {
        return codePoint == '\n'
            || codePoint == '\r'
            || codePoint == 0x0085
            || codePoint == 0x2028
            || codePoint == 0x2029;
    }

    private static boolean containsHardBreak(String value) {
        for (int i = 0; i < value.length(); ) {
            final int codePoint = value.codePointAt(i);
            if (isHardBreak(codePoint)) return true;
            i += Character.charCount(codePoint);
        }
        return false;
    }
}
