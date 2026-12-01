package dev.shewisoptweaks;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

final class PaletteColors {
    static final int[] DEFAULTS = { 0xff1b6c8b, 0xff566575, 0xff00736d };

    // Match the chroma of the phone's muted wallpaper palette
    private static final double[] CHROMA_LIMITS = { 0.055, 0.030, 0.045 };

    private static final String[] FAMILIES = { "primary", "secondary", "tertiary" };
    private static final int[] SHADES = { 0, 10, 50, 100, 200, 300, 400, 500, 600, 700, 800, 900, 1000 };
    private static final int HUE_STEP = 10;
    private static final int HUE_COUNT = 360 / HUE_STEP;

    private record Lab(double lightness, double a, double b) {
        double hue() {
            return (Math.toDegrees(Math.atan2(b, a)) + 360) % 360;
        }

        double chroma() {
            return Math.hypot(a, b);
        }

        Lab muted(int family) {
            double chroma = chroma();
            double limit = CHROMA_LIMITS[family];
            if (chroma <= limit) {
                return this;
            }

            double scale = limit / chroma;
            return new Lab(lightness, a * scale, b * scale);
        }
    }

    private static final class HueGroup {
        double area;
        double a;
        double b;

        void add(double weight, double a, double b) {
            area += weight;
            this.a += a * weight;
            this.b += b * weight;
        }

        void add(HueGroup neighbor, double factor) {
            if (neighbor.area > 0) {
                add(neighbor.area * factor, neighbor.a / neighbor.area, neighbor.b / neighbor.area);
            }
        }

        Lab average() {
            return new Lab(0, a / area, b / area);
        }
    }

    static int parse(String value) {
        String hex = value.trim().replaceFirst("^#", "");
        if (!hex.matches("(?i)[0-9a-f]{6}")) {
            throw new IllegalArgumentException("Enter a six-digit hex color");
        }
        return 0xff000000 | Integer.parseInt(hex, 16);
    }

    static String hex(int color) {
        return String.format(Locale.ROOT, "#%06X", color & 0x00ffffff);
    }

    static String argb(int color) {
        return String.format(Locale.ROOT, "%08X", color);
    }

    static int[] fromPixels(int[] pixels) {
        // Match the desktop generator by ranking neighboring hue bins by area
        var groups = new HueGroup[HUE_COUNT];
        for (int i = 0; i < groups.length; i++) {
            groups[i] = new HueGroup();
        }

        boolean visible = false;
        for (int pixel : pixels) {
            int alpha = pixel >>> 24;
            if (alpha == 0) {
                continue;
            }

            visible = true;
            Lab color = lab(pixel);
            if (color.lightness < 0.12 || color.lightness > 0.98 || color.chroma() < 0.025) {
                continue;
            }

            int bin = (int) Math.round(color.hue() / HUE_STEP) % HUE_COUNT;
            groups[bin].add(alpha / 255.0, color.a, color.b);
        }

        if (!visible) {
            throw new IllegalArgumentException("This image is fully transparent.");
        }

        HueGroup main = new HueGroup();
        for (int i = 0; i < HUE_COUNT; i++) {
            HueGroup center = new HueGroup();
            center.add(groups[i], 1);
            center.add(groups[(i + HUE_COUNT - 1) % HUE_COUNT], 0.5);
            center.add(groups[(i + 1) % HUE_COUNT], 0.5);
            if (center.area > main.area) {
                main = center;
            }
        }

        if (main.area == 0) {
            int gray = tone(0xff808080, 50);
            return new int[] { gray, gray, gray };
        }

        Lab primary = main.average();
        Lab secondary = related(groups, main.area, -24, primary.hue());
        Lab tertiary = related(groups, main.area, 28, primary.hue(), secondary.hue());
        return new int[] {
                tone(primary.muted(0), 50),
                tone(secondary.muted(1), 50),
                tone(tertiary.muted(2), 50),
        };
    }

    private static Lab related(HueGroup[] groups, double area, double fallback, double... used) {
        double bestArea = 0;
        double angle = Math.toRadians(used[0] + fallback);
        Lab best = new Lab(0, 0.085 * Math.cos(angle), 0.085 * Math.sin(angle));

        for (HueGroup candidate : groups) {
            if (candidate.area < area * 0.08 || candidate.area <= bestArea) {
                continue;
            }

            Lab color = candidate.average();
            if (distance(color.hue(), used[0]) > 65) {
                continue;
            }

            boolean distinct = true;
            for (double hue : used) {
                distinct &= distance(color.hue(), hue) >= 13;
            }
            if (distinct) {
                best = color;
                bestArea = candidate.area;
            }
        }
        return best;
    }

    private static double distance(double first, double second) {
        return Math.abs((first - second + 540) % 360 - 180);
    }

    static Map<String, Integer> accents(int[] seeds) {
        var colors = new LinkedHashMap<String, Integer>();
        Lab primary = lab(seeds[0]).muted(0);
        for (int i = 0; i < FAMILIES.length; i++) {
            Lab seed = i == 0 ? primary : lab(seeds[i]).muted(i);
            String family = FAMILIES[i];

            // Use perceptual L* tones like Android's shade families
            for (int shade : SHADES) {
                colors.put("system_accent" + (i + 1) + "_" + shade, tone(seed, 100 - shade / 10.0));
            }

            role(colors, seed, family, 40, 80);
            role(colors, seed, "on_" + family, 100, 20);
            role(colors, seed, family + "_container", 90, 30);
            role(colors, seed, "on_" + family + "_container", 10, 90);
            role(colors, seed, "palette_key_color_" + family, 50, 50);

            colors.put("system_" + family + "_fixed", tone(seed, 90));
            colors.put("system_" + family + "_fixed_dim", tone(seed, 80));
            colors.put("system_on_" + family + "_fixed", tone(seed, 10));
            colors.put("system_on_" + family + "_fixed_variant", tone(seed, 30));
        }

        // Android supplies its neutral ramps and background and surface roles
        role(colors, primary, "inverse_primary", 80, 40);
        role(colors, primary, "surface_tint", 40, 80);
        role(colors, primary, "control_activated", 90, 30);
        return colors;
    }

    private static void role(Map<String, Integer> colors, Lab seed, String role, int light, int dark) {
        colors.put("system_" + role + "_light", tone(seed, light));
        colors.put("system_" + role + "_dark", tone(seed, dark));
    }

    static int tone(int seed, double tone) {
        return tone(lab(seed), tone);
    }

    private static int tone(Lab color, double tone) {
        return tone(color.hue(), color.chroma(), tone);
    }

    private static int tone(double hue, double chroma, double tone) {
        if (tone == 0) {
            return 0xff000000;
        }
        if (tone == 100) {
            return 0xffffffff;
        }

        double targetY = tone > 8 ? Math.pow((tone + 16) / 116, 3) : tone / 903.296296;
        double angle = Math.toRadians(hue);
        double a = Math.cos(angle);
        double b = Math.sin(angle);
        double lowLight = 0;
        double highLight = 1;
        double[] rgb = { targetY, targetY, targetY };

        for (int i = 0; i < 17; i++) {
            double lightness = (lowLight + highLight) / 2;
            rgb = inGamut(lightness, a, b, chroma);
            double y = 0.2126 * rgb[0] + 0.7152 * rgb[1] + 0.0722 * rgb[2];
            if (y < targetY) {
                lowLight = lightness;
            } else {
                highLight = lightness;
            }
        }

        return 0xff000000 | (encoded(rgb[0]) << 16) | (encoded(rgb[1]) << 8) | encoded(rgb[2]);
    }

    private static double[] inGamut(double lightness, double a, double b, double chroma) {
        double[] full = linearRgb(lightness, a * chroma, b * chroma);
        if (inGamut(full)) {
            return full;
        }

        double low = 0;
        double high = chroma;
        double[] rgb = linearRgb(lightness, 0, 0);
        for (int i = 0; i < 14; i++) {
            double candidate = (low + high) / 2;
            double[] trial = linearRgb(lightness, a * candidate, b * candidate);
            if (inGamut(trial)) {
                low = candidate;
                rgb = trial;
            } else {
                high = candidate;
            }
        }
        return rgb;
    }

    private static boolean inGamut(double[] rgb) {
        return rgb[0] >= 0 && rgb[0] <= 1 && rgb[1] >= 0 && rgb[1] <= 1
                && rgb[2] >= 0 && rgb[2] <= 1;
    }

    private static Lab lab(int rgb) {
        // OKLab conversion from https://bottosson.github.io/posts/oklab/
        double r = linear(rgb >>> 16);
        double g = linear(rgb >>> 8);
        double b = linear(rgb);
        double l = Math.cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b);
        double m = Math.cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b);
        double s = Math.cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b);
        return new Lab(
                0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
                1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
                0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s);
    }

    private static double[] linearRgb(double lightness, double a, double b) {
        double l = Math.pow(lightness + 0.3963377774 * a + 0.2158037573 * b, 3);
        double m = Math.pow(lightness - 0.1055613458 * a - 0.0638541728 * b, 3);
        double s = Math.pow(lightness - 0.0894841775 * a - 1.2914855480 * b, 3);
        return new double[] {
                4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s,
                -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s,
                -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s,
        };
    }

    private static double linear(int channel) {
        double value = (channel & 255) / 255.0;
        return value <= 0.04045 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
    }

    private static int encoded(double value) {
        value = Math.max(0, Math.min(1, value));
        return (int) Math.round(255 * (value <= 0.0031308
                ? 12.92 * value
                : 1.055 * Math.pow(value, 1 / 2.4) - 0.055));
    }

    private PaletteColors() {
    }
}
