package dev.shewisoptweaks;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.io.IOException;

public final class PaletteRestoreJob extends JobService {
    private final Handler main = new Handler(Looper.getMainLooper());
    private Thread worker;

    @Override
    public boolean onStartJob(JobParameters params) {
        worker = new Thread(() -> restore(params), "palette-boot-restore");
        worker.start();
        return true;
    }

    private void restore(JobParameters params) {
        Thread current = Thread.currentThread();
        boolean watching = false;
        boolean retry = false;
        try {
            String command = params.getExtras().getString("command", "boot");
            watching = RootPalette.run(this, command).equals("watch");
        } catch (InterruptedException stopped) {
            current.interrupt();
        } catch (IOException error) {
            Log.w("AndroidMaterialYou", "Unable to restore the saved palette", error);
            retry = true;
        } finally {
            boolean observe = watching;
            boolean again = retry;
            main.post(() -> {
                if (worker == current) {
                    worker = null;
                    // Replacing the content job carries over changes observed while it was running
                    if (!observe || !PaletteBootReceiver.watch(this)) {
                        jobFinished(params, again);
                    }
                }
            });
        }
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        if (worker != null) {
            worker.interrupt();
            worker = null;
        }
        return true;
    }
}
