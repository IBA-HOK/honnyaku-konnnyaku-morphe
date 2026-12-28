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
 *
 * <p>The component can inherit direct-boot awareness from the host IME. It must
 * therefore avoid credential-encrypted prefs until the user has unlocked the
 * device; the job service checks again before touching storage.
 */
public final class ModelDownloadReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null
            || !DownloadManager.ACTION_DOWNLOAD_COMPLETE.equals(intent.getAction())) {
            return;
        }
        if (!Models.isUserUnlocked(context)) {
            // Do not read the download id from locked storage. The job service
            // re-arms itself and verifies the transfer once storage is available.
            ModelInstallJobService.schedule(context, 0L);
            return;
        }
        long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L);
        if (!Models.isCurrentDownload(context, id)) {
            return;
        }
        ModelInstallJobService.schedule(context, 0L);
    }
}
