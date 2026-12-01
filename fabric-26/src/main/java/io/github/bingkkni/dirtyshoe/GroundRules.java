package io.github.bingkkni.dirtyshoe;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.StandardCopyOption;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.state.BlockState;
import java.nio.file.Files;
import java.util.*;

public final class GroundRules {
    public boolean armorCheck = true;
    public Map<String, Double> blocks = new LinkedHashMap<>();
    public Set<String> dirtyWaterBiomes = new LinkedHashSet<>(List.of("minecraft:swamp", "minecraft:mangrove_swamp"));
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
    public double factor(BlockState state) {
        String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        Double explicit = blocks.get(id);
        if (explicit != null && Double.isFinite(explicit)) return Math.clamp(explicit, 0, 10);
        if (tag(state, "dirtyshoe:transparent") || tag(state, "c:glass_blocks") || tag(state, "c:glass_panes")) return .02;
        if (tag(state, "dirtyshoe:smooth")) return .5;
        if (tag(state, "dirtyshoe:very_dirty")) return 1.6;
        if (tag(state, "dirtyshoe:rough")) return 1.2;
        String name = id.substring(id.indexOf(':') + 1);
        if (name.contains("glass") || name.equals("ice") || name.endsWith("_ice")) return .02;
        if (name.startsWith("smooth_") || name.startsWith("polished_")) return .5;
        if (name.equals("netherrack") || name.equals("soul_sand") || name.equals("soul_soil") || name.equals("mud") || name.equals("muddy_mangrove_roots")) return 1.6;
        if (name.contains("dirt") || name.equals("farmland") || name.equals("podzol") || name.equals("mycelium")) return 1.5;
        if (name.equals("sand") || name.equals("red_sand")) return 1.4;
        if (name.equals("gravel") || name.equals("clay")) return 1.3;
        if (name.contains("cobblestone") || name.contains("mossy") || name.contains("grass_block") || name.endsWith("leaves") || name.contains("basalt")) return 1.2;
        return 1;
    }
    private boolean tag(BlockState state, String id) { return state.is(TagKey.create(Registries.BLOCK, Identifier.parse(id))); }
}
