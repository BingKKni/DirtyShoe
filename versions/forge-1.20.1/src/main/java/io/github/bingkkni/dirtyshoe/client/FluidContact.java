package io.github.bingkkni.dirtyshoe.client;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.bingkkni.dirtyshoe.core.physics.LegPixel;
import io.github.bingkkni.dirtyshoe.mixin.PlayerRendererAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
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

// Forge 1.20.1 腿部像素级流体与积雪接触采样器，按玩家当前模型骨骼变换判定各像素接触掩码
public final class FluidContact {
    // 默认浑水基准色与沼泽生物群系标签常量
    public static final class Const {
        public static final int DEFAULT_WATER_COLOR = 0x617b64; // 默认浑水染色基准色
        public static final TagKey<Biome> FORGE_SWAMPS = TagKey.create(Registries.BIOME, new ResourceLocation("forge", "is_swamp")); // Forge 沼泽群系标签
        public static final TagKey<Biome> C_SWAMPS = TagKey.create(Registries.BIOME, new ResourceLocation("c", "is_swamp")); // 通用沼泽群系标签
        public static final TagKey<Biome> DIRTY = TagKey.create(Registries.BIOME, new ResourceLocation("dirtyshoe", "dirty_water")); // 模组自定义浑水群系标签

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

    // 复现 1.20.1 PlayerRenderer 骨骼姿态变换并采样双腿全部逻辑像素的流体与积雪接触状态
    public static FluidContact sample(Minecraft mc, GroundRules rules, boolean moving) {
        int colors = 0;
        int lastBiomeWaterColor = 0;
        int sbx;
        int sby;
        int sbz;
        int bx;
        int by;
        int bz;
        int sfy;
        long red = 0L;
        long green = 0L;
        long blue = 0L;
        long lastSnowKey = 0L;
        long lastFluidKey = 0L;
        long lastBiomeKey = 0L;
        long sKey;
        long fKey;
        float bodyRot;
        float headYaw;
        float limbPos;
        float limbSpeed;
        float lastFluidHeight = 0.0f;
        double splash;
        double pxBase;
        double pyBase;
        double pzBase;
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
        boolean hasLastBiome = false;
        boolean lastDirtyBiome = false;
        AbstractClientPlayer p = mc.player;
        FluidContact result;
        PlayerModel<AbstractClientPlayer> model;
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
        if (!(mc.getEntityRenderDispatcher().getRenderer(p) instanceof PlayerRenderer playerRenderer)) return EMPTY;

        result = new FluidContact();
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
        pxBase = p.getX();
        pyBase = p.getY();
        pzBase = p.getZ();

        for (int leg = 0; leg < 2; leg++) {
            pose.pushPose();
            (leg == 0 ? model.rightLeg : model.leftLeg).translateAndRotate(pose);
            matrix = pose.last().pose();
            for (int i = leg * LegPixel.Const.PER_LEG; i < (leg + 1) * LegPixel.Const.PER_LEG; i++) {
                pixel = LegPixel.ALL.get(i);
                // 将逻辑像素坐标换算到模型空间并变换至世界坐标
                v.set((float) pixel.x() / 16.0f, (float) (12.0 - pixel.height()) / 16.0f, (float) pixel.z() / 16.0f);
                matrix.transformPosition(v);
                x = pxBase + v.x;
                y = pyBase + v.y;
                z = pzBase + v.z;

                if (checkSnow) {
                    // 将雪层采样高度钳位到脚底平面之上，防止走路摆腿角点穿入脚下实心块导致漏检
                    sy = Math.max(y, pyBase + 1e-4);
                    sbx = Mth.floor(x);
                    sby = Mth.floor(sy);
                    sbz = Mth.floor(z);
                    snowPos.set(sbx, sby, sbz);
                    sKey = snowPos.asLong();
                    // 缓存上一格方块查询结果以减少重复区块读取
                    if (!hasLastSnow || sKey != lastSnowKey) {
                        lastSnowBlock = mc.level.getBlockState(snowPos);
                        hasLastSnow = true;
                        lastSnowKey = sKey;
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
                bx = Mth.floor(x);
                by = Mth.floor(y);
                bz = Mth.floor(z);
                pos.set(bx, by, bz);
                fKey = pos.asLong();
                if (!hasLastFluid || fKey != lastFluidKey) {
                    lastFluid = mc.level.getFluidState(pos);
                    lastFluidHeight = lastFluid.isEmpty() ? 0.0f : lastFluid.getHeight(mc.level, pos);
                    hasLastFluid = true;
                    lastFluidKey = fKey;
                }
                // 高于液面时向下探测水花飞溅带，并用伪随机高度抖动柔化水线边缘
                if (lastFluid.isEmpty() || y > by + lastFluidHeight) {
                    sfy = Mth.floor(y - splash);
                    if (sfy == by) {
                        if (lastFluid.isEmpty()) continue;
                    } else {
                        by = sfy;
                        pos.set(bx, by, bz);
                        fKey = pos.asLong();
                        if (!hasLastFluid || fKey != lastFluidKey) {
                            lastFluid = mc.level.getFluidState(pos);
                            lastFluidHeight = lastFluid.isEmpty() ? 0.0f : lastFluid.getHeight(mc.level, pos);
                            hasLastFluid = true;
                            lastFluidKey = fKey;
                        }
                        if (lastFluid.isEmpty()) continue;
                    }
                    // 计算液面实际顶高与按像素编号抖动后的飞溅高度
                    top = by + lastFluidHeight;
                    edge = splash * (0.6 + 0.4 * ((i * 37 % 101) / 100.0));
                    if (y > top + edge || y < by) continue;
                }
                if (lastFluid.is(FluidTags.LAVA)) {
                    result.lava[i] = true;
                    result.hasLava = true;
                } else if (lastFluid.is(FluidTags.WATER)) {
                    result.water[i] = true;
                    result.hasWater = true;
                    // 同格水体复用生物群系浑水判定与群系平均水色
                    if (!hasLastBiome || fKey != lastBiomeKey) {
                        var biome = mc.level.getBiome(pos);
                        lastDirtyBiome = biome.is(Const.FORGE_SWAMPS) || biome.is(Const.C_SWAMPS) || biome.is(Const.DIRTY)
                            || (!rules.dirtyWaterBiomes().isEmpty()
                                && biome.unwrapKey().map(k -> rules.dirtyWaterBiomes().contains(k.location().toString())).orElse(false));
                        lastBiomeWaterColor = lastDirtyBiome ? BiomeColors.getAverageWaterColor(mc.level, pos) : 0;
                        hasLastBiome = true;
                        lastBiomeKey = fKey;
                    }
                    if (lastDirtyBiome) {
                        result.dirty[i] = true;
                        result.hasDirty = true;
                        // 累加接触浑水像素的三通道颜色以计算平均水色
                        red += (lastBiomeWaterColor >> 16) & 255;
                        green += (lastBiomeWaterColor >> 8) & 255;
                        blue += lastBiomeWaterColor & 255;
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

    // 快速扫描玩家包围盒周边是否存在积雪或细雪，未踩雪时跳过整套骨骼采样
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
