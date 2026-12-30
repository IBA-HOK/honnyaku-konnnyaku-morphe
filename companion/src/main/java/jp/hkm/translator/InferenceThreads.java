package jp.hkm.translator;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;

/** Estimate the performance cluster size once, on the model-opening worker. */
final class InferenceThreads {
    static final int MAX_THREADS = 4; // Upstream default and fallback.

    private InferenceThreads() {}

    private static final class Holder {
        static final int THREADS = select(Runtime.getRuntime().availableProcessors(),
            countBigCores(new File("/sys/devices/system/cpu")));
    }

    static int forNativeOpen() {
        return Holder.THREADS;
    }

    /**
     * Thread count for an open. Power saving halves the normal count (never
     * below one thread), so a later open uses less power while still making
     * progress on the single worker.
     */
    static int forNativeOpen(boolean powerSave) {
        int threads = Holder.THREADS;
        if (!powerSave) return threads;
        return Math.max(1, threads / 2);
    }

    static int select(int available, int bigCores) {
        // A lone faster core may just be a prime core, not the entire big cluster.
        int wanted = bigCores >= 2 ? Math.min(bigCores, MAX_THREADS) : MAX_THREADS;
        return Math.max(1, Math.min(available, wanted));
    }

    // Prefer scheduler capacity over clock speed: two higher-clocked prime cores
    // need not imply the other six are efficiency cores. Require complete data.
    static int countBigCores(File root) {
        try {
            File[] entries = root.listFiles();
            if (entries == null) return 0;
            int[] capacities = new int[entries.length];
            int count = 0, peak = 0;
            for (File cpu : entries) {
                String name = cpu.getName();
                if (!name.startsWith("cpu") || name.length() == 3 || !cpu.isDirectory()) continue;
                int i = 3;
                while (i < name.length() && Character.isDigit(name.charAt(i))) i++;
                if (i != name.length()) continue;
                File capacity = new File(cpu, "cpu_capacity");
                try (BufferedReader reader = new BufferedReader(new FileReader(capacity), 32)) {
                    String line = reader.readLine();
                    if (line == null) return 0;
                    int value = Integer.parseInt(line.trim());
                    if (value <= 0) return 0;
                    capacities[count++] = value;
                    peak = Math.max(peak, value);
                }
            }
            // Keep cores with at least two thirds of peak capacity. If similar
            // cores dominate, select() retains the four-thread ceiling.
            int big = 0;
            for (int i = 0; i < count; i++) {
                if (3L * capacities[i] >= 2L * peak) big++;
            }
            return big;
        } catch (IOException | SecurityException | NumberFormatException unavailable) {
            return 0;
        }
    }
}
