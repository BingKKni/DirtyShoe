package io.github.bingkkni.dirtyshoe.server;

import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig;
import it.unimi.dsi.fastutil.objects.Reference2DoubleOpenHashMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

// 每个逻辑端独立缓存倍率，统一从注册表获取完整方块名与标签
public final class GroundFactors {
    private final DirtyShoeConfig config;
    private final Reference2DoubleOpenHashMap<Block> cache = new Reference2DoubleOpenHashMap<>();

    // 绑定本端配置，允许有效倍率为零
    public GroundFactors(DirtyShoeConfig config) {
        this.config = config;
        cache.defaultReturnValue(Double.NaN);
    }

    // 精确方块命中时不枚举标签，其他情况由配置统一裁决优先级
    public double factor(BlockState state) {
        double value;
        Block block = state.getBlock();

        value = cache.getDouble(block);
        if (!Double.isNaN(value)) return value;
        value = config.blockFactor(BuiltInRegistries.BLOCK.getKey(block).toString(),
            () -> BuiltInRegistries.BLOCK.wrapAsHolder(block).tags().map(tag -> tag.location().toString()).iterator());
        cache.put(block, value);
        return value;
    }

    // 配置、连接或标签变更后重新求值
    public void clear() {
        cache.clear();
    }
}
