package dev.shewisoptweaks;

import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.PersistableBundle;
import android.provider.Settings;
import android.util.Log;

public final class PaletteBootReceiver extends BroadcastReceiver {
    static final int RESTORE_JOB = 1;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            RefreshRateOverlayService.restore(context);
            schedule(context, "boot", false);
        } else if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())) {
            schedule(context, "watch", false);
        }
    }

    static boolean watch(Context context) {
        return schedule(context, "watch", true);
    }

    private static boolean schedule(Context context, String command, boolean onChange) {
        var extras = new PersistableBundle();
        extras.putString("command", command);
        var restore = new JobInfo.Builder(RESTORE_JOB, new ComponentName(context, PaletteRestoreJob.class))
                .setExtras(extras);
        if (onChange) {
            restore.addTriggerContentUri(new JobInfo.TriggerContentUri(
                    Settings.Secure.getUriFor(PaletteCommand.SETTING), 0))
                    .setTriggerContentUpdateDelay(1000)
                    .setTriggerContentMaxDelay(3000);
        }
        var scheduler = context.getSystemService(JobScheduler.class);
        if (scheduler.schedule(restore.build()) == JobScheduler.RESULT_SUCCESS) {
            return true;
        }
        Log.w("AndroidMaterialYou", "Unable to schedule palette restoration");
        return false;
    }
}
