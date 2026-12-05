package io.github.bingkkni.dirtyshoe;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.bingkkni.dirtyshoe.core.SurfaceRules;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ITag;
import net.minecraft.tags.ITagCollection;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.registry.Registry;
import net.minecraftforge.fml.loading.FMLPaths;

public final class GroundRules {
    private static final ResourceLocation TAG_TRANSPARENT = new ResourceLocation("dirtyshoe", "transparent");
    private static final ResourceLocation TAG_FORGE_GLASS = new ResourceLocation("forge", "glass");
    private static final ResourceLocation TAG_FORGE_GLASS_PANES = new ResourceLocation("forge", "glass_panes");
    private static final ResourceLocation TAG_SMOOTH = new ResourceLocation("dirtyshoe", "smooth");
    private static final ResourceLocation TAG_VERY_DIRTY = new ResourceLocation("dirtyshoe", "very_dirty");
    private static final ResourceLocation TAG_ROUGH = new ResourceLocation("dirtyshoe", "rough");

    public boolean armorCheck = true;
    public Map<String, Double> blocks = new LinkedHashMap<String, Double>();
    public Set<String> dirtyWaterBiomes = new LinkedHashSet<String>(Arrays.asList("minecraft:swamp", "minecraft:swamp_hills"));

    private transient Map<Block, Double> factorCache = new IdentityHashMap<Block, Double>();
    private transient ITagCollection<Block> cachedTagCollection;

    public static GroundRules load() {
        return load(FMLPaths.CONFIGDIR.get());
    }

    public static GroundRules load(Path configDir) {
        Path path = configDir.resolve("dirtyshoe.json");
        Gson gson = new GsonBuilder().setPrettyPrinting().create();
        try {
            if (Files.exists(path)) {
                String json = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
                GroundRules rules = gson.fromJson(json, GroundRules.class);
                if (rules != null && rules.blocks != null && rules.dirtyWaterBiomes != null) return rules;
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

    public void saveArmorCheck(boolean enabled) throws IOException {
        saveArmorCheck(FMLPaths.CONFIGDIR.get(), enabled);
    }

    public void saveArmorCheck(Path configDir, boolean enabled) throws IOException {
        Path path = configDir.resolve("dirtyshoe.json");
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
        } finally { Files.deleteIfExists(temp); }
    }

    public double factor(BlockState state) {
        Block block = state.getBlock();
        ITagCollection<Block> currentTags = BlockTags.getAllTags();
        if (factorCache == null) {
            factorCache = new IdentityHashMap<Block, Double>();
        }
        if (currentTags != cachedTagCollection) {
            cachedTagCollection = currentTags;
            factorCache.clear();
        }
        Double cached = factorCache.get(block);
        if (cached != null) return cached.doubleValue();
        double computed = computeFactor(block, currentTags);
        factorCache.put(block, Double.valueOf(computed));
        return computed;
    }

    private double computeFactor(Block block, ITagCollection<Block> tags) {
        String id = Registry.BLOCK.getKey(block).toString();
        Double explicit = blocks.get(id);
        if (explicit != null && Double.isFinite(explicit)) return SurfaceRules.clampFactor(explicit);
        if (hasTag(tags, block, TAG_TRANSPARENT) || hasTag(tags, block, TAG_FORGE_GLASS) || hasTag(tags, block, TAG_FORGE_GLASS_PANES)) return .02;
        if (hasTag(tags, block, TAG_SMOOTH)) return .5;
        if (hasTag(tags, block, TAG_VERY_DIRTY)) return 1.6;
        if (hasTag(tags, block, TAG_ROUGH)) return 1.2;
        return SurfaceRules.factorByBlockName(id);
    }

    private static boolean hasTag(ITagCollection<Block> tags, Block block, ResourceLocation id) {
        if (tags == null) return false;
        ITag<Block> t = tags.getTag(id);
        return t != null && t.contains(block);
    }
}
