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
    private boolean synced, restored, localLoaded, dead;
    private int ticks;
    private Object dimension, world;
    private String serverKey;
    private UUID uuid;
    private byte[] lastSent;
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
                if (hello.protocolVersion != PROTOCOL_VERSION) { ClientPlatform.tell("DirtyShoe protocol mismatch"); return; }
                if (!synced) {
                    if (localLoaded) saveLocal();
                    synced = true; restored = false; engine.soil.clearSkinOnly(); engine.climate.clear();
                    engine.equipment.serverMode(); engine.teleport(); lastSent = null;
                }
                send(new ClientHello(PROTOCOL_VERSION));
            } else if (synced && msg instanceof RestoreSelf) {
                RestoreSelf restore = (RestoreSelf) msg;
                restore.playerData.applyTo(engine.soil, engine.climate);
                for (Map.Entry<String, SoilLayer> entry : restore.armorById.entrySet()) engine.equipment.hydrate(entry.getKey(), entry.getValue());
                restored = true; engine.teleport(); lastSent = null;
            } else if (synced && msg instanceof ArmorData) {
                ArmorData armor = (ArmorData) msg; engine.equipment.hydrate(armor.armorId, armor.soil);
            } else if (synced && msg instanceof RemoteVisual) {
                RemoteVisual visual = (RemoteVisual) msg; remoteVisuals.put(visual.playerUuid, visual);
            } else if (synced && msg instanceof RemoteClear) {
                UUID id = ((RemoteClear) msg).playerUuid; remoteVisuals.remove(id); engine.textures.removePlayer(id);
            } else if (synced && msg instanceof CommandResult) {
                CommandResult result = (CommandResult) msg;
                if (result.success) { pendingCommands.add(result); applyPendingCommands(); }
                else ClientPlatform.tell(result.message);
            }
        } catch (IOException | RuntimeException ex) { DirtyShoeClient.LOG.warn("Invalid server DirtyShoe payload", ex); }
    }
    public boolean beforeTick() {
        ticks++;
        if (uuid == null) { uuid = ClientPlatform.uuid(); serverKey = ClientPlatform.serverKey(); }
        Object now = ClientPlatform.dimension();
        if (dimension != null && (!dimension.equals(now) || world != ClientPlatform.worldToken())) {
            engine.equipment.memory.onDimensionChanged(); engine.teleport();
            remoteVisuals.clear(); engine.textures.clearPlayers();
        }
        dimension = now; world = ClientPlatform.worldToken();
        engine.equipment.tick(Minecraft.getMinecraft());
        if (!synced && !localLoaded && ticks >= 20) {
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
            remoteVisuals.keySet().removeIf(id -> !ClientPlatform.present(id));
        }
        if (dead) { dead = false; engine.teleport(); }
        applyPendingCommands();
        // Null armor fields request authority without ever transmitting clean placeholders.
        if (synced && restored && ticks % 10 == 0 && (!engine.equipment.ready(boots) || !engine.equipment.ready(legs))) {
            lastSent = null; flush();
        }
        return synced ? restored && engine.equipment.ready(boots) && engine.equipment.ready(legs) : localLoaded;
    }
    public void afterTick() { if (synced && ticks % 10 == 0) flush(); if (!synced && ticks % 600 == 0) saveLocal(); }
    public void equipmentChanged() {
        if (!ClientPlatform.available()) return;
        engine.equipment.tick(Minecraft.getMinecraft());
        engine.textures.prepare(engine.soil, engine.equipment);
        flush();
    }
    public void death() {
        if (dead) return;
        dead = true; engine.soil.clearSkinOnly(); engine.climate.clear(); engine.teleport(); flush();
    }
    public void flush() {
        if (!synced) { if (localLoaded) saveLocal(); return; }
        if (!restored || dead || !ClientPlatform.connected()) return;
        EquipmentTracker.Piece b = engine.equipment.boots(), l = engine.equipment.leggings();
        try {
            // Never upload an unknown ID, even if a clean placeholder already exists for rendering.
            byte[] data = DirtyShoeProtocol.encode(new SyncSelf(PlayerPersistenceData.capture(engine.soil, engine.climate),
                b == null || !engine.equipment.ready(b) ? null : b.id(), b == null || !engine.equipment.ready(b) ? null : b.soil(),
                l == null || !engine.equipment.ready(l) ? null : l.id(), l == null || !engine.equipment.ready(l) ? null : l.soil()));
            if (!Arrays.equals(data, lastSent)) { DirtyShoeNetwork.sendToServer(data); lastSent = data; }
        } catch (IOException | RuntimeException ex) { DirtyShoeClient.LOG.warn("Cannot sync DirtyShoe state", ex); }
    }
    private void saveLocal() {
        if (!localLoaded || uuid == null) return;
        EquippedArmorSnapshot[] armor = engine.equipment.memory.exportEquipped();
        storage.save(serverKey, uuid, new ClientServerPersistenceData(PlayerPersistenceData.capture(engine.soil, engine.climate), armor[0], armor[1]));
    }
    /** True means handled by server authority; caller must not apply optimistically. */
    public boolean request(byte action, double value, int level, boolean enabled) {
        if (!synced) return false;
        if (restored && engine.equipment.ready(engine.equipment.boots()) && engine.equipment.ready(engine.equipment.leggings())) {
            engine.textures.prepare(engine.soil, engine.equipment);
            flush(); send(new CommandAction(action, value, level, enabled));
        }
        else ClientPlatform.tell("DirtyShoe: 等待服务端恢复数据。");
        return true;
    }
    private void applyPendingCommands() {
        if (pendingCommands.isEmpty() || !ClientPlatform.available() || !restored) return;
        engine.equipment.tick(Minecraft.getMinecraft());
        if (!engine.equipment.ready(engine.equipment.boots()) || !engine.equipment.ready(engine.equipment.leggings())) return;
        engine.textures.prepare(engine.soil, engine.equipment);
        while (!pendingCommands.isEmpty()) apply(pendingCommands.remove());
        flush();
    }
    private void apply(CommandResult result) {
        switch (result.actionType) {
            case ACTION_SET_COVERAGE: engine.soil.setCoverage(result.doubleValue); break;
            case ACTION_SET_CONCENTRATION:
                if (!engine.soil.setConcentration(result.doubleValue)) ClientPlatform.tell("当前没有污渍，请先设置面积。"); break;
            case ACTION_EFFECT_WET: engine.climate.wetCommand.set(result.intValue, result.doubleValue); engine.climate.refresh(); break;
            case ACTION_EFFECT_DRY: engine.climate.dryCommand.set(result.intValue, result.doubleValue); engine.climate.refresh(); break;
            case ACTION_ARMOR_CHECK: engine.setArmorCheck(result.boolValue); break;
            default: return;
        }
        ClientPlatform.tell("§a[DirtyShoe] 指令已应用。");
    }
    public void close() { if (synced) flush(); else saveLocal(); remoteVisuals.clear(); }
}
