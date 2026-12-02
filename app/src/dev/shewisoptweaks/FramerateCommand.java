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
            if (Files.exists(stop)) {
                return;
            }

            refresh.setAllowed(power.allowsBoost());
            System.out.println(READY + cadence.apply());
            while (!Files.exists(stop)) {
                Thread.sleep(POWER_CHECK_MS);
                if (!Files.exists(stop)) {
                    refresh.setAllowed(power.allowsBoost());
                }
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

        boolean allowsBoost() throws ReflectiveOperationException {
            return Boolean.TRUE.equals(interactive.invoke(power))
                    && !Boolean.TRUE.equals(powerSave.invoke(power))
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

        void setAllowed(boolean allowed) throws ReflectiveOperationException, IOException {
            if (allowed == active) {
                return;
            }

            var existing = (Bundle) getVote.invoke(screenMode, APP_REQUEST_PRIORITY);
            if (allowed && existing != null) {
                throw new IOException("Another app already has a ColorOS display request at this priority.");
            }
            if (!allowed && existing != null && Float.compare(rate, existing.getFloat("targetRate")) != 0) {
                active = false;
                return;
            }

            if (!Boolean.TRUE.equals(requestRate.invoke(
                    screenMode, APP_REQUEST_PRIORITY, allowed ? 1 : 0, rate, request))) {
                throw new IOException("ColorOS rejected the adaptive display request.");
            }
            active = allowed;
        }

        @Override
        public void close() throws ReflectiveOperationException, IOException {
            setAllowed(false);
        }
    }

    private FramerateCommand() {
    }
}
