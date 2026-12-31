package io.github.bingkkni.dirtyshoe.client;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.bingkkni.dirtyshoe.GameAccess;
import io.github.bingkkni.dirtyshoe.core.physics.LegKinematics;
import io.github.bingkkni.dirtyshoe.core.physics.MediumContact;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.biome.Biome;

// 1.21 腿部像素级流体、炼药锅与积雪接触采样桥，复用共享 ContactGrid 完成判定
public final class FluidContact {
    // 仅查询浑水时才初始化依赖游戏注册表的群系标签
    public static final class Const {
        public static final TagKey<Biome> SWAMPS = TagKey.create(Registries.BIOME, GameAccess.id("c", "is_swamp")); // 通用沼泽群系标签
        public static final TagKey<Biome> DIRTY = TagKey.create(Registries.BIOME, GameAccess.id("dirtyshoe", "dirty_water")); // 模组自定义浑水群系标签

        private Const() {}
    }

    private FluidContact() {}

    // 按玩家实时模型骨骼矩阵采样双腿与水、浑水、岩浆、炼药锅、积雪及细雪的接触掩码
    public static MediumContact sample(Minecraft mc, GroundRules rules, boolean moving) {
        double splash;
        boolean checkFluid;
        boolean checkSnow;
        var p = mc.player;
        LegPose legs;
        PoseStack pose;

        if (p == null || mc.level == null) return MediumContact.Const.EMPTY;
        checkFluid = p.isInWater() || p.isInLava() || ContactGrid.hasFireOrCauldronNearby(mc.level, p.getBoundingBox());
        checkSnow = !p.isSpectator() && (p.isInPowderSnow || ContactGrid.hasSnowNearby(mc.level, p.getBoundingBox()));
        if (!checkFluid && !checkSnow) return MediumContact.Const.EMPTY;
        pose = new PoseStack();
        legs = LegPose.prepare(mc, pose);
        if (legs == null) return MediumContact.Const.EMPTY;
        // 复用纯数学飞溅带高度计算并随体型缩放
        splash = LegKinematics.splashHeight(moving, legs.scale());
        return ContactGrid.sample(mc, pose, legs.right(), legs.left(), splash, checkSnow, checkFluid, biome -> dirtyBiome(biome, rules));
    }

    // 使用本版本群系标签和配置判断浑水
    static boolean dirtyBiome(Holder<Biome> biome, GroundRules rules) {
        return biome.is(Const.SWAMPS) || biome.is(Const.DIRTY)
            || (!rules.dirtyWaterBiomes().isEmpty()
                && biome.unwrapKey().map(k -> rules.dirtyWaterBiomes().contains(GameAccess.name(k))).orElse(false));
    }
}
