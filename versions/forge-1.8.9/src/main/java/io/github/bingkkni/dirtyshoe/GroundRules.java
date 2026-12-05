package io.github.bingkkni.dirtyshoe;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.bingkkni.dirtyshoe.core.SurfaceRules;
import net.minecraft.block.Block;
import net.minecraft.block.BlockRedSandstone;
import net.minecraft.block.BlockSandStone;
import net.minecraft.block.BlockStone;
import net.minecraft.block.BlockStoneBrick;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.util.ResourceLocation;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;

public final class GroundRules {
    private static final Double VARIANT_DEPENDENT = Double.valueOf(-1.0);
    public boolean armorCheck = true;
    public Map<String, Double> blocks = new LinkedHashMap<String, Double>();
    public Set<String> dirtyWaterBiomes = new LinkedHashSet<String>(Arrays.asList("swampland", "swampland m", "minecraft:swampland"));
    private transient IdentityHashMap<Block, Double> factorCache = new IdentityHashMap<Block, Double>();

    public void clearCache() {
        if (factorCache != null) factorCache.clear();
    }

    public static GroundRules load(File configDir) {
        Path path = new File(configDir, "dirtyshoe.json").toPath();
        Gson gson = new GsonBuilder().setPrettyPrinting().create();
        try {
            if (Files.exists(path)) {
                String json = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
                GroundRules rules = gson.fromJson(json, GroundRules.class);
                if (rules != null && rules.blocks != null && rules.dirtyWaterBiomes != null) {
                    rules.clearCache();
                    return rules;
                }
            }
            GroundRules rules = new GroundRules();
            Files.createDirectories(path.getParent());
            Files.write(path, gson.toJson(rules).getBytes(StandardCharsets.UTF_8));
            return rules;
        } catch (Exception ex) {
            DirtyShoeClient.LOG.warn("Unable to read dirtyshoe.json; using built-in surface rules", ex);
            return new GroundRules();
        }
    }

    public void saveArmorCheck(File configDir, boolean enabled) throws IOException {
        Path path = new File(configDir, "dirtyshoe.json").toPath();
        Gson gson = new GsonBuilder().setPrettyPrinting().create();
        JsonObject config = Files.exists(path)
            ? new JsonParser().parse(new String(Files.readAllBytes(path), StandardCharsets.UTF_8)).getAsJsonObject()
            : gson.toJsonTree(this).getAsJsonObject();
        config.addProperty("armorCheck", enabled);
        Files.createDirectories(path.getParent());
        Path temp = Files.createTempFile(path.getParent(), "dirtyshoe-", ".tmp");
        try {
            Files.write(temp, gson.toJson(config).getBytes(StandardCharsets.UTF_8));
            try { Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException ex) { Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING); }
            armorCheck = enabled;
            clearCache();
        } finally { Files.deleteIfExists(temp); }
    }

    public double factor(IBlockState state) {
        if (state == null) return 1.0;
        Block block = state.getBlock();
        IdentityHashMap<Block, Double> cache = factorCache;
        if (cache == null) {
            cache = new IdentityHashMap<Block, Double>();
            factorCache = cache;
        }
        Double cached = cache.get(block);
        if (cached == null) {
            cached = resolveBlockFactor(block);
            cache.put(block, cached);
        }
        if (cached != VARIANT_DEPENDENT) return cached.doubleValue();
        return resolveVariantFactor(block, state);
    }

    private Double resolveBlockFactor(Block block) {
        ResourceLocation key = Block.blockRegistry.getNameForObject(block);
        String id = key == null ? "" : key.toString();
        Double explicit = blocks.get(id);
        if (explicit != null && Double.isFinite(explicit)) {
            return Double.valueOf(SurfaceRules.clampFactor(explicit));
        }
        if (block == Blocks.stone || block == Blocks.sandstone || block == Blocks.red_sandstone || block == Blocks.stonebrick) {
            return VARIANT_DEPENDENT;
        }
        return Double.valueOf(SurfaceRules.factorByBlockName(id));
    }

    private double resolveVariantFactor(Block block, IBlockState state) {
        try {
            if (block == Blocks.stone) {
                BlockStone.EnumType variant = state.getValue(BlockStone.VARIANT);
                if (variant == BlockStone.EnumType.GRANITE_SMOOTH
                        || variant == BlockStone.EnumType.DIORITE_SMOOTH
                        || variant == BlockStone.EnumType.ANDESITE_SMOOTH) {
                    return 0.5;
                }
                return 1.0;
            }
            if (block == Blocks.sandstone) {
                return state.getValue(BlockSandStone.TYPE) == BlockSandStone.EnumType.SMOOTH ? 0.5 : 1.0;
            }
            if (block == Blocks.red_sandstone) {
                return state.getValue(BlockRedSandstone.TYPE) == BlockRedSandstone.EnumType.SMOOTH ? 0.5 : 1.0;
            }
            if (block == Blocks.stonebrick) {
                return state.getValue(BlockStoneBrick.VARIANT) == BlockStoneBrick.EnumType.MOSSY ? 1.2 : 1.0;
            }
        } catch (RuntimeException ignored) {}
        return 1.0;
    }
}
