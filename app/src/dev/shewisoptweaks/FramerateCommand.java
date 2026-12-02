package dev.shewisoptweaks;

import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.RemoteException;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;

public final class FramerateCommand {
    static final String READY = "FRAMERATE_READY";
    static final String REQUEST_ACCEPTED = "FRAMERATE_REQUEST_ACCEPTED";
    private static final int SYSTEM_UID = 1000;

    public static void main(String[] args) {
        try {
            if (android.os.Process.myUid() != SYSTEM_UID) {
                throw new IOException("Framerate Unlocker needs root to access the ColorOS display policy.");
            }
            run(Float.parseFloat(args[0]));
        } catch (Exception failure) {
            System.err.println("Framerate Unlocker stopped: " + failure);
            System.exit(1);
        }
    }

    private static void run(float rate) throws Exception {
        try (var refresh = new NativeRefresh(rate);
                var control = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            System.out.println(READY);
            String line;
            while ((line = control.readLine()) != null) {
                refresh.setAllowed("1".equals(line));
            }
        }
        // Exiting also releases the request through the vendor Binder death listener
        System.exit(0);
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
            var getService = Class.forName("android.os.ServiceManager").getMethod("getService", String.class);
            var binder = (IBinder) getService.invoke(null, "oplusscreenmode");
            if (binder == null || !api.getName().equals(binder.getInterfaceDescriptor())) {
                throw new IOException("This firmware does not expose a compatible OPlus display service.");
            }
            var stub = Class.forName(api.getName() + "$Stub");
            screenMode = stub.getMethod("asInterface", IBinder.class).invoke(null, binder);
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
            if (allowed) {
                System.out.println(REQUEST_ACCEPTED);
            }
        }

        @Override
        public void close() throws ReflectiveOperationException, IOException {
            setAllowed(false);
        }
    }

    private FramerateCommand() {
    }
}
