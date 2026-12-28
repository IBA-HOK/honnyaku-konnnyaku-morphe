package jp.hkm.translator;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;

/**
 * Verifies and atomically installs the completed model download even when the
 * activity is gone. If the transfer is still running the job re-arms itself; the
 * completion receiver normally wakes it immediately when DownloadManager finishes.
 *
 * <p>Storage is credential-encrypted, so a job that runs during direct boot only
 * polls until the user has unlocked the device. It never reads prefs or files
 * before that point.
 */
public final class ModelInstallJobService extends JobService {
    private static final int JOB_ID = 0x484B4D31; // "HK M1"
    private static final long POLL_MS = 60_000L;

    static void schedule(Context context, long delayMs) {
        JobScheduler scheduler =
            (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (scheduler == null) {
            return;
        }
        JobInfo.Builder builder = new JobInfo.Builder(JOB_ID,
            new ComponentName(context, ModelInstallJobService.class))
            .setMinimumLatency(delayMs);
        try {
            scheduler.schedule(builder.build());
        } catch (RuntimeException ignored) {
            // The receiver will try again; the maximum job count is very unlikely here.
        }
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        new Thread(() -> {
            boolean keepPolling;
            try {
                keepPolling = !Models.isUserUnlocked(this) || Models.handlePending(this);
            } finally {
                jobFinished(params, false);
            }
            if (keepPolling) {
                schedule(this, POLL_MS);
            }
        }, "hkm-model-install").start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        // Models.isPending reads credential-encrypted prefs. While locked, ask
        // the scheduler to retry instead of risking that read.
        return !Models.isUserUnlocked(this) || Models.isPending(this);
    }
}
