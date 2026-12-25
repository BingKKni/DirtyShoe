package io.github.bingkkni.dirtyshoe.client;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.bingkkni.dirtyshoe.core.physics.LegPixel;
import io.github.bingkkni.dirtyshoe.mixin.AvatarRendererAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.biome.Biome;

// Fabric 26.x 腿部像素级流体与积雪接触采样器，按玩家当前模型姿态精确判定各像素浸没状态
public final class FluidContact {
    // 仅查询浑水时才初始化依赖游戏注册表的群系标签
    public static final class Const {
        public static final TagKey<Biome> SWAMPS = TagKey.create(Registries.BIOME, Identifier.fromNamespaceAndPath("c", "is_swamp")); // 通用沼泽群系标签
        public static final TagKey<Biome> DIRTY = TagKey.create(Registries.BIOME, Identifier.fromNamespaceAndPath("dirtyshoe", "dirty_water")); // 模组自定义浑水群系标签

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

    // 按玩家当前骨骼变换矩阵采样双腿全部逻辑像素与水、浑水、岩浆、雪层和细雪的接触掩码
    @SuppressWarnings({"rawtypes", "unchecked"})
    public static FluidContact sample(Minecraft mc, GroundRules rules, boolean moving) {
        double splash;
        boolean checkFluid;
        boolean checkSnow;
        var p = mc.player;
        AvatarRenderState state;
        PlayerModel model;
        PoseStack pose;

        if (p == null || mc.level == null) return ContactPhysics.Const.EMPTY;
        checkFluid = p.isInWater() || p.isInLava();
        checkSnow = !p.isSpectator() && (p.isInPowderSnow || ContactGrid.hasSnowNearby(mc.level, p.getBoundingBox()));
        if (!checkFluid && !checkSnow) return ContactPhysics.Const.EMPTY;
        if (!(mc.getEntityRenderDispatcher().getRenderer(p) instanceof AvatarRenderer avatar)) return ContactPhysics.Const.EMPTY;
        // 复现原版渲染器的姿态提取与骨骼变换链，使采样位置与实际渲染腿部姿态保持一致
        state = (AvatarRenderState) avatar.createRenderState();
        avatar.extractRenderState(p, state, 1.0f);
        model = (PlayerModel) avatar.getModel();
        model.setupAnim(state);
        pose = new PoseStack();
        pose.translate(avatar.getRenderOffset(state).x, avatar.getRenderOffset(state).y, avatar.getRenderOffset(state).z);
        pose.scale(state.scale, state.scale, state.scale);
        ((AvatarRendererAccess) avatar).dirtyshoe$rotations(state, pose, state.bodyRot, state.scale);
        pose.scale(-1.0f, -1.0f, 1.0f);
        ((AvatarRendererAccess) avatar).dirtyshoe$scale(state, pose);
        pose.translate(0.0, -1.501, 0.0);
        model.root().translateAndRotate(pose);
        // 移动时提高水花飞溅判定高度并随模型缩放调整
        splash = (moving ? 2.0 : 1.0) / 16.0 * 0.9375 * state.scale;
        return ContactGrid.sample(mc, rules, pose, model.rightLeg, model.leftLeg, splash, checkSnow, checkFluid);
    }

    // 使用本版本群系标签和配置判断浑水
    static boolean dirtyBiome(Holder<Biome> biome, GroundRules rules) {
        return biome.is(Const.SWAMPS) || biome.is(Const.DIRTY)
            || (!rules.dirtyWaterBiomes().isEmpty()
                && biome.unwrapKey().map(k -> rules.dirtyWaterBiomes().contains(k.identifier().toString())).orElse(false));
    }
}
