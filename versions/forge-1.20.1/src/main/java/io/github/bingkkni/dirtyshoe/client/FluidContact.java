package io.github.bingkkni.dirtyshoe.client;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.bingkkni.dirtyshoe.core.physics.LegPixel;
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

// Forge 1.20.1 腿部像素级流体与积雪接触采样器，按玩家当前模型骨骼变换判定各像素接触掩码
public final class FluidContact {
    // 仅查询浑水时才初始化依赖游戏注册表的群系标签
    public static final class Const {
        public static final TagKey<Biome> FORGE_SWAMPS = TagKey.create(Registries.BIOME, new ResourceLocation("forge", "is_swamp")); // Forge 沼泽群系标签
        public static final TagKey<Biome> C_SWAMPS = TagKey.create(Registries.BIOME, new ResourceLocation("c", "is_swamp")); // 通用沼泽群系标签
        public static final TagKey<Biome> DIRTY = TagKey.create(Registries.BIOME, new ResourceLocation("dirtyshoe", "dirty_water")); // 模组自定义浑水群系标签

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

    // 复现 1.20.1 PlayerRenderer 骨骼姿态变换并采样双腿全部逻辑像素的流体与积雪接触状态
    public static FluidContact sample(Minecraft mc, GroundRules rules, boolean moving) {
        float bodyRot;
        float headYaw;
        float limbPos;
        float limbSpeed;
        float lastFluidHeight = 0.0f;
        double splash;
        boolean checkFluid;
        boolean checkSnow;
        AbstractClientPlayer p = mc.player;
        PlayerModel<AbstractClientPlayer> model;
        PoseStack pose;

        if (p == null || mc.level == null) return ContactPhysics.Const.EMPTY;
        checkFluid = p.isInWater() || p.isInLava();
        checkSnow = !p.isSpectator() && (p.isInPowderSnow || ContactGrid.hasSnowNearby(mc.level, p.getBoundingBox()));
        if (!checkFluid && !checkSnow) return ContactPhysics.Const.EMPTY;
        if (!(mc.getEntityRenderDispatcher().getRenderer(p) instanceof PlayerRenderer playerRenderer)) return ContactPhysics.Const.EMPTY;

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
        pose.translate(playerRenderer.getRenderOffset(p, 1.0f).x, playerRenderer.getRenderOffset(p, 1.0f).y, playerRenderer.getRenderOffset(p, 1.0f).z);
        ((PlayerRendererAccess) playerRenderer).dirtyshoe$rotations(p, pose, p.tickCount, bodyRot, 1.0f);
        pose.scale(-1.0f, -1.0f, 1.0f);
        ((PlayerRendererAccess) playerRenderer).dirtyshoe$scale(p, pose, 1.0f);
        pose.translate(0.0, -1.501, 0.0);

        // 移动时提高水花飞溅判定高度
        splash = (moving ? 2.0 : 1.0) / 16.0 * 0.9375;
        return ContactGrid.sample(mc, rules, pose, model.rightLeg, model.leftLeg, splash, checkSnow, checkFluid);
    }

    // 使用本版本群系标签和配置判断浑水
    static boolean dirtyBiome(Holder<Biome> biome, GroundRules rules) {
        return biome.is(Const.FORGE_SWAMPS) || biome.is(Const.C_SWAMPS) || biome.is(Const.DIRTY)
            || (!rules.dirtyWaterBiomes().isEmpty()
                && biome.unwrapKey().map(k -> rules.dirtyWaterBiomes().contains(k.location().toString())).orElse(false));
    }
}
