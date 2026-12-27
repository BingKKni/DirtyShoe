package io.github.bingkkni.dirtyshoe.core.physics;

import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.BlockDefaults;
import java.util.Locale;
import java.util.Set;

// 跨版本通用的方块表面沾灰倍率规则与数值格式化工具
public final class SurfaceRules {
    // 地面沾灰倍率档位及精确方块名查找表
    public static final class Const {
        public static final double MIN_FACTOR = 0.0; // 允许配置的最低地面倍率
        public static final double MAX_FACTOR = 10.0; // 允许配置的最高地面倍率
        public static final double DEFAULT_FACTOR = 1.0; // 未命中特殊规则时的默认倍率
        public static final double FACTOR_GLASS_ICE = 0.02; // 玻璃与自然冰面极低沾灰倍率
        public static final double FACTOR_ICE_BRICK = 0.15; // 冰砖类建筑方块倍率
        public static final double FACTOR_GLAZED = 0.2; // 带釉陶瓦与晶体类光滑方块倍率
        public static final double FACTOR_SNOW = 0.3; // 压实雪层与雪砖倍率
        public static final double FACTOR_CARPET = 0.4; // 室内地毯与黑曜石类倍率
        public static final double FACTOR_SMOOTH = 0.5; // 磨制石材、混凝土、羊毛与金属块倍率
        public static final double FACTOR_CUT = 0.7; // 切制石材与方解石类倍率
        public static final double FACTOR_ROUGH = 1.2; // 粗糙岩石、苔藓、草地、树叶与陶瓦倍率
        public static final double FACTOR_GRAVEL = 1.3; // 沙砾、黏土、幽匿与硫磺类倍率
        public static final double FACTOR_SAND = 1.4; // 沙土、泥坯与菌岩倍率
        public static final double FACTOR_SOIL = 1.5; // 泥土、耕地、粉末混凝土与煤块倍率
        public static final double FACTOR_MUD = 1.6; // 泥泞地面与下界易脏地形倍率

        public static final Set<String> EXACT_GLAZED = Set.of("amethyst_block", "ice_crystal"); // 精确匹配晶体档方块
        public static final Set<String> EXACT_SNOW = Set.of("snow", "snow_block"); // 精确匹配压实雪档方块
        public static final Set<String> EXACT_OBSIDIAN = Set.of("obsidian", "crying_obsidian"); // 精确匹配黑曜石档方块
        public static final Set<String> EXACT_SMOOTH = Set.of( // 精确匹配平滑档方块
            "concrete", "quartz_block", "quartz_pillar", "quartz_bricks", "chiseled_quartz_block",
            "quartz_stairs", "quartz_slab", "wool", "iron_block", "gold_block", "diamond_block",
            "emerald_block", "netherite_block", "copper_block", "waxed_copper_block"
        );
        public static final Set<String> EXACT_MUD = Set.of( // 精确匹配泥泞档方块
            "netherrack", "soul_sand", "soul_soil", "mud", "muddy_mangrove_roots"
        );
        public static final Set<String> EXACT_SOIL = Set.of( // 精确匹配泥土档方块
            "farmland", "podzol", "mycelium", "grass_path", "coal_block", "potent_sulfur"
        );
        public static final Set<String> EXACT_SAND = Set.of( // 精确匹配沙地档方块
            "sand", "red_sand", "suspicious_sand", "packed_mud", "crimson_nylium", "warped_nylium"
        );
        public static final Set<String> EXACT_GRAVEL = Set.of( // 精确匹配沙砾档方块
            "gravel", "suspicious_gravel", "clay", "leaf_litter", "sculk", "sculk_vein", "dripstone_block", "sulfur"
        );
        public static final Set<String> EXACT_ROUGH = Set.of( // 精确匹配粗糙档方块
            "grass", "leaves2", "blackstone", "gilded_blackstone", "tuff", "cinnabar",
            "sandstone", "red_sandstone", "terracotta", "hardened_clay", "stained_hardened_clay",
            "hay_block", "raw_iron_block", "raw_copper_block", "raw_gold_block"
        );

        private static final BlockDefaults BUILTIN = new BlockDefaults(); // 内置材质档位

        private Const() {}
    }

    // 内置标签按数值从小到大选取
    private static final class Tag {
        private static final int GLASS = 0; // 透明表面
        private static final int SMOOTH = 1; // 平滑表面
        private static final int MUD = 2; // 易脏表面
        private static final int ROUGH = 3; // 粗糙表面

        private Tag() {}
    }

    // 匹配带井号的规范标签名
    public static int tagPriority(String key) {
        return switch (key) {
            case "#dirtyshoe:transparent", "#c:glass_blocks", "#c:glass_panes", "#forge:glass", "#forge:glass_panes" -> Tag.GLASS;
            case "#dirtyshoe:smooth" -> Tag.SMOOTH;
            case "#dirtyshoe:very_dirty" -> Tag.MUD;
            case "#dirtyshoe:rough" -> Tag.ROUGH;
            default -> Integer.MAX_VALUE;
        };
    }

    // 未命中内置标签时才按方块名称匹配
    public static double factorByPriority(int priority, String id, BlockDefaults defaults) {
        return switch (priority) {
            case Tag.GLASS -> defaults.glassIce;
            case Tag.SMOOTH -> defaults.smooth;
            case Tag.MUD -> defaults.mud;
            case Tag.ROUGH -> defaults.rough;
            default -> factorByBlockName(id, defaults);
        };
    }

    private SurfaceRules() {}

    // 将配置中的自定义地面倍率限制在安全区间内
    public static double clampFactor(double value) {
        return Math.max(Const.MIN_FACTOR, Math.min(Const.MAX_FACTOR, value));
    }

    // 根据方块注册名按优先级匹配默认沾灰倍率
    public static double factorByBlockName(String id) {
        return factorByBlockName(id, Const.BUILTIN);
    }

    // 按注册名匹配配置中的材质档位
    public static double factorByBlockName(String id, BlockDefaults defaults) {
        int colon;
        String name;

        if (id == null || id.isEmpty()) return defaults.defaultFactor;
        colon = id.indexOf(':');
        name = colon >= 0 ? id.substring(colon + 1) : id;

        // 玻璃与自然冰面
        if (name.contains("glass") || name.equals("ice") || name.endsWith("_ice")) return defaults.glassIce;
        // 冰砖类建筑方块
        if (name.startsWith("packed_ice_brick")) return defaults.iceBrick;
        // 带釉陶瓦需在普通陶瓦规则之前判定
        if (name.endsWith("_glazed_terracotta") || Const.EXACT_GLAZED.contains(name)) return defaults.glazed;
        // 压实雪块与雪砖（细雪保持默认倍率）
        if (Const.EXACT_SNOW.contains(name) || name.startsWith("snow_brick")) return defaults.snow;
        // 混凝土粉末需在固化混凝土之前判定
        if (name.equals("concrete_powder") || name.endsWith("_concrete_powder")) return defaults.soil;
        // 室内地毯（排除苔藓地毯）与黑曜石
        if ((!name.contains("moss") && (name.equals("carpet") || name.endsWith("_carpet")))
                || Const.EXACT_OBSIDIAN.contains(name)) {
            return defaults.carpet;
        }
        // 磨制石材、固化混凝土、石英、羊毛与金属块
        if (name.startsWith("smooth_") || name.startsWith("polished_")
                || Const.EXACT_SMOOTH.contains(name)
                || name.endsWith("_concrete") || name.endsWith("_concrete_stairs") || name.endsWith("_concrete_slab")
                || name.endsWith("_wool") || name.endsWith("_wool_stairs") || name.endsWith("_wool_slab")) {
            return defaults.smooth;
        }
        // 切制石材、未氧化切制铜与方解石
        if (name.startsWith("cut_") || name.startsWith("waxed_cut_copper")
                || name.equals("calcite") || name.startsWith("calcite_")) {
            return defaults.cut;
        }
        // 泥泞与下界易脏地面
        if (Const.EXACT_MUD.contains(name)) return defaults.mud;
        // 泥土类、煤块与高活硫磺
        if (name.contains("dirt") || Const.EXACT_SOIL.contains(name)) return defaults.soil;
        // 沙子、泥坯与菌岩
        if (Const.EXACT_SAND.contains(name)) return defaults.sand;
        // 沙砾、黏土、落叶、幽匿、滴水石与硫磺
        if (Const.EXACT_GRAVEL.contains(name) || name.startsWith("sulfur_")) return defaults.gravel;
        // 粗糙岩石、苔藓、草地、树叶、普通陶瓦、裂纹砖与粗矿块
        if (Const.EXACT_ROUGH.contains(name)
                || name.contains("cobblestone") || name.startsWith("cobbled_deepslate")
                || name.contains("mossy") || name.contains("moss_block") || name.contains("moss_carpet")
                || name.contains("grass_block") || name.endsWith("leaves")
                || name.contains("basalt") || name.startsWith("blackstone_")
                || name.startsWith("tuff_") || name.startsWith("cinnabar_")
                || name.startsWith("sandstone_") || name.startsWith("red_sandstone_")
                || name.endsWith("_terracotta") || name.startsWith("cracked_")) {
            return defaults.rough;
        }
        return defaults.defaultFactor;
    }

    // 格式化小数并裁去末尾多余的零与小数点
    public static String number(double value) {
        int end;
        String s = String.format(Locale.ROOT, "%.2f", value);

        end = s.length();
        while (end > 0 && s.charAt(end - 1) == '0') end--;
        if (end > 0 && s.charAt(end - 1) == '.') end--;
        return end == s.length() ? s : s.substring(0, end);
    }

    // 将比例值格式化为百分比文本
    public static String pct(double value) {
        // 换算为百分数后复用精简小数格式
        return number(value * 100.0) + "%";
    }
}
