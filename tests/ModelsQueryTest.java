package jp.hkm.translator;

import android.app.DownloadManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

public class ModelsQueryTest {
    private static final String STAGING_NAME = "microplamo-model-download.p3q";

    public static void main(String[] args) throws Exception {
        transientQueryErrorsKeepTheDownloadPending();
        missingDownloadRowsStillFailAndCleanUp();
        completedDownloadsStillInstall();
        System.out.println("Model query tests passed");
    }

    private static void transientQueryErrorsKeepTheDownloadPending() throws Exception {
        File root = Files.createTempDirectory("hkm-model-query-").toFile();
        try {
            FakeContext context = new FakeContext(root);
            context.dm = new FakeDownloadManager();
            context.dm.throwOnQuery = true;
            context.prefs.values.put("phase", "downloading");
            context.prefs.values.put("download_id", 42L);
            File staging = new File(context.externalDir, STAGING_NAME);
            Files.write(staging.toPath(), new byte[]{1, 2, 3});

            assert Models.handlePending(context) : "transient error must keep polling";
            assert "downloading".equals(context.prefs.getString("phase", ""));
            assert context.prefs.getLong("download_id", 0L) == 42L;
            assert context.prefs.getString("error", null) == null;
            assert context.dm.removed.isEmpty() : "transient error must not remove download";
            assert staging.isFile() : "transient error must keep staged bytes";
            Models.Status status = Models.status(context);
            assert status.state == Models.State.DOWNLOADING : status.state;
            assert status.error == null;

            context.dm.throwOnQuery = false;
            context.dm.returnNullCursor = true;
            assert Models.handlePending(context) : "null cursor is also transient";
            assert "downloading".equals(context.prefs.getString("phase", ""));
            assert context.dm.removed.isEmpty();
            assert staging.isFile();
        } finally {
            deleteTree(root);
        }
    }

    private static void missingDownloadRowsStillFailAndCleanUp() throws Exception {
        File root = Files.createTempDirectory("hkm-model-missing-").toFile();
        try {
            FakeContext context = new FakeContext(root);
            context.dm = new FakeDownloadManager();
            context.dm.hasRow = false;
            context.prefs.values.put("phase", "downloading");
            context.prefs.values.put("download_id", 42L);
            File staging = new File(context.externalDir, STAGING_NAME);
            Files.write(staging.toPath(), new byte[]{1, 2, 3});

            assert !Models.handlePending(context) : "missing row must stop polling";
            assert "failed".equals(context.prefs.getString("phase", ""));
            assert context.prefs.getLong("download_id", 0L) == 0L;
            assert context.prefs.getString("error", null) != null;
            assert context.dm.removed.contains(42L);
            assert !staging.isFile();
        } finally {
            deleteTree(root);
        }
    }

    private static void completedDownloadsStillInstall() throws Exception {
        File root = Files.createTempDirectory("hkm-model-complete-").toFile();
        try {
            FakeContext context = new FakeContext(root);
            context.dm = new FakeDownloadManager();
            context.dm.status = DownloadManager.STATUS_SUCCESSFUL;
            File staging = new File(context.externalDir, STAGING_NAME);
            Files.write(staging.toPath(), "verified model bytes".getBytes("UTF-8"));
            String sha = Models.sha256(staging);
            context.prefs.values.put("phase", "downloading");
            context.prefs.values.put("download_id", 7L);
            context.prefs.values.put("sha256", sha);
            context.prefs.values.put("size", staging.length());
            context.prefs.values.put("tag", "v1");
            context.prefs.values.put("asset", "model.p3q");

            assert !Models.handlePending(context);
            File installed = Models.installed(context);
            assert installed.isFile();
            assert sha.equals(Models.sha256(installed));
            assert "idle".equals(context.prefs.getString("phase", ""));
            assert context.prefs.getLong("download_id", 0L) == 0L;
            assert sha.equals(context.prefs.getString("installed_sha", ""));
            assert context.dm.removed.contains(7L);
            assert !staging.isFile();

            // A failed update must not take an already verified model with it.
            Files.writeString(staging.toPath(), "damaged replacement");
            context.prefs.values.put("phase", "downloading");
            context.prefs.values.put("download_id", 8L);
            context.prefs.values.put("sha256", sha);
            context.prefs.values.put("size", staging.length());
            assert !Models.deleteInstalled(context) : "refuse deletion during an update";
            assert !Models.handlePending(context);
            assert sha.equals(Models.sha256(installed));
            assert Models.deleteInstalled(context);
            assert !installed.exists();
            assert context.prefs.getString("installed_sha", null) == null;
        } finally {
            deleteTree(root);
        }
    }

    private static void deleteTree(File root) throws IOException {
        try (Stream<java.nio.file.Path> tree = Files.walk(root.toPath())) {
            for (java.nio.file.Path path : tree.sorted(Comparator.reverseOrder())
                .toArray(java.nio.file.Path[]::new)) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static final class FakeContext extends Context {
        final Prefs prefs = new Prefs();
        final File filesDir;
        final File externalDir;
        FakeDownloadManager dm;

        FakeContext(File root) {
            filesDir = new File(root, "files");
            externalDir = new File(root, "external");
            assert filesDir.mkdirs() && externalDir.mkdirs();
        }

        @Override
        public Context getApplicationContext() {
            return this;
        }

        @Override
        public SharedPreferences getSharedPreferences(String name, int mode) {
            return prefs;
        }

        @Override
        public File getFilesDir() {
            return filesDir;
        }

        @Override
        public File getExternalFilesDir(String type) {
            return externalDir;
        }

        @Override
        public Object getSystemService(String name) {
            return DOWNLOAD_SERVICE.equals(name) ? dm : null;
        }

        @Override
        public <T> T getSystemService(Class<T> serviceClass) {
            return null;
        }
    }

    private static final class Prefs implements SharedPreferences {
        final Map<String, Object> values = new HashMap<>();

        @Override
        public String getString(String key, String defValue) {
            Object value = values.get(key);
            return value instanceof String ? (String) value : defValue;
        }

        @Override
        public boolean getBoolean(String key, boolean defValue) {
            Object value = values.get(key);
            return value instanceof Boolean ? (Boolean) value : defValue;
        }

        @Override
        public long getLong(String key, long defValue) {
            Object value = values.get(key);
            return value instanceof Long ? (Long) value : defValue;
        }

        @Override
        public Editor edit() {
            return new Editor() {
                @Override
                public Editor putString(String key, String value) {
                    values.put(key, value);
                    return this;
                }

                @Override
                public Editor putLong(String key, long value) {
                    values.put(key, value);
                    return this;
                }

                @Override
                public Editor putBoolean(String key, boolean value) {
                    values.put(key, value);
                    return this;
                }

                @Override
                public Editor remove(String key) {
                    values.remove(key);
                    return this;
                }

                @Override
                public void apply() {}

                @Override
                public boolean commit() {
                    return true;
                }
            };
        }
    }

    private static final class FakeDownloadManager extends DownloadManager {
        boolean throwOnQuery;
        boolean returnNullCursor;
        boolean hasRow = true;
        int status = 2;
        long downloaded = 0L;
        long total = 0L;
        int reason = 0;
        final List<Long> removed = new ArrayList<>();

        @Override
        public Cursor query(Query query) {
            if (throwOnQuery) {
                throw new IllegalStateException("DownloadManager is temporarily unavailable");
            }
            if (returnNullCursor) {
                return null;
            }
            return new FakeCursor(hasRow, status, downloaded, total, reason);
        }

        @Override
        public void remove(long id) {
            removed.add(id);
        }
    }

    private static final class FakeCursor implements Cursor {
        final boolean hasRow;
        final int status;
        final long downloaded;
        final long total;
        final int reason;

        FakeCursor(boolean hasRow, int status, long downloaded, long total, int reason) {
            this.hasRow = hasRow;
            this.status = status;
            this.downloaded = downloaded;
            this.total = total;
            this.reason = reason;
        }

        @Override
        public boolean moveToFirst() {
            return hasRow;
        }

        @Override
        public int getColumnIndexOrThrow(String columnName) {
            switch (columnName) {
                case DownloadManager.COLUMN_STATUS:
                    return 0;
                case DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR:
                    return 1;
                case DownloadManager.COLUMN_TOTAL_SIZE_BYTES:
                    return 2;
                case DownloadManager.COLUMN_REASON:
                    return 3;
                default:
                    throw new IllegalArgumentException(columnName);
            }
        }

        @Override
        public int getInt(int columnIndex) {
            if (columnIndex == 0) {
                return status;
            }
            if (columnIndex == 3) {
                return reason;
            }
            throw new IllegalArgumentException("column " + columnIndex);
        }

        @Override
        public long getLong(int columnIndex) {
            if (columnIndex == 1) {
                return downloaded;
            }
            if (columnIndex == 2) {
                return total;
            }
            throw new IllegalArgumentException("column " + columnIndex);
        }

        @Override
        public void close() {}
    }
}
