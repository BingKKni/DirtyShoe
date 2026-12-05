package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.*;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EquipmentSlot;
import java.io.IOException;
import java.util.*;
import static io.github.bingkkni.dirtyshoe.core.DirtyShoeCodec.*;
import static io.github.bingkkni.dirtyshoe.core.DirtyShoeProtocol.*;

/** Lifetime is the network connection, NOT the PLAY handler (proxy reconfiguration). */
public final class DirtyShoeSession {
    private static final class SyncStamp {
        final long innerVersion, outerVersion, bootsVersion, leggingsVersion, contacts;
        final boolean armorCheck;
        final long dustBudgetBits, stain0Bits, stain1Bits;
        final String bootsId, leggingsId;
        final SoilLayer bootsRef, leggingsRef;
        final long waterAgeBits, rainBonusBits, snowBonusBits, lavaProtectionBits, intervalBits, activityBits;
        final boolean wasWater, wasLava, wasRain, wasSnow;
        final long automaticWetBits, automaticDryBits, wetBits, dryBits;
        final int wetManualLevel, dryManualLevel;
        final long wetManualRemainingBits, dryManualRemainingBits;

        SyncStamp(SoilState soil, Climate climate, String bootsId, SoilLayer bootsRef, String leggingsId, SoilLayer leggingsRef) {
            this.innerVersion = soil.inner.version;
            this.outerVersion = soil.outer.version;
            this.armorCheck = soil.armorCheck;
            this.contacts = soil.contacts();
            this.dustBudgetBits = Double.doubleToLongBits(soil.dustBudget());
            this.stain0Bits = Double.doubleToLongBits(soil.stainBudget(0));
            this.stain1Bits = Double.doubleToLongBits(soil.stainBudget(1));
            this.bootsId = bootsId;
            this.bootsRef = bootsRef;
            this.bootsVersion = bootsRef == null ? -1L : bootsRef.version;
            this.leggingsId = leggingsId;
            this.leggingsRef = leggingsRef;
            this.leggingsVersion = leggingsRef == null ? -1L : leggingsRef.version;

            Climate.Snapshot s = climate.snapshot();
            boolean idleClimate = s.waterAge >= 60.0 && s.rainBonus == 0.0 && s.snowBonus == 0.0 && s.lavaProtection == 0.0
                && !s.wasWater && !s.wasLava && !s.wasRain && !s.wasSnow;
            this.waterAgeBits = Double.doubleToLongBits(idleClimate ? 60.0 : s.waterAge);
            this.rainBonusBits = Double.doubleToLongBits(s.rainBonus);
            this.snowBonusBits = Double.doubleToLongBits(s.snowBonus);
            this.lavaProtectionBits = Double.doubleToLongBits(s.lavaProtection);
            this.intervalBits = Double.doubleToLongBits(idleClimate ? 0.0 : s.interval);
            this.activityBits = Double.doubleToLongBits(idleClimate ? 1.0 : s.activity);
            this.wasWater = s.wasWater;
            this.wasLava = s.wasLava;
            this.wasRain = s.wasRain;
            this.wasSnow = s.wasSnow;
            this.automaticWetBits = Double.doubleToLongBits(s.automaticWet);
            this.automaticDryBits = Double.doubleToLongBits(s.automaticDry);
            this.wetBits = Double.doubleToLongBits(s.wet);
            this.dryBits = Double.doubleToLongBits(s.dry);
            this.wetManualLevel = s.wetManualLevel;
            this.wetManualRemainingBits = Double.doubleToLongBits(s.wetManualRemaining);
            this.dryManualLevel = s.dryManualLevel;
            this.dryManualRemainingBits = Double.doubleToLongBits(s.dryManualRemaining);
        }

        boolean matches(SyncStamp o) {
            return o != null
                && innerVersion == o.innerVersion
                && outerVersion == o.outerVersion
                && bootsVersion == o.bootsVersion
                && leggingsVersion == o.leggingsVersion
                && contacts == o.contacts
                && armorCheck == o.armorCheck
                && dustBudgetBits == o.dustBudgetBits
                && stain0Bits == o.stain0Bits
                && stain1Bits == o.stain1Bits
                && bootsRef == o.bootsRef
                && leggingsRef == o.leggingsRef
                && Objects.equals(bootsId, o.bootsId)
                && Objects.equals(leggingsId, o.leggingsId)
                && waterAgeBits == o.waterAgeBits
                && rainBonusBits == o.rainBonusBits
                && snowBonusBits == o.snowBonusBits
                && lavaProtectionBits == o.lavaProtectionBits
                && intervalBits == o.intervalBits
                && activityBits == o.activityBits
                && wasWater == o.wasWater
                && wasLava == o.wasLava
                && wasRain == o.wasRain
                && wasSnow == o.wasSnow
                && automaticWetBits == o.automaticWetBits
                && automaticDryBits == o.automaticDryBits
                && wetBits == o.wetBits
                && dryBits == o.dryBits
                && wetManualLevel == o.wetManualLevel
                && dryManualLevel == o.dryManualLevel
                && wetManualRemainingBits == o.wetManualRemainingBits
                && dryManualRemainingBits == o.dryManualRemainingBits;
        }
    }

    private final DirtyShoeEngine engine;
    private final ClientLocalStorage storage = new ClientLocalStorage(Minecraft.getInstance().gameDirectory.toPath(),
        (message, error) -> DirtyShoeClient.LOG.warn(message, error));
    public boolean serverSynced;
    private boolean restored, localLoaded, dead;
    private int ticks;
    private String address;
    private UUID uuid;
    private ClientServerPersistenceData lastLocal;
    private byte[] lastUpload;
    private SyncStamp lastSyncStamp;
    private final DisconnectBarrier disconnectBarrier = new DisconnectBarrier();
    private String lastBoots, lastLegs;

    public DirtyShoeSession(DirtyShoeEngine engine) { this.engine = engine; }

    public boolean deferDisconnect(Runnable close) {
        var mc = Minecraft.getInstance();
        if (mc.getSingleplayerServer() != null) return false;
        if (!serverSynced || !restored || dead || !connected()) return false;
        return disconnectBarrier.defer(close, () -> flush(true), () -> send(new ClientHello(PROTOCOL_VERSION)));
    }

    public boolean disconnectPending() { return disconnectBarrier.pending(); }

    public void tickDisconnect() {
        Minecraft client = Minecraft.getInstance();
        disconnectBarrier.tick(connected(), action -> client.execute(() -> DirtyShoeClient.runDisconnectCompletion(client, action)));
    }

    private boolean connected() {
        var mc = Minecraft.getInstance();
        return mc.getConnection() != null && mc.getConnection().getConnection().isConnected();
    }

    public void send(Message message) {
        if (!connected() || !DirtyShoeNetwork.available(Minecraft.getInstance().getConnection().getConnection())) return;
        try {
            DirtyShoeNetwork.CHANNEL.sendToServer(new SyncPacket(DirtyShoeProtocol.encode(message)));
        } catch (IOException | RuntimeException ex) {
            DirtyShoeClient.LOG.warn("Cannot send DirtyShoe state", ex);
        }
    }

    public void receive(byte[] data) {
        try {
            Message message = DirtyShoeProtocol.decode(data);
            if (message instanceof ServerHello hello) {
                if (hello.protocolVersion != PROTOCOL_VERSION) {
                    Minecraft.getInstance().getConnection().getConnection().disconnect(Component.literal(DirtyShoeServerCore.REQUIRED_MOD_REASON));
                    return;
                }
                if (!serverSynced) {
                    serverSynced = true;
                    restored = false;
                    localLoaded = false;
                    lastLocal = null;
                    lastUpload = null;
                    lastSyncStamp = null;
                    engine.soil.clearSkinOnly();
                    engine.climate.clear();
                    engine.soil.boots = null;
                    engine.soil.leggings = null;
                    engine.equipment.serverMode();
                    engine.remoteVisuals.clear();
                    engine.teleport();
                }
                send(new ClientHello(PROTOCOL_VERSION));
            } else if (serverSynced && message instanceof RestoreSelf restore) {
                restore.playerData.applyTo(engine.soil, engine.climate);
                for (var entry : restore.armorById.entrySet()) engine.equipment.hydrate(entry.getKey(), entry.getValue());
                restored = true;
                lastUpload = null;
                lastSyncStamp = null;
                engine.teleport();
                disconnectBarrier.acknowledge();
            } else if (serverSynced && message instanceof ArmorData armor) {
                engine.equipment.hydrate(armor.armorId, armor.soil);
            } else if (serverSynced && message instanceof RemoteVisual visual) {
                RemotePlayerState existing = engine.remoteVisuals.get(visual.playerUuid);
                if (existing == null) engine.remoteVisuals.put(visual.playerUuid, new RemotePlayerState(visual));
                else existing.update(visual);
            } else if (serverSynced && message instanceof RemoteClear clear) {
                engine.remoteVisuals.remove(clear.playerUuid);
                engine.textures.removePlayer(clear.playerUuid);
            } else if (serverSynced && message instanceof CommandResult result) {
                if (result.success) {
                    if (apply(result.actionType, result.doubleValue, result.intValue, result.boolValue)) {
                        flush(false);
                    }
                } else {
                    feedback(DirtyShoeServerCore.DENIED.equals(result.message)
                        ? DirtyCommands.tr("dirtyshoe.command.denied")
                        : result.message);
                }
            }
        } catch (IOException | RuntimeException ex) {
            DirtyShoeClient.LOG.warn("Invalid DirtyShoe server message", ex);
        }
    }

    /** Called after the current equipment snapshot has been collected, before simulation. */
    public boolean beforeTick(Minecraft mc) {
        ticks++;
        if (uuid == null) {
            uuid = mc.player.getUUID();
            var server = mc.getCurrentServer();
            address = server != null ? server.ip : AtomicFiles.formatSocketAddress(mc.getConnection().getConnection().getRemoteAddress());
        }
        if (!serverSynced && !localLoaded && ticks >= 20 && mc.getSingleplayerServer() == null) {
            var saved = storage.load(address, uuid);
            if (saved != null) {
                saved.player.applyTo(engine.soil, engine.climate);
                engine.equipment.pluginMemory.restoreEquipped(saved.boots, saved.leggings);
            }
            localLoaded = true;
            engine.teleport();
        }
        boolean dying = mc.player.isDeadOrDying();
        if (dying && !dead) {
            engine.soil.clearSkinOnly();
            engine.climate.clear();
            engine.teleport();
        }
        dead = dying;
        return !disconnectBarrier.pending() && !dying && (serverSynced ? restored : localLoaded);
    }

    public void afterTick(Minecraft mc) {
        if (serverSynced && restored) {
            var b = engine.equipment.equipped(mc.player.getItemBySlot(EquipmentSlot.FEET));
            var l = engine.equipment.equipped(mc.player.getItemBySlot(EquipmentSlot.LEGS));
            String bid = b == null ? null : b.id(), lid = l == null ? null : l.id();
            boolean changed = !Objects.equals(bid, lastBoots) || !Objects.equals(lid, lastLegs);
            if (changed || ticks % 10 == 0) flush(changed);
            lastBoots = bid;
            lastLegs = lid;
        } else if (localLoaded && ticks % 600 == 0) {
            captureLocal();
            saveLocal();
        }
    }

    public void flush(boolean force) {
        var mc = Minecraft.getInstance();
        if (!serverSynced || !restored || dead || mc.player == null || !connected()) return;
        var b = engine.equipment.equipped(mc.player.getItemBySlot(EquipmentSlot.FEET));
        var l = engine.equipment.equipped(mc.player.getItemBySlot(EquipmentSlot.LEGS));
        String bid = b == null ? null : b.id(), lid = l == null ? null : l.id();
        SoilLayer bSoil = engine.equipment.upload(b), lSoil = engine.equipment.upload(l);
        SyncStamp stamp = new SyncStamp(engine.soil, engine.climate, bid, bSoil, lid, lSoil);
        if (!force && lastUpload != null && stamp.matches(lastSyncStamp)) return;
        var message = new SyncSelf(PlayerPersistenceData.capture(engine.soil, engine.climate), bid, bSoil, lid, lSoil);
        try {
            byte[] bytes = DirtyShoeProtocol.encode(message);
            lastSyncStamp = stamp;
            if ((force || !Arrays.equals(bytes, lastUpload)) && DirtyShoeNetwork.available(mc.getConnection().getConnection())) {
                DirtyShoeNetwork.CHANNEL.sendToServer(new SyncPacket(bytes));
                lastUpload = bytes;
            }
        } catch (IOException | RuntimeException ex) {
            DirtyShoeClient.LOG.warn("Cannot upload DirtyShoe state", ex);
        }
    }

    private void captureLocal() {
        var equipped = engine.equipment.pluginMemory.exportEquipped();
        lastLocal = new ClientServerPersistenceData(PlayerPersistenceData.capture(engine.soil, engine.climate), equipped[0], equipped[1]);
    }

    private void saveLocal() {
        if (!serverSynced && localLoaded && uuid != null && address != null && lastLocal != null) {
            storage.save(address, uuid, lastLocal);
        }
    }

    public void beforeDisconnect() {
        if (serverSynced) {
            var mc = Minecraft.getInstance();
            var server = mc.getSingleplayerServer();
            if (server != null && restored && !dead && mc.player != null) {
                var b = engine.equipment.equipped(mc.player.getItemBySlot(EquipmentSlot.FEET));
                var l = engine.equipment.equipped(mc.player.getItemBySlot(EquipmentSlot.LEGS));
                var message = new SyncSelf(PlayerPersistenceData.capture(engine.soil, engine.climate),
                    b == null ? null : b.id(), engine.equipment.upload(b), l == null ? null : l.id(), engine.equipment.upload(l));
                try {
                    byte[] bytes = DirtyShoeProtocol.encode(message);
                    if (!Arrays.equals(bytes, lastUpload)) {
                        lastUpload = bytes;
                        UUID playerId = mc.player.getUUID();
                        server.execute(() -> {
                            var adapter = DirtyShoeServer.get(server);
                            if (adapter != null) adapter.core.onFinalPlayerSync(playerId, bytes);
                        });
                    }
                } catch (IOException | RuntimeException ex) {
                    DirtyShoeClient.LOG.warn("Cannot flush singleplayer DirtyShoe state", ex);
                }
            } else {
                flush(true);
            }
        } else if (localLoaded) {
            captureLocal();
            saveLocal();
        }
    }

    public void command(byte type, double value, int level, boolean enabled) {
        if (serverSynced) {
            if (!restored) {
                feedback(DirtyCommands.tr("dirtyshoe.command.wait_sync"));
                return;
            }
            send(new CommandAction(type, value, level, enabled));
        } else {
            apply(type, value, level, enabled);
        }
    }

    private boolean apply(byte type, double value, int level, boolean enabled) {
        switch (type) {
            case ACTION_HELP:
                DirtyCommands.showMenu();
                return false;
            case ACTION_CURRENT:
                DirtyCommands.showCurrent(engine);
                return false;
            case ACTION_SET_COVERAGE:
                engine.soil.setCoverage(value);
                engine.equipment.markEquippedModified();
                feedback(DirtyCommands.tr("dirtyshoe.command.set_coverage", SurfaceRules.pct(value)));
                return true;
            case ACTION_SET_CONCENTRATION:
                if (!engine.soil.setConcentration(value)) {
                    feedback(DirtyCommands.tr("dirtyshoe.command.no_stain"));
                    return false;
                }
                engine.equipment.markEquippedModified();
                feedback(DirtyCommands.tr("dirtyshoe.command.set_concentration", SurfaceRules.pct(value)));
                return true;
            case ACTION_EFFECT_WET:
            case ACTION_EFFECT_DRY: {
                boolean wet = type == ACTION_EFFECT_WET;
                (wet ? engine.climate.wetCommand : engine.climate.dryCommand).set(level, value);
                engine.climate.refresh();
                String effectName = DirtyCommands.tr(wet ? "effect.dirtyshoe.wet" : "effect.dirtyshoe.dry");
                if (level == 0) {
                    feedback(DirtyCommands.tr("dirtyshoe.command.effect_cleared", effectName));
                } else {
                    String dur = value < 0
                        ? DirtyCommands.tr("dirtyshoe.duration.permanent")
                        : DirtyCommands.tr("dirtyshoe.duration.seconds", (long) value);
                    feedback(DirtyCommands.tr("dirtyshoe.command.effect_set", effectName, level, dur));
                }
                return true;
            }
            case ACTION_ARMOR_CHECK:
                engine.setArmorCheck(enabled);
                try {
                    engine.rules.saveArmorCheck(enabled);
                } catch (IOException ex) {
                    DirtyShoeClient.LOG.warn("Cannot save armorcheck", ex);
                    feedback(DirtyCommands.tr("dirtyshoe.command.save_failed"));
                }
                feedback(DirtyCommands.tr(enabled ? "dirtyshoe.command.armor_enabled" : "dirtyshoe.command.armor_disabled"));
                return true;
            default:
                return false;
        }
    }

    private static void feedback(String text) {
        var mc = Minecraft.getInstance();
        if (mc.player != null) mc.player.displayClientMessage(DirtyCommands.legacy("§6[DirtyShoe] " + text), false);
    }
}
