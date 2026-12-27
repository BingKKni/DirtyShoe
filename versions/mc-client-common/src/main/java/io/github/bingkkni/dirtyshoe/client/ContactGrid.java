package io.github.bingkkni.dirtyshoe.client;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.bingkkni.dirtyshoe.core.physics.LegKinematics;
import io.github.bingkkni.dirtyshoe.core.physics.LegPixel;
import io.github.bingkkni.dirtyshoe.core.physics.MediumContact;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LayeredCauldronBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import org.joml.Matrix4f;
import org.joml.Vector3f;

// 客户端主线程腿部环境采样桥，复用 LegKinematics 核心接触逻辑并支持装水炼药锅液面识别
public final class ContactGrid {
    // 雪层与炼药锅粗扫保护常量
    private static final class Const {
        private static final int MAX_SPAN = 16; // 单轴允许粗扫的最大方块跨度

        private Const() {}
    }

    private static final BlockPos.MutableBlockPos POS = new BlockPos.MutableBlockPos(); // 查询时复用的可变坐标
    private static final double[] WORLD_COORDS = new double[LegPixel.Const.COUNT * 3]; // 客户端主线程复用像素投影缓冲

    private ContactGrid() {}

    // 按双腿渲染骨骼变换投影像素并复用 LegKinematics 完成流体、炼药锅与积雪采样
    public static MediumContact sample(
        Minecraft mc,
        PoseStack pose,
        ModelPart right,
        ModelPart left,
        double splash,
        boolean checkSnow,
        boolean checkFluid,
        Predicate<Holder<Biome>> dirtyBiome
    ) {
        int base;
        double px = mc.player.getX();
        double py = mc.player.getY();
        double pz = mc.player.getZ();
        Vector3f v = new Vector3f();
        Matrix4f matrix;
        LegPixel pixel;

        for (int leg = 0; leg < 2; leg++) {
            pose.pushPose();
            (leg == 0 ? right : left).translateAndRotate(pose);
            matrix = pose.last().pose();
            for (int i = leg * LegPixel.Const.PER_LEG; i < (leg + 1) * LegPixel.Const.PER_LEG; i++) {
                pixel = LegPixel.ALL.get(i);
                // 将腿部逻辑像素从模型单位变换到玩家周围世界坐标
                v.set((float) pixel.x() / 16.0f, (float) (12.0 - pixel.height()) / 16.0f, (float) pixel.z() / 16.0f);
                matrix.transformPosition(v);
                base = i * 3;
                WORLD_COORDS[base] = px + v.x;
                WORLD_COORDS[base + 1] = py + v.y;
                WORLD_COORDS[base + 2] = pz + v.z;
            }
            pose.popPose();
        }
        return LegKinematics.sampleProjected(
            py,
            WORLD_COORDS,
            splash,
            checkSnow,
            checkFluid,
            (bx, by, bz, out) -> fillCell(mc.level, bx, by, bz, out, dirtyBiome)
        );
    }

    // 读取单个方块格子的积雪、流体及装水炼药锅高度信息写入运动学槽位
    private static void fillCell(
        ClientLevel level,
        int bx,
        int by,
        int bz,
        LegKinematics.Cell out,
        Predicate<Holder<Biome>> dirtyBiome
    ) {
        int cauldronLevel;
        BlockState state = level.getBlockState(POS.set(bx, by, bz));
        FluidState fluid = state.getFluidState();

        if (state.is(Blocks.POWDER_SNOW)) {
            out.powderSnow = true;
            out.snowTop = by + 1.0;
        } else if (state.is(Blocks.SNOW)) {
            out.snow = true;
            // 按原版雪层层数折算世界坐标下的积雪顶面高度
            out.snowTop = by + state.getValue(SnowLayerBlock.LAYERS) / 8.0;
        }
        if (state.is(Blocks.WATER_CAULDRON)) {
            cauldronLevel = state.getValue(LayeredCauldronBlock.LEVEL);
            if (cauldronLevel > 0) {
                out.fluid = LegKinematics.Medium.WATER;
                out.fluidBottom = by + LegKinematics.Const.CAULDRON_BOTTOM;
                out.fluidTop = LegKinematics.cauldronTop(by, cauldronLevel);
                out.fluidInset = LegKinematics.Const.CAULDRON_INSET;
            }
            return;
        }
        if (fluid.isEmpty()) return;
        // 缓存流体世界顶面高度
        out.fluidBottom = by;
        out.fluidTop = by + fluid.getHeight(level, POS);
        if (fluid.is(FluidTags.LAVA)) {
            out.fluid = LegKinematics.Medium.LAVA;
        } else if (fluid.is(FluidTags.WATER)) {
            if (dirtyBiome != null && dirtyBiome.test(level.getBiome(POS))) {
                out.fluid = LegKinematics.Medium.WATER | LegKinematics.Medium.DIRTY_WATER;
                out.waterColor = BiomeColors.getAverageWaterColor(level, POS);
            } else {
                out.fluid = LegKinematics.Medium.WATER;
            }
        }
    }

    // 拦截非有限坐标、整型边界和过大包围盒，避免循环计数溢出
    private static boolean bounded(double low, double high) {
        // 预留粗扫外扩及循环自增空间
        return low > Integer.MIN_VALUE + 1.0 && high < Integer.MAX_VALUE - 1.0 && high >= low && high - low <= Const.MAX_SPAN;
    }

    // 仅在包围盒附近存在积雪或细雪时启用雪层骨骼采样
    public static boolean hasSnowNearby(Level level, AABB box) {
        int minX;
        int maxX;
        int minY;
        int maxY;
        int minZ;
        int maxZ;
        BlockState state;

        if (!bounded(box.minX, box.maxX) || !bounded(box.minY, box.maxY) || !bounded(box.minZ, box.maxZ)) return false;
        // 将玩家包围盒微幅外扩并转换为方块坐标范围
        minX = Mth.floor(box.minX - 0.15);
        maxX = Mth.floor(box.maxX + 0.15);
        minY = Mth.floor(box.minY - 0.05);
        maxY = Mth.floor(box.maxY);
        minZ = Mth.floor(box.minZ - 0.15);
        maxZ = Mth.floor(box.maxZ + 0.15);
        for (int y = minY; y <= maxY; y++) {
            for (int z = minZ; z <= maxZ; z++) {
                for (int x = minX; x <= maxX; x++) {
                    state = level.getBlockState(POS.set(x, y, z));
                    if (state.is(Blocks.SNOW) || state.is(Blocks.POWDER_SNOW)) return true;
                }
            }
        }
        return false;
    }

    // 仅在包围盒附近存在装水炼药锅时补充触发液体采样
    public static boolean hasWaterCauldronNearby(Level level, AABB box) {
        int minX;
        int maxX;
        int minY;
        int maxY;
        int minZ;
        int maxZ;
        BlockState state;

        if (!bounded(box.minX, box.maxX) || !bounded(box.minY, box.maxY) || !bounded(box.minZ, box.maxZ)) return false;
        minX = Mth.floor(box.minX - 0.05);
        maxX = Mth.floor(box.maxX + 0.05);
        minY = Mth.floor(box.minY - 0.05);
        maxY = Mth.floor(box.maxY);
        minZ = Mth.floor(box.minZ - 0.05);
        maxZ = Mth.floor(box.maxZ + 0.05);
        for (int y = minY; y <= maxY; y++) {
            for (int z = minZ; z <= maxZ; z++) {
                for (int x = minX; x <= maxX; x++) {
                    state = level.getBlockState(POS.set(x, y, z));
                    if (state.is(Blocks.WATER_CAULDRON) && state.getValue(LayeredCauldronBlock.LEVEL) > 0) return true;
                }
            }
        }
        return false;
    }
}
