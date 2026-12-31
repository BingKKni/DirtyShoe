package io.github.bingkkni.dirtyshoe.bukkit;

import io.github.bingkkni.dirtyshoe.core.physics.LegKinematics.Cell;
import io.github.bingkkni.dirtyshoe.core.physics.LegKinematics.Medium;
import io.github.bingkkni.dirtyshoe.core.physics.LegKinematics;
import io.github.bingkkni.dirtyshoe.core.physics.MediumContact;
import io.github.bingkkni.dirtyshoe.core.physics.PlayerSimulation;
import io.github.bingkkni.dirtyshoe.core.server.DirtyShoeServerCore;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.HeightMap;
import org.bukkit.Keyed;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Levelled;
import org.bukkit.block.data.Lightable;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.block.data.type.Snow;

// 单次配置生命周期内缓存材质命中结果
final class Environment {
    // 原版介质参数
    private static final class Const {
        static final double SUPPORT_OFFSET = 1.0E-5; // 脚下支撑面偏移
        static final double RAIN = 0.75; // 普通降雨强度
        static final double FREEZING = 0.15; // 降雪温度边界
        static final int MANGROVE = 0x3A7A6A; // 红树林水色
        static final int FALLING = 8; // 流体下落等级起点
        static final double HEIGHT = 9.0; // 流体高度换算基数

        private Const() {}
    }

    private final DirtyShoeConfig config;
    private final Supplier<DirtyShoeServerCore> coreSupplier;
    private final Map<Material, Double> factors = new HashMap<>();

    // 重载时连同缓存整体替换
    Environment(DirtyShoeConfig config) {
        this(config, () -> null);
    }

    // 绑定配置与可选的服务端核心以接入公开 API 环境规则
    Environment(DirtyShoeConfig config, Supplier<DirtyShoeServerCore> coreSupplier) {
        this.config = config;
        this.coreSupplier = coreSupplier;
    }

    // 清空静态方块倍率缓存以立即生效 API 覆写变化
    void clearCache() {
        factors.clear();
    }

    // 优先命中公开 API 静态方块覆写，否则首次遇到材质时遍历已注册方块标签
    private double factor(Material material) {
        String id = material.getKey().toString();
        Double override;
        DirtyShoeServerCore active = coreSupplier.get();
        List<String> tags = new ArrayList<>();

        override = active == null ? null : active.customGroundFactor(id);
        if (override != null && Double.isFinite(override)) {
            return Math.max(0.0, Math.min(PlayerSimulation.RuntimeModifiers.Const.MAX_DIRT_MULTIPLIER, override));
        }
        if (!config.blocks.containsKey(id)) {
            for (Tag<Material> tag : Bukkit.getTags(Tag.REGISTRY_BLOCKS, Material.class)) {
                if (tag.isTagged(material)) tags.add(tag.getKey().toString());
            }
        }
        return config.blockFactor(id, tags);
    }

    // 薄层优先，非整格地面按脚下实际高度定位
    double ground(Location location) {
        Block feet = location.getBlock();
        Material type = feet.getType();
        String name = type.name();

        if (!(type == Material.SNOW || name.equals("CARPET") || name.endsWith("_CARPET") || name.equals("LEAF_LITTER")
                || name.equals("SCULK_VEIN")) || feet.isLiquid() || water(type, feet.getBlockData())) {
            // 微幅下移以命中支撑面所在格
            type = support(location).getType();
        }
        return factors.computeIfAbsent(type, this::factor);
    }

    // 栅栏和墙的碰撞面可能高于方块所在格
    private static Block support(Location location) {
        // 用脚底微小偏移定位支撑格
        Block surface = location.clone().subtract(0, Const.SUPPORT_OFFSET, 0).getBlock();
        Block below;

        if (!surface.isPassable() || surface.getY() <= location.getWorld().getMinHeight()) return surface;
        below = surface.getRelative(0, -1, 0);
        // 只接受确实延伸到脚底的下层碰撞面
        return below.getBoundingBox().getMaxY() >= location.getY() - Const.SUPPORT_OFFSET ? below : surface;
    }

    // 世界注册名和自定义名称优先于环境默认值
    DirtyShoeConfig.DimensionClimate climate(World world) {
        String key = PlatformApi.key(world);

        if (!config.dimensions.containsKey(key)) key = world.getName();
        if (!config.dimensions.containsKey(key)) {
            key = switch (world.getEnvironment()) {
                case NETHER -> "minecraft:the_nether";
                case THE_END -> "minecraft:the_end";
                default -> "minecraft:overworld";
            };
        }
        return config.dimensionClimate(key);
    }

    // 通过公共键接口避免群系从枚举改为接口时发生链接错误
    private static String biome(Keyed biome) {
        return biome.getKey().toString();
    }

    // 检查遮挡、温度和干燥群系
    static double rain(World world, Location location, Boolean raining) {
        Block block;
        String name;

        if (raining != null) return raining ? world.isThundering() ? 1 : Const.RAIN : 0;
        if (!world.hasStorm() || world.getEnvironment() == World.Environment.NETHER
                || world.getEnvironment() == World.Environment.THE_END) return 0;
        if (world.getHighestBlockYAt(location.getBlockX(), location.getBlockZ(), HeightMap.MOTION_BLOCKING)
                > location.getBlockY()) return 0;
        block = location.getBlock();
        name = biome(block.getBiome());
        if (block.getTemperature() < Const.FREEZING || block.getHumidity() <= 0 || name.contains("desert")
                || name.contains("badlands") || name.contains("savanna") || name.contains("snowy")) return 0;
        return world.isThundering() ? 1 : Const.RAIN;
    }

    // 识别含水方块和水下植被
    private static boolean water(Material type, BlockData data) {
        return type == Material.WATER || type == Material.BUBBLE_COLUMN || type == Material.KELP || type == Material.KELP_PLANT
            || type == Material.SEAGRASS || type == Material.TALL_SEAGRASS || data instanceof Waterlogged wet && wet.isWaterlogged();
    }

    // 不为边界采样加载新区块
    void fill(World world, int x, int y, int z, Cell out) {
        int level;
        int defaultColor;
        boolean lava;
        boolean defaultDirty;
        Block block;
        Block above;
        Material type;
        BlockData data;
        String biome;
        DirtyShoeServerCore active;

        // 将方块横坐标映射为区块坐标
        if (y < world.getMinHeight() || y >= world.getMaxHeight() || !world.isChunkLoaded(x >> 4, z >> 4)) return;
        block = world.getBlockAt(x, y, z);
        type = block.getType();
        if (type.isAir()) return;
        data = block.getBlockData();
        if (type == Material.FIRE || type == Material.SOUL_FIRE
                || (type == Material.CAMPFIRE || type == Material.SOUL_CAMPFIRE) && data instanceof Lightable lit && lit.isLit()) {
            out.setFire(y);
            return;
        }
        if (type == Material.POWDER_SNOW) {
            out.powderSnow = true;
            // 细雪占满整格
            out.snowTop = y + 1;
        } else if (data instanceof Snow snow) {
            out.snow = true;
            // 折算雪层顶面的世界高度
            out.snowTop = y + (double) snow.getLayers() / snow.getMaximumLayers();
        }
        level = data instanceof Levelled levels ? levels.getLevel() : 0;
        if (type == Material.WATER_CAULDRON && level > 0) {
            out.fluid = Medium.WATER;
            // 使用核心内腔几何参数
            out.fluidBottom = y + LegKinematics.Const.CAULDRON_BOTTOM;
            out.fluidTop = LegKinematics.cauldronTop(y, level);
            out.fluidInset = LegKinematics.Const.CAULDRON_INSET;
            return;
        }
        lava = type == Material.LAVA;
        if (!lava && !water(type, data)) return;
        out.fluid = lava ? Medium.LAVA : Medium.WATER;
        out.fluidBottom = y;
        // 下落流体按源头高度处理，连续液柱填满当前格
        out.fluidTop = y + (Const.FALLING - (level < Const.FALLING ? level : 0)) / Const.HEIGHT;
        if (y + 1 < world.getMaxHeight()) {
            above = block.getRelative(0, 1, 0);
            // 上格存在同类流体时液面延伸到格顶
            if (lava ? above.getType() == Material.LAVA : water(above.getType(), above.getBlockData())) out.fluidTop = y + 1;
        }
        if (lava) return;
        biome = biome(block.getBiome());
        defaultDirty = config.dirtyWaterBiomes.contains(biome);
        defaultColor = defaultDirty
            ? (biome.equals("minecraft:mangrove_swamp") ? Const.MANGROVE : MediumContact.Const.DEFAULT_WATER_COLOR) : 0;
        active = coreSupplier.get();
        if (active != null && active.hasWaterRules()) {
            active.applyWaterDecision(BukkitBridge.semanticDimension(world), world.getUID().toString(),
                x, y, z, defaultDirty, defaultColor, out);
        } else if (defaultDirty) {
            // 浑水同时参与普通水接触和染色
            out.fluid |= Medium.DIRTY_WATER;
            out.waterColor = defaultColor;
        }
    }
}
