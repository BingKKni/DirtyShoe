package io.github.bingkkni.dirtyshoe.core;

import java.util.Locale;

/** Pure-Java surface multiplier fallback rules and formatting helpers shared across all MC versions. */
public final class SurfaceRules {
    private SurfaceRules() {}

    public static double clampFactor(double value) {
        return Math.max(0.0, Math.min(10.0, value));
    }

    public static double factorByBlockName(String id) {
        int colon = id.indexOf(':');
        String name = colon >= 0 ? id.substring(colon + 1) : id;
        if (name.contains("glass") || name.equals("ice") || name.endsWith("_ice") || name.equals("packed_ice") || name.equals("frosted_ice") || name.equals("blue_ice")) return 0.02;
        if (name.startsWith("smooth_") || name.startsWith("polished_")) return 0.5;
        if (name.equals("netherrack") || name.equals("soul_sand") || name.equals("soul_soil") || name.equals("mud") || name.equals("muddy_mangrove_roots")) return 1.6;
        if (name.contains("dirt") || name.equals("farmland") || name.equals("podzol") || name.equals("mycelium")) return 1.5;
        if (name.equals("sand") || name.equals("red_sand")) return 1.4;
        if (name.equals("gravel") || name.equals("clay")) return 1.3;
        if (name.contains("cobblestone") || name.contains("mossy") || name.equals("grass") || name.contains("grass_block") || name.endsWith("leaves") || name.contains("basalt")) return 1.2;
        return 1.0;
    }

    public static String number(double value) {
        return String.format(Locale.ROOT, "%.2f", value).replaceAll("0+$", "").replaceAll("\\.$", "");
    }

    public static String pct(double value) {
        return number(value * 100.0) + "%";
    }
}
