package jp.hkm.bridge;

import jp.hkm.translator.Direction;

public class TranslationTest {
    public static void main(String[] args) {
        assert Source.line(null).isEmpty();
        assert Source.line("old\r\n  hello ").equals("  hello ");
        assert Source.line("x\n").isEmpty();
        assert Source.line("x".repeat(96)).length() == 96;
        assert Source.line("x".repeat(97)).isEmpty();
        assert Source.line("\udc00abc").isEmpty();
        assert Source.replace("  hello \t", " こんにちは ").equals("  こんにちは \t");
        assert Direction.toJapanese("Good morning!");
        assert !Direction.toJapanese("おはよう");
        assert !Direction.toJapanese("Android端末");
        assert !Direction.toJapanese("ｶﾀｶﾅ");
        assert !Direction.toJapanese("𠮷");
        System.out.println("Translation tests passed");
    }
}
