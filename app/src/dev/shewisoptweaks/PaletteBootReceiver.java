package dev.shewisoptweaks;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

public final class PaletteBootReceiver extends BroadcastReceiver {
    static final int RESTORE_JOB = 1;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            return;
        }

        FramerateService.restore(context);
        RefreshRateOverlayService.restore(context);

        var restore = new JobInfo.Builder(RESTORE_JOB, new ComponentName(context, PaletteRestoreJob.class))
                .build();
        var scheduler = context.getSystemService(JobScheduler.class);
        if (scheduler.schedule(restore) != JobScheduler.RESULT_SUCCESS) {
            Log.w("AndroidMaterialYou", "Unable to schedule boot palette restoration");
        }
    }
}
