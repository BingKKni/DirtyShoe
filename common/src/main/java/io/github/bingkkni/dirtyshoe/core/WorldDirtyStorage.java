package io.github.bingkkni.dirtyshoe.core;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import static io.github.bingkkni.dirtyshoe.core.DirtyShoeCodec.*;

/** All operations fail closed to clean state; failed saves remain dirty in the server core. */
public final class WorldDirtyStorage {
    private final Path root;
    private final BiConsumer<String, Throwable> warning;
    public WorldDirtyStorage(Path overworldRoot) { this(overworldRoot, WorldDirtyStorage::warn); }
    public WorldDirtyStorage(Path overworldRoot, BiConsumer<String, Throwable> warning) {
        this.root = overworldRoot.resolve("dirtyshoe"); this.warning = warning;
    }
    static void warn(String message, Throwable error) { Logger.getLogger("DirtyShoe").log(Level.WARNING, message, error); }
    public Path playerPath(UUID uuid) { return root.resolve("players").resolve(uuid.toString() + ".dat"); }
    public Path armorPath() { return root.resolve("armor.dat"); }
    static byte[] readBounded(Path path) throws IOException {
        if (Files.exists(path) && Files.size(path) > MAX_ENCODED_BYTES) throw new IOException("Storage file exceeds limit");
        return AtomicFiles.readIfExists(path);
    }
    public PlayerPersistenceData loadPlayer(UUID uuid) {
        try { byte[] bytes = readBounded(playerPath(uuid)); return bytes == null ? PlayerPersistenceData.empty() : decodePlayerData(bytes); }
        catch (IOException | RuntimeException ex) { warning.accept("Cannot load " + playerPath(uuid), ex); return PlayerPersistenceData.empty(); }
    }
    public boolean savePlayer(UUID uuid, PlayerPersistenceData data) {
        try { AtomicFiles.writeAtomic(playerPath(uuid), encodePlayerData(data)); return true; }
        catch (IOException | RuntimeException ex) { warning.accept("Cannot save " + playerPath(uuid), ex); return false; }
    }
    public Map<String, SoilLayer> loadArmor() {
        try { byte[] bytes = readBounded(armorPath()); return bytes == null ? new LinkedHashMap<String, SoilLayer>() : decodeArmorStore(bytes); }
        catch (IOException | RuntimeException ex) { warning.accept("Cannot load " + armorPath(), ex); return new LinkedHashMap<String, SoilLayer>(); }
    }
    public boolean saveArmor(Map<String, SoilLayer> armor) {
        try { AtomicFiles.writeAtomic(armorPath(), encodeArmorStore(armor)); return true; }
        catch (IOException | RuntimeException ex) { warning.accept("Cannot save " + armorPath(), ex); return false; }
    }
}
