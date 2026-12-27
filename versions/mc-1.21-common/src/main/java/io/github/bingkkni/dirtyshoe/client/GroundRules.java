package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.GameAccess;
import io.github.bingkkni.dirtyshoe.core.physics.SurfaceRules;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig;
import it.unimi.dsi.fastutil.objects.Reference2DoubleOpenHashMap;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

// 1.21 地表沾灰倍率解析器，按自定义配置、方块标签与内置材质名称依次查找并缓存结果
public final class GroundRules {
    // 地面材质分类方块标签常量
    public static final class Const {
        public static final TagKey<Block> TRANSPARENT = TagKey.create(Registries.BLOCK, GameAccess.id("dirtyshoe", "transparent")); // 透明光滑表面标签
        public static final TagKey<Block> C_GLASS_BLOCKS = TagKey.create(Registries.BLOCK, GameAccess.id("c", "glass_blocks")); // 通用玻璃方块标签
        public static final TagKey<Block> C_GLASS_PANES = TagKey.create(Registries.BLOCK, GameAccess.id("c", "glass_panes")); // 通用玻璃板标签
        public static final TagKey<Block> SMOOTH = TagKey.create(Registries.BLOCK, GameAccess.id("dirtyshoe", "smooth")); // 平滑地面标签
        public static final TagKey<Block> VERY_DIRTY = TagKey.create(Registries.BLOCK, GameAccess.id("dirtyshoe", "very_dirty")); // 极易沾灰泥泞地面标签
        public static final TagKey<Block> ROUGH = TagKey.create(Registries.BLOCK, GameAccess.id("dirtyshoe", "rough")); // 粗糙地面标签

        private Const() {}
    }

    private final Path configDir;
    private final DirtyShoeConfig config;
    private final Reference2DoubleOpenHashMap<Block> factorCache = new Reference2DoubleOpenHashMap<>();

    // 绑定配置目录与已加载配置对象，并用 NaN 标记缓存未命中
    private GroundRules(Path configDir, DirtyShoeConfig config) {
        this.configDir = configDir;
        this.config = config;
        this.factorCache.defaultReturnValue(Double.NaN);
    }

    // 从指定配置目录加载地面规则配置
    public static GroundRules load(Path configDir) {
        return new GroundRules(configDir, DirtyShoeConfig.load(configDir, ClientRuntime.LOG::warn));
    }

    // 获取配置中的护甲沾灰开关默认值
    public boolean armorCheck() {
        return config.armorCheck;
    }

    // 获取配置中的虚拟状态图标显示开关
    public boolean showHudEffects() {
        return config.showHudEffects;
    }

    // 获取配置中的全局脏污速率倍率
    public double dirtRateMultiplier() {
        return config.dirtRateMultiplier;
    }

    // 获取配置中视为浑水的生物群系 ID 集合
    public Set<String> dirtyWaterBiomes() {
        return config.dirtyWaterBiomes;
    }

    // 异步持久化护甲沾灰开关配置
    public CompletableFuture<Boolean> saveArmorCheckAsync(boolean enabled) {
        return config.saveArmorCheckAsync(configDir, enabled, ClientRuntime.LOG::warn);
    }

    // 重读配置文件并清空方块倍率缓存（供资源重载时调用）
    public void reload() {
        config.reload(configDir, ClientRuntime.LOG::warn);
        factorCache.clear();
    }

    // 清空方块倍率缓存（资源重载或重进服务器标签更新后调用）
    public void invalidateCache() {
        factorCache.clear();
    }

    // 优先检测脚底薄层方块，避免 getOnPos() 穿透地毯与薄雪
    public double groundFactor(Level level, BlockPos feetPos, BlockPos onPos) {
        BlockState feetState = level.getBlockState(feetPos);

        return factor(isThinSurface(feetState) ? feetState : level.getBlockState(onPos));
    }

    // 判断脚底所在格是否为薄层表面方块
    private static boolean isThinSurface(BlockState state) {
        int colon;
        String id;
        String name;

        if (state.isAir() || !state.getFluidState().isEmpty()) return false;
        if (state.is(BlockTags.WOOL_CARPETS) || state.is(Blocks.MOSS_CARPET) || state.is(Blocks.SNOW)) return true;
        id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        colon = id.indexOf(':');
        name = colon >= 0 ? id.substring(colon + 1) : id;
        return name.equals("carpet") || name.endsWith("_carpet") || name.equals("leaf_litter") || name.equals("sculk_vein");
    }

    // 查询指定方块状态的沾灰倍率，命中引用哈希缓存时直接返回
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

    // 按显式配置覆盖、方块标签与方块名回退规则计算沾灰倍率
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
