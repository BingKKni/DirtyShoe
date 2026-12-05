package io.github.bingkkni.dirtyshoe;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.bingkkni.dirtyshoe.core.SurfaceRules;
import it.unimi.dsi.fastutil.objects.Reference2DoubleOpenHashMap;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;

public final class GroundRules {
    private static final TagKey<Block> TAG_TRANSPARENT = TagKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath("dirtyshoe", "transparent"));
    private static final TagKey<Block> TAG_GLASS_BLOCKS = TagKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath("c", "glass_blocks"));
    private static final TagKey<Block> TAG_GLASS_PANES = TagKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath("c", "glass_panes"));
    private static final TagKey<Block> TAG_SMOOTH = TagKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath("dirtyshoe", "smooth"));
    private static final TagKey<Block> TAG_VERY_DIRTY = TagKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath("dirtyshoe", "very_dirty"));
    private static final TagKey<Block> TAG_ROUGH = TagKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath("dirtyshoe", "rough"));

    public boolean armorCheck = true;
    public Map<String, Double> blocks = new LinkedHashMap<>();
    public Set<String> dirtyWaterBiomes = new LinkedHashSet<>(List.of("minecraft:swamp", "minecraft:mangrove_swamp"));
    private transient Reference2DoubleOpenHashMap<Block> factorCache;

    public static GroundRules load() {
        var path = FabricLoader.getInstance().getConfigDir().resolve("dirtyshoe.json");
        var gson = new GsonBuilder().setPrettyPrinting().create();
        try {
            if (Files.exists(path)) {
                GroundRules rules = gson.fromJson(Files.readString(path), GroundRules.class);
                if (rules != null && rules.blocks != null && rules.dirtyWaterBiomes != null) return rules;
            }
            GroundRules rules = new GroundRules();
            Files.createDirectories(path.getParent());
            Files.writeString(path, gson.toJson(rules));
            return rules;
        } catch (Exception ex) {
            DirtyShoeClient.LOG.warn("Unable to read dirtyshoe.json; using built-in surface rules", ex);
            return new GroundRules();
        }
    }
    public void saveArmorCheck(boolean enabled) throws IOException {
        var path = FabricLoader.getInstance().getConfigDir().resolve("dirtyshoe.json");
        var gson = new GsonBuilder().setPrettyPrinting().create();
        // Preserve other settings, including changes made on disk during this session.
        JsonObject config = Files.exists(path)
            ? JsonParser.parseString(Files.readString(path)).getAsJsonObject()
            : gson.toJsonTree(this).getAsJsonObject();
        config.addProperty("armorCheck", enabled);
        Files.createDirectories(path.getParent());
        var temp = Files.createTempFile(path.getParent(), "dirtyshoe-", ".tmp");
        try {
            Files.writeString(temp, gson.toJson(config));
            try { Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException ex) { Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING); }
            armorCheck = enabled;
        } finally { Files.deleteIfExists(temp); }
    }
    public void invalidateCache() {
        if (factorCache != null) factorCache.clear();
    }
    private Reference2DoubleOpenHashMap<Block> cache() {
        if (factorCache == null) {
            factorCache = new Reference2DoubleOpenHashMap<>();
            factorCache.defaultReturnValue(Double.NaN);
        }
        return factorCache;
    }
    public double factor(BlockState state) {
        Block block = state.getBlock();
        var map = cache();
        double cached = map.getDouble(block);
        if (!Double.isNaN(cached)) return cached;
        double computed = computeFactor(state, block);
        map.put(block, computed);
        return computed;
    }
    private double computeFactor(BlockState state, Block block) {
        String id = BuiltInRegistries.BLOCK.getKey(block).toString();
        Double explicit = blocks.get(id);
        if (explicit != null && Double.isFinite(explicit)) return SurfaceRules.clampFactor(explicit);
        if (state.is(TAG_TRANSPARENT) || state.is(TAG_GLASS_BLOCKS) || state.is(TAG_GLASS_PANES)) return .02;
        if (state.is(TAG_SMOOTH)) return .5;
        if (state.is(TAG_VERY_DIRTY)) return 1.6;
        if (state.is(TAG_ROUGH)) return 1.2;
        return SurfaceRules.factorByBlockName(id);
    }
}
