package android.app;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;

public class DownloadManager {
    public static final String COLUMN_BYTES_DOWNLOADED_SO_FAR =
        "bytes_so_far";
    public static final String COLUMN_TOTAL_SIZE_BYTES = "total_size";
    public static final String COLUMN_STATUS = "status";
    public static final String COLUMN_REASON = "reason";

    public static final int STATUS_SUCCESSFUL = 8;
    public static final int STATUS_FAILED = 16;
    public static final int ERROR_UNKNOWN = 1000;
    public static final int ERROR_FILE_ERROR = 1001;
    public static final int ERROR_UNHANDLED_HTTP_CODE = 1002;
    public static final int ERROR_HTTP_DATA_ERROR = 1004;
    public static final int ERROR_TOO_MANY_REDIRECTS = 1005;
    public static final int ERROR_INSUFFICIENT_SPACE = 1006;
    public static final int ERROR_DEVICE_NOT_FOUND = 1007;
    public static final int ERROR_CANNOT_RESUME = 1008;
    public static final int ERROR_FILE_ALREADY_EXISTS = 1009;

    public long enqueue(Request request) {
        throw new UnsupportedOperationException("test stub");
    }

    public void remove(long id) {
        throw new UnsupportedOperationException("test stub");
    }

    public Cursor query(Query query) {
        throw new UnsupportedOperationException("test stub");
    }

    public static class Request {
        public static final int VISIBILITY_VISIBLE_NOTIFY_COMPLETED = 1;
        public static final int NETWORK_MOBILE = 1;
        public static final int NETWORK_WIFI = 2;

        public Request(Uri uri) {}

        public Request setTitle(CharSequence title) {
            return this;
        }

        public Request setDescription(CharSequence description) {
            return this;
        }

        public Request setMimeType(String mimeType) {
            return this;
        }

        public Request setNotificationVisibility(int visibility) {
            return this;
        }

        public Request setAllowedOverMetered(boolean allow) {
            return this;
        }

        public Request setAllowedOverRoaming(boolean allow) {
            return this;
        }

        public Request setAllowedNetworkTypes(int allowedNetworkTypes) {
            return this;
        }

        public Request setDestinationInExternalFilesDir(
            Context context, String dirType, String subPath) {
            return this;
        }
    }

    public static class Query {
        public Query setFilterById(long... ids) {
            return this;
        }
    }
}
