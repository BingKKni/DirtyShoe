package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.*;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EquipmentSlot;
import java.io.IOException;
import java.util.*;
import static io.github.bingkkni.dirtyshoe.core.DirtyShoeCodec.*;
import static io.github.bingkkni.dirtyshoe.core.DirtyShoeProtocol.*;

/** Lifetime is the network connection, NOT the PLAY handler (proxy reconfiguration). */
public final class DirtyShoeSession {
    private final DirtyShoeEngine engine;
    private final ClientLocalStorage storage = new ClientLocalStorage(FabricLoader.getInstance().getGameDir(),
        (message, error) -> DirtyShoeClient.LOG.warn(message, error));
    public boolean serverSynced;
    private boolean restored, localLoaded, dead;
    private int ticks;
    private String address;
    private UUID uuid;
    private ClientServerPersistenceData lastLocal;
    private byte[] lastUpload;
    private SyncStamp lastStamp;
    private final DisconnectBarrier disconnectBarrier = new DisconnectBarrier();

    private record SyncStamp(
            long innerVersion, long outerVersion,
            boolean armorCheck, long contacts, long dustBits, long stain0Bits, long stain1Bits,
            String bootsId, long bootsVersion, String legsId, long legsVersion,
            Climate.Snapshot climate) {
        static SyncStamp capture(SoilState soil, Climate climate, String bid, SoilLayer ub, String lid, SoilLayer ul) {
            return new SyncStamp(
                soil.inner.version, soil.outer.version,
                soil.armorCheck, soil.contacts(),
                Double.doubleToRawLongBits(soil.dustBudget()),
                Double.doubleToRawLongBits(soil.stainBudget(0)),
                Double.doubleToRawLongBits(soil.stainBudget(1)),
                bid, ub == null ? -1L : ub.version,
                lid, ul == null ? -1L : ul.version,
                climate.snapshot());
        }
        boolean matches(SyncStamp o) {
            if (o == null || innerVersion != o.innerVersion || outerVersion != o.outerVersion
                    || armorCheck != o.armorCheck || contacts != o.contacts
                    || dustBits != o.dustBits || stain0Bits != o.stain0Bits || stain1Bits != o.stain1Bits
                    || bootsVersion != o.bootsVersion || legsVersion != o.legsVersion
                    || !Objects.equals(bootsId, o.bootsId) || !Objects.equals(legsId, o.legsId)) return false;
            Climate.Snapshot a = climate, b = o.climate;
            return Double.compare(a.waterAge, b.waterAge) == 0
                && Double.compare(a.rainBonus, b.rainBonus) == 0
                && Double.compare(a.snowBonus, b.snowBonus) == 0
                && Double.compare(a.lavaProtection, b.lavaProtection) == 0
                && Double.compare(a.interval, b.interval) == 0
                && Double.compare(a.activity, b.activity) == 0
                && a.wasWater == b.wasWater && a.wasLava == b.wasLava
                && a.wasRain == b.wasRain && a.wasSnow == b.wasSnow
                && Double.compare(a.automaticWet, b.automaticWet) == 0
                && Double.compare(a.automaticDry, b.automaticDry) == 0
                && Double.compare(a.wet, b.wet) == 0
                && Double.compare(a.dry, b.dry) == 0
                && a.wetManualLevel == b.wetManualLevel
                && Double.compare(a.wetManualRemaining, b.wetManualRemaining) == 0
                && a.dryManualLevel == b.dryManualLevel
                && Double.compare(a.dryManualRemaining, b.dryManualRemaining) == 0;
        }
    }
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
        if (!connected() || !ClientPlayNetworking.canSend(DirtyShoePayload.TYPE)) return;
        try { ClientPlayNetworking.send(new DirtyShoePayload(DirtyShoeProtocol.encode(message))); }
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
                    serverSynced = true; restored = false; localLoaded = false; lastLocal = null; lastUpload = null; lastStamp = null;
                    engine.soil.clearSkinOnly(); engine.climate.clear(); engine.soil.boots = null; engine.soil.leggings = null;
                    engine.equipment.serverMode(); engine.remoteVisuals.clear(); engine.teleport();
                }
                send(new ClientHello(PROTOCOL_VERSION));
            } else if (serverSynced && message instanceof RestoreSelf restore) {
                restore.playerData.applyTo(engine.soil, engine.climate);
                for (var entry : restore.armorById.entrySet()) engine.equipment.hydrate(entry.getKey(), entry.getValue());
                restored = true; engine.teleport();
                disconnectBarrier.acknowledge();
            } else if (serverSynced && message instanceof ArmorData armor) {
                engine.equipment.hydrate(armor.armorId, armor.soil);
            } else if (serverSynced && message instanceof RemoteVisual visual) {
                var existing = engine.remoteVisuals.get(visual.playerUuid);
                if (existing != null) existing.update(visual);
                else engine.remoteVisuals.put(visual.playerUuid, new RemotePlayerState(visual));
            } else if (serverSynced && message instanceof RemoteClear clear) {
                engine.remoteVisuals.remove(clear.playerUuid); engine.textures.removePlayer(clear.playerUuid);
            } else if (serverSynced && message instanceof CommandResult result) {
                if (result.success) {
                    if (apply(result.actionType, result.doubleValue, result.intValue, result.boolValue)) {
                        flush(false);
                    }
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
        } else if (localLoaded) {
            if (ticks % 600 == 0) { captureLocal(); saveLocal(); }
        }
    }
    public void flush(boolean force) {
        var mc = Minecraft.getInstance();
        if (!serverSynced || !restored || dead || mc.player == null || !connected()) return;
        var b = engine.equipment.equipped(mc.player.getItemBySlot(EquipmentSlot.FEET));
        var l = engine.equipment.equipped(mc.player.getItemBySlot(EquipmentSlot.LEGS));
        String bid = b == null ? null : b.id(), lid = l == null ? null : l.id();
        SoilLayer ub = engine.equipment.upload(b), ul = engine.equipment.upload(l);
        SyncStamp stamp = SyncStamp.capture(engine.soil, engine.climate, bid, ub, lid, ul);
        if (!force && lastUpload != null && stamp.matches(lastStamp)) return;
        var message = new SyncSelf(PlayerPersistenceData.capture(engine.soil, engine.climate), bid, ub, lid, ul);
        try {
            byte[] bytes = DirtyShoeProtocol.encode(message);
            if (force || !Arrays.equals(bytes, lastUpload)) {
                if (ClientPlayNetworking.canSend(DirtyShoePayload.TYPE)) {
                    ClientPlayNetworking.send(new DirtyShoePayload(bytes));
                    lastUpload = bytes;
                    lastStamp = stamp;
                }
            } else {
                lastStamp = stamp;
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
                DirtyCommands.printMenu();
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
                String effectName = DirtyCommands.tr(type == ACTION_EFFECT_WET ? "effect.dirtyshoe.wet" : "effect.dirtyshoe.dry");
                if (level == 0) {
                    feedback(DirtyCommands.tr("dirtyshoe.command.effect_cleared", effectName));
                } else {
                    String dur = value < 0
                        ? DirtyCommands.tr("dirtyshoe.duration.permanent")
                        : DirtyCommands.tr("dirtyshoe.duration.seconds", (long) Math.round(value));
                    feedback(DirtyCommands.tr("dirtyshoe.command.effect_set", effectName, level, dur));
                }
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
        var mc = Minecraft.getInstance(); if (mc.player != null) mc.player.sendSystemMessage(DirtyCommands.legacy("§6[DirtyShoe] " + text));
    }
}
