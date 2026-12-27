package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.DirtyShoeClient;
import io.github.bingkkni.dirtyshoe.core.physics.SurfaceRules;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig;
import it.unimi.dsi.fastutil.objects.Reference2DoubleOpenHashMap;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

// Fabric 26.x 地表沾灰倍率解析器，按配置覆盖、方块标签与内置材质名依次计算并缓存
public final class GroundRules {
    // 地面材质分类方块标签常量
    public static final class Const {
        public static final TagKey<Block> TRANSPARENT = TagKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath("dirtyshoe", "transparent")); // 透明光滑表面标签
        public static final TagKey<Block> C_GLASS_BLOCKS = TagKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath("c", "glass_blocks")); // 通用玻璃方块标签
        public static final TagKey<Block> C_GLASS_PANES = TagKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath("c", "glass_panes")); // 通用玻璃板标签
        public static final TagKey<Block> SMOOTH = TagKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath("dirtyshoe", "smooth")); // 平滑地面标签
        public static final TagKey<Block> VERY_DIRTY = TagKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath("dirtyshoe", "very_dirty")); // 极易沾灰泥泞地面标签
        public static final TagKey<Block> ROUGH = TagKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath("dirtyshoe", "rough")); // 粗糙地面标签

        private Const() {}
    }

    private final Path configDir;
    private final DirtyShoeConfig config;
    private final Reference2DoubleOpenHashMap<Block> factorCache = new Reference2DoubleOpenHashMap<>();

    // 绑定配置目录与配置实例，用 NaN 标记缓存未命中
    private GroundRules(Path configDir, DirtyShoeConfig config) {
        this.configDir = configDir;
        this.config = config;
        this.factorCache.defaultReturnValue(Double.NaN);
    }

    // 从 Fabric 配置目录加载地表沾灰规则
    public static GroundRules load() {
        Path dir = FabricLoader.getInstance().getConfigDir();

        return new GroundRules(dir, DirtyShoeConfig.load(dir, DirtyShoeClient.LOG::warn));
    }

    // 就地重读配置文件并清空方块倍率缓存
    public void reload() {
        config.reload(configDir, DirtyShoeClient.LOG::warn);
        factorCache.clear();
    }

    // 获取配置中的护甲沾灰默认开关
    public boolean armorCheck() {
        return config.armorCheck;
    }

    // 获取配置中的虚拟状态效果显示开关
    public boolean showHudEffects() {
        return config.showHudEffects;
    }

    // 获取配置中的全局脏污沉积倍率
    public double dirtRateMultiplier() {
        return config.dirtRateMultiplier;
    }

    // 获取配置中视为浑水的生物群系集合
    public Set<String> dirtyWaterBiomes() {
        return config.dirtyWaterBiomes;
    }

    // 异步保存护甲沾灰开关到配置文件
    public CompletableFuture<Boolean> saveArmorCheckAsync(boolean enabled) {
        return config.saveArmorCheckAsync(configDir, enabled, DirtyShoeClient.LOG::warn);
    }

    // 清空方块倍率引用缓存（标签同步或资源重载后调用）
    public void invalidateCache() {
        factorCache.clear();
    }

    // 查询指定方块状态的沾灰倍率，命中缓存时直接返回
    public double factor(BlockState state) {
        double cached;
        double computed;
        Block block = state.getBlock();

        cached = factorCache.getDouble(block);
        if (!Double.isNaN(cached)) return cached;
        computed = computeFactor(state, block);
        factorCache.put(block, computed);
        return computed;
    }

    // 按显式配置、方块标签与内置名称规则计算沾灰倍率
    private double computeFactor(BlockState state, Block block) {
        String id = BuiltInRegistries.BLOCK.getKey(block).toString();
        Double explicit = config.blocks.get(id);

        if (explicit != null && Double.isFinite(explicit)) return SurfaceRules.clampFactor(explicit);
        if (state.is(Const.TRANSPARENT) || state.is(Const.C_GLASS_BLOCKS) || state.is(Const.C_GLASS_PANES)) {
            return SurfaceRules.Const.FACTOR_GLASS_ICE;
        }
        if (state.is(Const.SMOOTH)) return SurfaceRules.Const.FACTOR_SMOOTH;
        if (state.is(Const.VERY_DIRTY)) return SurfaceRules.Const.FACTOR_MUD;
        if (state.is(Const.ROUGH)) return SurfaceRules.Const.FACTOR_ROUGH;
        return SurfaceRules.factorByBlockName(id);
    }
}
