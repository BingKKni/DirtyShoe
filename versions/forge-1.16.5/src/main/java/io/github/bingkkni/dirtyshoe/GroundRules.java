package io.github.bingkkni.dirtyshoe;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.bingkkni.dirtyshoe.core.SurfaceRules;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ITag;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.registry.Registry;
import net.minecraftforge.fml.loading.FMLPaths;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;

public final class GroundRules {
    public boolean armorCheck = true;
    public Map<String, Double> blocks = new LinkedHashMap<String, Double>();
    public Set<String> dirtyWaterBiomes = new LinkedHashSet<String>(Arrays.asList("minecraft:swamp", "minecraft:swamp_hills"));

    public static GroundRules load() {
        Path path = FMLPaths.CONFIGDIR.get().resolve("dirtyshoe.json");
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
        Path path = FMLPaths.CONFIGDIR.get().resolve("dirtyshoe.json");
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
        String id = Registry.BLOCK.getKey(state.getBlock()).toString();
        Double explicit = blocks.get(id);
        if (explicit != null && Double.isFinite(explicit)) return SurfaceRules.clampFactor(explicit);
        if (tag(state, "dirtyshoe:transparent") || tag(state, "forge:glass") || tag(state, "forge:glass_panes")) return .02;
        if (tag(state, "dirtyshoe:smooth")) return .5;
        if (tag(state, "dirtyshoe:very_dirty")) return 1.6;
        if (tag(state, "dirtyshoe:rough")) return 1.2;
        return SurfaceRules.factorByBlockName(id);
    }

    private boolean tag(BlockState state, String id) {
        ITag<Block> t = BlockTags.getAllTags().getTag(new ResourceLocation(id));
        return t != null && t.contains(state.getBlock());
    }
}
