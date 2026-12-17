package io.github.bingkkni.dirtyshoe.core;

import java.util.Locale;

/** Pure-Java surface multiplier fallback rules and formatting helpers shared across all MC versions. */
public final class SurfaceRules {
    private SurfaceRules() {}

    public static double clampFactor(double value) {
        return Math.max(0.0, Math.min(10.0, value));
    }

    public static double factorByBlockName(String id) {
        if (id == null || id.isEmpty()) return 1.0;
        int colon = id.indexOf(':');
        String name = colon >= 0 ? id.substring(colon + 1) : id;
        // 0.02x: transparent glass and natural ice surfaces
        if (name.contains("glass") || name.equals("ice") || name.endsWith("_ice")) return 0.02;
        // 0.15x: packed ice brick building variants (26.4)
        if (name.startsWith("packed_ice_brick")) return 0.15;
        // 0.2x: glazed terracotta (must precede terracotta) and smooth crystals
        if (name.endsWith("_glazed_terracotta") || name.equals("amethyst_block") || name.equals("ice_crystal")) return 0.2;
        // 0.3x: compacted snow blocks and snow bricks (1.8.9/1.12.2 snow, 1.13+ snow_block, 26.4 snow_bricks)
        if (name.equals("snow") || name.equals("snow_block") || name.startsWith("snow_brick")) return 0.3;

        // 1.5x: concrete powder must precede concrete
        if (name.equals("concrete_powder") || name.endsWith("_concrete_powder")) return 1.5;

        // 0.4x: indoor carpets (excluding moss carpets) and volcanic glass
        if ((!name.contains("moss") && (name.equals("carpet") || name.endsWith("_carpet")))
            || name.equals("obsidian") || name.equals("crying_obsidian")) return 0.4;
        // 0.5x: smooth/polished stone, cured concrete (incl. 26.3 stairs/slabs), quartz, wool (incl. 26.3), refined metal/gem blocks
        if (name.startsWith("smooth_") || name.startsWith("polished_")
            || name.equals("concrete") || name.endsWith("_concrete") || name.endsWith("_concrete_stairs") || name.endsWith("_concrete_slab")
            || name.equals("quartz_block") || name.equals("quartz_pillar") || name.equals("quartz_bricks")
            || name.equals("chiseled_quartz_block") || name.equals("quartz_stairs") || name.equals("quartz_slab")
            || name.equals("wool") || name.endsWith("_wool") || name.endsWith("_wool_stairs") || name.endsWith("_wool_slab")
            || name.equals("iron_block") || name.equals("gold_block") || name.equals("diamond_block")
            || name.equals("emerald_block") || name.equals("netherite_block")
            || name.equals("copper_block") || name.equals("waxed_copper_block")) return 0.5;
        // 0.7x: cut stone/unoxidized cut copper and calcite (incl. 26.4 variants; polished_calcite matched above)
        if (name.startsWith("cut_") || name.startsWith("waxed_cut_copper")
            || name.equals("calcite") || name.startsWith("calcite_")) return 0.7;

        // 1.6x: very dirty / muddy / ash-like terrain
        if (name.equals("netherrack") || name.equals("soul_sand") || name.equals("soul_soil")
            || name.equals("mud") || name.equals("muddy_mangrove_roots")) return 1.6;
        // 1.5x: soil (incl. legacy grass_path), coal dust, and potent sulfur (26.2)
        if (name.contains("dirt") || name.equals("farmland") || name.equals("podzol") || name.equals("mycelium")
            || name.equals("grass_path") || name.equals("coal_block") || name.equals("potent_sulfur")) return 1.5;
        // 1.4x: sand, packed mud, and nether forest ground
        if (name.equals("sand") || name.equals("red_sand") || name.equals("suspicious_sand")
            || name.equals("packed_mud") || name.equals("crimson_nylium") || name.equals("warped_nylium")) return 1.4;
        // 1.3x: gravel, clay, leaf litter, sculk, dripstone, and sulfur (26.2; polished_sulfur matched above)
        if (name.equals("gravel") || name.equals("suspicious_gravel") || name.equals("clay")
            || name.equals("leaf_litter") || name.equals("sculk") || name.equals("sculk_vein")
            || name.equals("dripstone_block") || name.equals("sulfur") || name.startsWith("sulfur_")) return 1.3;
        // 1.2x: rough cave/surface rock, moss, grass, leaves (incl. legacy leaves2), terracotta, sandstone, cracked bricks, raw ores, hay
        if (name.contains("cobblestone") || name.startsWith("cobbled_deepslate")
            || name.contains("mossy") || name.contains("moss_block") || name.contains("moss_carpet")
            || name.equals("grass") || name.contains("grass_block") || name.endsWith("leaves") || name.equals("leaves2")
            || name.contains("basalt") || name.equals("blackstone") || name.startsWith("blackstone_") || name.equals("gilded_blackstone")
            || name.equals("tuff") || name.startsWith("tuff_")
            || name.equals("cinnabar") || name.startsWith("cinnabar_")
            || name.equals("sandstone") || name.startsWith("sandstone_") || name.equals("red_sandstone") || name.startsWith("red_sandstone_")
            || name.equals("terracotta") || name.endsWith("_terracotta") || name.equals("hardened_clay") || name.equals("stained_hardened_clay")
            || name.startsWith("cracked_")
            || name.equals("hay_block") || name.equals("raw_iron_block") || name.equals("raw_copper_block") || name.equals("raw_gold_block")) return 1.2;
        return 1.0;
    }

    public static String number(double value) {
        String s = String.format(Locale.ROOT, "%.2f", value);
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == '0') end--;
        if (end > 0 && s.charAt(end - 1) == '.') end--;
        return end == s.length() ? s : s.substring(0, end);
    }

    public static String pct(double value) {
        return number(value * 100.0) + "%";
    }
}
