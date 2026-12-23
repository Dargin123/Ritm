package app.ritm.mobile;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;

import java.io.IOException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class SyncJob extends JobService {
    private static final int JOB_ID = 1001;
    private AtomicBoolean activeJob;

    static void schedule(Context context) {
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        ComponentName service = new ComponentName(context, SyncJob.class);
        for (JobInfo job : scheduler.getAllPendingJobs()) {
            if (job.getService().equals(service) && job.getId() != JOB_ID) scheduler.cancel(job.getId());
        }
        if (new ScheduleStore(context).group().isEmpty()) {
            scheduler.cancel(JOB_ID);
            return;
        }
        if (scheduler.getPendingJob(JOB_ID) != null) return;
        scheduler.schedule(new JobInfo.Builder(JOB_ID, service)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(TimeUnit.HOURS.toMillis(3)).setPersisted(true).build());
    }

    @Override public boolean onStartJob(JobParameters parameters) {
        AtomicBoolean stopped = new AtomicBoolean();
        activeJob = stopped;
        new Thread(() -> {
            boolean retry = false;
            try {
                new ScheduleStore(this).sync();
            } catch (IOException error) {
                retry = true;
            }
            if (!stopped.get()) {
                if (!retry) ScheduleReceiver.refresh(this);
                jobFinished(parameters, retry);
            }
        }, "ritm-background-sync").start();
        return true;
    }

    @Override public boolean onStopJob(JobParameters parameters) {
        if (activeJob != null) activeJob.set(true);
        return true;
    }
}
