package jp.hkm.translator;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

public class InferenceThreadsTest {
    public static void main(String[] args) throws Exception {
        assert InferenceThreads.select(8, 2) == 2;
        assert InferenceThreads.select(8, 3) == 3;
        assert InferenceThreads.select(8, 6) == 4;
        assert InferenceThreads.select(8, 1) == 4; // ambiguous prime core
        assert InferenceThreads.select(8, 0) == 4;
        assert InferenceThreads.select(2, 0) == 2;
        assert InferenceThreads.select(1, 4) == 1;
        assert InferenceThreads.select(0, 0) == 1;
        Path root = Files.createTempDirectory("hkm-cpu-");
        try {
            Files.createDirectory(root.resolve("cpufreq"));
            for (int i = 0; i < 8; ++i) capacity(root, i, "820");
            assert InferenceThreads.countBigCores(root.toFile()) == 8;
            capacity(root, 0, "1024");
            capacity(root, 7, "1024");
            assert InferenceThreads.countBigCores(root.toFile()) == 8; // two prime + six fast
            for (int i = 1; i < 7; ++i) capacity(root, i, "430");
            assert InferenceThreads.countBigCores(root.toFile()) == 2;
            capacity(root, 1, "820");
            capacity(root, 6, "820");
            assert InferenceThreads.countBigCores(root.toFile()) == 4;
            for (String invalid : new String[]{"", "fast", "0", "-1"}) {
                capacity(root, 7, invalid);
                assert InferenceThreads.countBigCores(root.toFile()) == 0;
            }
            Files.delete(root.resolve("cpu7/cpu_capacity"));
            assert InferenceThreads.countBigCores(root.toFile()) == 0;
        } finally {
            try (Stream<Path> tree = Files.walk(root)) {
                for (Path path : tree.sorted(Comparator.reverseOrder()).toArray(Path[]::new)) {
                    Files.delete(path);
                }
            }
        }
        System.out.println("Inference thread tests passed");
    }

    private static void capacity(Path root, int cpu, String value) throws Exception {
        Path dir = Files.createDirectories(root.resolve("cpu" + cpu));
        Files.writeString(dir.resolve("cpu_capacity"), value + "\n");
    }
}
