package io.github.bingkkni.dirtyshoe.client;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.bingkkni.dirtyshoe.GameAccess;
import io.github.bingkkni.dirtyshoe.core.physics.LegPixel;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.biome.Biome;

// 1.21 腿部像素级流体与积雪接触采样器，按玩家当前姿态骨骼变换精确判定各像素浸没状态
public final class FluidContact {
    // 仅查询浑水时才初始化依赖游戏注册表的群系标签
    public static final class Const {
        public static final TagKey<Biome> SWAMPS = TagKey.create(Registries.BIOME, GameAccess.id("c", "is_swamp")); // 通用沼泽群系标签
        public static final TagKey<Biome> DIRTY = TagKey.create(Registries.BIOME, GameAccess.id("dirtyshoe", "dirty_water")); // 模组自定义浑水群系标签

        private Const() {}
    }

    public final boolean[] water = new boolean[LegPixel.Const.COUNT];
    public final boolean[] lava = new boolean[LegPixel.Const.COUNT];
    public final boolean[] dirty = new boolean[LegPixel.Const.COUNT];
    public final boolean[] snow = new boolean[LegPixel.Const.COUNT];
    public final boolean[] powderSnow = new boolean[LegPixel.Const.COUNT];
    public int waterColor = ContactPhysics.Const.DEFAULT_WATER_COLOR;
    public boolean hasWater;
    public boolean hasLava;
    public boolean hasDirty;
    public boolean hasSnow;
    public boolean hasPowderSnow;

    // 按玩家实时模型骨骼矩阵采样双腿每个逻辑像素与水、浑水、岩浆、雪层和细雪的接触掩码
    public static FluidContact sample(Minecraft mc, GroundRules rules, boolean moving) {
        double splash;
        boolean checkFluid;
        boolean checkSnow;
        var p = mc.player;
        LegPose legs;
        PoseStack pose;

        if (p == null || mc.level == null) return ContactPhysics.Const.EMPTY;
        checkFluid = p.isInWater() || p.isInLava();
        checkSnow = !p.isSpectator() && (p.isInPowderSnow || ContactGrid.hasSnowNearby(mc.level, p.getBoundingBox()));
        if (!checkFluid && !checkSnow) return ContactPhysics.Const.EMPTY;
        pose = new PoseStack();
        legs = LegPose.prepare(mc, pose);
        if (legs == null) return ContactPhysics.Const.EMPTY;
        // 移动时水花飞溅高度高于静止状态，并随角色缩放比例调整
        splash = (moving ? 2.0 : 1.0) / 16.0 * 0.9375 * legs.scale();
        return ContactGrid.sample(mc, rules, pose, legs.right(), legs.left(), splash, checkSnow, checkFluid);
    }

    // 使用本版本群系标签和配置判断浑水
    static boolean dirtyBiome(Holder<Biome> biome, GroundRules rules) {
        return biome.is(Const.SWAMPS) || biome.is(Const.DIRTY)
            || (!rules.dirtyWaterBiomes().isEmpty()
                && biome.unwrapKey().map(k -> rules.dirtyWaterBiomes().contains(GameAccess.name(k))).orElse(false));
    }
}
