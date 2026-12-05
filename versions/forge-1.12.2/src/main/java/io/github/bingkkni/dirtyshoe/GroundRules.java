package io.github.bingkkni.dirtyshoe;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.bingkkni.dirtyshoe.core.SurfaceRules;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;
import net.minecraft.block.Block;
import net.minecraft.block.BlockStone;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.util.ResourceLocation;

public final class GroundRules {
    public boolean armorCheck = true;
    public Map<String, Double> blocks = new LinkedHashMap<String, Double>();
    public Set<String> dirtyWaterBiomes = new LinkedHashSet<String>(Arrays.asList("minecraft:swampland", "minecraft:mutated_swampland"));
    private transient IdentityHashMap<Block, Double> factorCache;

    public static GroundRules load(File configDir) {
        Path path = new File(configDir, "dirtyshoe.json").toPath();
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
        } finally { Files.deleteIfExists(temp); }
    }

    public double factor(IBlockState state) {
        Block block = state.getBlock();
        if (block == Blocks.STONE && !blocks.containsKey("minecraft:stone")) {
            BlockStone.EnumType variant = state.getValue(BlockStone.VARIANT);
            if (variant == BlockStone.EnumType.GRANITE_SMOOTH
                    || variant == BlockStone.EnumType.DIORITE_SMOOTH
                    || variant == BlockStone.EnumType.ANDESITE_SMOOTH) {
                return 0.5;
            }
        }
        if (factorCache == null) factorCache = new IdentityHashMap<Block, Double>();
        Double cached = factorCache.get(block);
        if (cached != null) return cached.doubleValue();
        ResourceLocation key = block.getRegistryName();
        String id = key == null ? "" : key.toString();
        Double explicit = blocks.get(id);
        double resolved = (explicit != null && Double.isFinite(explicit.doubleValue()))
            ? SurfaceRules.clampFactor(explicit.doubleValue())
            : SurfaceRules.factorByBlockName(id);
        factorCache.put(block, Double.valueOf(resolved));
        return resolved;
    }
}
