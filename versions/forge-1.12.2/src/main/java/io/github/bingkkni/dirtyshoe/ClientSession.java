package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.*;
import static io.github.bingkkni.dirtyshoe.core.DirtyShoeCodec.*;
import static io.github.bingkkni.dirtyshoe.core.DirtyShoeProtocol.*;
import java.io.IOException;
import java.util.*;
import net.minecraft.client.Minecraft;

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
    private long lastInnerVersion = Long.MIN_VALUE, lastOuterVersion = Long.MIN_VALUE;
    private boolean lastArmorCheck;
    private long lastContacts = Long.MIN_VALUE;
    private long lastDustBits, lastStain0Bits, lastStain1Bits;
    private Climate.Snapshot lastClimate;
    private String lastBootsId, lastLegsId;
    private SoilLayer lastBootsLayer, lastLegsLayer;
    private long lastBootsVersion = Long.MIN_VALUE, lastLegsVersion = Long.MIN_VALUE;
    private final Queue<CommandResult> pendingCommands = new ArrayDeque<CommandResult>();
    private String equipmentKey = "";

    public ClientSession(DirtyShoeEngine engine) { this.engine = engine; }
    public boolean serverSynced() { return synced; }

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
                    synced = true;
                }
                restored = false;
                lastSent = null;
                engine.soil.clearSkinOnly();
                engine.climate.clear();
                remoteVisuals.clear();
                engine.textures.clearPlayers();
                engine.equipment.serverMode();
                engine.teleport();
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
                lastSent = null;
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
        if (uuid == null) { uuid = ClientPlatform.uuid(); serverKey = ClientPlatform.serverKey(); }
        Object now = ClientPlatform.dimension();
        if (dimension != null && (!dimension.equals(now) || world != ClientPlatform.worldToken())) {
            engine.equipment.memory.onDimensionChanged();
            engine.teleport();
            remoteVisuals.clear();
            engine.textures.clearPlayers();
        }
        dimension = now;
        world = ClientPlatform.worldToken();
        engine.equipment.tick(Minecraft.getMinecraft());
        if (!synced && !localLoaded && ticks >= 20 && !Minecraft.getMinecraft().isIntegratedServerRunning()) {
            localLoaded = true;
            ClientServerPersistenceData data = storage.load(serverKey, uuid);
            if (data != null) {
                data.player.applyTo(engine.soil, engine.climate);
                engine.equipment.memory.restoreEquipped(data.boots, data.leggings);
            }
            engine.teleport();
        }
        EquipmentTracker.Piece boots = engine.equipment.boots(), legs = engine.equipment.leggings();
        String key = (boots == null ? "" : boots.id()) + "/" + (legs == null ? "" : legs.id());
        if (!equipmentKey.equals(key)) { equipmentKey = key; flush(); }
        if (ticks % 20 == 0) {
            engine.textures.prunePlayers();
        }
        if (dead) { dead = false; engine.teleport(); }
        applyPendingCommands();
        // Null armor fields request authority without ever transmitting clean placeholders.
        if (synced && restored && ticks % 10 == 0 && (!engine.equipment.ready(boots) || !engine.equipment.ready(legs))) {
            lastSent = null;
            flush();
        }
        return synced ? restored && engine.equipment.ready(boots) && engine.equipment.ready(legs) : localLoaded;
    }

    public void afterTick() {
        if (synced && ticks % 10 == 0) flush();
        if (!synced && localLoaded && ticks % 600 == 0) saveLocal();
    }

    public void equipmentChanged() {
        if (!synced || !ClientPlatform.available()) return;
        engine.equipment.tick(Minecraft.getMinecraft());
        engine.textures.prepare(engine.soil, engine.equipment);
        flush();
    }

    public void death() {
        if (dead) return;
        dead = true;
        engine.soil.clearSkinOnly();
        engine.climate.clear();
        engine.teleport();
        flush();
    }

    public void flush() {
        if (!synced || !restored || dead || !ClientPlatform.connected()) return;
        EquipmentTracker.Piece b = engine.equipment.boots(), l = engine.equipment.leggings();
        String bId = b == null || !engine.equipment.ready(b) ? null : b.id();
        SoilLayer bSoil = bId == null ? null : b.soil();
        long bVer = bSoil == null ? -1L : bSoil.version;
        String lId = l == null || !engine.equipment.ready(l) ? null : l.id();
        SoilLayer lSoil = lId == null ? null : l.soil();
        long lVer = lSoil == null ? -1L : lSoil.version;

        long innerVer = engine.soil.inner.version;
        long outerVer = engine.soil.outer.version;
        boolean armorCheck = engine.soil.armorCheck;
        long contacts = engine.soil.contacts();
        long dustBits = Double.doubleToLongBits(engine.soil.dustBudget());
        long stain0Bits = Double.doubleToLongBits(engine.soil.stainBudget(0));
        long stain1Bits = Double.doubleToLongBits(engine.soil.stainBudget(1));
        Climate.Snapshot climateSnap = engine.climate.snapshot();

        if (lastSent != null
                && innerVer == lastInnerVersion
                && outerVer == lastOuterVersion
                && armorCheck == lastArmorCheck
                && contacts == lastContacts
                && dustBits == lastDustBits
                && stain0Bits == lastStain0Bits
                && stain1Bits == lastStain1Bits
                && Objects.equals(bId, lastBootsId)
                && bSoil == lastBootsLayer
                && bVer == lastBootsVersion
                && Objects.equals(lId, lastLegsId)
                && lSoil == lastLegsLayer
                && lVer == lastLegsVersion
                && sameClimate(climateSnap, lastClimate)) {
            return;
        }
        try {
            // Never upload an unknown ID, even if a clean placeholder already exists for rendering.
            PlayerPersistenceData pd = new PlayerPersistenceData(
                copyLayer(engine.soil.inner), copyLayer(engine.soil.outer), climateSnap,
                armorCheck, contacts, engine.soil.dustBudget(), engine.soil.stainBudget(0), engine.soil.stainBudget(1));
            byte[] data = DirtyShoeProtocol.encode(new SyncSelf(pd, bId, bSoil, lId, lSoil));
            if (!Arrays.equals(data, lastSent)) {
                DirtyShoeNetwork.sendToServer(data);
                lastSent = data;
            }
            lastInnerVersion = innerVer;
            lastOuterVersion = outerVer;
            lastArmorCheck = armorCheck;
            lastContacts = contacts;
            lastDustBits = dustBits;
            lastStain0Bits = stain0Bits;
            lastStain1Bits = stain1Bits;
            lastClimate = climateSnap;
            lastBootsId = bId;
            lastBootsLayer = bSoil;
            lastBootsVersion = bVer;
            lastLegsId = lId;
            lastLegsLayer = lSoil;
            lastLegsVersion = lVer;
        } catch (IOException | RuntimeException ex) {
            DirtyShoeClient.LOG.warn("Cannot sync DirtyShoe state", ex);
        }
    }

    private static boolean sameClimate(Climate.Snapshot a, Climate.Snapshot b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        return a.wasWater == b.wasWater && a.wasLava == b.wasLava
            && a.wasRain == b.wasRain && a.wasSnow == b.wasSnow
            && a.wetManualLevel == b.wetManualLevel && a.dryManualLevel == b.dryManualLevel
            && Double.doubleToLongBits(a.waterAge) == Double.doubleToLongBits(b.waterAge)
            && Double.doubleToLongBits(a.rainBonus) == Double.doubleToLongBits(b.rainBonus)
            && Double.doubleToLongBits(a.snowBonus) == Double.doubleToLongBits(b.snowBonus)
            && Double.doubleToLongBits(a.lavaProtection) == Double.doubleToLongBits(b.lavaProtection)
            && Double.doubleToLongBits(a.interval) == Double.doubleToLongBits(b.interval)
            && Double.doubleToLongBits(a.activity) == Double.doubleToLongBits(b.activity)
            && Double.doubleToLongBits(a.automaticWet) == Double.doubleToLongBits(b.automaticWet)
            && Double.doubleToLongBits(a.automaticDry) == Double.doubleToLongBits(b.automaticDry)
            && Double.doubleToLongBits(a.wet) == Double.doubleToLongBits(b.wet)
            && Double.doubleToLongBits(a.dry) == Double.doubleToLongBits(b.dry)
            && Double.doubleToLongBits(a.wetManualRemaining) == Double.doubleToLongBits(b.wetManualRemaining)
            && Double.doubleToLongBits(a.dryManualRemaining) == Double.doubleToLongBits(b.dryManualRemaining);
    }

    public synchronized void saveLocal() {
        if (synced || !localLoaded || closed || uuid == null || serverKey == null) return;
        EquippedArmorSnapshot[] armor = engine.equipment.memory.exportEquipped();
        storage.save(serverKey, uuid, new ClientServerPersistenceData(
            PlayerPersistenceData.capture(engine.soil, engine.climate), armor[0], armor[1]));
    }

    /** True means handled by server authority; caller must not apply optimistically. */
    public boolean request(byte action, double value, int level, boolean enabled) {
        if (!synced) return false;
        if (restored && engine.equipment.ready(engine.equipment.boots()) && engine.equipment.ready(engine.equipment.leggings())) {
            engine.textures.prepare(engine.soil, engine.equipment);
            flush();
            send(new CommandAction(action, value, level, enabled));
        } else {
            ClientPlatform.tell(DirtyCommands.tr("dirtyshoe.command.wait_sync"));
        }
        return true;
    }

    private void applyPendingCommands() {
        if (pendingCommands.isEmpty() || !ClientPlatform.available() || !restored) return;
        engine.equipment.tick(Minecraft.getMinecraft());
        if (!engine.equipment.ready(engine.equipment.boots()) || !engine.equipment.ready(engine.equipment.leggings())) return;
        engine.textures.prepare(engine.soil, engine.equipment);
        boolean mutated = false;
        while (!pendingCommands.isEmpty()) {
            CommandResult cmd = pendingCommands.remove();
            mutated |= apply(cmd);
        }
        if (mutated) {
            engine.textures.prepare(engine.soil, engine.equipment);
            flush();
        }
    }

    private boolean apply(CommandResult result) {
        switch (result.actionType) {
            case ACTION_HELP:
                DirtyCommands.printMenu();
                return false;
            case ACTION_CURRENT:
                DirtyCommands.printCurrent(engine);
                return false;
            case ACTION_SET_COVERAGE:
                engine.soil.setCoverage(result.doubleValue);
                ClientPlatform.tell(DirtyCommands.tr("dirtyshoe.command.set_coverage", SurfaceRules.pct(result.doubleValue)));
                return true;
            case ACTION_SET_CONCENTRATION:
                if (!engine.soil.setConcentration(result.doubleValue)) {
                    ClientPlatform.tell(DirtyCommands.tr("dirtyshoe.command.no_stain"));
                    return false;
                }
                ClientPlatform.tell(DirtyCommands.tr("dirtyshoe.command.set_concentration", SurfaceRules.pct(result.doubleValue)));
                return true;
            case ACTION_EFFECT_WET:
            case ACTION_EFFECT_DRY: {
                boolean wet = result.actionType == ACTION_EFFECT_WET;
                (wet ? engine.climate.wetCommand : engine.climate.dryCommand).set(result.intValue, result.doubleValue);
                engine.climate.refresh();
                ClientPlatform.tell(DirtyCommands.formatEffectMessage(wet, result.intValue, result.doubleValue));
                return true;
            }
            case ACTION_ARMOR_CHECK:
                engine.setArmorCheck(result.boolValue);
                try {
                    engine.rules.saveArmorCheck(DirtyShoeClient.configDir(), result.boolValue);
                } catch (Exception ex) {
                    DirtyShoeClient.LOG.warn("Unable to save armorcheck setting", ex);
                    ClientPlatform.tell(DirtyCommands.tr("dirtyshoe.command.save_failed"));
                    return true;
                }
                ClientPlatform.tell(DirtyCommands.tr(result.boolValue ? "dirtyshoe.command.armor_enabled" : "dirtyshoe.command.armor_disabled"));
                return true;
            default:
                return false;
        }
    }

    public synchronized void close() {
        if (closed) return;
        if (synced) flush();
        else saveLocal();
        closed = true;
        remoteVisuals.clear();
    }
}
