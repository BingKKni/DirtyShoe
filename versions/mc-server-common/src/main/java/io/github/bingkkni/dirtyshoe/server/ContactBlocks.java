package io.github.bingkkni.dirtyshoe.server;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.LayeredCauldronBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

// 客户端和服务端共用的火焰与炼药锅查询
public final class ContactBlocks {
    // 方块扫描范围限制
    private static final class Const {
        private static final int MAX_SPAN = 16; // 单轴最大扫描跨度
        private static final double PAD = 0.15; // 脚下及水平扫描余量

        private Const() {}
    }

    private ContactBlocks() {}

    // 仅点燃的营火具有火焰接触效果
    public static boolean isFire(BlockState state) {
        return state.is(Blocks.FIRE) || state.is(Blocks.SOUL_FIRE)
            || (state.is(Blocks.CAMPFIRE) || state.is(Blocks.SOUL_CAMPFIRE)) && state.getValue(CampfireBlock.LIT);
    }

    // 拦截非有限坐标、整型边界和过大包围盒，避免循环计数溢出
    private static boolean bounded(double low, double high) {
        // 预留粗扫外扩及循环自增空间
        return low > Integer.MIN_VALUE + 1.0 && high < Integer.MAX_VALUE - 1.0 && high >= low && high - low <= Const.MAX_SPAN;
    }

    // 仅在包围盒附近存在装水炼药锅或火焰时补充触发介质采样
    public static boolean nearby(Level level, AABB box, BlockPos.MutableBlockPos pos) {
        int minX;
        int maxX;
        int minY;
        int maxY;
        int minZ;
        int maxZ;
        BlockState state;

        if (!bounded(box.minX, box.maxX) || !bounded(box.minY, box.maxY) || !bounded(box.minZ, box.maxZ)) return false;
        // 向西扩展扫描起点
        minX = Mth.floor(box.minX - Const.PAD);
        // 向东扩展扫描终点
        maxX = Mth.floor(box.maxX + Const.PAD);
        // 向脚下探测营火所在格
        minY = Mth.floor(box.minY - Const.PAD);
        // 取包围盒顶部所在格
        maxY = Mth.floor(box.maxY);
        // 向北扩展扫描起点
        minZ = Mth.floor(box.minZ - Const.PAD);
        // 向南扩展扫描终点
        maxZ = Mth.floor(box.maxZ + Const.PAD);
        for (int y = minY; y <= maxY; y++) {
            for (int z = minZ; z <= maxZ; z++) {
                for (int x = minX; x <= maxX; x++) {
                    state = level.getBlockState(pos.set(x, y, z));
                    if (isFire(state) || state.is(Blocks.WATER_CAULDRON) && state.getValue(LayeredCauldronBlock.LEVEL) > 0) return true;
                }
            }
        }
        return false;
    }
}
