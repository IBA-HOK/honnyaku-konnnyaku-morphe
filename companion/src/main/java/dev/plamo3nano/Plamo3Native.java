package dev.plamo3nano;

/**
 * JNI declarations for the upstream microPLaMo Android engine.
 *
 * <p>The native library ({@code libplamo3_nano.so}) registers its methods under the
 * exact binary class name {@code dev.plamo3nano.Plamo3Native}. This class therefore
 * has to keep the upstream package and method names; renaming it or moving it would
 * break symbol resolution. It is not used for its own UI, only as the bridge from
 * {@link jp.hkm.translator.Engine}.
 */
public final class Plamo3Native {
    static {
        System.loadLibrary("plamo3_nano");
    }

    public interface TokenCallback {
        /**
         * Receives complete text: byte-level token fragments are buffered by the
         * native layer before this callback runs. Return true to abort early.
         */
        boolean onToken(String piece);
    }

    public interface ProgressCallback {
        void onProgress(int pct, String message);
    }

    public static native String nativeCpuKernel();
    public static native long nativeOpen(String modelPath, int maxCtx, int nThreads);
    public static native void nativeClose(long handle);
    public static native int nativeConvertSafetensors(
        String safetensorsPath,
        String tokenizerJsonlPath,
        String configJsonPath,
        String outP3qPath,
        ProgressCallback callback
    );
    /**
     * Returns a human-readable summary. A decode that reaches its token budget
     * without EOS is reported as {@code ERROR(TRUNCATED)} instead of success.
     */
    public static native String nativeTranslate(
        long handle,
        String text,
        String srcLang,
        String tgtLang,
        String form,
        int maxNewTokens,
        TokenCallback callback
    );
}
