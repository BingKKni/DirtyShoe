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

// Fabric 26.x 腿部像素级流体与积雪接触采样器，按玩家当前模型姿态精确判定各像素浸没状态
public final class FluidContact {
    // 默认浑水基准色与沼泽群系标签常量
    public static final class Const {
        public static final int DEFAULT_WATER_COLOR = 0x617b64; // 默认浑水染色基准色
        public static final TagKey<Biome> SWAMPS = TagKey.create(Registries.BIOME, Identifier.fromNamespaceAndPath("c", "is_swamp")); // 通用沼泽群系标签
        public static final TagKey<Biome> DIRTY = TagKey.create(Registries.BIOME, Identifier.fromNamespaceAndPath("dirtyshoe", "dirty_water")); // 模组自定义浑水群系标签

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

    // 按玩家当前骨骼变换矩阵采样双腿全部逻辑像素与水、浑水、岩浆、雪层和细雪的接触掩码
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
        int sx;
        int syi;
        int sz;
        int fx;
        int fy;
        int fz;
        int sfy;
        long red = 0L;
        long green = 0L;
        long blue = 0L;
        double splash;
        double lastFluidTop = 0.0;
        double px;
        double py;
        double pz;
        double x;
        double y;
        double z;
        double sy;
        double edge;
        boolean checkFluid;
        boolean checkSnow;
        boolean hasLastSnow = false;
        boolean hasLastFluid = false;
        boolean hasLastWater = false;
        boolean lastDirtyWater = false;
        var p = mc.player;
        FluidContact result;
        AvatarRenderState state;
        PlayerModel model;
        PoseStack pose;
        Matrix4f poseMatrix;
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
        px = p.getX();
        py = p.getY();
        pz = p.getZ();
        for (int leg = 0; leg < 2; leg++) {
            pose.pushPose();
            (leg == 0 ? model.rightLeg : model.leftLeg).translateAndRotate(pose);
            poseMatrix = pose.last().pose();
            for (int i = leg * LegPixel.Const.PER_LEG; i < (leg + 1) * LegPixel.Const.PER_LEG; i++) {
                pixel = LegPixel.ALL.get(i);
                // 将逻辑像素坐标换算到模型空间并变换至世界坐标
                v.set((float) pixel.x() / 16.0f, (float) (12.0 - pixel.height()) / 16.0f, (float) pixel.z() / 16.0f);
                poseMatrix.transformPosition(v);
                x = px + v.x;
                y = py + v.y;
                z = pz + v.z;
                if (checkSnow) {
                    // 将采样高度钳位到脚底平面之上，防止走路摆腿角点穿入脚下实心方块漏检雪层
                    sy = Math.max(y, py + 1e-4);
                    sx = Mth.floor(x);
                    syi = Mth.floor(sy);
                    sz = Mth.floor(z);
                    // 缓存上一格方块查询结果以减少重复访问世界区块
                    if (!hasLastSnow || sx != lastSnowX || syi != lastSnowY || sz != lastSnowZ) {
                        snowPos.set(sx, syi, sz);
                        lastSnowBlock = mc.level.getBlockState(snowPos);
                        lastSnowX = sx;
                        lastSnowY = syi;
                        lastSnowZ = sz;
                        hasLastSnow = true;
                    }
                    // 细雪整格视为接触，积雪按层数折算顶部高度判定像素是否浸入
                    if (lastSnowBlock.is(Blocks.POWDER_SNOW)) {
                        result.powderSnow[i] = true;
                        result.hasPowderSnow = true;
                    } else if (lastSnowBlock.is(Blocks.SNOW) && sy <= syi + lastSnowBlock.getValue(SnowLayerBlock.LAYERS) / 8.0) {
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
                    lastFluidTop = lastFluid.isEmpty() ? fy : fy + lastFluid.getHeight(mc.level, pos);
                    lastFluidX = fx;
                    lastFluidY = fy;
                    lastFluidZ = fz;
                    hasLastFluid = true;
                }
                // 高于液面时向下探测水花飞溅带，并用伪随机边缘高度柔化水线边界
                if (lastFluid.isEmpty() || y > lastFluidTop) {
                    sfy = Mth.floor(y - splash);
                    if (!hasLastFluid || fx != lastFluidX || sfy != lastFluidY || fz != lastFluidZ) {
                        pos.set(fx, sfy, fz);
                        lastFluid = mc.level.getFluidState(pos);
                        lastFluidTop = lastFluid.isEmpty() ? sfy : sfy + lastFluid.getHeight(mc.level, pos);
                        lastFluidX = fx;
                        lastFluidY = sfy;
                        lastFluidZ = fz;
                        hasLastFluid = true;
                    }
                    if (lastFluid.isEmpty()) continue;
                    // 按像素编号抖动飞溅边缘形成自然不规则过渡
                    edge = splash * (0.6 + 0.4 * ((i * 37 % 101) / 100.0));
                    if (y > lastFluidTop + edge || y < sfy) continue;
                    fy = sfy;
                }
                if (lastFluid.is(FluidTags.LAVA)) {
                    result.lava[i] = true;
                    result.hasLava = true;
                } else if (lastFluid.is(FluidTags.WATER)) {
                    result.water[i] = true;
                    result.hasWater = true;
                    // 缓存同格群系浑水判定与群系平均水色
                    if (!hasLastWater || fx != lastWaterX || fy != lastWaterY || fz != lastWaterZ) {
                        pos.set(fx, fy, fz);
                        var biome = mc.level.getBiome(pos);
                        lastDirtyWater = biome.is(Const.SWAMPS) || biome.is(Const.DIRTY)
                            || (!rules.dirtyWaterBiomes().isEmpty()
                                && biome.unwrapKey().map(k -> rules.dirtyWaterBiomes().contains(k.identifier().toString())).orElse(false));
                        lastWaterColor = lastDirtyWater ? BiomeColors.getAverageWaterColor(mc.level, pos) : 0;
                        lastWaterX = fx;
                        lastWaterY = fy;
                        lastWaterZ = fz;
                        hasLastWater = true;
                    }
                    if (lastDirtyWater) {
                        result.dirty[i] = true;
                        result.hasDirty = true;
                        // 累加接触浑水像素的三通道颜色以计算平均染色色值
                        red += (lastWaterColor >> 16) & 255;
                        green += (lastWaterColor >> 8) & 255;
                        blue += lastWaterColor & 255;
                        colors++;
                    }
                }
            }
            pose.popPose();
        }
        // 汇总所有浑水接触点的平均 RGB 颜色
        if (colors > 0) {
            result.waterColor = ((int) (red / colors) << 16) | ((int) (green / colors) << 8) | (int) (blue / colors);
        }
        return result;
    }

    // 快速扫描玩家包围盒周边是否存在积雪或细雪，避免平地行走也运行完整骨骼采样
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
