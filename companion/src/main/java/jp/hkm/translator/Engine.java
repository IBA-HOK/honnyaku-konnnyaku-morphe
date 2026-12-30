package jp.hkm.translator;

import dev.plamo3nano.Plamo3Native;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.function.BooleanSupplier;

/**
 * Local multilingual translation backed by microPLaMo's {@code libplamo3_nano.so}
 * (optimized generic ARM64 build). Run {@code companion/fetch-engine.sh} once to
 * place the native library in {@code src/main/jniLibs/arm64-v8a/}.
 *
 * <p>Source and target codes come from {@link Languages}. An auto source is sent to
 * the native engine as an empty string, which makes upstream omit the input
 * language key and detect it from the text. The upstream JNI v2.0
 * {@code nativeTranslate} signature accepts source, target and form strings; the
 * form is only used by the native prompt when the target is {@code ja}.
 *
 * <p>The engine is lazy: the first successful call to {@link #translate} opens the
 * model, and later calls reuse that model if the same file is passed. Calling
 * {@link #translate} with a different model (or a replaced file) closes the old
 * context and opens the new one. {@link #translate} is synchronized so a single
 * {@code Engine} instance can be shared between threads; the upstream native engine
 * does not allow concurrent calls on one open context.
 *
 * <p>{@link #cancel()} is deliberately not synchronized: callers may use it from
 * another thread to interrupt an in-flight translation. The current decode stops at
 * the next generated token and {@link #translate} returns the text produced so far.
 * A decode that reaches its token budget without ending is not returned as a
 * truncated translation; it fails with an {@link IOException} instead.
 */
public final class Engine {
    /**
     * Context size used for every open. 2048 is the middle of upstream's RAM-adaptive
     * range and keeps the KV cache small enough for lower-memory arm64 devices.
     */
    private static final int MAX_CONTEXT = 2048;

    /** Inputs at or below this many UTF-16 chars get a bounded generation budget. */
    private static final int SHORT_INPUT_MAX_CHARS = 96;

    /** Leave room for translation expansion without raising the cap on tiny drafts. */
    private static final int MIN_DRAFT_BUDGET = 96;

    /** Native summary marker for a decode stopped by its token budget, not EOS. */
    private static final String NATIVE_TRUNCATED = "ERROR(TRUNCATED)";

    private long handle;
    private String loadedPath;
    private long loadedLength;
    private long loadedLastModified;
    private int loadedThreads;

    /**
     * Requested thread policy for the next model open. Changing it never
     * interrupts a decode; the next open (for example the first translation
     * after the preference changes) picks up the reduced count.
     */
    private boolean powerSave;

    /**
     * Incremented by {@link #cancel()}. A translation only emits tokens while this
     * still equals the value captured when it started.
     */
    private volatile long generation;

    /**
     * Translates {@code text} using the microPLaMo {@code .p3q} model at {@code model}.
     *
     * @param model      converted microPLaMo model file (for example a downloaded
     *                   {@code PLaMo-3-Translate-0.8B-q4-full.p3q})
     * @param text       source text
     * @param sourceLang source language code from {@link Languages}; {@code auto},
     *                   an empty string or {@code null} lets the model detect it
     * @param targetLang concrete target language code from {@link Languages}
     * @return the translated text
     * @throws IllegalArgumentException if {@code model} or {@code text} is null, or
     *                                  if a language code is not supported
     * @throws IOException              if the model cannot be opened or the native
     *                                  translation fails
     */
    public synchronized String translate(
        File model, String text, String sourceLang, String targetLang
    ) throws Exception {
        return translate(model, text, sourceLang, targetLang, null);
    }

    /**
     * Package-private variant for {@link TranslationService}: {@code isCurrent}
     * is consulted after the model is open and before native decoding, so a
     * request that went stale while {@link #ensureModelLoaded} opened the model
     * does not spend a full decode. A {@code null} check keeps the public
     * contract that {@link #cancel()} only affects an already running decode.
     */
    synchronized String translate(
        File model, String text, String sourceLang, String targetLang,
        BooleanSupplier isCurrent
    ) throws Exception {
        if (model == null) {
            throw new IllegalArgumentException("model == null");
        }
        if (text == null) {
            throw new IllegalArgumentException("text == null");
        }
        if (text.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("NUL cannot be represented in the native text API");
        }
        if (!Languages.isSource(sourceLang)) {
            throw new IllegalArgumentException("unsupported source language: " + sourceLang);
        }
        if (!Languages.isTarget(targetLang)) {
            throw new IllegalArgumentException("unsupported target language: " + targetLang);
        }

        final String path = model.getAbsolutePath();
        ensureModelLoaded(model, path);
        final int textLength = text.length();
        // Source was already validated above; avoid scanning the catalog twice.
        final String srcLang = sourceLang == null || Languages.AUTO.equals(sourceLang) ? "" : sourceLang;
        final String tgtLang = targetLang;
        final String form = Languages.formForTarget(tgtLang);
        // Keep short, interactive inputs from generating or looping indefinitely.
        final int maxNewTokens =
            textLength <= SHORT_INPUT_MAX_CHARS ? Math.max(MIN_DRAFT_BUDGET, 4 * textLength) : 0;
        final StringBuilder result = new StringBuilder(textLength + 64);
        final long startGeneration = generation;
        if (isCurrent != null && !isCurrent.getAsBoolean()) {
            return "";
        }

        final String summary;
        try {
            summary = Plamo3Native.nativeTranslate(
                handle,
                text,
                srcLang,
                tgtLang,
                form,
                /* 0 means fill the remaining context (upstream default) */ maxNewTokens,
                new Plamo3Native.TokenCallback() {
                    @Override
                    public boolean onToken(String piece) {
                        if (generation != startGeneration) {
                            return true; // Superseded: stop producing stale output.
                        }
                        if (piece != null) {
                            result.append(piece);
                        }
                        return false;
                    }
                }
            );
        } catch (LinkageError error) {
            throw new IOException(
                "microPLaMo native library is unavailable; run companion/fetch-engine.sh "
                    + "and rebuild so libplamo3_nano.so is packaged for arm64-v8a",
                error
            );
        }

        if (summary != null && summary.startsWith(NATIVE_TRUNCATED)) {
            throw new IOException(
                "microPLaMo translation was truncated at its token budget"
            );
        }
        if (summary == null || summary.startsWith("ERROR(")) {
            throw new IOException("microPLaMo translation failed: " + summary);
        }
        return result.toString();
    }

    /**
     * Stops the translation currently running on this engine at the next generated
     * token. This method is intentionally not synchronized so it can be called from
     * another thread, for example when a newer request supersedes the in-flight one.
     * A call made before a translation starts does not cancel that later translation.
     */
    public void cancel() {
        generation++;
    }

    /**
     * Enables or disables the lower-power inference thread count. This does not
     * reopen an already loaded model: the reduced count is used the next time
     * the model has to be opened (a different model file, a close, or the next
     * translation after the setting changed).
     */
    public synchronized void setPowerSave(boolean enabled) {
        powerSave = enabled;
    }

    /**
     * Releases the native model context. Safe to call more than once. A later call to
     * {@link #translate} opens its model again lazily.
     */
    public synchronized void close() {
        final long oldHandle = handle;
        handle = 0L;
        loadedPath = null;
        loadedLength = 0L;
        loadedLastModified = 0L;
        loadedThreads = 0;
        if (oldHandle != 0L) {
            try {
                Plamo3Native.nativeClose(oldHandle);
            } catch (LinkageError ignored) {
                // The library is already gone; there is nothing left to release.
            }
        }
    }

    private void ensureModelLoaded(File model, String path) throws Exception {
        final long length = model.length();
        final long lastModified = model.lastModified();
        final int threads = InferenceThreads.forNativeOpen(powerSave);
        if (handle != 0L
            && path.equals(loadedPath)
            && length == loadedLength
            && lastModified == loadedLastModified
            && threads == loadedThreads) {
            return;
        }

        if (!model.isFile()) {
            throw new FileNotFoundException("microPLaMo model not found: " + path);
        }
        if (!model.canRead()) {
            throw new IOException("microPLaMo model is not readable: " + path);
        }

        close();

        final long newHandle;
        try {
            newHandle = Plamo3Native.nativeOpen(path, MAX_CONTEXT, threads);
        } catch (LinkageError error) {
            throw new IOException(
                "microPLaMo native library is unavailable; run companion/fetch-engine.sh "
                    + "and rebuild so libplamo3_nano.so is packaged for arm64-v8a",
                error
            );
        }
        if (newHandle == 0L) {
            throw new IOException(
                "microPLaMo could not load model (not a supported .p3q file?): " + path
            );
        }

        handle = newHandle;
        loadedPath = path;
        loadedLength = length;
        loadedLastModified = lastModified;
        loadedThreads = threads;
    }
}
