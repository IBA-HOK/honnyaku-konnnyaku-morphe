package jp.hkm.translator;

import dev.plamo3nano.Plamo3Native;
import java.io.File;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

public class EngineTest {
    public static void main(String[] args) throws Exception {
        File model = File.createTempFile("mock-model", ".p3q");
        model.deleteOnExit();
        Engine engine = new Engine();
        AtomicBoolean current = new AtomicBoolean(true);
        Plamo3Native.onOpen = () -> current.set(false);
        Plamo3Native.onToken = () -> {};
        try {
            assert engine.translate(model, "old", "auto", "ja", current::get).isEmpty();
            assert Plamo3Native.opens == 1 && Plamo3Native.decodes == 0;
            assert Plamo3Native.openedThreads == InferenceThreads.forNativeOpen();
            assert Plamo3Native.openedThreads <= Runtime.getRuntime().availableProcessors();
            current.set(true);
            assert engine.translate(model, "x".repeat(96), "auto", "ja", current::get)
                .equals(":ja:polite:384!");
            assert Plamo3Native.opens == 1 && Plamo3Native.decodes == 1;
            engine.cancel();
            assert engine.translate(model, "x".repeat(97), null, "en").equals(":en::0!");
            Plamo3Native.truncated = true;
            try {
                engine.translate(model, "hi", "en", "ja");
                assert false : "truncated generation returned partial output";
            } catch (IOException expected) {
                assert expected.getMessage().contains("truncated");
            } finally {
                Plamo3Native.truncated = false;
            }
            assert engine.translate(model, "hi", "en", "ja").equals("en:ja:polite:96!");
            Plamo3Native.onToken = engine::cancel;
            assert engine.translate(model, "hi", "en", "ja").equals("en:ja:polite:96");
            Plamo3Native.onToken = () -> {};
            Plamo3Native.onOpen = () -> {};
            int normal = Plamo3Native.openedThreads;
            int opens = Plamo3Native.opens;
            engine.setPowerSave(true);
            assert Plamo3Native.opens == opens;
            engine.translate(model, "hello", "en", "ja");
            assert Plamo3Native.openedThreads == Math.max(1, normal / 2);
            int reducedOpens = Plamo3Native.opens;
            engine.translate(model, "world", "en", "ja");
            assert Plamo3Native.opens == reducedOpens;
            engine.setPowerSave(false);
            engine.translate(model, "hello", "en", "ja");
            assert Plamo3Native.openedThreads == normal;
        } finally {
            engine.close();
        }
        System.out.println("Engine wrapper tests passed");
    }
}
