package jp.hkm.translator;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Chooses a model asset whose checksum can actually be read.
 *
 * <p>Discovery must not fail just because one asset's sidecar is temporarily
 * unavailable. Candidates are tried in a stable order: all stable releases
 * before any prerelease, and within a release assets named "full" before the
 * others, preserving the API order inside each group. A candidate is accepted
 * only after the fetcher returns a valid SHA-256; a missing or malformed
 * sidecar falls through to the next candidate.
 */
final class ModelCandidateSelector {
    private static final Pattern SHA256 = Pattern.compile("[0-9a-fA-F]{64}");

    interface ChecksumFetcher {
        /** Returns the checksum for {@code url}, or throws when it cannot be read. */
        String fetch(String url) throws Exception;
    }

    static final class Asset {
        final String name;
        final String url;
        final long size;
        final String checksumUrl;

        Asset(String name, String url, long size, String checksumUrl) {
            this.name = name;
            this.url = url;
            this.size = size;
            this.checksumUrl = checksumUrl;
        }
    }

    static final class Release {
        final String tag;
        final boolean prerelease;
        final String licenseUrl;
        /** Eligible model assets in API order. */
        final List<Asset> assets;

        Release(String tag, boolean prerelease, String licenseUrl, List<Asset> assets) {
            this.tag = tag;
            this.prerelease = prerelease;
            this.licenseUrl = licenseUrl;
            this.assets = assets;
        }
    }

    static final class Selected {
        final Release release;
        final Asset asset;
        final String checksum;

        Selected(Release release, Asset asset, String checksum) {
            this.release = release;
            this.asset = asset;
            this.checksum = checksum;
        }
    }

    private ModelCandidateSelector() {}

    static Selected select(List<Release> releases, ChecksumFetcher fetcher)
        throws IOException {
        Exception lastFailure = null;
        for (boolean prereleasePhase : new boolean[]{false, true}) {
            for (Release release : releases) {
                if (release.prerelease != prereleasePhase) {
                    continue;
                }
                for (Asset asset : preferredAssets(release.assets)) {
                    try {
                        String checksum = fetcher.fetch(asset.checksumUrl);
                        if (checksum == null || !SHA256.matcher(checksum).matches()) {
                            throw new IOException("SHA-256 の形式が不正です。");
                        }
                        return new Selected(release, asset, checksum.toLowerCase(Locale.US));
                    } catch (Exception failure) {
                        lastFailure = failure;
                    }
                }
            }
        }
        if (lastFailure != null) {
            throw new IOException("SHA-256 情報を取得できませんでした: " + describe(lastFailure),
                lastFailure);
        }
        throw new IOException("対応する .p3q モデルと SHA-256 が公開されているリリースが見つかりません。");
    }

    /** "full" assets first, then the rest; API order is preserved within each group. */
    private static List<Asset> preferredAssets(List<Asset> assets) {
        List<Asset> ordered = new ArrayList<>(assets.size());
        for (Asset asset : assets) {
            if (isFull(asset)) {
                ordered.add(asset);
            }
        }
        for (Asset asset : assets) {
            if (!isFull(asset)) {
                ordered.add(asset);
            }
        }
        return ordered;
    }

    private static boolean isFull(Asset asset) {
        return asset.name.toLowerCase(Locale.US).contains("full");
    }

    private static String describe(Exception e) {
        String message = e.getMessage();
        return message == null || message.isEmpty() ? e.getClass().getSimpleName() : message;
    }
}
