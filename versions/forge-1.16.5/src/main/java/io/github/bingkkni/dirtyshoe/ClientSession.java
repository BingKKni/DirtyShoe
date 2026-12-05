package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.*;
import static io.github.bingkkni.dirtyshoe.core.DirtyShoeCodec.*;
import static io.github.bingkkni.dirtyshoe.core.DirtyShoeProtocol.*;
import java.io.IOException;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.server.integrated.IntegratedServer;

/** One connection, two mutually exclusive persistence authorities. Main client thread only. */
public final class ClientSession {
    private final DirtyShoeEngine engine;
    private final ClientLocalStorage storage = new ClientLocalStorage(ClientPlatform.gameDir());
    public final Map<UUID, RemoteVisual> remoteVisuals = new HashMap<UUID, RemoteVisual>();
    private boolean synced, restored, localLoaded, dead, closed;
    private int ticks;
    private Object dimension, world;
    private String serverKey;
    private UUID uuid;
    private byte[] lastSent;
    private final Queue<CommandResult> pendingCommands = new ArrayDeque<CommandResult>();
    private String equipmentKey = "";

    // Revision stamp for SyncSelf so unchanged state skips array copying and Deflater.
    private boolean hasStamp;
    private long stampInnerVer, stampOuterVer, stampBootsVer, stampLegsVer, stampContacts;
    private long stampDustBits, stampStain0Bits, stampStain1Bits;
    private boolean stampArmorCheck;
    private String stampBootsId, stampLegsId;
    private Climate.Snapshot stampClimate;

    // Volatile snapshot for JVM shutdown hook without touching Minecraft/GL off-thread.
    private volatile ClientServerPersistenceData lastLocalSnapshot;
    private volatile boolean localDirtySinceSave;

    public ClientSession(DirtyShoeEngine engine) { this.engine = engine; }
    public boolean serverSynced() { return synced; }

    private void resetSyncStamp() {
        hasStamp = false;
        lastSent = null;
        stampClimate = null;
    }

    private static void send(Message message) {
        if (!ClientPlatform.connected()) return;
        try { DirtyShoeNetwork.sendToServer(DirtyShoeProtocol.encode(message)); }
        catch (IOException | RuntimeException ex) { DirtyShoeClient.LOG.warn("Cannot send DirtyShoe state", ex); }
    }

    public void onPayload(byte[] bytes) {
        try {
            Message msg = DirtyShoeProtocol.decode(bytes);
            if (msg instanceof ServerHello) {
                ServerHello hello = (ServerHello) msg;
                if (hello.protocolVersion != PROTOCOL_VERSION) {
                    ClientPlatform.tell(DirtyCommands.tr("dirtyshoe.command.protocol_mismatch"));
                    return;
                }
                if (!synced) {
                    if (localLoaded) saveLocal();
                    localLoaded = false;
                    lastLocalSnapshot = null;
                    localDirtySinceSave = false;
                    synced = true;
                    restored = false;
                    engine.soil.clearSkinOnly();
                    engine.climate.clear();
                    engine.equipment.serverMode();
                    engine.teleport();
                    engine.refreshTextures = true;
                    resetSyncStamp();
                }
                send(new ClientHello(PROTOCOL_VERSION));
            } else if (synced && msg instanceof RestoreSelf) {
                RestoreSelf restore = (RestoreSelf) msg;
                restore.playerData.applyTo(engine.soil, engine.climate);
                for (Map.Entry<String, SoilLayer> entry : restore.armorById.entrySet()) {
                    engine.equipment.hydrate(entry.getKey(), entry.getValue());
                }
                restored = true;
                dead = false;
                engine.teleport();
                engine.refreshTextures = true;
                resetSyncStamp();
            } else if (synced && msg instanceof ArmorData) {
                ArmorData armor = (ArmorData) msg;
                engine.equipment.hydrate(armor.armorId, armor.soil);
            } else if (synced && msg instanceof RemoteVisual) {
                RemoteVisual visual = (RemoteVisual) msg;
                remoteVisuals.put(visual.playerUuid, visual);
            } else if (synced && msg instanceof RemoteClear) {
                UUID id = ((RemoteClear) msg).playerUuid;
                remoteVisuals.remove(id);
                engine.textures.removePlayer(id);
            } else if (synced && msg instanceof CommandResult) {
                CommandResult result = (CommandResult) msg;
                if (result.success) {
                    pendingCommands.add(result);
                    applyPendingCommands();
                } else {
                    ClientPlatform.tell(DirtyShoeServerCore.DENIED.equals(result.message)
                        ? DirtyCommands.tr("dirtyshoe.command.denied")
                        : result.message);
                }
            }
        } catch (IOException | RuntimeException ex) {
            DirtyShoeClient.LOG.warn("Invalid server DirtyShoe payload", ex);
        }
    }

    public boolean beforeTick() {
        ticks++;
        Minecraft mc = Minecraft.getInstance();
        if (uuid == null) { uuid = ClientPlatform.uuid(); serverKey = ClientPlatform.serverKey(); }
        Object now = ClientPlatform.dimension();
        Object nowWorld = ClientPlatform.worldToken();
        if (dimension != null) {
            if (!dimension.equals(now)) {
                engine.equipment.memory.onDimensionChanged();
                engine.teleport();
                remoteVisuals.clear();
                engine.textures.clearPlayers();
            } else if (world != nowWorld) {
                // Same-dimension respawn creates a new ClientWorld; preserve PluginArmorMemory drops!
                engine.teleport();
                remoteVisuals.clear();
                engine.textures.clearPlayers();
                engine.refreshTextures = true;
            }
        }
        dimension = now;
        world = nowWorld;
        engine.equipment.tick(mc);

        if (mc.player != null && mc.player.isDeadOrDying()) {
            death();
            return false;
        }
        if (dead) {
            dead = false;
            engine.teleport();
            engine.refreshTextures = true;
            resetSyncStamp();
        }

        if (!synced && !localLoaded && ticks >= 20) {
            localLoaded = true;
            ClientServerPersistenceData data = storage.load(serverKey, uuid);
            if (data != null) {
                data.player.applyTo(engine.soil, engine.climate);
                engine.equipment.memory.restoreEquipped(data.boots, data.leggings);
            }
            captureLocalSnapshot();
            localDirtySinceSave = false;
            engine.teleport();
            engine.refreshTextures = true;
        }
        EquipmentTracker.Piece boots = engine.equipment.boots(), legs = engine.equipment.leggings();
        String key = (boots == null ? "" : boots.id()) + "/" + (legs == null ? "" : legs.id());
        if (!equipmentKey.equals(key)) { equipmentKey = key; flush(); }
        if (ticks % 20 == 0) {
            engine.textures.prunePlayers();
            remoteVisuals.keySet().removeIf(id -> !ClientPlatform.present(id));
        }
        applyPendingCommands();
        // Null armor fields request authority without ever transmitting clean placeholders.
        if (synced && restored && ticks % 10 == 0 && (!engine.equipment.ready(boots) || !engine.equipment.ready(legs))) {
            resetSyncStamp();
            flush();
        }
        return synced ? restored && engine.equipment.ready(boots) && engine.equipment.ready(legs) : localLoaded;
    }

    public void afterTick() {
        if (synced) {
            if (ticks % 10 == 0) flush();
        } else if (localLoaded) {
            if (ticks % 20 == 0) {
                captureLocalSnapshot();
                localDirtySinceSave = true;
            }
            if (ticks % 600 == 0) saveLocal();
        }
    }

    public void death() {
        if (dead) return;
        dead = true;
        engine.soil.clearSkinOnly();
        engine.climate.clear();
        engine.teleport();
        engine.refreshTextures = true;
        if (!synced && localLoaded) {
            captureLocalSnapshot();
            localDirtySinceSave = true;
        }
    }

    private static boolean sameClimate(Climate.Snapshot a, Climate.Snapshot b) {
        if (a == null || b == null) return false;
        double ageA = a.waterAge >= 60.0 ? 60.0 : a.waterAge;
        double ageB = b.waterAge >= 60.0 ? 60.0 : b.waterAge;
        if (Double.doubleToLongBits(ageA) != Double.doubleToLongBits(ageB)) return false;
        if (Double.doubleToLongBits(a.rainBonus) != Double.doubleToLongBits(b.rainBonus)) return false;
        if (Double.doubleToLongBits(a.snowBonus) != Double.doubleToLongBits(b.snowBonus)) return false;
        if (Double.doubleToLongBits(a.lavaProtection) != Double.doubleToLongBits(b.lavaProtection)) return false;
        if (Double.doubleToLongBits(a.activity) != Double.doubleToLongBits(b.activity)) return false;
        if (a.wasWater != b.wasWater || a.wasLava != b.wasLava || a.wasRain != b.wasRain || a.wasSnow != b.wasSnow) return false;
        if (Double.doubleToLongBits(a.automaticWet) != Double.doubleToLongBits(b.automaticWet)) return false;
        if (Double.doubleToLongBits(a.automaticDry) != Double.doubleToLongBits(b.automaticDry)) return false;
        if (Double.doubleToLongBits(a.wet) != Double.doubleToLongBits(b.wet)) return false;
        if (Double.doubleToLongBits(a.dry) != Double.doubleToLongBits(b.dry)) return false;
        if (a.wetManualLevel != b.wetManualLevel || a.dryManualLevel != b.dryManualLevel) return false;
        if (Double.doubleToLongBits(a.wetManualRemaining) != Double.doubleToLongBits(b.wetManualRemaining)) return false;
        if (Double.doubleToLongBits(a.dryManualRemaining) != Double.doubleToLongBits(b.dryManualRemaining)) return false;
        boolean activeStepClock = a.rainBonus > 0 || a.snowBonus > 0 || a.lavaProtection > 0
            || a.wasRain || a.wasSnow || a.wasLava;
        return !activeStepClock || Double.doubleToLongBits(a.interval) == Double.doubleToLongBits(b.interval);
    }

    private boolean unchangedSinceLastSync(String bId, SoilLayer bSoil, String lId, SoilLayer lSoil, Climate.Snapshot climateSnap) {
        if (!hasStamp || lastSent == null) return false;
        long bVer = bSoil == null ? -1L : bSoil.version;
        long lVer = lSoil == null ? -1L : lSoil.version;
        return stampInnerVer == engine.soil.inner.version
            && stampOuterVer == engine.soil.outer.version
            && stampBootsVer == bVer
            && stampLegsVer == lVer
            && stampArmorCheck == engine.soil.armorCheck
            && stampContacts == engine.soil.contacts()
            && stampDustBits == Double.doubleToLongBits(engine.soil.dustBudget())
            && stampStain0Bits == Double.doubleToLongBits(engine.soil.stainBudget(0))
            && stampStain1Bits == Double.doubleToLongBits(engine.soil.stainBudget(1))
            && Objects.equals(stampBootsId, bId)
            && Objects.equals(stampLegsId, lId)
            && sameClimate(stampClimate, climateSnap);
    }

    private void recordSyncStamp(String bId, SoilLayer bSoil, String lId, SoilLayer lSoil, Climate.Snapshot climateSnap) {
        hasStamp = true;
        stampInnerVer = engine.soil.inner.version;
        stampOuterVer = engine.soil.outer.version;
        stampBootsVer = bSoil == null ? -1L : bSoil.version;
        stampLegsVer = lSoil == null ? -1L : lSoil.version;
        stampArmorCheck = engine.soil.armorCheck;
        stampContacts = engine.soil.contacts();
        stampDustBits = Double.doubleToLongBits(engine.soil.dustBudget());
        stampStain0Bits = Double.doubleToLongBits(engine.soil.stainBudget(0));
        stampStain1Bits = Double.doubleToLongBits(engine.soil.stainBudget(1));
        stampBootsId = bId;
        stampLegsId = lId;
        stampClimate = climateSnap;
    }

    public void flush() {
        if (!synced || !restored || dead || !ClientPlatform.connected()) return;
        EquipmentTracker.Piece b = engine.equipment.boots(), l = engine.equipment.leggings();
        String bId = b == null || !engine.equipment.ready(b) ? null : b.id();
        SoilLayer bSoil = bId == null ? null : b.soil();
        String lId = l == null || !engine.equipment.ready(l) ? null : l.id();
        SoilLayer lSoil = lId == null ? null : l.soil();
        Climate.Snapshot climateSnap = engine.climate.snapshot();
        if (unchangedSinceLastSync(bId, bSoil, lId, lSoil, climateSnap)) return;
        try {
            // Never upload an unknown ID, even if a clean placeholder already exists for rendering.
            byte[] data = DirtyShoeProtocol.encode(new SyncSelf(
                PlayerPersistenceData.capture(engine.soil, engine.climate),
                bId, bSoil, lId, lSoil));
            if (!Arrays.equals(data, lastSent)) {
                DirtyShoeNetwork.sendToServer(data);
                lastSent = data;
            }
            recordSyncStamp(bId, bSoil, lId, lSoil, climateSnap);
        } catch (IOException | RuntimeException ex) {
            DirtyShoeClient.LOG.warn("Cannot sync DirtyShoe state", ex);
        }
    }

    private void flushFinal() {
        if (!synced || !restored || dead || uuid == null) return;
        EquipmentTracker.Piece b = engine.equipment.boots(), l = engine.equipment.leggings();
        String bId = b == null || !engine.equipment.ready(b) ? null : b.id();
        SoilLayer bSoil = bId == null ? null : b.soil();
        String lId = l == null || !engine.equipment.ready(l) ? null : l.id();
        SoilLayer lSoil = lId == null ? null : l.soil();
        Climate.Snapshot climateSnap = engine.climate.snapshot();
        if (unchangedSinceLastSync(bId, bSoil, lId, lSoil, climateSnap)) return;
        try {
            final byte[] data = DirtyShoeProtocol.encode(new SyncSelf(
                PlayerPersistenceData.capture(engine.soil, engine.climate),
                bId, bSoil, lId, lSoil));
            if (!Arrays.equals(data, lastSent)) {
                lastSent = data;
                IntegratedServer spServer = Minecraft.getInstance().getSingleplayerServer();
                if (spServer != null) {
                    final UUID playerId = uuid;
                    spServer.execute(new Runnable() {
                        @Override public void run() { DirtyShoeServer.onFinalPlayerSync(playerId, data); }
                    });
                } else if (ClientPlatform.connected()) {
                    DirtyShoeNetwork.sendToServer(data);
                }
            }
            recordSyncStamp(bId, bSoil, lId, lSoil, climateSnap);
        } catch (IOException | RuntimeException ex) {
            DirtyShoeClient.LOG.warn("Cannot flush final DirtyShoe state", ex);
        }
    }

    private void captureLocalSnapshot() {
        if (!localLoaded || uuid == null || serverKey == null) return;
        EquippedArmorSnapshot[] armor = engine.equipment.memory.exportEquipped();
        lastLocalSnapshot = new ClientServerPersistenceData(
            PlayerPersistenceData.capture(engine.soil, engine.climate), armor[0], armor[1]);
    }

    private void saveLocal() {
        if (synced || !localLoaded || uuid == null || serverKey == null) return;
        captureLocalSnapshot();
        ClientServerPersistenceData snap = lastLocalSnapshot;
        if (snap != null && storage.save(serverKey, uuid, snap)) {
            localDirtySinceSave = false;
        }
    }

    public void saveLocalOnShutdown() {
        if (synced || closed || !localDirtySinceSave || uuid == null || serverKey == null) return;
        ClientServerPersistenceData snap = lastLocalSnapshot;
        if (snap != null && storage.save(serverKey, uuid, snap)) {
            localDirtySinceSave = false;
        }
    }

    public void beforeDisconnect() {
        if (closed) return;
        if (synced) flushFinal();
        else if (localLoaded) saveLocal();
    }

    /** True means handled by server authority; caller must not apply optimistically. */
    public boolean request(byte action, double value, int level, boolean enabled) {
        if (!synced) return false;
        if (restored && engine.equipment.ready(engine.equipment.boots()) && engine.equipment.ready(engine.equipment.leggings())) {
            engine.textures.prepare(engine.soil, engine.equipment, false);
            flush();
            send(new CommandAction(action, value, level, enabled));
        } else {
            ClientPlatform.tell(DirtyCommands.tr("dirtyshoe.command.wait_sync"));
        }
        return true;
    }

    private void applyPendingCommands() {
        if (pendingCommands.isEmpty() || !ClientPlatform.available() || !restored) return;
        engine.equipment.tick(Minecraft.getInstance());
        if (!engine.equipment.ready(engine.equipment.boots()) || !engine.equipment.ready(engine.equipment.leggings())) return;
        boolean mutated = false;
        while (!pendingCommands.isEmpty()) {
            mutated |= apply(pendingCommands.remove());
        }
        if (mutated) flush();
    }

    private boolean apply(CommandResult result) {
        switch (result.actionType) {
            case ACTION_HELP:
                DirtyCommands.printMenu();
                return false;
            case ACTION_CURRENT:
                DirtyCommands.printCurrent(engine);
                return false;
            case ACTION_ARMOR_CHECK:
                DirtyCommands.applyArmorCheck(engine, result.boolValue);
                return true;
            case ACTION_SET_COVERAGE:
            case ACTION_SET_CONCENTRATION:
                return DirtyCommands.applySet(engine, result.actionType, result.doubleValue);
            case ACTION_EFFECT_WET:
            case ACTION_EFFECT_DRY:
                DirtyCommands.applyEffect(engine, result.actionType, result.intValue, result.doubleValue);
                return true;
            default:
                return false;
        }
    }

    public void close() {
        if (closed) return;
        if (synced) flushFinal();
        else if (localLoaded) saveLocal();
        closed = true;
        remoteVisuals.clear();
    }
}
