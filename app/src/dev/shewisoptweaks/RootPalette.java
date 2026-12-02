package dev.shewisoptweaks;

import android.content.Context;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

final class RootPalette {
    static String run(Context context, String... args) throws IOException, InterruptedException {
        var paletteArgs = new String[args.length + 1];
        paletteArgs[0] = context.getNoBackupFilesDir().getAbsolutePath();
        System.arraycopy(args, 0, paletteArgs, 1, args.length);
        return runCommand(appProcessCommand(context, PaletteCommand.class, paletteArgs));
    }

    static String appProcessCommand(Context context, Class<?> entryPoint, String... args) {
        var command = new StringBuilder("CLASSPATH=")
                .append(quote(context.getApplicationInfo().sourceDir))
                .append(" /system/bin/app_process /system/bin ")
                .append(entryPoint.getName());

        for (String arg : args) {
            command.append(' ').append(quote(arg));
        }

        return command.toString();
    }

    static java.lang.Process startCommand(String command) throws IOException {
        try {
            return new ProcessBuilder("su", "-c", command).redirectErrorStream(true).start();
        } catch (IOException error) {
            throw new IOException("Root access is required. Install a root manager with su.", error);
        }
    }

    static String runCommand(String command) throws IOException, InterruptedException {
        var root = startCommand(command);
        try {
            if (!root.waitFor(90, TimeUnit.SECONDS)) {
                throw new IOException("The root manager did not respond. Check its Superuser settings.");
            }

            String output = new String(root.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            if (root.exitValue() != 0) {
                if (output.isEmpty() || output.toLowerCase(Locale.ROOT).contains("permission denied")) {
                    throw new IOException("Grant Shewi's OP Tweaks root access in your root manager, then try again.");
                }
                throw new IOException(output);
            }
            return output;
        } finally {
            root.destroy();
        }
    }

    static String quote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    private RootPalette() {
    }
}
