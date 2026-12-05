package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.*;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EquipmentSlot;
import java.io.IOException;
import java.util.*;
import static io.github.bingkkni.dirtyshoe.core.DirtyShoeCodec.*;
import static io.github.bingkkni.dirtyshoe.core.DirtyShoeProtocol.*;

/** Lifetime is the network connection, NOT the PLAY handler (proxy reconfiguration). */
public final class DirtyShoeSession {
    private record SyncRevision(
        long innerVersion, long outerVersion, boolean armorCheck,
        long contacts, double dustBudget, double stain0, double stain1,
        String bootsId, long bootsVersion, String leggingsId, long leggingsVersion,
        double waterAge, double rainBonus, double snowBonus, double lavaProtection,
        boolean wasWater, boolean wasLava, boolean wasRain, boolean wasSnow,
        double automaticWet, double automaticDry, double wet, double dry,
        int wetManualLevel, double wetManualRemaining, int dryManualLevel, double dryManualRemaining
    ) {}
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
    private SyncRevision lastRevision;
    private final DisconnectBarrier disconnectBarrier = new DisconnectBarrier();
    public boolean deferDisconnect(Runnable close) {
        var mc = Minecraft.getInstance();
        if (mc.getSingleplayerServer() != null) return false;
        if (!serverSynced || !restored || dead || !connected()) return false;
        return disconnectBarrier.defer(close, () -> flush(true), () -> send(new ClientHello(PROTOCOL_VERSION)));
    }
    public boolean disconnectPending() { return disconnectBarrier.pending(); }
    public void tickDisconnect() { disconnectBarrier.tick(connected(), Minecraft.getInstance()::execute); }
    private String lastBoots, lastLegs;
    public DirtyShoeSession(DirtyShoeEngine engine) { this.engine = engine; }
    private boolean connected() {
        var mc = Minecraft.getInstance();
        return mc.getConnection() != null && mc.getConnection().getConnection().isConnected();
    }
    public void send(Message message) {
        if (!connected() || !Minecraft.getInstance().getConnection().hasChannel(DirtyShoePayload.TYPE)) return;
        try { ClientPacketDistributor.sendToServer(new DirtyShoePayload(DirtyShoeProtocol.encode(message))); }
        catch (IOException | RuntimeException ex) { DirtyShoeClient.LOG.warn("Cannot send DirtyShoe state", ex); }
    }
    public void receive(byte[] data) {
        try {
            Message message = DirtyShoeProtocol.decode(data);
            if (message instanceof ServerHello hello) {
                if (hello.protocolVersion != PROTOCOL_VERSION) {
                    Minecraft.getInstance().getConnection().getConnection().disconnect(Component.literal(DirtyShoeServerCore.REQUIRED_MOD_REASON)); return;
                }
                if (!serverSynced) {
                    serverSynced = true; restored = false; localLoaded = false; lastLocal = null; lastUpload = null; lastRevision = null;
                    engine.soil.clearSkinOnly(); engine.climate.clear(); engine.soil.boots = null; engine.soil.leggings = null;
                    engine.equipment.serverMode(); engine.remoteVisuals.clear(); engine.teleport();
                }
                send(new ClientHello(PROTOCOL_VERSION));
            } else if (serverSynced && message instanceof RestoreSelf restore) {
                restore.playerData.applyTo(engine.soil, engine.climate);
                for (var entry : restore.armorById.entrySet()) engine.equipment.hydrate(entry.getKey(), entry.getValue());
                restored = true; lastRevision = null; engine.teleport();
                disconnectBarrier.acknowledge();
            } else if (serverSynced && message instanceof ArmorData armor) {
                engine.equipment.hydrate(armor.armorId, armor.soil);
            } else if (serverSynced && message instanceof RemoteVisual visual) {
                var existing = engine.remoteVisuals.get(visual.playerUuid);
                if (existing != null) existing.apply(visual);
                else engine.remoteVisuals.put(visual.playerUuid, new RemotePlayerState(visual));
            } else if (serverSynced && message instanceof RemoteClear clear) {
                engine.remoteVisuals.remove(clear.playerUuid); engine.textures.removePlayer(clear.playerUuid);
            } else if (serverSynced && message instanceof CommandResult result) {
                if (result.success) {
                    if (apply(result.actionType, result.doubleValue, result.intValue, result.boolValue)) flush(false);
                } else feedback(DirtyShoeServerCore.DENIED.equals(result.message) ? DirtyCommands.tr("dirtyshoe.command.denied") : result.message);
            }
        } catch (IOException | RuntimeException ex) { DirtyShoeClient.LOG.warn("Invalid DirtyShoe server message", ex); }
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
            localLoaded = true; engine.teleport();
        }
        boolean dying = mc.player.isDeadOrDying();
        if (dying && !dead) { engine.soil.clearSkinOnly(); engine.climate.clear(); engine.teleport(); }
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
            lastBoots = bid; lastLegs = lid;
        } else if (localLoaded && ticks % 600 == 0) {
            captureLocal(); saveLocal();
        }
    }
    public void flush(boolean force) {
        var mc = Minecraft.getInstance();
        if (!serverSynced || !restored || dead || mc.player == null || !connected()) return;
        var b = engine.equipment.equipped(mc.player.getItemBySlot(EquipmentSlot.FEET));
        var l = engine.equipment.equipped(mc.player.getItemBySlot(EquipmentSlot.LEGS));
        String bid = b == null ? null : b.id(), lid = l == null ? null : l.id();
        SoilLayer bSoil = engine.equipment.upload(b), lSoil = engine.equipment.upload(l);
        Climate.Snapshot cs = engine.climate.snapshot();
        SyncRevision rev = new SyncRevision(
            engine.soil.inner.version, engine.soil.outer.version, engine.soil.armorCheck,
            engine.soil.contacts(), engine.soil.dustBudget(), engine.soil.stainBudget(0), engine.soil.stainBudget(1),
            bid, bSoil == null ? -1L : bSoil.version, lid, lSoil == null ? -1L : lSoil.version,
            Math.min(60.0, cs.waterAge), cs.rainBonus, cs.snowBonus, cs.lavaProtection,
            cs.wasWater, cs.wasLava, cs.wasRain, cs.wasSnow,
            cs.automaticWet, cs.automaticDry, cs.wet, cs.dry,
            cs.wetManualLevel, cs.wetManualRemaining, cs.dryManualLevel, cs.dryManualRemaining
        );
        if (!force && rev.equals(lastRevision)) return;
        var playerData = new PlayerPersistenceData(copyLayer(engine.soil.inner), copyLayer(engine.soil.outer), cs,
            engine.soil.armorCheck, engine.soil.contacts(), engine.soil.dustBudget(), engine.soil.stainBudget(0), engine.soil.stainBudget(1));
        var message = new SyncSelf(playerData, bid, bSoil, lid, lSoil);
        try {
            byte[] bytes = DirtyShoeProtocol.encode(message);
            if (force || !Arrays.equals(bytes, lastUpload)) {
                if (mc.getConnection().hasChannel(DirtyShoePayload.TYPE)) {
                    ClientPacketDistributor.sendToServer(new DirtyShoePayload(bytes));
                    lastUpload = bytes;
                    lastRevision = rev;
                }
            } else {
                lastRevision = rev;
            }
        } catch (IOException | RuntimeException ex) { DirtyShoeClient.LOG.warn("Cannot upload DirtyShoe state", ex); }
    }
    private void captureLocal() {
        var equipped = engine.equipment.pluginMemory.exportEquipped();
        lastLocal = new ClientServerPersistenceData(PlayerPersistenceData.capture(engine.soil, engine.climate), equipped[0], equipped[1]);
    }
    private void saveLocal() {
        if (!serverSynced && localLoaded && uuid != null && address != null && lastLocal != null) storage.save(address, uuid, lastLocal);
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
                } catch (IOException | RuntimeException ex) { DirtyShoeClient.LOG.warn("Cannot flush singleplayer DirtyShoe state", ex); }
            } else {
                flush(true);
            }
        } else if (localLoaded) { captureLocal(); saveLocal(); }
    }
    public void command(byte type, double value, int level, boolean enabled) {
        if (serverSynced) {
            if (!restored) { feedback(DirtyCommands.tr("dirtyshoe.command.wait_sync")); return; }
            send(new CommandAction(type, value, level, enabled));
        } else {
            apply(type, value, level, enabled);
        }
    }
    private boolean apply(byte type, double value, int level, boolean enabled) {
        switch (type) {
            case ACTION_HELP -> {
                DirtyCommands.printHelp();
                return false;
            }
            case ACTION_CURRENT -> {
                DirtyCommands.printCurrent(engine);
                return false;
            }
            case ACTION_SET_COVERAGE -> {
                engine.soil.setCoverage(value);
                engine.equipment.markEquippedModified();
                feedback(DirtyCommands.tr("dirtyshoe.command.set_coverage", DirtyCommands.pct(value)));
                return true;
            }
            case ACTION_SET_CONCENTRATION -> {
                if (!engine.soil.setConcentration(value)) {
                    feedback(DirtyCommands.tr("dirtyshoe.command.no_stain"));
                    return false;
                }
                engine.equipment.markEquippedModified();
                feedback(DirtyCommands.tr("dirtyshoe.command.set_concentration", DirtyCommands.pct(value)));
                return true;
            }
            case ACTION_EFFECT_WET, ACTION_EFFECT_DRY -> {
                (type == ACTION_EFFECT_WET ? engine.climate.wetCommand : engine.climate.dryCommand).set(level, value);
                engine.climate.refresh();
                String name = DirtyCommands.tr(type == ACTION_EFFECT_WET ? "effect.dirtyshoe.wet" : "effect.dirtyshoe.dry");
                if (level == 0) feedback(DirtyCommands.tr("dirtyshoe.command.effect_cleared", name));
                else feedback(DirtyCommands.tr("dirtyshoe.command.effect_set", name, level,
                    value < 0 ? DirtyCommands.tr("dirtyshoe.duration.permanent") : DirtyCommands.tr("dirtyshoe.duration.seconds", (long) Math.ceil(value))));
                return true;
            }
            case ACTION_ARMOR_CHECK -> {
                engine.setArmorCheck(enabled);
                try { engine.rules.saveArmorCheck(enabled); }
                catch (IOException ex) { DirtyShoeClient.LOG.warn("Cannot save armorcheck", ex); feedback(DirtyCommands.tr("dirtyshoe.command.save_failed")); }
                feedback(DirtyCommands.tr(enabled ? "dirtyshoe.command.armor_enabled" : "dirtyshoe.command.armor_disabled"));
                return true;
            }
            default -> { return false; }
        }
    }
    private static void feedback(String text) {
        var mc = Minecraft.getInstance(); if (mc.player != null) mc.player.displayClientMessage(DirtyCommands.legacy("§6[DirtyShoe] " + text), false);
    }
}
