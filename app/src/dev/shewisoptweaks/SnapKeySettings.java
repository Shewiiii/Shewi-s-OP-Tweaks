package dev.shewisoptweaks;

import android.content.ComponentName;
import android.content.Context;
import android.provider.Settings;

import java.io.IOException;

final class SnapKeySettings {
    private static final String KEY = "shewi_op_tweaks_snap_key";
    static final Action NONE = new Action(Type.NONE, null);
    private static final Config DEFAULT = new Config(false, NONE, NONE);

    enum Type {
        NONE("No action"),
        FLASHLIGHT("Toggle flashlight"),
        PLAY_PAUSE("Play or pause"),
        NEXT_TRACK("Next track"),
        PREVIOUS_TRACK("Previous track"),
        CIRCLE_TO_SEARCH("Circle to Search"),
        DIGITAL_ASSISTANT("Digital assistant"),
        SCREENSHOT("Take a screenshot"),
        APP("Open an app");

        final String label;

        Type(String label) {
            this.label = label;
        }
    }

    record Action(Type type, ComponentName component) {
        String encode() {
            return component == null ? type.name() : type.name() + ":" + component.flattenToShortString();
        }

        static Action decode(String value) {
            String[] parts = value.split(":", 2);
            Type type = Type.valueOf(parts[0]);
            ComponentName component = parts.length == 2 ? ComponentName.unflattenFromString(parts[1]) : null;
            if (type == Type.APP ? component == null : parts.length != 1) {
                throw new IllegalArgumentException("Invalid Snap Key action");
            }
            return new Action(type, component);
        }
    }

    record Config(boolean enabled, Action single, Action doublePress) {
        String encode() {
            return (enabled ? "1" : "0") + "|" + single.encode() + "|" + doublePress.encode();
        }
    }

    static Config read(Context context) {
        String value = Settings.Secure.getString(context.getContentResolver(), KEY);
        if (value != null) {
            String[] parts = value.split("\\|", -1);
            if (parts.length == 3 && ("0".equals(parts[0]) || "1".equals(parts[0]))) {
                try {
                    return new Config("1".equals(parts[0]), Action.decode(parts[1]), Action.decode(parts[2]));
                } catch (IllegalArgumentException ignored) {
                    return DEFAULT;
                }
            }
        }
        return DEFAULT;
    }

    static void write(Context context, Config config) throws IOException, InterruptedException {
        RootPalette.runCommand("/system/bin/settings --user current put secure " + KEY + " "
                + RootPalette.quote(config.encode()));
        if (!config.equals(read(context))) {
            throw new IOException("Could not save the Snap Key actions.");
        }
    }

    private SnapKeySettings() {
    }
}
