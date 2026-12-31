package io.github.bingkkni.dirtyshoe.api.modifier;

// 非持久化的物理倍率与临时区域气候修饰集合
public record ModifierSet(double walkDirt, double dirtyWaterStain, double scopedWet, double scopedDry) {
    // 修饰器数值范围与等级换算常量
    public static final class Const {
        public static final int MAX_LEVEL = 255; // 临时气候等级上限
        public static final double MAX_WALK_DIRT = 100.0; // 行走沾灰倍率上限
        public static final double MAX_DIRTY_WATER_STAIN = 1000.0; // 浑水浸染倍率上限
        public static final double LEVEL_STEP = 0.25; // 单级气候对应的强度步长
        public static final double MAX_WET = MAX_LEVEL * LEVEL_STEP; // 临时潮湿强度上限
        public static final double MAX_DRY = 1.0; // 临时干燥强度上限
        public static final ModifierSet NONE = new ModifierSet(1.0, 1.0, 0.0, 0.0); // 无任何加成的默认修饰集合

        private Const() {}
    }

    // 规范化非有限值并钳制各修饰分量至安全范围
    public ModifierSet {
        walkDirt = Double.isFinite(walkDirt) ? Math.max(0.0, Math.min(Const.MAX_WALK_DIRT, walkDirt)) : 1.0;
        dirtyWaterStain = Double.isFinite(dirtyWaterStain)
            ? Math.max(0.0, Math.min(Const.MAX_DIRTY_WATER_STAIN, dirtyWaterStain)) : 1.0;
        scopedWet = Double.isFinite(scopedWet) ? Math.max(0.0, Math.min(Const.MAX_WET, scopedWet)) : 0.0;
        scopedDry = Double.isFinite(scopedDry) ? Math.max(0.0, Math.min(Const.MAX_DRY, scopedDry)) : 0.0;
    }

    // 构造同时作用于行走沾灰与浑水浸染的倍率修饰集合
    public static ModifierSet dirtRate(double multiplier) {
        return new ModifierSet(multiplier, multiplier, 0.0, 0.0);
    }

    // 构造仅作用于行走沾灰的倍率修饰集合
    public static ModifierSet walkDirt(double multiplier) {
        return new ModifierSet(multiplier, 1.0, 0.0, 0.0);
    }

    // 构造指定强度的临时潮湿修饰集合
    public static ModifierSet wetBonus(double wet) {
        return new ModifierSet(1.0, 1.0, wet, 0.0);
    }

    // 按气候等级换算构造临时潮湿修饰集合
    public static ModifierSet wetLevel(int level) {
        // 非正等级归零，正等级按单级步长换算强度
        return new ModifierSet(1.0, 1.0, level <= 0 ? 0.0 : Math.min(Const.MAX_LEVEL, level) * Const.LEVEL_STEP, 0.0);
    }

    // 构造指定强度的临时干燥修饰集合
    public static ModifierSet dryBonus(double dry) {
        return new ModifierSet(1.0, 1.0, 0.0, dry);
    }

    // 按气候等级换算构造临时干燥修饰集合
    public static ModifierSet dryLevel(int level) {
        // 非正等级归零，正等级按单级步长换算并封顶干燥上限
        return new ModifierSet(1.0, 1.0, 0.0, level <= 0 ? 0.0 : Math.min(Const.MAX_DRY, level * Const.LEVEL_STEP));
    }
}
