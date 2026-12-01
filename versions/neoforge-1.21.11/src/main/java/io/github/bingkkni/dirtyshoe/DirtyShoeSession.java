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
                    serverSynced = true; restored = false; localLoaded = false; lastLocal = null; lastUpload = null;
                    engine.soil.clearSkinOnly(); engine.climate.clear(); engine.soil.boots = null; engine.soil.leggings = null;
                    engine.equipment.serverMode(); engine.remoteVisuals.clear(); engine.refreshTextures = true; engine.teleport();
                }
                send(new ClientHello(PROTOCOL_VERSION));
            } else if (serverSynced && message instanceof RestoreSelf restore) {
                restore.playerData.applyTo(engine.soil, engine.climate);
                for (var entry : restore.armorById.entrySet()) engine.equipment.hydrate(entry.getKey(), entry.getValue());
                restored = true; engine.refreshTextures = true; engine.teleport();
                disconnectBarrier.acknowledge();
            } else if (serverSynced && message instanceof ArmorData armor) {
                engine.equipment.hydrate(armor.armorId, armor.soil); engine.refreshTextures = true;
            } else if (serverSynced && message instanceof RemoteVisual visual) {
                engine.remoteVisuals.put(visual.playerUuid, new RemotePlayerState(visual));
            } else if (serverSynced && message instanceof RemoteClear clear) {
                engine.remoteVisuals.remove(clear.playerUuid); engine.textures.removePlayer(clear.playerUuid);
            } else if (serverSynced && message instanceof CommandResult result) {
                if (result.success) {
                    if (result.actionType != ACTION_ARMOR_CHECK) apply(result.actionType, result.doubleValue, result.intValue, result.boolValue);
                    flush(true);
                } else feedback(result.message);
            }
        } catch (IOException | RuntimeException ex) { DirtyShoeClient.LOG.warn("Invalid DirtyShoe server message", ex); }
    }
    /** Called after the current equipment snapshot has been collected, before simulation. */
    public boolean beforeTick(Minecraft mc) {
        ticks++;
        if (uuid == null) {
            uuid = mc.player.getUUID();
            var server = mc.getCurrentServer();
            address = server != null ? server.ip : String.valueOf(mc.getConnection().getConnection().getRemoteAddress());
        }
        if (!serverSynced && !localLoaded && ticks >= 20) {
            var saved = storage.load(address, uuid);
            if (saved != null) {
                saved.player.applyTo(engine.soil, engine.climate);
                engine.equipment.pluginMemory.restoreEquipped(saved.boots, saved.leggings);
            }
            localLoaded = true; engine.refreshTextures = true; engine.teleport();
        }
        boolean dying = mc.player.isDeadOrDying();
        if (dying && !dead) { engine.soil.clearSkinOnly(); engine.climate.clear(); engine.teleport(); engine.refreshTextures = true; }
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
            captureLocal(); if (ticks % 600 == 0) saveLocal();
        }
    }
    public void flush(boolean force) {
        var mc = Minecraft.getInstance();
        if (!serverSynced || !restored || dead || mc.player == null || !connected()) return;
        var b = engine.equipment.equipped(mc.player.getItemBySlot(EquipmentSlot.FEET));
        var l = engine.equipment.equipped(mc.player.getItemBySlot(EquipmentSlot.LEGS));
        var message = new SyncSelf(PlayerPersistenceData.capture(engine.soil, engine.climate),
            b == null ? null : b.id(), engine.equipment.upload(b), l == null ? null : l.id(), engine.equipment.upload(l));
        try {
            byte[] bytes = DirtyShoeProtocol.encode(message);
            if ((force || !Arrays.equals(bytes, lastUpload)) && mc.getConnection().hasChannel(DirtyShoePayload.TYPE)) {
                ClientPacketDistributor.sendToServer(new DirtyShoePayload(bytes)); lastUpload = bytes;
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
                            var sp = server.getPlayerList().getPlayer(playerId);
                            if (adapter != null && sp != null) adapter.onPayload(sp, bytes);
                        });
                    }
                } catch (IOException | RuntimeException ex) { DirtyShoeClient.LOG.warn("Cannot flush singleplayer DirtyShoe state", ex); }
            } else {
                flush(true);
            }
        } else if (localLoaded) { captureLocal(); saveLocal(); }
    }
    public void command(byte type, double value, int level, boolean enabled) {
        if (type == ACTION_ARMOR_CHECK) {
            apply(type, value, level, enabled);
            if (serverSynced) send(new CommandAction(type, value, level, enabled));
        } else if (serverSynced) {
            if (!restored) { feedback("§e正在等待服务端恢复数据。"); return; }
            send(new CommandAction(type, value, level, enabled));
        } else apply(type, value, level, enabled);
    }
    private void apply(byte type, double value, int level, boolean enabled) {
        switch (type) {
            case ACTION_SET_COVERAGE -> { engine.soil.setCoverage(value); engine.equipment.markEquippedModified(); }
            case ACTION_SET_CONCENTRATION -> {
                if (!engine.soil.setConcentration(value)) { feedback("§e当前没有污渍，请先设置面积。"); return; }
                engine.equipment.markEquippedModified();
            }
            case ACTION_EFFECT_WET, ACTION_EFFECT_DRY -> {
                (type == ACTION_EFFECT_WET ? engine.climate.wetCommand : engine.climate.dryCommand).set(level, value); engine.climate.refresh();
            }
            case ACTION_ARMOR_CHECK -> {
                engine.setArmorCheck(enabled);
                try { engine.rules.saveArmorCheck(enabled); }
                catch (IOException ex) { DirtyShoeClient.LOG.warn("Cannot save armorcheck", ex); feedback("§c保存配置失败。"); }
            }
            default -> { return; }
        }
        engine.refreshTextures = true;
        feedback(type == ACTION_ARMOR_CHECK ? (enabled ? "§a已开启护甲沾染。" : "§a已关闭护甲沾染。") : "§aDirtyShoe 设置已生效。");
    }
    private static void feedback(String text) {
        var mc = Minecraft.getInstance(); if (mc.player != null) mc.player.displayClientMessage(DirtyCommands.legacy("§6[DirtyShoe] " + text), false);
    }
}
