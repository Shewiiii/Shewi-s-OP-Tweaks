package dev.shewisoptweaks;

import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.RemoteException;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;

public final class FramerateCommand {
    static final String READY = "FRAMERATE_READY ";
    static final String ERROR = "FRAMERATE_ERROR ";
    private static final long POWER_CHECK_MS = 1_000;
    private static final int STARTUP_ATTEMPTS = 4;

    public static void main(String[] args) {
        try {
            if (android.os.Process.myUid() != 1000 || args.length != 2) {
                throw new IOException("The Magisk refresh worker must run as the Android system user.");
            }
            run(Float.parseFloat(args[0]), Path.of(args[1]));
        } catch (Exception failure) {
            System.out.println(ERROR + failure);
            System.exit(1);
        }

        // Exiting also releases the request through the vendor Binder death listener
        System.exit(0);
    }

    private static void run(float rate, Path stop) throws Exception {
        var power = new PowerState();
        try (var cadence = new MvtCadence(); var refresh = new NativeRefresh(rate)) {
            Boolean previousPowerSaver = null;
            boolean ready = false;
            int attempts = 0;
            while (!Files.exists(stop)) {
                boolean powerSaver = power.isPowerSaving();
                if (previousPowerSaver == null || powerSaver != previousPowerSaver) {
                    System.out.println(powerSaver ? "FRAMERATE_POWER_SAVE on" : "FRAMERATE_POWER_SAVE off");
                    previousPowerSaver = powerSaver;
                }

                boolean accepted = refresh.setAllowed(!powerSaver && power.allowsBoost());
                if (!ready) {
                    if (accepted) {
                        System.out.println(READY + cadence.apply());
                        ready = true;
                    } else if (++attempts == STARTUP_ATTEMPTS) {
                        throw new IOException("ColorOS did not accept the adaptive display request.");
                    }
                }
                Thread.sleep(POWER_CHECK_MS);
            }
        }
    }

    private static Object service(String name, Class<?> api) throws ReflectiveOperationException, IOException,
            RemoteException {
        var getService = Class.forName("android.os.ServiceManager").getMethod("getService", String.class);
        var binder = (IBinder) getService.invoke(null, name);
        if (binder == null || !api.getName().equals(binder.getInterfaceDescriptor())) {
            throw new IOException("This firmware does not expose a compatible " + name + " service.");
        }

        return Class.forName(api.getName() + "$Stub").getMethod("asInterface", IBinder.class)
                .invoke(null, binder);
    }

    private static final class PowerState {
        private final Object power;
        private final Object thermal;
        private final Method interactive;
        private final Method powerSave;
        private final Method thermalStatus;

        PowerState() throws ReflectiveOperationException, IOException, RemoteException {
            var powerApi = Class.forName("android.os.IPowerManager");
            power = service("power", powerApi);
            interactive = powerApi.getMethod("isInteractive");
            powerSave = powerApi.getMethod("isPowerSaveMode");

            var thermalApi = Class.forName("android.os.IThermalService");
            thermal = service("thermalservice", thermalApi);
            thermalStatus = thermalApi.getMethod("getCurrentThermalStatus");
        }

        boolean isPowerSaving() throws ReflectiveOperationException {
            return Boolean.TRUE.equals(powerSave.invoke(power));
        }

        boolean allowsBoost() throws ReflectiveOperationException {
            return Boolean.TRUE.equals(interactive.invoke(power))
                    && (int) thermalStatus.invoke(thermal) < PowerManager.THERMAL_STATUS_CRITICAL;
        }
    }

    private static final class NativeRefresh implements AutoCloseable {
        // Use the ordinary app request priority so stock thermal and display protections still take precedence
        private static final int APP_REQUEST_PRIORITY = 10;

        private final float rate;
        private final Object screenMode;
        private final Method getVote;
        private final Method requestRate;
        private final Bundle request = new Bundle();
        private boolean active;

        NativeRefresh(float rate) throws ReflectiveOperationException, IOException, RemoteException {
            this.rate = rate;
            var api = Class.forName("com.oplus.screenmode.IOplusScreenMode");
            screenMode = service("oplusscreenmode", api);
            getVote = api.getMethod("getVoteInfo", int.class);
            requestRate = api.getMethod("requestRefreshRateCommon", int.class, int.class, float.class, Bundle.class);
            request.putBinder("deathBinder", new Binder());
        }

        boolean setAllowed(boolean allowed) throws ReflectiveOperationException {
            if (!allowed && !active) {
                return true;
            }

            var existing = (Bundle) getVote.invoke(screenMode, APP_REQUEST_PRIORITY);
            // ColorOS can clear the vote during screen-off or reject a repeat release
            active &= matches(existing);
            if (allowed == active) {
                return true;
            }
            if (allowed && existing != null) {
                return false;
            }

            // Mode selection can fail while the display powers down even if the request changed
            requestRate.invoke(screenMode, APP_REQUEST_PRIORITY, allowed ? 1 : 0, rate, request);
            active = matches((Bundle) getVote.invoke(screenMode, APP_REQUEST_PRIORITY));
            return allowed == active;
        }

        private boolean matches(Bundle vote) {
            return vote != null && Float.compare(rate, vote.getFloat("targetRate")) == 0;
        }

        @Override
        public void close() throws ReflectiveOperationException {
            setAllowed(false);
        }
    }

    private FramerateCommand() {
    }
}
