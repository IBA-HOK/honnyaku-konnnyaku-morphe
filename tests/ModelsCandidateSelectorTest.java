package jp.hkm.translator;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class ModelsCandidateSelectorTest {
    private static final String SHA_A = "a".repeat(64);
    private static final String SHA_B = "b".repeat(64);
    private static final String SHA_C = "c".repeat(64);

    public static void main(String[] args) throws Exception {
        fallbackWithinReleasePrefersFull();
        stableReleaseBeatsPrereleaseDuringFallback();
        malformedChecksumIsNeverAccepted();
        allChecksumFailuresAreReportedWithoutSelection();
        System.out.println("Model candidate selector tests passed");
    }

    private static void fallbackWithinReleasePrefersFull() throws Exception {
        ModelCandidateSelector.Asset plain = asset("model-small.p3q", "sha-plain");
        ModelCandidateSelector.Asset failedFull = asset("model-full-a.p3q", "sha-full-a");
        ModelCandidateSelector.Asset workingFull = asset("model-full-b.p3q", "sha-full-b");
        ModelCandidateSelector.Asset other = asset("model-small-b.p3q", "sha-small-b");
        ModelCandidateSelector.Release release = release("v1", false,
            Arrays.asList(plain, failedFull, workingFull, other));
        List<String> calls = new ArrayList<>();
        ModelCandidateSelector.Selected selected = ModelCandidateSelector.select(
            List.of(release), url -> {
                calls.add(url);
                if (url.equals("sha-full-a")) {
                    throw new IOException("temporary checksum failure");
                }
                return url.equals("sha-full-b") ? SHA_B : SHA_A;
            });
        assert selected.release == release;
        assert selected.asset == workingFull;
        assert selected.checksum.equals(SHA_B);
        assert calls.equals(List.of("sha-full-a", "sha-full-b")) : calls;
    }

    private static void stableReleaseBeatsPrereleaseDuringFallback() throws Exception {
        ModelCandidateSelector.Release prerelease = release("v3-pre", true,
            List.of(asset("model-full-pre.p3q", "sha-pre")));
        ModelCandidateSelector.Release brokenStable = release("v2", false,
            List.of(asset("model-full-v2.p3q", "sha-v2")));
        ModelCandidateSelector.Release olderStable = release("v1", false,
            List.of(asset("model-full-v1.p3q", "sha-v1")));
        List<String> calls = new ArrayList<>();
        ModelCandidateSelector.Selected selected = ModelCandidateSelector.select(
            List.of(prerelease, brokenStable, olderStable), url -> {
                calls.add(url);
                if (url.equals("sha-pre")) {
                    throw new IOException("prerelease must not be preferred");
                }
                if (url.equals("sha-v2")) {
                    throw new IOException("v2 checksum unavailable");
                }
                return SHA_C;
            });
        assert selected.release == olderStable;
        assert selected.asset.checksumUrl.equals("sha-v1");
        assert calls.equals(List.of("sha-v2", "sha-v1")) : calls;
    }

    private static void malformedChecksumIsNeverAccepted() throws Exception {
        ModelCandidateSelector.Asset broken = asset("model-full.p3q", "sha-broken");
        ModelCandidateSelector.Asset fallback = asset("model-small.p3q", "sha-fallback");
        ModelCandidateSelector.Release release = release("v1", false,
            Arrays.asList(fallback, broken));
        List<String> calls = new ArrayList<>();
        ModelCandidateSelector.Selected selected = ModelCandidateSelector.select(
            List.of(release), url -> {
                calls.add(url);
                if (url.equals("sha-broken")) {
                    return "not-a-sha256";
                }
                return SHA_A.toUpperCase();
            });
        assert selected.asset == fallback;
        assert selected.checksum.equals(SHA_A);
        assert calls.equals(List.of("sha-broken", "sha-fallback")) : calls;
    }

    private static void allChecksumFailuresAreReportedWithoutSelection() throws Exception {
        ModelCandidateSelector.Asset stableAsset = asset("model-full.p3q", "sha-stable");
        ModelCandidateSelector.Asset preAsset = asset("model-full-pre.p3q", "sha-pre");
        ModelCandidateSelector.Release stable = release("v1", false, List.of(stableAsset));
        ModelCandidateSelector.Release prerelease = release("v2", true, List.of(preAsset));
        List<String> calls = new ArrayList<>();
        boolean threw = false;
        try {
            ModelCandidateSelector.select(List.of(prerelease, stable), url -> {
                calls.add(url);
                throw new IOException("unavailable");
            });
        } catch (IOException expected) {
            threw = true;
        }
        assert threw : "all checksum failures must throw";
        assert calls.equals(List.of("sha-stable", "sha-pre")) : calls;
    }

    private static ModelCandidateSelector.Asset asset(String name, String checksumUrl) {
        return new ModelCandidateSelector.Asset(name, "https://example.test/" + name, 1L,
            checksumUrl);
    }

    private static ModelCandidateSelector.Release release(
        String tag, boolean prerelease, List<ModelCandidateSelector.Asset> assets) {
        return new ModelCandidateSelector.Release(tag, prerelease,
            "https://example.test/license", assets);
    }
}
