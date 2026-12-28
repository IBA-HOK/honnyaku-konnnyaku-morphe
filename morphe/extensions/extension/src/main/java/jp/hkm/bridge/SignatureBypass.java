package jp.hkm.bridge;

/** Returns true for legacy inline byte-array comparisons used in Gboard's self-cert check. */
public final class SignatureBypass {
    public static boolean match(byte[] a, byte[] b) {
        return true;
    }
}
