package dev.shewisoptweaks;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Process;
import android.view.Display;
import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;

public final class RefreshModule {
    // Keep the module ID so the root manager can replace older installs at boot
    private static final String ID = "shewi_native_refresh_test";
    private static final int MODULE_VERSION = 13;
    private static final Path ADB_DIR = Path.of("/data/adb");
    private static final Path ACTIVE = ADB_DIR.resolve("modules").resolve(ID);
    private static final Path PENDING = ADB_DIR.resolve("modules_update").resolve(ID);
    private static final File SINK = new File("/dev/null");
    private static final Path RUNTIME = Path.of("/data/local/shewi-op-refresh");
    private static final Path RUN_LOCK = ADB_DIR.resolve("shewi_op_refresh_run.lock");

    static final String RECENTS_VERIFIED = "shewi_op_tweaks_recents_verified";

    enum PatchState {
        OK, PENDING, FAIL
    }

    record PatchStatus(PatchState worker, PatchState mvt, PatchState transitions, PatchState recents) {
    }

    static int supportedRate(Context context) {
        String brand = (Build.BRAND + " " + Build.MANUFACTURER).toLowerCase(Locale.ROOT);
        if (!brand.contains("oneplus") && !brand.contains("oppo")) {
            return 0;
        }

        Display display = context.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
        if (display == null) {
            return 0;
        }

        var active = display.getMode();
        float max = 0f;
        for (var candidate : display.getSupportedModes()) {
            if (candidate.getPhysicalWidth() == active.getPhysicalWidth()
                    && candidate.getPhysicalHeight() == active.getPhysicalHeight()) {
                max = Math.max(max, candidate.getRefreshRate());
            }
        }
        return max > 120.5f ? Math.round(max) : 0;
    }

    static boolean request(Context context, String action, int rate) throws IOException, InterruptedException {
        String output = RootPalette.runCommand(RootPalette.appProcessCommand(context, RefreshModule.class,
                action, context.getApplicationInfo().sourceDir, Integer.toString(rate)));
        return switch (output) {
            case "disabled" -> false;
            case "enabled" -> true;
            default -> throw new IOException("Could not read the refresh module state.");
        };
    }

    public static void main(String[] args) {
        try {
            if (Process.myUid() != 0 || args.length != 3) {
                throw new IOException("Framerate Unlocker requires root access.");
            }
            var manager = RefreshModuleManager.detect();
            try (var file = FileChannel.open(ADB_DIR.resolve(ID + ".lock"),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                    var ignored = file.lock()) {
                switch (args[0]) {
                    case "patches" -> System.out.println(patchStatus());
                    case "status" -> {
                        Path selected = module();
                        if (enabled(selected) && Files.readAllLines(selected.resolve("module.prop"))
                                .contains("versionCode=12") && Integer.parseInt(args[2]) > 120) {
                            enable(manager, Path.of(args[1]), Integer.parseInt(args[2]));
                        } else {
                            System.out.println(enabled(selected) ? "enabled" : "disabled");
                        }
                    }
                    case "enable" -> enable(manager, Path.of(args[1]), Integer.parseInt(args[2]));
                    case "disable" -> {
                        disable();
                        System.out.println("disabled");
                    }
                    default -> throw new IOException("Unknown refresh module action.");
                }
            }
        } catch (Exception failure) {
            System.err.println(failure.getMessage());
            System.exit(1);
        }
    }

    static PatchStatus patchStatus(Context context) throws IOException, InterruptedException {
        String output = RootPalette.runCommand(RootPalette.appProcessCommand(context, RefreshModule.class,
                "patches", context.getApplicationInfo().sourceDir, "0"));
        String[] parts = output.split(" ");
        if (parts.length != 4) {
            throw new IOException("Could not read the active patches.");
        }
        return new PatchStatus(PatchState.valueOf(parts[0]), PatchState.valueOf(parts[1]),
                PatchState.valueOf(parts[2]), PatchState.valueOf(parts[3]));
    }

    private static String patchStatus() throws IOException, InterruptedException {
        Path module = module();
        boolean expected = enabled(module);
        boolean workerRunning = running();
        var result = workerRunning ? readWorkerResult() : null;
        PatchState worker = result != null ? PatchState.OK
                : workerRunning ? PatchState.PENDING : PatchState.FAIL;
        PatchState mvt = result == null ? PatchState.PENDING
                : result.active() ? PatchState.OK : PatchState.FAIL;

        Path status = ACTIVE.resolve("transition-status");
        String transition = Files.isRegularFile(status) ? Files.readString(status).strip() : "";
        PatchState transitions = transition.startsWith("applied:")
                || transition.equals("skipped: app-switch boost is already off") ? PatchState.OK
                        : transition.isEmpty() && expected ? PatchState.PENDING : PatchState.FAIL;
        PatchState recents = worker == PatchState.OK ? recentsStatus() : PatchState.PENDING;
        return worker + " " + mvt + " " + transitions + " " + recents;
    }

    private static PatchState recentsStatus() throws IOException, InterruptedException {
        var probe = new ProcessBuilder("/system/bin/sh", "-c",
                "settings get global boot_count; pidof com.android.launcher; "
                        + "settings --user 0 get secure " + RECENTS_VERIFIED)
                .redirectError(SINK).start();
        try {
            if (probe.waitFor(4, TimeUnit.SECONDS) && probe.exitValue() == 0) {
                String[] lines = new String(probe.getInputStream().readAllBytes(), UTF_8).split("\\R");
                if (lines.length == 3 && lines[0].matches("[0-9]+") && lines[1].matches("[0-9]+")) {
                    String session = lines[0] + ":" + lines[1];
                    if (lines[2].equals(session) || lines[2].equals(session + ":OK")) {
                        return PatchState.OK;
                    }
                    if (lines[2].equals(session + ":FAIL")) {
                        return PatchState.FAIL;
                    }
                }
            }
        } finally {
            probe.destroy();
        }
        return PatchState.PENDING;
    }

    private static boolean present(Path module) throws IOException {
        var properties = module.resolve("module.prop");
        if (!Files.isRegularFile(properties, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        if (!Files.readAllLines(properties).contains("id=" + ID)) {
            throw new IOException("The refresh module has an unexpected ID.");
        }
        return true;
    }

    private static Path module() throws IOException {
        return present(PENDING) ? PENDING : ACTIVE;
    }

    private static boolean current(Path module) throws IOException {
        return present(module)
                && Files.isRegularFile(module.resolve("worker.jar"), LinkOption.NOFOLLOW_LINKS)
                && Files.readAllLines(module.resolve("module.prop")).contains("versionCode=" + MODULE_VERSION);
    }

    private static boolean enabled(Path module) throws IOException {
        return present(module) && Files.isRegularFile(module.resolve("worker.jar"), LinkOption.NOFOLLOW_LINKS)
                && !Files.exists(module.resolve("remove")) && !Files.exists(module.resolve("disable"))
                && !Files.exists(ACTIVE.resolve("remove")) && !Files.exists(ACTIVE.resolve("disable"));
    }

    private static void disable() throws IOException, InterruptedException {
        Path selected = module();
        for (Path module : List.of(PENDING, ACTIVE)) {
            if (present(module)) {
                Files.writeString(module.resolve("remove"), "", StandardOpenOption.CREATE,
                        StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
            }
        }
        stopWorker(selected);
    }

    private static void stopWorker(Path module) throws IOException, InterruptedException {
        if (!present(module) || !Files.isRegularFile(module.resolve("worker.jar"), LinkOption.NOFOLLOW_LINKS)) {
            return;
        }

        var stop = new ProcessBuilder("/system/bin/sh", module.resolve("service.sh").toString(), "stop")
                .redirectErrorStream(true).start();
        try {
            if (!stop.waitFor(30, TimeUnit.SECONDS) || stop.exitValue() != 0) {
                throw new IOException("Could not stop the refresh worker.");
            }
        } finally {
            stop.destroy();
        }
    }

    private static void enable(RefreshModuleManager manager, Path apk, int rate)
            throws IOException, InterruptedException {
        if (rate <= 120) {
            throw new IOException("No supported display mode above 120 Hz was found.");
        }
        Path module = module();
        boolean replacing = !current(module)
                || !Files.readString(module.resolve("rate")).strip().equals(Integer.toString(rate));
        if (replacing) {
            install(manager, apk, rate);
            module = module();
        }
        if (!current(module)) {
            throw new IOException(manager.label() + " could not stage the refresh module.");
        }

        for (Path own : List.of(PENDING, ACTIVE)) {
            if (present(own)) {
                Files.deleteIfExists(own.resolve("remove"));
                Files.deleteIfExists(own.resolve("disable"));
            }
        }

        try {
            if (replacing) {
                stopWorker(module);
            }
            if (!running()) {
                Files.deleteIfExists(RUNTIME.resolve("status"));
                new ProcessBuilder("/system/bin/setsid", "/system/bin/sh", module.resolve("service.sh").toString())
                        .redirectInput(SINK).redirectOutput(SINK).redirectError(SINK).start();
            }
            waitForWorker();
            System.out.println("enabled");
        } catch (IOException failure) {
            disable();
            throw failure;
        }
    }

    private static boolean running() throws IOException, InterruptedException {
        var test = new ProcessBuilder("/system/bin/sh", "-c",
                "exec 9>\"$1\" || exit 2; /system/bin/flock -n 9 9>&9", "sh", RUN_LOCK.toString())
                .redirectOutput(SINK)
                .redirectError(SINK).start();
        try {
            if (!test.waitFor(2, TimeUnit.SECONDS)) {
                throw new IOException("Could not check the refresh worker.");
            }
            int result = test.exitValue();
            if (result > 1) {
                throw new IOException("Could not check the refresh worker.");
            }
            return result == 1;
        } finally {
            test.destroy();
        }
    }

    private static MvtCadence.Result readWorkerResult() throws IOException {
        Path status = RUNTIME.resolve("status");
        if (Files.isRegularFile(status, LinkOption.NOFOLLOW_LINKS)) {
            MvtCadence.Result result = null;
            for (String line : Files.readAllLines(status)) {
                if (line.startsWith(FramerateCommand.ERROR)) {
                    throw new IOException(line.substring(FramerateCommand.ERROR.length()));
                }
                if (line.startsWith(FramerateCommand.READY)) {
                    result = MvtCadence.Result.valueOf(line.substring(FramerateCommand.READY.length()));
                }
            }
            return result;
        }
        return null;
    }

    private static void waitForWorker() throws IOException, InterruptedException {
        long timeout = System.nanoTime() + TimeUnit.SECONDS.toNanos(22);
        while (System.nanoTime() < timeout) {
            if (readWorkerResult() != null && running()) {
                return;
            }
            Thread.sleep(150);
        }
        throw new IOException("The refresh worker did not become ready.");
    }

    private static void install(RefreshModuleManager manager, Path apk, int rate)
            throws IOException, InterruptedException {
        Path archive = Files.createTempFile(ADB_DIR, ID, ".zip");
        try {
            writeModule(archive, apk, rate);
            var installer = new ProcessBuilder(manager.installCommand(archive))
                    .redirectOutput(SINK)
                    .redirectError(SINK).start();
            try {
                if (!installer.waitFor(50, TimeUnit.SECONDS) || installer.exitValue() != 0) {
                    throw new IOException(manager.label() + " could not stage the refresh module.");
                }
            } finally {
                installer.destroy();
            }
        } finally {
            Files.deleteIfExists(archive);
        }
    }

    private static void writeModule(Path archive, Path apk, int rate) throws IOException {
        try (var source = new ZipFile(apk.toFile()); var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            String properties = """
                    id=%s
                    name=Shewi Framerate Unlocker
                    version=v%d
                    versionCode=%d
                    author=Shewi
                    description=Adaptive high refresh rate managed from Shewi's OP Tweaks
                    """.formatted(ID, MODULE_VERSION, MODULE_VERSION);
            add(zip, "module.prop", properties.getBytes(UTF_8));
            add(zip, "post-fs-data.sh", asset(source, "refresh-post-fs-data.sh"));
            add(zip, "refresh-transition.awk", asset(source, "refresh-transition.awk"));
            add(zip, "service.sh", asset(source, "refresh-service.sh"));
            add(zip, "uninstall.sh", asset(source, "refresh-uninstall.sh"));
            add(zip, "skip_mount", new byte[0]);
            add(zip, "rate", (rate + "\n").getBytes(UTF_8));

            var worker = new java.io.ByteArrayOutputStream();
            try (var dex = new ZipOutputStream(worker)) {
                for (var entry : source.stream().filter(entry -> entry.getName().matches("classes\\d*\\.dex"))
                        .toList()) {
                    try (var input = source.getInputStream(entry)) {
                        add(dex, entry.getName(), input.readAllBytes());
                    }
                }
            }
            add(zip, "worker.jar", worker.toByteArray());
        }
    }

    private static byte[] asset(ZipFile apk, String name) throws IOException {
        ZipEntry entry = apk.getEntry("assets/" + name);
        if (entry == null) {
            throw new IOException("The refresh script is missing from the APK.");
        }
        try (var input = apk.getInputStream(entry)) {
            return new String(input.readAllBytes(), UTF_8).replace("\r\n", "\n").getBytes(UTF_8);
        }
    }

    private static void add(ZipOutputStream zip, String name, byte[] contents) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(contents);
        zip.closeEntry();
    }

    private RefreshModule() {
    }
}
