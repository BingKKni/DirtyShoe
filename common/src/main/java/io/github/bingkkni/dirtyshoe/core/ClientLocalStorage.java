package io.github.bingkkni.dirtyshoe.core;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;
import java.util.function.BiConsumer;
import static io.github.bingkkni.dirtyshoe.core.DirtyShoeCodec.*;

public final class ClientLocalStorage {
    private final Path root;
    private final BiConsumer<String, Throwable> warning;
    public ClientLocalStorage(Path gameDir) { this(gameDir, WorldDirtyStorage::warn); }
    public ClientLocalStorage(Path gameDir, BiConsumer<String, Throwable> warning) {
        root = gameDir.resolve("dirtyshoe").resolve("servers"); this.warning = warning;
    }
    public Path path(String serverAddress, UUID playerUuid) {
        return root.resolve(AtomicFiles.sha256Hex(AtomicFiles.normalizeServerKey(serverAddress))).resolve(playerUuid + ".dat");
    }
    public ClientServerPersistenceData load(String serverAddress, UUID uuid) {
        Path file = path(serverAddress, uuid);
        try { byte[] data = WorldDirtyStorage.readBounded(file); return data == null ? null : decodeClientServerData(data); }
        catch (IOException | RuntimeException ex) { warning.accept("Cannot load " + file, ex); return null; }
    }
    public boolean save(String serverAddress, UUID uuid, ClientServerPersistenceData data) {
        Path file = path(serverAddress, uuid);
        try { AtomicFiles.writeAtomic(file, encodeClientServerData(data)); return true; }
        catch (IOException | RuntimeException ex) { warning.accept("Cannot save " + file, ex); return false; }
    }
}
