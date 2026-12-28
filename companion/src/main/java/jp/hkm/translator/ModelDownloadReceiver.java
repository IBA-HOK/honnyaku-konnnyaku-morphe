package jp.hkm.translator;

import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Manifest receiver for {@link DownloadManager#ACTION_DOWNLOAD_COMPLETE}. The
 * broadcast is package-targeted and wakes this app even when the UI is closed.
 * Work is handed to a job service because verifying a ~480 MiB file can exceed
 * the broadcast receiver timeout.
 */
public final class ModelDownloadReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null
            || !DownloadManager.ACTION_DOWNLOAD_COMPLETE.equals(intent.getAction())) {
            return;
        }
        long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L);
        if (!Models.isCurrentDownload(context, id)) {
            return;
        }
        ModelInstallJobService.schedule(context, 0L);
    }
}
