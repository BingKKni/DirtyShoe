package io.github.bingkkni.dirtyshoe.client;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.bingkkni.dirtyshoe.core.physics.LegPixel;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import org.joml.Matrix4f;
import org.joml.Vector3f;

// 客户端主线程的腿部环境采样网格，缓存只在同一次姿态采样中有效
final class ContactGrid {
    // 坐标缓存容量及雪层粗扫保护
    private static final class Const {
        private static final int CAPACITY = 16; // 循环复用的坐标槽数
        private static final int MAX_SPAN = 16; // 单轴允许扫描的最大方块跨度

        private Const() {}
    }

    // 单格方块、液面和按需解析的水色
    private static final class Cell {
        long key;
        double top;
        int color;
        boolean checked;
        boolean dirty;
        BlockState block;
        FluidState fluid;
    }

    private static final Cell[] CELLS = new Cell[Const.CAPACITY]; // 客户端采样临时槽
    private static final BlockPos.MutableBlockPos POS = new BlockPos.MutableBlockPos(); // 查询时复用的可变坐标
    private static int size;
    private static int cursor;

    private ContactGrid() {}

    // 定位方块并保留当前坐标供群系查询，交替跨格时复用先前结果
    private static Cell lookup(Level level, int x, int y, int z) {
        long key = POS.set(x, y, z).asLong();
        Cell cell;

        for (int i = 0; i < size; i++) {
            if (CELLS[i].key == key) return CELLS[i];
        }
        cell = CELLS[cursor];
        if (cell == null) CELLS[cursor] = cell = new Cell();
        // 顺序填满后循环覆盖，避免异常模型放大导致缓存无界增长
        cursor = (cursor + 1) % Const.CAPACITY;
        size = Math.min(size + 1, Const.CAPACITY);
        cell.key = key;
        cell.block = level.getBlockState(POS);
        cell.fluid = cell.block.getFluidState();
        // 缓存世界坐标下的绝对液面高度
        cell.top = cell.fluid.isEmpty() ? y : y + cell.fluid.getHeight(level, POS);
        cell.checked = false;
        return cell;
    }

    // 按双腿骨骼变换把逻辑像素投影到世界坐标并汇总接触掩码
    static FluidContact sample(Minecraft mc, GroundRules rules, PoseStack pose, ModelPart right, ModelPart left,
                               double splash, boolean checkSnow, boolean checkFluid) {
        int colors = 0;
        int bx;
        int by;
        int bz;
        long red = 0L;
        long green = 0L;
        long blue = 0L;
        double x;
        double y;
        double z;
        double sy;
        double edge;
        FluidContact result = new FluidContact();
        Vector3f v = new Vector3f();
        Matrix4f matrix;
        LegPixel pixel;
        Cell cell;

        size = cursor = 0;
        for (int leg = 0; leg < 2; leg++) {
            pose.pushPose();
            (leg == 0 ? right : left).translateAndRotate(pose);
            matrix = pose.last().pose();
            // 将腿部纹理坐标转换到玩家所在世界
            for (int i = leg * LegPixel.Const.PER_LEG; i < (leg + 1) * LegPixel.Const.PER_LEG; i++) {
                pixel = LegPixel.ALL.get(i);
                // 逻辑像素以模型单位计量，按骨骼变换到方块单位
                v.set((float) pixel.x() / 16.0f, (float) (12.0 - pixel.height()) / 16.0f, (float) pixel.z() / 16.0f);
                matrix.transformPosition(v);
                x = mc.player.getX() + v.x;
                y = mc.player.getY() + v.y;
                z = mc.player.getZ() + v.z;
                bx = Mth.floor(x);
                bz = Mth.floor(z);
                if (checkSnow) {
                    // 雪层采样点不低于脚底，避免摆腿穿入地面
                    sy = Math.max(y, mc.player.getY() + 1e-4);
                    by = Mth.floor(sy);
                    cell = lookup(mc.level, bx, by, bz);
                    // 细雪覆盖整格，积雪按层数折算顶部高度
                    if (cell.block.is(Blocks.POWDER_SNOW)) {
                        result.powderSnow[i] = result.hasPowderSnow = true;
                    } else if (cell.block.is(Blocks.SNOW) && sy <= by + cell.block.getValue(SnowLayerBlock.LAYERS) / 8.0) {
                        result.snow[i] = result.hasSnow = true;
                    }
                }
                if (!checkFluid) continue;
                cell = lookup(mc.level, bx, Mth.floor(y), bz);
                if (cell.fluid.isEmpty() || y > cell.top) {
                    // 向下探测飞溅带，按像素编号扰动水线
                    by = Mth.floor(y - splash);
                    cell = lookup(mc.level, bx, by, bz);
                    edge = splash * (0.6 + 0.4 * ((i * 37 % 101) / 100.0));
                    if (cell.fluid.isEmpty() || y > cell.top + edge || y < by) continue;
                }
                if (cell.fluid.is(FluidTags.LAVA)) {
                    result.lava[i] = result.hasLava = true;
                } else if (cell.fluid.is(FluidTags.WATER)) {
                    result.water[i] = result.hasWater = true;
                    if (!cell.checked) {
                        cell.dirty = FluidContact.dirtyBiome(mc.level.getBiome(POS), rules);
                        if (cell.dirty) cell.color = BiomeColors.getAverageWaterColor(mc.level, POS);
                        cell.checked = true;
                    }
                    if (!cell.dirty) continue;
                    result.dirty[i] = result.hasDirty = true;
                    // 按浸水像素累加群系颜色通道
                    red += (cell.color >> 16) & 255;
                    green += (cell.color >> 8) & 255;
                    blue += cell.color & 255;
                    colors++;
                }
            }
            pose.popPose();
        }
        if (colors > 0) {
            // 合成接触区域的平均水色
            result.waterColor = ((int) (red / colors) << 16) | ((int) (green / colors) << 8) | (int) (blue / colors);
        }
        return result;
    }

    // 拦截非有限坐标、整型边界和过大包围盒，避免循环计数溢出
    private static boolean bounded(double low, double high) {
        // 预留粗扫外扩及循环自增空间
        return low > Integer.MIN_VALUE + 1.0 && high < Integer.MAX_VALUE - 1.0 && high >= low && high - low <= Const.MAX_SPAN;
    }

    // 仅在包围盒附近存在积雪或细雪时启用骨骼采样
    static boolean hasSnowNearby(Level level, AABB box) {
        int minX;
        int maxX;
        int minY;
        int maxY;
        int minZ;
        int maxZ;
        BlockState state;

        if (!bounded(box.minX, box.maxX) || !bounded(box.minY, box.maxY) || !bounded(box.minZ, box.maxZ)) return false;
        // 将玩家包围盒略微扩展并转换为方块坐标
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
}
