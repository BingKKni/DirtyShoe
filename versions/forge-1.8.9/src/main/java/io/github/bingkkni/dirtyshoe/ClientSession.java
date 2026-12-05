package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.*;
import static io.github.bingkkni.dirtyshoe.core.DirtyShoeCodec.*;
import static io.github.bingkkni.dirtyshoe.core.DirtyShoeProtocol.*;
import java.io.IOException;
import java.util.*;
import net.minecraft.client.Minecraft;

/** One connection, two mutually exclusive persistence authorities. Main client thread only. */
public final class ClientSession {
    private static final class SyncStamp {
        final long innerVersion, outerVersion, bootsVersion, leggingsVersion;
        final String bootsId, leggingsId;
        final boolean armorCheck;
        final long contacts, dustBits, stain0Bits, stain1Bits;
        final long waterAgeBits, rainBonusBits, snowBonusBits, lavaProtBits, intervalBits, activityBits;
        final boolean wasWater, wasLava, wasRain, wasSnow;
        final long autoWetBits, autoDryBits, wetBits, dryBits;
        final int wetManualLevel, dryManualLevel;
        final long wetManualRemBits, dryManualRemBits;

        SyncStamp(SoilState soil, Climate climate, String bootsId, SoilLayer boots, String leggingsId, SoilLayer leggings) {
            this.innerVersion = soil.inner.version;
            this.outerVersion = soil.outer.version;
            this.bootsId = bootsId;
            this.bootsVersion = boots == null ? -1L : boots.version;
            this.leggingsId = leggingsId;
            this.leggingsVersion = leggings == null ? -1L : leggings.version;
            this.armorCheck = soil.armorCheck;
            this.contacts = soil.contacts();
            this.dustBits = Double.doubleToRawLongBits(soil.dustBudget());
            this.stain0Bits = Double.doubleToRawLongBits(soil.stainBudget(0));
            this.stain1Bits = Double.doubleToRawLongBits(soil.stainBudget(1));
            Climate.Snapshot cs = climate.snapshot();
            boolean activeClimateTimer = cs.rainBonus > 0 || cs.snowBonus > 0 || cs.lavaProtection > 0
                || cs.wasRain || cs.wasSnow || cs.wasLava;
            this.waterAgeBits = Double.doubleToRawLongBits(Math.min(cs.waterAge, 60.0));
            this.rainBonusBits = Double.doubleToRawLongBits(cs.rainBonus);
            this.snowBonusBits = Double.doubleToRawLongBits(cs.snowBonus);
            this.lavaProtBits = Double.doubleToRawLongBits(cs.lavaProtection);
            this.intervalBits = activeClimateTimer ? Double.doubleToRawLongBits(cs.interval) : 0L;
            this.activityBits = (cs.waterAge < 60.0 || activeClimateTimer) ? Double.doubleToRawLongBits(cs.activity) : 0L;
            this.wasWater = cs.wasWater;
            this.wasLava = cs.wasLava;
            this.wasRain = cs.wasRain;
            this.wasSnow = cs.wasSnow;
            this.autoWetBits = Double.doubleToRawLongBits(cs.automaticWet);
            this.autoDryBits = Double.doubleToRawLongBits(cs.automaticDry);
            this.wetBits = Double.doubleToRawLongBits(cs.wet);
            this.dryBits = Double.doubleToRawLongBits(cs.dry);
            this.wetManualLevel = cs.wetManualLevel;
            this.dryManualLevel = cs.dryManualLevel;
            this.wetManualRemBits = Double.doubleToRawLongBits(cs.wetManualRemaining);
            this.dryManualRemBits = Double.doubleToRawLongBits(cs.dryManualRemaining);
        }

        boolean sameAs(SyncStamp o) {
            if (o == null) return false;
            return innerVersion == o.innerVersion && outerVersion == o.outerVersion
                && bootsVersion == o.bootsVersion && leggingsVersion == o.leggingsVersion
                && Objects.equals(bootsId, o.bootsId) && Objects.equals(leggingsId, o.leggingsId)
                && armorCheck == o.armorCheck && contacts == o.contacts
                && dustBits == o.dustBits && stain0Bits == o.stain0Bits && stain1Bits == o.stain1Bits
                && waterAgeBits == o.waterAgeBits && rainBonusBits == o.rainBonusBits
                && snowBonusBits == o.snowBonusBits && lavaProtBits == o.lavaProtBits
                && intervalBits == o.intervalBits && activityBits == o.activityBits
                && wasWater == o.wasWater && wasLava == o.wasLava && wasRain == o.wasRain && wasSnow == o.wasSnow
                && autoWetBits == o.autoWetBits && autoDryBits == o.autoDryBits
                && wetBits == o.wetBits && dryBits == o.dryBits
                && wetManualLevel == o.wetManualLevel && dryManualLevel == o.dryManualLevel
                && wetManualRemBits == o.wetManualRemBits && dryManualRemBits == o.dryManualRemBits;
        }
    }

    private final DirtyShoeEngine engine;
    private final ClientLocalStorage storage = new ClientLocalStorage(ClientPlatform.gameDir());
    public final Map<UUID, RemoteVisual> remoteVisuals = new HashMap<UUID, RemoteVisual>();
    private boolean synced, restored, localLoaded, dead, closed;
    private int ticks;
    private Object dimension, world;
    private String serverKey;
    private UUID uuid;
    private byte[] lastSent;
    private SyncStamp lastSyncStamp;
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
                    engine.soil.clearSkinOnly();
                    engine.climate.clear();
                    engine.equipment.serverMode();
                    engine.teleport();
                }
                restored = false;
                lastSent = null;
                lastSyncStamp = null;
                send(new ClientHello(PROTOCOL_VERSION));
            } else if (synced && msg instanceof RestoreSelf) {
                RestoreSelf restore = (RestoreSelf) msg;
                restore.playerData.applyTo(engine.soil, engine.climate);
                for (Map.Entry<String, SoilLayer> entry : restore.armorById.entrySet()) {
                    engine.equipment.hydrate(entry.getKey(), entry.getValue());
                }
                restored = true;
                engine.teleport();
                lastSent = null;
                lastSyncStamp = null;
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
                    ClientPlatform.tell(DirtyShoeServerCore.DENIED.equals(result.message) ? DirtyCommands.tr("dirtyshoe.command.denied") : result.message);
                }
            }
        } catch (IOException | RuntimeException ex) { DirtyShoeClient.LOG.warn("Invalid server DirtyShoe payload", ex); }
    }

    public synchronized boolean beforeTick() {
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
            lastSyncStamp = null;
            flush();
        }
        return synced ? restored && engine.equipment.ready(boots) && engine.equipment.ready(legs) : localLoaded;
    }

    public void afterTick() {
        if (synced && ticks % 10 == 0) flush();
        if (!synced && ticks % 600 == 0) saveLocal();
    }

    public void equipmentChanged() {
        if (!synced || !ClientPlatform.available()) return;
        engine.equipment.refreshSynced();
        engine.textures.prepare(engine.soil, engine.equipment, false);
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
        String lId = l == null || !engine.equipment.ready(l) ? null : l.id();
        SoilLayer lSoil = lId == null ? null : l.soil();
        SyncStamp stamp = new SyncStamp(engine.soil, engine.climate, bId, bSoil, lId, lSoil);
        if (lastSent != null && stamp.sameAs(lastSyncStamp)) return;
        try {
            // Never upload an unknown ID, even if a clean placeholder already exists for rendering.
            byte[] data = DirtyShoeProtocol.encode(new SyncSelf(
                PlayerPersistenceData.capture(engine.soil, engine.climate), bId, bSoil, lId, lSoil));
            if (!Arrays.equals(data, lastSent)) {
                DirtyShoeNetwork.sendToServer(data);
                lastSent = data;
            }
            lastSyncStamp = stamp;
        } catch (IOException | RuntimeException ex) { DirtyShoeClient.LOG.warn("Cannot sync DirtyShoe state", ex); }
    }

    public synchronized void saveLocal() {
        if (closed || synced || !localLoaded || uuid == null) return;
        EquippedArmorSnapshot[] armor = engine.equipment.memory.exportEquipped();
        storage.save(serverKey, uuid, new ClientServerPersistenceData(
            PlayerPersistenceData.capture(engine.soil, engine.climate), armor[0], armor[1]));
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
        engine.equipment.refreshSynced();
        if (!engine.equipment.ready(engine.equipment.boots()) || !engine.equipment.ready(engine.equipment.leggings())) return;
        engine.textures.prepare(engine.soil, engine.equipment, false);
        while (!pendingCommands.isEmpty()) apply(pendingCommands.remove());
        flush();
    }

    private void apply(CommandResult result) {
        switch (result.actionType) {
            case ACTION_HELP:
                DirtyCommands.printMenu();
                return;
            case ACTION_CURRENT:
                DirtyCommands.printCurrent(engine);
                return;
            case ACTION_SET_COVERAGE:
                engine.soil.setCoverage(result.doubleValue);
                engine.textures.prepare(engine.soil, engine.equipment);
                ClientPlatform.tell(DirtyCommands.tr("dirtyshoe.command.set_coverage", SurfaceRules.pct(result.doubleValue)));
                return;
            case ACTION_SET_CONCENTRATION:
                if (!engine.soil.setConcentration(result.doubleValue)) {
                    ClientPlatform.tell(DirtyCommands.tr("dirtyshoe.command.no_stain"));
                    return;
                }
                engine.textures.prepare(engine.soil, engine.equipment);
                ClientPlatform.tell(DirtyCommands.tr("dirtyshoe.command.set_concentration", SurfaceRules.pct(result.doubleValue)));
                return;
            case ACTION_EFFECT_WET:
            case ACTION_EFFECT_DRY: {
                boolean wet = result.actionType == ACTION_EFFECT_WET;
                (wet ? engine.climate.wetCommand : engine.climate.dryCommand).set(result.intValue, result.doubleValue);
                engine.climate.refresh();
                String name = DirtyCommands.tr(wet ? "effect.dirtyshoe.wet" : "effect.dirtyshoe.dry");
                if (result.intValue == 0) {
                    ClientPlatform.tell(DirtyCommands.tr("dirtyshoe.command.effect_cleared", name));
                } else {
                    String dur = result.doubleValue < 0
                        ? DirtyCommands.tr("dirtyshoe.duration.permanent")
                        : DirtyCommands.tr("dirtyshoe.duration.seconds", Long.toString(Math.round(result.doubleValue)));
                    ClientPlatform.tell(DirtyCommands.tr("dirtyshoe.command.effect_set", name, result.intValue, dur));
                }
                return;
            }
            case ACTION_ARMOR_CHECK:
                engine.setArmorCheck(result.boolValue);
                try {
                    engine.rules.saveArmorCheck(DirtyShoeClient.configDir(), result.boolValue);
                } catch (Exception ex) {
                    DirtyShoeClient.LOG.warn("Unable to save armorcheck setting", ex);
                    ClientPlatform.tell(DirtyCommands.tr("dirtyshoe.command.save_failed"));
                    return;
                }
                ClientPlatform.tell(DirtyCommands.tr(result.boolValue ? "dirtyshoe.command.armor_enabled" : "dirtyshoe.command.armor_disabled"));
                return;
            default:
                return;
        }
    }

    public synchronized void close() {
        if (synced) flush();
        else saveLocal();
        closed = true;
        remoteVisuals.clear();
    }
}
