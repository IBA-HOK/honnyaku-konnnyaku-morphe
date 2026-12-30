package jp.hkm.translator;

import android.app.DownloadManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.os.UserManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * Downloads and installs the microPLaMo {@code .p3q} model.
 *
 * <p>Discovery uses the GitHub releases API and prefers the newest non-prerelease
 * release that has a {@code .p3q} asset plus a matching {@code .sha256} asset.
 * Because the project currently publishes its only model as a prerelease, the
 * newest suitable prerelease is used as a fallback. The chosen release is then
 * downloaded by the system {@link DownloadManager}, so the transfer continues
 * when the UI is closed. A manifest receiver wakes a job service that verifies
 * the checksum and atomically installs the model; a polling job is a fallback if
 * the completion broadcast is missed.
 *
 * <p>Public entry points are {@link #installed(Context)}, {@link #start(Context)},
 * {@link #retry(Context)}, {@link #reinstall(Context)},
 * {@link #checkForUpdate(Context, UpdateCheckCallback)}, {@link #kick(Context)},
 * {@link #status(Context)} and {@link #deleteInstalled(Context)}.
 *
 * <p>Network access is limited to the fixed GitHub releases API and HTTPS asset
 * URLs. Typed text never enters this class, and the download is not trusted until
 * its size and SHA-256 have been verified and it has been copied into private
 * storage. The model and bookkeeping live in credential-encrypted storage, so
 * callers guard on {@link #isUserUnlocked(Context)} and never read that storage
 * before the user unlocks the device.
 */
public final class Models {
    public static final String MODEL_FILE = "model.p3q";
    public static final String LICENSE_URL =
        "https://plamo.preferredai.jp/info/plamo-community-license-en";

    private static final String PREFS = "hkm_models";
    private static final String API = "https://api.github.com/repos/IBA-HOK/microPLaMo/releases?per_page=100";
    private static final String STAGING_FILE = "microplamo-model-download.p3q";
    private static final String TEMP_FILE = MODEL_FILE + ".tmp";
    private static final long SLACK = 32L * 1024L * 1024L;
    private static final Pattern SHA256 = Pattern.compile("[0-9a-fA-F]{64}");

    private static final String K_PHASE = "phase";
    private static final String K_ERROR = "error";
    private static final String K_ID = "download_id";
    private static final String K_TAG = "release_tag";
    private static final String K_ASSET = "asset";
    private static final String K_SHA = "sha256";
    private static final String K_SIZE = "size";
    private static final String K_PRERELEASE = "prerelease";
    private static final String K_LICENSE = "license_url";
    private static final String K_INSTALLED_SHA = "installed_sha";
    private static final String K_INSTALLED_TAG = "installed_tag";
    private static final String K_INSTALLED_ASSET = "installed_asset";

    private static final String PHASE_IDLE = "idle";
    private static final String PHASE_DISCOVERING = "discovering";
    private static final String PHASE_DOWNLOADING = "downloading";
    private static final String PHASE_VERIFYING = "verifying";
    private static final String PHASE_FAILED = "failed";

    private static final Object LOCK = new Object();
    private static final AtomicBoolean DISCOVERING = new AtomicBoolean(false);
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "hkm-model");
        t.setDaemon(true);
        return t;
    });

    public enum State { IDLE, DISCOVERING, DOWNLOADING, VERIFYING, READY, FAILED }

    /** Immutable UI snapshot. {@code percent} is -1 when the total is not known yet. */
    public static final class Status {
        public final State state;
        public final int percent;
        public final long downloaded;
        public final long total;
        public final String error;
        public final String tag;
        public final String asset;
        public final String sha256;
        public final boolean prerelease;
        public final String licenseUrl;
        public final boolean installed;

        private Status(State state, int percent, long downloaded, long total, String error,
                       String tag, String asset, String sha256, boolean prerelease,
                       String licenseUrl, boolean installed) {
            this.state = state;
            this.percent = percent;
            this.downloaded = downloaded;
            this.total = total;
            this.error = error;
            this.tag = tag;
            this.asset = asset;
            this.sha256 = sha256;
            this.prerelease = prerelease;
            this.licenseUrl = licenseUrl;
            this.installed = installed;
        }

        // Keep in sync with MainActivity.render, detail and releaseLabel.
        boolean sameDisplayAs(Status other) {
            return state == other.state && percent == other.percent
                && downloaded == other.downloaded && total == other.total
                && prerelease == other.prerelease && installed == other.installed
                && java.util.Objects.equals(error, other.error)
                && java.util.Objects.equals(tag, other.tag)
                && java.util.Objects.equals(asset, other.asset)
                && java.util.Objects.equals(sha256, other.sha256)
                && java.util.Objects.equals(licenseUrl, other.licenseUrl);
        }
    }

    private Models() {}

    /** Final model location. The returned file may not exist. */
    public static File installed(Context context) {
        return new File(context.getFilesDir(), MODEL_FILE);
    }

    /** True while credential-encrypted storage is available to the current user. */
    static boolean isUserUnlocked(Context context) {
        UserManager users = context.getSystemService(UserManager.class);
        return users == null || users.isUserUnlocked();
    }

    /** Starts discovery and (if not already active) a background download. */
    public static void start(Context context) {
        final Context app = context.getApplicationContext();
        IO.execute(() -> begin(app, false));
    }

    /** Forced restart after a failure: cancels/removes the old download first. */
    public static void retry(Context context) {
        final Context app = context.getApplicationContext();
        IO.execute(() -> begin(app, true));
    }

    /**
     * Downloads the latest release again and replaces the installed model only
     * after the new file passes size and SHA-256 verification. The old model
     * stays in place while the transfer runs and if verification fails.
     */
    public static void reinstall(Context context) {
        final Context app = context.getApplicationContext();
        IO.execute(() -> begin(app, true));
    }

    /**
     * Result of looking up the latest release without downloading it. The
     * callback is invoked on the model worker thread, not the main thread.
     */
    public interface UpdateCheckCallback {
        void onUpdateCheck(UpdateCheck result);
    }

    /** Immutable comparison of the installed model with the latest release. */
    public static final class UpdateCheck {
        public final boolean installed;
        public final boolean updateAvailable;
        public final String tag;
        public final String asset;
        public final String sha256;
        public final long size;
        public final boolean prerelease;
        public final String error;

        private UpdateCheck(boolean installed, boolean updateAvailable, String tag,
                            String asset, String sha256, long size, boolean prerelease,
                            String error) {
            this.installed = installed;
            this.updateAvailable = updateAvailable;
            this.tag = tag == null ? "" : tag;
            this.asset = asset == null ? "" : asset;
            this.sha256 = sha256 == null ? "" : sha256;
            this.size = size;
            this.prerelease = prerelease;
            this.error = error;
        }
    }

    /**
     * Looks up the newest release with a verified {@code .p3q}/{@code .sha256}
     * pair and compares it with the installed model. Nothing is downloaded or
     * modified. The callback runs on a background thread.
     */
    public static void checkForUpdate(Context context, UpdateCheckCallback callback) {
        if (callback == null) {
            return;
        }
        final Context app = context.getApplicationContext();
        IO.execute(() -> {
            if (!isUserUnlocked(app)) {
                callback.onUpdateCheck(new UpdateCheck(false, false, "", "", "", -1L,
                    false, "端末のロックを解除してください。"));
                return;
            }
            try {
                SharedPreferences sp = prefs(app);
                boolean installed = installed(app).isFile();
                if (isActive(sp) || PHASE_DISCOVERING.equals(sp.getString(K_PHASE, ""))) {
                    callback.onUpdateCheck(new UpdateCheck(installed, false, "", "", "", -1L,
                        false, "ダウンロードまたは確認の実行中です。"));
                    return;
                }
                Candidate candidate = discover();
                String currentSha = sp.getString(K_INSTALLED_SHA, "");
                boolean current = installed
                    && candidate.sha256.equalsIgnoreCase(currentSha);
                callback.onUpdateCheck(new UpdateCheck(installed, !current, candidate.tag,
                    candidate.asset, candidate.sha256, candidate.size, candidate.prerelease,
                    null));
            } catch (Exception e) {
                callback.onUpdateCheck(new UpdateCheck(installed(app).isFile(), false, "", "",
                    "", -1L, false, "更新の確認に失敗しました: " + describe(e)));
            }
        });
    }

    /**
     * Re-arms background completion handling after the process was restarted.
     * Safe to call from the UI thread; does no network I/O.
     */
    public static void kick(Context context) {
        Context app = context.getApplicationContext();
        if (!isUserUnlocked(app)) {
            return;
        }
        SharedPreferences sp = prefs(app);
        if (isActive(sp) && sp.getLong(K_ID, 0L) > 0L) {
            ModelInstallJobService.schedule(app, 0L);
        }
    }

    /** Current UI state. Reads only local SharedPreferences and the DownloadManager. */
    public static Status status(Context context) {
        if (!isUserUnlocked(context)) {
            return new Status(State.FAILED, -1, 0, -1L,
                "端末のロックを解除してください。", "", "", "", false, "", false);
        }
        SharedPreferences sp = prefs(context);
        String phase = sp.getString(K_PHASE, PHASE_IDLE);
        boolean installed = installed(context).isFile();
        String error = sp.getString(K_ERROR, null);
        String tag = sp.getString(K_TAG, "");
        String asset = sp.getString(K_ASSET, "");
        String sha = sp.getString(K_SHA, "");
        String license = sp.getString(K_LICENSE, "");
        boolean pre = sp.getBoolean(K_PRERELEASE, false);
        long size = sp.getLong(K_SIZE, -1L);

        if (PHASE_DISCOVERING.equals(phase)) {
            if (!DISCOVERING.get()) {
                return new Status(State.FAILED, -1, 0, size,
                    "配布情報の取得が中断されました。再試行してください。", tag, asset, sha, pre,
                    license, installed);
            }
            return new Status(State.DISCOVERING, -1, 0, size, null, tag, asset, sha, pre,
                license, installed);
        }
        if (PHASE_FAILED.equals(phase)) {
            return new Status(State.FAILED, -1, 0, size,
                error == null || error.isEmpty() ? "ダウンロードに失敗しました。" : error,
                tag, asset, sha, pre, license, installed);
        }
        if (isActive(sp)) {
            DownloadInfo dl;
            try {
                dl = query(context, sp.getLong(K_ID, 0L));
            } catch (RuntimeException transientFailure) {
                // A failed query does not mean the download is gone. Keep the active
                // state so the periodic job retries without discarding the transfer.
                State state = PHASE_VERIFYING.equals(phase)
                    ? State.VERIFYING : State.DOWNLOADING;
                return new Status(state, -1, 0, size, null, tag, asset, sha, pre, license,
                    installed);
            }
            if (dl == null) {
                return new Status(State.FAILED, -1, 0, size,
                    "ダウンロード情報が見つかりません。再試行してください。", tag, asset, sha, pre,
                    license, installed);
            }
            long total = dl.total > 0 ? dl.total : size;
            if (dl.status == DownloadManager.STATUS_SUCCESSFUL) {
                return new Status(State.VERIFYING, 100, Math.max(0, dl.downloaded), total, null,
                    tag, asset, sha, pre, license, installed);
            }
            if (dl.status == DownloadManager.STATUS_FAILED) {
                return new Status(State.FAILED, -1, Math.max(0, dl.downloaded), total,
                    failureReason(dl.reason), tag, asset, sha, pre, license, installed);
            }
            int percent = -1;
            if (total > 0 && dl.downloaded >= 0) {
                percent = (int) Math.min(100L, Math.max(0L, dl.downloaded * 100L / total));
            }
            return new Status(State.DOWNLOADING, percent, Math.max(0, dl.downloaded), total, null,
                tag, asset, sha, pre, license, installed);
        }
        if (installed) {
            return new Status(State.READY, 100, size > 0 ? size : 0, size, null,
                sp.getString(K_INSTALLED_TAG, ""), sp.getString(K_INSTALLED_ASSET, ""),
                sp.getString(K_INSTALLED_SHA, ""), false, license, true);
        }
        return new Status(State.IDLE, 0, 0, size, null, tag, asset, sha, pre, license, false);
    }

    /**
     * Deletes the installed model and its bookkeeping. Returns false when a
     * download, discovery or install is in progress, when storage is locked, or
     * when the model file cannot be removed.
     *
     * <p>This only removes the file. A native engine that already opened it keeps
     * its in-memory copy until that engine is closed (normally when the keyboard
     * process exits); the next translation that needs to open the model fails
     * until it is downloaded again. Deletion never interrupts an active install,
     * so a failed update can never discard the working old model.
     */
    public static boolean deleteInstalled(Context context) {
        if (!isUserUnlocked(context)) {
            return false;
        }
        final Context app = context.getApplicationContext();
        synchronized (LOCK) {
            SharedPreferences sp = prefs(app);
            if (DISCOVERING.get() || isActive(sp)
                || PHASE_DISCOVERING.equals(sp.getString(K_PHASE, ""))) {
                return false;
            }
            File dest = installed(app);
            if (dest.exists() && !dest.delete()) {
                return false;
            }
            deleteQuietly(stagingFile(app));
            deleteQuietly(new File(app.getFilesDir(), TEMP_FILE));
            sp.edit()
                .putString(K_PHASE, PHASE_IDLE)
                .remove(K_ERROR).remove(K_ID).remove(K_SHA).remove(K_TAG)
                .remove(K_ASSET).remove(K_SIZE).remove(K_PRERELEASE)
                .remove(K_INSTALLED_SHA).remove(K_INSTALLED_TAG)
                .remove(K_INSTALLED_ASSET)
                .commit();
            return true;
        }
    }

    static boolean isCurrentDownload(Context context, long id) {
        return id > 0L && isUserUnlocked(context)
            && prefs(context).getLong(K_ID, 0L) == id;
    }

    static boolean isPending(Context context) {
        if (!isUserUnlocked(context)) {
            return false;
        }
        SharedPreferences sp = prefs(context);
        return isActive(sp) && sp.getLong(K_ID, 0L) > 0L;
    }

    /**
     * Called by {@link ModelInstallJobService}. Returns true when the download is
     * still running and the caller should check again later.
     */
    static boolean handlePending(Context context) {
        Context app = context.getApplicationContext();
        synchronized (LOCK) {
            if (!isUserUnlocked(app)) {
                return true;
            }
            SharedPreferences sp = prefs(app);
            long id = sp.getLong(K_ID, 0L);
            if (id <= 0L || !isActive(sp)) {
                return false;
            }
            DownloadInfo dl;
            try {
                dl = query(app, id);
            } catch (RuntimeException transientFailure) {
                // Keep the active download and let the job's poll delay retry. Only an
                // explicitly missing row is treated as a failure worth discarding.
                return true;
            }
            if (dl == null) {
                fail(app, id, sp, "ダウンロード情報が見つかりません。再試行してください。");
                return false;
            }
            if (dl.status == DownloadManager.STATUS_FAILED) {
                fail(app, id, sp, failureReason(dl.reason));
                return false;
            }
            if (dl.status != DownloadManager.STATUS_SUCCESSFUL) {
                return true;
            }
            if (!PHASE_VERIFYING.equals(sp.getString(K_PHASE, ""))) {
                sp.edit().putString(K_PHASE, PHASE_VERIFYING).apply();
            }
            install(app, sp, id);
            return false;
        }
    }

    private static void begin(Context app, boolean force) {
        if (!isUserUnlocked(app)) {
            return;
        }
        synchronized (LOCK) {
            SharedPreferences sp = prefs(app);
            if (isActive(sp) && !force) {
                return;
            }
            if (!DISCOVERING.compareAndSet(false, true)) {
                return;
            }
            try {
                long oldId = sp.getLong(K_ID, 0L);
                if (oldId > 0L) {
                    cancelDownload(app, oldId);
                }
                deleteQuietly(stagingFile(app));
                deleteQuietly(new File(app.getFilesDir(), TEMP_FILE));
                sp.edit()
                    .putString(K_PHASE, PHASE_DISCOVERING)
                    .remove(K_ERROR).remove(K_ID).remove(K_SHA).remove(K_TAG)
                    .remove(K_ASSET).remove(K_SIZE).remove(K_PRERELEASE)
                    .apply();
            } catch (RuntimeException e) {
                DISCOVERING.set(false);
                throw e;
            }
        }

        try {
            Candidate candidate = discover();
            File dest = installed(app);
            SharedPreferences latest = prefs(app);
            // "Check for updates" should be cheap when the verified file is
            // already current: same content hash and size means there is nothing
            // to replace. A forced reinstall goes through the full verified path.
            if (!force && dest.isFile() && candidate.size == dest.length()
                && candidate.sha256.equalsIgnoreCase(
                    latest.getString(K_INSTALLED_SHA, ""))) {
                markInstalled(latest, candidate.sha256, candidate.tag, candidate.asset);
                return;
            }
            File staging = stagingFile(app);
            if (staging == null) {
                throw new IOException("外部ストレージが利用できません。");
            }
            requireSpace(staging.getParentFile(), candidate.size + SLACK, "ダウンロード先");
            long internalNeed = candidate.size * (dest.isFile() ? 2L : 1L) + SLACK;
            requireSpace(app.getFilesDir(), internalNeed, "インストール先");
            deleteQuietly(staging);

            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(candidate.url));
            request.setTitle("microPLaMo model");
            request.setDescription(candidate.asset + " (" + candidate.tag + ")");
            request.setMimeType("application/octet-stream");
            request.setNotificationVisibility(
                DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            request.setAllowedOverRoaming(false);
            if (HkmPrefs.wifiOnly(app)) {
                request.setAllowedNetworkTypes(DownloadManager.Request.NETWORK_WIFI);
            } else {
                request.setAllowedOverMetered(true);
            }
            request.setDestinationInExternalFilesDir(
                app, Environment.DIRECTORY_DOWNLOADS, STAGING_FILE);
            DownloadManager dm = (DownloadManager) app.getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm == null) {
                throw new IOException("DownloadManager が利用できません。");
            }
            long id = dm.enqueue(request);
            boolean saved = prefs(app).edit()
                .putLong(K_ID, id)
                .putString(K_PHASE, PHASE_DOWNLOADING)
                .putString(K_TAG, candidate.tag)
                .putString(K_ASSET, candidate.asset)
                .putString(K_SHA, candidate.sha256)
                .putLong(K_SIZE, candidate.size)
                .putBoolean(K_PRERELEASE, candidate.prerelease)
                .putString(K_LICENSE, candidate.licenseUrl)
                .remove(K_ERROR)
                .commit();
            if (!saved) {
                cancelDownload(app, id);
                throw new IOException("ダウンロード状態を保存できませんでした。");
            }
            ModelInstallJobService.schedule(app, 0L);
        } catch (Exception e) {
            fail(app, 0L, prefs(app), "ダウンロードを開始できませんでした: " + describe(e));
        } finally {
            DISCOVERING.set(false);
        }
    }

    private static void install(Context app, SharedPreferences sp, long id) {
        File dest = installed(app);
        File staging = stagingFile(app);
        File temp = new File(dest.getParentFile(), TEMP_FILE);
        String expected = sp.getString(K_SHA, "");
        String tag = sp.getString(K_TAG, "");
        String asset = sp.getString(K_ASSET, "");
        long expectedSize = sp.getLong(K_SIZE, -1L);
        try {
            if (!SHA256.matcher(expected).matches()) {
                throw new IOException("検証用の SHA-256 がありません。再試行してください。");
            }
            if (staging == null || !staging.isFile()) {
                // The process may have died after the atomic rename but before
                // the final bookkeeping. In that case verify the installed file.
                if (dest.isFile() && expected.equalsIgnoreCase(sha256(dest))) {
                    markInstalled(sp, expected, tag, asset);
                    cleanup(app, id, dest.getParentFile());
                    return;
                }
                throw new IOException("ダウンロード済みファイルが見つかりません。再試行してください。");
            }
            if (expectedSize > 0 && staging.length() != expectedSize) {
                throw new IOException("ダウンロードされたファイルのサイズが一致しません。");
            }
            long required = staging.length() + SLACK;
            if (dest.getParentFile().getUsableSpace() < required) {
                throw new IOException("インストール先の空き容量が不足しています。");
            }
            if (!dest.getParentFile().isDirectory() && !dest.getParentFile().mkdirs()) {
                throw new IOException("モデルの保存先を作成できませんでした。");
            }
            deleteQuietly(temp);
            copyAndSync(staging, temp);
            // Only trust the private copy, not the mutable external staging file.
            if (temp.length() != expectedSize || !expected.equalsIgnoreCase(sha256(temp))) {
                throw new IOException("SHA-256 またはサイズが一致しません。再試行してください。");
            }
            try {
                // Same directory on the same filesystem: this is the atomic commit point.
                // A previously installed model stays intact until this rename succeeds.
                Files.move(temp.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                if (!temp.renameTo(dest)) {
                    throw new IOException("モデルをアトミックに置き換えられませんでした。", e);
                }
            }
            markInstalled(sp, expected, tag, asset);
            cleanup(app, id, dest.getParentFile());
        } catch (Exception e) {
            fail(app, id, sp, "インストールに失敗しました: " + describe(e));
        }
    }

    private static void markInstalled(SharedPreferences sp, String sha, String tag, String asset) {
        sp.edit()
            .putString(K_PHASE, PHASE_IDLE)
            .remove(K_ERROR).remove(K_ID)
            .putString(K_INSTALLED_SHA, sha.toLowerCase(Locale.US))
            .putString(K_INSTALLED_TAG, tag)
            .putString(K_INSTALLED_ASSET, asset)
            .commit();
    }

    private static void cleanup(Context app, long id, File dir) {
        deleteQuietly(stagingFile(app));
        deleteQuietly(new File(dir, TEMP_FILE));
        if (id > 0L) {
            cancelDownload(app, id);
        }
    }

    private static void fail(Context app, long id, SharedPreferences sp, String message) {
        deleteQuietly(stagingFile(app));
        deleteQuietly(new File(app.getFilesDir(), TEMP_FILE));
        sp.edit()
            .putString(K_PHASE, PHASE_FAILED)
            .putString(K_ERROR, message)
            .remove(K_ID)
            .commit();
        if (id > 0L) {
            cancelDownload(app, id);
        }
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static boolean isActive(SharedPreferences sp) {
        String phase = sp.getString(K_PHASE, PHASE_IDLE);
        return PHASE_DOWNLOADING.equals(phase) || PHASE_VERIFYING.equals(phase);
    }

    private static File stagingFile(Context context) {
        File dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        return dir == null ? null : new File(dir, STAGING_FILE);
    }

    private static void cancelDownload(Context context, long id) {
        DownloadManager dm = (DownloadManager) context.getSystemService(Context.DOWNLOAD_SERVICE);
        if (dm != null) {
            try {
                dm.remove(id);
            } catch (RuntimeException ignored) {
                // Already gone (for example after a system cleanup).
            }
        }
    }

    private static void requireSpace(File dir, long need, String label) throws IOException {
        if (dir == null) {
            throw new IOException(label + "が利用できません。");
        }
        long usable = dir.getUsableSpace();
        if (usable >= 0L && usable < need) {
            throw new IOException(label + "の空き容量が不足しています（約 "
                + ((need + 1024L * 1024L - 1L) / (1024L * 1024L)) + " MiB 必要）。");
        }
    }

    private static void copyAndSync(File source, File dest) throws IOException {
        try (InputStream in = new FileInputStream(source);
             FileOutputStream out = new FileOutputStream(dest)) {
            byte[] buffer = new byte[256 * 1024];
            int count;
            while ((count = in.read(buffer)) != -1) {
                out.write(buffer, 0, count);
            }
            out.flush();
            out.getFD().sync();
        }
    }

    static String sha256(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[256 * 1024];
            int count;
            while ((count = in.read(buffer)) != -1) {
                digest.update(buffer, 0, count);
            }
        }
        char[] hex = "0123456789abcdef".toCharArray();
        byte[] bytes = digest.digest();
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            result.append(hex[(b >> 4) & 0xf]).append(hex[b & 0xf]);
        }
        return result.toString();
    }

    private static void deleteQuietly(File file) {
        if (file != null) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    private static String describe(Exception e) {
        String message = e.getMessage();
        return message == null || message.isEmpty() ? e.getClass().getSimpleName() : message;
    }

    private static String failureReason(int reason) {
        switch (reason) {
            case DownloadManager.ERROR_CANNOT_RESUME:
                return "ダウンロードを再開できませんでした。";
            case DownloadManager.ERROR_DEVICE_NOT_FOUND:
                return "ストレージが見つかりません。";
            case DownloadManager.ERROR_FILE_ALREADY_EXISTS:
                return "保存先に同名ファイルが存在します。";
            case DownloadManager.ERROR_FILE_ERROR:
                return "ファイルの書き込みに失敗しました。";
            case DownloadManager.ERROR_INSUFFICIENT_SPACE:
                return "空き容量が不足しています。";
            case DownloadManager.ERROR_TOO_MANY_REDIRECTS:
                return "リダイレクトが多すぎます。";
            case DownloadManager.ERROR_UNHANDLED_HTTP_CODE:
            case DownloadManager.ERROR_HTTP_DATA_ERROR:
                return "HTTP 通信に失敗しました。";
            case DownloadManager.ERROR_UNKNOWN:
            default:
                return reason >= 400 && reason < 600
                    ? "HTTP " + reason + " エラーでダウンロードに失敗しました。"
                    : "ダウンロードに失敗しました (code " + reason + ")。";
        }
    }

    private static final class DownloadInfo {
        final int status;
        final long downloaded;
        final long total;
        final int reason;

        DownloadInfo(int status, long downloaded, long total, int reason) {
            this.status = status;
            this.downloaded = downloaded;
            this.total = total;
            this.reason = reason;
        }
    }

    private static DownloadInfo query(Context context, long id) {
        DownloadManager dm = (DownloadManager) context.getSystemService(Context.DOWNLOAD_SERVICE);
        if (dm == null) {
            throw new IllegalStateException("DownloadManager が利用できません。");
        }
        Cursor cursor = null;
        try {
            cursor = dm.query(new DownloadManager.Query().setFilterById(id));
            if (cursor == null) {
                throw new IllegalStateException("ダウンロード情報を照会できませんでした。");
            }
            if (!cursor.moveToFirst()) {
                return null;
            }
            int status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
            long downloaded = cursor.getLong(
                cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
            long total = cursor.getLong(
                cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES));
            int reason = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON));
            return new DownloadInfo(status, downloaded, total, reason);
        } finally {
            if (cursor != null) {
                try {
                    cursor.close();
                } catch (RuntimeException ignored) {
                    // The row was already read; a failed close must not turn it into
                    // a transient query failure.
                }
            }
        }
    }

    private static final class Candidate {
        final String tag;
        final String asset;
        final String url;
        final String sha256;
        final long size;
        final boolean prerelease;
        final String licenseUrl;

        Candidate(String tag, String asset, String url, String sha256, long size,
                  boolean prerelease, String licenseUrl) {
            this.tag = tag;
            this.asset = asset;
            this.url = url;
            this.sha256 = sha256;
            this.size = size;
            this.prerelease = prerelease;
            this.licenseUrl = licenseUrl;
        }
    }

    /** Newest stable release with a .p3q and matching .sha256; else newest suitable prerelease. */
    private static Candidate discover() throws Exception {
        JSONArray releases = new JSONArray(getText(API, 4 * 1024 * 1024,
            "application/vnd.github+json"));
        List<ModelCandidateSelector.Release> candidates = new ArrayList<>();
        for (int i = 0; i < releases.length(); i++) {
            JSONObject release = releases.optJSONObject(i);
            if (release == null || release.optBoolean("draft", false)) {
                continue;
            }
            boolean isPrerelease = release.optBoolean("prerelease", false);
            JSONArray assets = release.optJSONArray("assets");
            if (assets == null) {
                continue;
            }
            List<ModelCandidateSelector.Asset> models = modelAssets(assets);
            if (models.isEmpty()) {
                continue;
            }
            candidates.add(new ModelCandidateSelector.Release(
                release.optString("tag_name", ""), isPrerelease, licenseUrl(assets), models));
        }
        if (candidates.isEmpty()) {
            throw new IOException("対応する .p3q モデルと SHA-256 が公開されているリリースが見つかりません。");
        }
        ModelCandidateSelector.Selected selected = ModelCandidateSelector.select(candidates,
            url -> parseChecksum(getText(url, 64 * 1024, "*/*")));
        ModelCandidateSelector.Asset asset = selected.asset;
        return new Candidate(selected.release.tag, asset.name, asset.url, selected.checksum,
            asset.size, selected.release.prerelease, selected.release.licenseUrl);
    }

    /** Every .p3q asset with a same-named HTTPS .sha256 sidecar, in API order. */
    private static List<ModelCandidateSelector.Asset> modelAssets(JSONArray assets) {
        List<ModelCandidateSelector.Asset> models = new ArrayList<>();
        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.optJSONObject(i);
            if (asset == null) {
                continue;
            }
            String name = asset.optString("name", "");
            long size = asset.optLong("size", -1L);
            String modelUrl = asset.optString("browser_download_url", "");
            if (!name.endsWith(".p3q") || size <= 0L || !isHttps(modelUrl)) {
                continue;
            }
            String checksumUrl = "";
            String checksumName = name + ".sha256";
            for (int j = 0; j < assets.length(); j++) {
                JSONObject other = assets.optJSONObject(j);
                if (other != null && checksumName.equals(other.optString("name", ""))) {
                    checksumUrl = other.optString("browser_download_url", "");
                    break;
                }
            }
            if (!isHttps(checksumUrl)) {
                continue;
            }
            models.add(new ModelCandidateSelector.Asset(name, modelUrl, size, checksumUrl));
        }
        return models;
    }

    private static String licenseUrl(JSONArray assets) {
        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.optJSONObject(i);
            if (asset == null) {
                continue;
            }
            String lower = asset.optString("name", "").toLowerCase(Locale.US);
            String url = asset.optString("browser_download_url", "");
            if (lower.contains("license") && isHttps(url)) {
                return url;
            }
        }
        return LICENSE_URL;
    }

    /** Parses the first token of a {@code sha256sum}-style sidecar. */
    static String parseChecksum(String text) throws IOException {
        if (text == null) {
            throw new IOException("SHA-256 が空です。");
        }
        String[] parts = text.trim().split("\\s+");
        if (parts.length == 0 || !SHA256.matcher(parts[0]).matches()) {
            throw new IOException("SHA-256 の形式が不正です。");
        }
        return parts[0].toLowerCase(Locale.US);
    }

    private static String getText(String url, int maxBytes, String accept) throws Exception {
        if (!isHttps(url)) {
            throw new IOException("HTTPS が必要です。");
        }
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) URI.create(url).toURL().openConnection();
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(30000);
            connection.setInstanceFollowRedirects(true);
            connection.setRequestProperty("User-Agent", "hkm-translator/0.1 (Android)");
            connection.setRequestProperty("Accept", accept);
            int code = connection.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                throw new IOException("HTTP " + code + " (" + url + ")");
            }
            try (InputStream in = connection.getInputStream();
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = in.read(buffer)) != -1) {
                    if (out.size() + count > maxBytes) {
                        throw new IOException("応答が大きすぎます。");
                    }
                    out.write(buffer, 0, count);
                }
                return out.toString("UTF-8");
            }
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static boolean isHttps(String url) {
        if (url == null || url.isEmpty()) {
            return false;
        }
        try {
            URI uri = URI.create(url);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
