package io.github.bingkkni.dirtyshoe.server;

import io.github.bingkkni.dirtyshoe.core.physics.PlayerSimulation;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig;
import it.unimi.dsi.fastutil.objects.Reference2DoubleOpenHashMap;
import java.util.function.Function;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

// 每个逻辑端独立缓存倍率，统一从注册表获取完整方块名与标签
public final class GroundFactors {
    private final DirtyShoeConfig config;
    private final Function<String, Double> customLookup;
    private final Reference2DoubleOpenHashMap<Block> cache = new Reference2DoubleOpenHashMap<>();

    // 绑定本端配置，允许有效倍率为零
    public GroundFactors(DirtyShoeConfig config) {
        this(config, null);
    }

    // 绑定本端配置与可选的公开 API 静态方块覆写查询
    public GroundFactors(DirtyShoeConfig config, Function<String, Double> customLookup) {
        this.config = config;
        this.customLookup = customLookup;
        cache.defaultReturnValue(Double.NaN);
    }

    // 精确覆写与精确方块命中时不枚举标签，其他情况由配置统一裁决优先级
    public double factor(BlockState state) {
        double value;
        String id;
        Double override;
        Block block = state.getBlock();

        value = cache.getDouble(block);
        if (!Double.isNaN(value)) return value;
        id = BuiltInRegistries.BLOCK.getKey(block).toString();
        override = customLookup == null ? null : customLookup.apply(id);
        if (override != null && Double.isFinite(override)) {
            value = Math.max(0.0, Math.min(PlayerSimulation.RuntimeModifiers.Const.MAX_DIRT_MULTIPLIER, override));
        } else {
            value = config.blockFactor(id,
                () -> BuiltInRegistries.BLOCK.wrapAsHolder(block).tags().map(tag -> tag.location().toString()).iterator());
        }
        cache.put(block, value);
        return value;
    }

    // 配置、连接或标签变更后重新求值
    public void clear() {
        cache.clear();
    }
}
