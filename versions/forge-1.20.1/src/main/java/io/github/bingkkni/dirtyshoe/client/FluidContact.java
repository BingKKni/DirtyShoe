package io.github.bingkkni.dirtyshoe.client;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.bingkkni.dirtyshoe.core.physics.LegKinematics;
import io.github.bingkkni.dirtyshoe.core.physics.MediumContact;
import io.github.bingkkni.dirtyshoe.mixin.PlayerRendererAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Mth;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.phys.Vec3;

// Forge 1.20.1 客户端双腿介质接触采样适配器，复现骨骼变换并委托 ContactGrid 判定水、炼药锅与积雪
public final class FluidContact {
    // 仅在判定浑水群系时初始化的群系标签常量
    public static final class Const {
        public static final TagKey<Biome> FORGE_SWAMPS = TagKey.create(Registries.BIOME, new ResourceLocation("forge", "is_swamp")); // Forge 沼泽群系标签
        public static final TagKey<Biome> C_SWAMPS = TagKey.create(Registries.BIOME, new ResourceLocation("c", "is_swamp")); // 通用沼泽群系标签
        public static final TagKey<Biome> DIRTY = TagKey.create(Registries.BIOME, new ResourceLocation("dirtyshoe", "dirty_water")); // 模组自定义浑水群系标签

        private Const() {}
    }

    private FluidContact() {}

    // 复现 1.20.1 PlayerRenderer 骨骼姿态变换并采样双腿全部逻辑像素的介质接触状态
    public static MediumContact sample(Minecraft mc, GroundRules rules, boolean moving) {
        float bodyRot;
        float headYaw;
        float limbPos;
        float limbSpeed;
        double splash;
        boolean checkFluid;
        boolean checkSnow;
        AbstractClientPlayer p = mc.player;
        PlayerModel<AbstractClientPlayer> model;
        PoseStack pose;
        Vec3 offset;

        if (p == null || mc.level == null) return MediumContact.Const.EMPTY;
        checkFluid = p.isInWater() || p.isInLava() || ContactGrid.hasFireOrCauldronNearby(mc.level, p.getBoundingBox());
        checkSnow = !p.isSpectator() && (p.isInPowderSnow || ContactGrid.hasSnowNearby(mc.level, p.getBoundingBox()));
        if (!checkFluid && !checkSnow) return MediumContact.Const.EMPTY;
        if (!(mc.getEntityRenderDispatcher().getRenderer(p) instanceof PlayerRenderer playerRenderer)) {
            return MediumContact.Const.EMPTY;
        }
        // 复现原版 1.20.1 玩家模型动画与变换栈，使腿部摆动与潜行姿态精确对齐渲染位置
        model = playerRenderer.getModel();
        bodyRot = p.yBodyRot;
        headYaw = Mth.wrapDegrees(p.yHeadRot - bodyRot);
        limbPos = p.walkAnimation.position(1.0f);
        limbSpeed = Math.min(p.walkAnimation.speed(1.0f), 1.0f);
        model.crouching = p.isCrouching();
        model.attackTime = p.getAttackAnim(1.0f);
        model.riding = p.isPassenger();
        model.young = p.isBaby();
        model.prepareMobModel(p, limbPos, limbSpeed, 1.0f);
        model.setupAnim(p, limbPos, limbSpeed, p.tickCount, headYaw, p.getXRot());
        pose = new PoseStack();
        offset = playerRenderer.getRenderOffset(p, 1.0f);
        pose.translate(offset.x, offset.y, offset.z);
        ((PlayerRendererAccess) playerRenderer).dirtyshoe$rotations(p, pose, p.tickCount, bodyRot, 1.0f);
        pose.scale(-1.0f, -1.0f, 1.0f);
        ((PlayerRendererAccess) playerRenderer).dirtyshoe$scale(p, pose, 1.0f);
        pose.translate(0.0, -LegKinematics.Const.MODEL_ORIGIN_Y, 0.0);
        // 1.20.1 无原版实体缩放属性，按标准体型计算飞溅带高度
        splash = LegKinematics.splashHeight(moving, 1.0f);
        return ContactGrid.sample(
            mc, pose, model.rightLeg, model.leftLeg, splash, checkSnow, checkFluid,
            biome -> dirtyBiome(biome, rules)
        );
    }

    // 依据群系标签与客户端配置判断水体是否属于浑水
    public static boolean dirtyBiome(Holder<Biome> biome, GroundRules rules) {
        return biome.is(Const.FORGE_SWAMPS) || biome.is(Const.C_SWAMPS) || biome.is(Const.DIRTY)
            || (!rules.dirtyWaterBiomes().isEmpty()
                && biome.unwrapKey().map(k -> rules.dirtyWaterBiomes().contains(k.location().toString())).orElse(false));
    }
}
