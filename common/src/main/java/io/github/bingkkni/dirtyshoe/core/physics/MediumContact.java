package io.github.bingkkni.dirtyshoe.core.physics;

// 双腿逻辑像素与水、浑水、岩浆、火焰、积雪及细雪的接触采样结果（零游戏依赖）
public final class MediumContact {
    // 默认浑水染色基准色与共享空占位常量
    public static final class Const {
        public static final int DEFAULT_WATER_COLOR = 0x617b64; // 默认浑水染色基准色
        public static final MediumContact EMPTY = new MediumContact(); // 未接触任何介质时共享的只读占位

        private Const() {}
    }

    public final boolean[] water = new boolean[LegPixel.Const.COUNT];
    public final boolean[] cauldron = new boolean[LegPixel.Const.COUNT]; // 清水中落在炼药锅内腔的像素子集
    public final boolean[] lava = new boolean[LegPixel.Const.COUNT];
    public final boolean[] fire = new boolean[LegPixel.Const.COUNT];
    public final boolean[] dirty = new boolean[LegPixel.Const.COUNT];
    public final boolean[] snow = new boolean[LegPixel.Const.COUNT];
    public final boolean[] powderSnow = new boolean[LegPixel.Const.COUNT];
    public int waterColor = Const.DEFAULT_WATER_COLOR;
    public boolean hasWater;
    public boolean hasLava;
    public boolean hasFire;
    public boolean hasDirty;
    public boolean hasSnow;
    public boolean hasPowderSnow;

    // 判断当前采样结果是否未接触任何介质
    public boolean isEmpty() {
        return !hasWater && !hasLava && !hasFire && !hasDirty && !hasSnow && !hasPowderSnow;
    }
}
