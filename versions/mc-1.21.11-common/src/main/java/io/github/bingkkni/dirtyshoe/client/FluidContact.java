package io.github.bingkkni.dirtyshoe.client;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.bingkkni.dirtyshoe.core.physics.LegPixel;
import io.github.bingkkni.dirtyshoe.mixin.AvatarRendererAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import org.joml.Matrix4f;
import org.joml.Vector3f;

// 1.21.11 腿部像素级流体与积雪接触采样器，按玩家当前姿态骨骼变换精确判定各像素浸没状态
public final class FluidContact {
    // 默认沼泽水色与浑水生物群系标签常量
    public static final class Const {
        public static final int DEFAULT_WATER_COLOR = 0x617b64; // 默认浑水染色基准色
        public static final TagKey<Biome> SWAMPS = TagKey.create(Registries.BIOME, Identifier.parse("c:is_swamp")); // 通用沼泽群系标签
        public static final TagKey<Biome> DIRTY = TagKey.create(Registries.BIOME, Identifier.parse("dirtyshoe:dirty_water")); // 模组自定义浑水群系标签

        private Const() {}
    }

    public static final FluidContact EMPTY = new FluidContact();
    private static final BlockPos.MutableBlockPos SCAN_POS = new BlockPos.MutableBlockPos();

    public final boolean[] water = new boolean[LegPixel.Const.COUNT];
    public final boolean[] lava = new boolean[LegPixel.Const.COUNT];
    public final boolean[] dirty = new boolean[LegPixel.Const.COUNT];
    public final boolean[] snow = new boolean[LegPixel.Const.COUNT];
    public final boolean[] powderSnow = new boolean[LegPixel.Const.COUNT];
    public int waterColor = Const.DEFAULT_WATER_COLOR;
    public boolean hasWater;
    public boolean hasLava;
    public boolean hasDirty;
    public boolean hasSnow;
    public boolean hasPowderSnow;

    // 按玩家实时模型骨骼矩阵采样双腿每个逻辑像素与水、浑水、岩浆、雪层和细雪的接触掩码
    @SuppressWarnings({"rawtypes", "unchecked"})
    public static FluidContact sample(Minecraft mc, GroundRules rules, boolean moving) {
        int colors = 0;
        int lastSnowX = 0;
        int lastSnowY = 0;
        int lastSnowZ = 0;
        int lastFluidX = 0;
        int lastFluidY = 0;
        int lastFluidZ = 0;
        int lastWaterX = 0;
        int lastWaterY = 0;
        int lastWaterZ = 0;
        int lastWaterColor = 0;
        int sbx;
        int sby;
        int sbz;
        int fx;
        int fy;
        int fz;
        int sfy;
        long red = 0L;
        long green = 0L;
        long blue = 0L;
        double splash;
        double lastFluidHeight = 0.0;
        double px;
        double py;
        double pz;
        double x;
        double y;
        double z;
        double sy;
        double top;
        double edge;
        boolean checkFluid;
        boolean checkSnow;
        boolean hasLastSnow = false;
        boolean hasLastFluid = false;
        boolean hasLastWater = false;
        boolean lastWaterDirty = false;
        var p = mc.player;
        FluidContact result;
        AvatarRenderState state;
        PlayerModel model;
        PoseStack pose;
        Matrix4f matrix;
        LegPixel pixel;
        BlockState lastSnowBlock = null;
        FluidState lastFluid = null;
        Vector3f v = new Vector3f();
        BlockPos.MutableBlockPos snowPos = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        if (p == null || mc.level == null) return EMPTY;
        checkFluid = p.isInWater() || p.isInLava();
        checkSnow = !p.isSpectator() && (p.isInPowderSnow || hasSnowNearby(mc.level, p.getBoundingBox()));
        if (!checkFluid && !checkSnow) return EMPTY;
        if (!(mc.getEntityRenderDispatcher().getRenderer(p) instanceof AvatarRenderer avatar)) return EMPTY;
        result = new FluidContact();
        // 复现原版渲染器的姿态提取与变换链，确保走路摆腿、潜行、游泳等姿势下采样坐标与视觉一致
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
        // 移动时水花飞溅高度高于静止状态，并随角色缩放比例调整
        splash = (moving ? 2.0 : 1.0) / 16.0 * 0.9375 * state.scale;
        px = p.getX();
        py = p.getY();
        pz = p.getZ();
        for (int leg = 0; leg < 2; leg++) {
            pose.pushPose();
            (leg == 0 ? model.rightLeg : model.leftLeg).translateAndRotate(pose);
            matrix = pose.last().pose();
            for (int i = leg * LegPixel.Const.PER_LEG; i < (leg + 1) * LegPixel.Const.PER_LEG; i++) {
                pixel = LegPixel.ALL.get(i);
                // 将逻辑像素局部坐标换算为模型空间米制坐标并变换到世界坐标
                v.set((float) pixel.x() / 16.0f, (float) (12.0 - pixel.height()) / 16.0f, (float) pixel.z() / 16.0f);
                matrix.transformPosition(v);
                x = px + v.x;
                y = py + v.y;
                z = pz + v.z;
                if (checkSnow) {
                    // 将雪地采样高度抬升到脚底平面之上，防止走路摆腿角点扎进脚下实心方块导致漏检
                    sy = Math.max(y, py + 1e-4);
                    sbx = Mth.floor(x);
                    sby = Mth.floor(sy);
                    sbz = Mth.floor(z);
                    // 缓存上一格方块查询结果以大幅降低逐像素查询开销
                    if (!hasLastSnow || sbx != lastSnowX || sby != lastSnowY || sbz != lastSnowZ) {
                        snowPos.set(sbx, sby, sbz);
                        lastSnowBlock = mc.level.getBlockState(snowPos);
                        lastSnowX = sbx;
                        lastSnowY = sby;
                        lastSnowZ = sbz;
                        hasLastSnow = true;
                    }
                    // 细雪整格视为接触，积雪按层数折算顶部高度判定像素是否浸入
                    if (lastSnowBlock.is(Blocks.POWDER_SNOW)) {
                        result.powderSnow[i] = true;
                        result.hasPowderSnow = true;
                    } else if (lastSnowBlock.is(Blocks.SNOW) && sy <= sby + lastSnowBlock.getValue(SnowLayerBlock.LAYERS) / 8.0) {
                        result.snow[i] = true;
                        result.hasSnow = true;
                    }
                }
                if (!checkFluid) continue;
                fx = Mth.floor(x);
                fy = Mth.floor(y);
                fz = Mth.floor(z);
                if (!hasLastFluid || fx != lastFluidX || fy != lastFluidY || fz != lastFluidZ) {
                    pos.set(fx, fy, fz);
                    lastFluid = mc.level.getFluidState(pos);
                    lastFluidHeight = lastFluid.isEmpty() ? 0.0 : lastFluid.getHeight(mc.level, pos);
                    lastFluidX = fx;
                    lastFluidY = fy;
                    lastFluidZ = fz;
                    hasLastFluid = true;
                }
                // 当前像素高于液面时向下探测飞溅带，并用伪随机边缘高度形成自然不规则水线
                if (lastFluid.isEmpty() || y > fy + lastFluidHeight) {
                    sfy = Mth.floor(y - splash);
                    if (sfy != lastFluidY || fx != lastFluidX || fz != lastFluidZ) {
                        pos.set(fx, sfy, fz);
                        lastFluid = mc.level.getFluidState(pos);
                        lastFluidHeight = lastFluid.isEmpty() ? 0.0 : lastFluid.getHeight(mc.level, pos);
                        lastFluidX = fx;
                        lastFluidY = sfy;
                        lastFluidZ = fz;
                    }
                    if (lastFluid.isEmpty()) continue;
                    // 计算液面实际顶高与按像素编号抖动后的飞溅过渡高度
                    top = sfy + lastFluidHeight;
                    edge = splash * (0.6 + 0.4 * ((i * 37 % 101) / 100.0));
                    if (y > top + edge || y < sfy) continue;
                    fy = sfy;
                }
                if (lastFluid.is(FluidTags.LAVA)) {
                    result.lava[i] = true;
                    result.hasLava = true;
                } else if (lastFluid.is(FluidTags.WATER)) {
                    result.water[i] = true;
                    result.hasWater = true;
                    // 同格水体复用群系浑水判定与平均水色结果
                    if (!hasLastWater || fx != lastWaterX || fy != lastWaterY || fz != lastWaterZ) {
                        pos.set(fx, fy, fz);
                        var biome = mc.level.getBiome(pos);
                        lastWaterDirty = biome.is(Const.SWAMPS) || biome.is(Const.DIRTY)
                            || (!rules.dirtyWaterBiomes().isEmpty()
                                && biome.unwrapKey().map(k -> rules.dirtyWaterBiomes().contains(k.identifier().toString())).orElse(false));
                        if (lastWaterDirty) lastWaterColor = BiomeColors.getAverageWaterColor(mc.level, pos);
                        lastWaterX = fx;
                        lastWaterY = fy;
                        lastWaterZ = fz;
                        hasLastWater = true;
                    }
                    if (lastWaterDirty) {
                        result.dirty[i] = true;
                        result.hasDirty = true;
                        // 累加接触浑水像素的三通道颜色以便计算平均水体色调
                        red += (lastWaterColor >> 16) & 255;
                        green += (lastWaterColor >> 8) & 255;
                        blue += lastWaterColor & 255;
                        colors++;
                    }
                }
            }
            pose.popPose();
        }
        // 汇总所有浑水采样点的平均 RGB 颜色
        if (colors > 0) {
            result.waterColor = ((int) (red / colors) << 16) | ((int) (green / colors) << 8) | (int) (blue / colors);
        }
        return result;
    }

    // 快速粗扫玩家包围盒周边是否存在积雪或细雪，避免未踩雪时也付出整套骨骼采样开销
    private static boolean hasSnowNearby(Level level, AABB box) {
        int minX = Mth.floor(box.minX - 0.15);
        int maxX = Mth.floor(box.maxX + 0.15);
        int minY = Mth.floor(box.minY - 0.05);
        int maxY = Mth.floor(box.maxY);
        int minZ = Mth.floor(box.minZ - 0.15);
        int maxZ = Mth.floor(box.maxZ + 0.15);
        BlockState state;

        for (int y = minY; y <= maxY; y++) {
            for (int z = minZ; z <= maxZ; z++) {
                for (int x = minX; x <= maxX; x++) {
                    state = level.getBlockState(SCAN_POS.set(x, y, z));
                    if (state.is(Blocks.SNOW) || state.is(Blocks.POWDER_SNOW)) return true;
                }
            }
        }
        return false;
    }
}
