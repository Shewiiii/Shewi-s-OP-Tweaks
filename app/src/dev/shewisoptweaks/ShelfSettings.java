package dev.shewisoptweaks;

import android.content.ContentResolver;
import android.provider.Settings;
import java.io.IOException;

final class ShelfSettings {
    private static final String TYPE = "assistant_screen_type";
    private static final String LEFT_ENABLED = "assistant_screen_type_left_enable";
    private static final String SETTINGS = "/system/bin/settings --user current ";

    enum Mode {
        DISABLED("0", "0"),
        SHELF("1", "1"),
        DISCOVER("2", "1");

        private final Values values;

        Mode(String type, String leftEnabled) {
            values = new Values(type, leftEnabled);
        }
    }

    static Mode currentMode(ContentResolver resolver) {
        Values current = read(resolver);
        if ("0".equals(current.type()) || "0".equals(current.leftEnabled())) {
            return Mode.DISABLED;
        }
        return "1".equals(current.type()) ? Mode.SHELF : Mode.DISCOVER;
    }

    static synchronized void apply(ContentResolver resolver, Mode mode)
            throws IOException, InterruptedException {
        Values previous = read(resolver);
        if (previous.equals(mode.values)) {
            return;
        }

        try {
            write(mode.values);
            if (!mode.values.equals(read(resolver))) {
                throw new IOException("Could not save the launcher feed settings.");
            }
        } catch (IOException | InterruptedException failure) {
            if (!previous.equals(read(resolver))) {
                try {
                    write(previous);
                } catch (IOException | InterruptedException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
            }
            throw failure;
        }
    }

    private static Values read(ContentResolver resolver) {
        return new Values(
                Settings.Secure.getString(resolver, TYPE),
                Settings.Secure.getString(resolver, LEFT_ENABLED));
    }

    private static void write(Values values) throws IOException, InterruptedException {
        RootPalette.runCommand(command(TYPE, values.type()) + " && "
                + command(LEFT_ENABLED, values.leftEnabled()));
    }

    private static String command(String key, String value) {
        return value == null
                ? SETTINGS + "delete secure " + key
                : SETTINGS + "put secure " + key + " " + RootPalette.quote(value);
    }

    private record Values(String type, String leftEnabled) {
    }

    private ShelfSettings() {
    }
}
