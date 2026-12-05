package io.github.bingkkni.dirtyshoe.core;

import java.io.IOException;
import java.util.*;
import static io.github.bingkkni.dirtyshoe.core.DirtyShoeCodec.*;
import static io.github.bingkkni.dirtyshoe.core.DirtyShoeProtocol.*;

/** Single server-thread state machine. No Minecraft or client class dependencies. */
public final class DirtyShoeServerCore {
    public interface ServerBridge {
        void sendToPlayer(UUID player, byte[] payload);
        void disconnectPlayer(UUID player, String reason);
        boolean isMultiplayer();
        boolean hasOpPermission(UUID player);
        default boolean hasPermission(UUID player, DirtyPermission permission) {
            return hasOpPermission(player) || (permission != null && permission.defaultAllowInMultiplayer);
        }
        default boolean canSend(UUID player) { return true; }
        boolean isRealPlayer(UUID player);
        Collection<UUID> getOnlinePlayers();
        String getDimensionKey(UUID player);
        double[] getPlayerPos(UUID player);
        String[] getEquippedArmorIds(UUID player);
        void logInfo(String message);
        void logWarn(String message, Throwable error);
    }
    public static final String REQUIRED_MOD_REASON = "This server requires DirtyShoe mod (protocol v1). / 此服务器需要安装对应版本的 DirtyShoe（物理灰尘）模组才能加入。";
    public static final String DENIED = "§c需要管理员权限（OP 等级 2）才能使用此指令。";
    private static final class Session {
        int pending = 100; boolean authenticated, dead;
        long revision;
        String bootsId, leggingsId;
        final Set<String> hydratedArmorIds = new HashSet<String>();
        final Map<UUID, Long> seen = new HashMap<UUID, Long>();
        long cachedVisualRevision = -1;
        byte[] cachedVisualBytes;
    }
    private static final class PlayerSnapshot {
        final String dimension;
        final double x, y, z;
        final boolean validPos;
        PlayerSnapshot(String dimension, double[] pos) {
            this.dimension = dimension;
            if (pos != null && pos.length >= 3) {
                this.x = pos[0]; this.y = pos[1]; this.z = pos[2]; this.validPos = true;
            } else {
                this.x = 0; this.y = 0; this.z = 0; this.validPos = false;
            }
        }
    }
    private final ServerBridge bridge;
    private final WorldDirtyStorage storage;
    private final Map<UUID, Session> sessions = new LinkedHashMap<UUID, Session>();
    private final Map<UUID, PlayerPersistenceData> players = new HashMap<UUID, PlayerPersistenceData>();
    private final Map<String, SoilLayer> armorSoil;
    private final Set<UUID> dirtyPlayers = new HashSet<UUID>();
    private boolean armorDirty;
    private long version;
    private int ticks;
    public DirtyShoeServerCore(ServerBridge bridge, WorldDirtyStorage storage) {
        this.bridge = bridge; this.storage = storage; armorSoil = storage.loadArmor();
    }
    public boolean isAuthenticated(UUID uuid) { Session s = sessions.get(uuid); return s != null && s.authenticated; }
    public PlayerPersistenceData playerData(UUID uuid) { return players.get(uuid); }
    public SoilLayer armorData(String id) { SoilLayer soil = armorSoil.get(id); return soil == null ? null : copyLayer(soil); }
    public void onPlayerJoin(UUID uuid) {
        if (uuid == null || !bridge.isRealPlayer(uuid)) return;
        if (sessions.containsKey(uuid)) onPlayerLeave(uuid);
        sessions.put(uuid, new Session());
        if (bridge.canSend(uuid)) {
            send(uuid, new ServerHello(PROTOCOL_VERSION, bridge.isMultiplayer(), canAdmin(uuid)));
        }
    }
    private boolean canUse(UUID uuid, DirtyPermission permission) {
        if (permission == null) return false;
        if (!bridge.isMultiplayer() || bridge.hasOpPermission(uuid)) return true;
        return bridge.hasPermission(uuid, permission);
    }
    private boolean canAdmin(UUID uuid) {
        return canUse(uuid, DirtyPermission.SET) && canUse(uuid, DirtyPermission.EFFECT) && canUse(uuid, DirtyPermission.ARMOR_CHECK);
    }
    private boolean send(UUID uuid, Message message) {
        try { return sendRaw(uuid, DirtyShoeProtocol.encode(message)); }
        catch (IOException | RuntimeException ex) { bridge.logWarn("Cannot send DirtyShoe message to " + uuid, ex); return false; }
    }
    private boolean sendRaw(UUID uuid, byte[] encoded) {
        try { bridge.sendToPlayer(uuid, encoded); return true; }
        catch (RuntimeException ex) { bridge.logWarn("Cannot send DirtyShoe message to " + uuid, ex); return false; }
    }
    public void onPayload(UUID uuid, byte[] payload) {
        if (uuid == null || !bridge.isRealPlayer(uuid) || !sessions.containsKey(uuid)) return;
        try { onMessage(uuid, DirtyShoeProtocol.decode(payload)); }
        catch (IOException | RuntimeException ex) { bridge.logWarn("Invalid DirtyShoe packet from " + uuid, ex); }
    }
    /** Accepts a final closing SyncSelf from an integrated-server local player whose Netty channel just closed. */
    public void onFinalPlayerSync(UUID uuid, byte[] payload) {
        Session s = uuid == null ? null : sessions.get(uuid);
        if (s == null || !s.authenticated) return;
        try {
            Message msg = DirtyShoeProtocol.decode(payload);
            if (msg instanceof SyncSelf) applySyncSelf(uuid, s, (SyncSelf) msg, false);
        } catch (IOException | RuntimeException ex) { bridge.logWarn("Invalid final DirtyShoe packet from " + uuid, ex); }
    }
    public void onMessage(UUID uuid, Message message) {
        Session s = sessions.get(uuid);
        if (s == null || !bridge.isRealPlayer(uuid)) return;
        if (message instanceof ClientHello) {
            if (((ClientHello) message).protocolVersion != PROTOCOL_VERSION) {
                onPlayerLeave(uuid); bridge.disconnectPlayer(uuid, REQUIRED_MOD_REASON); return;
            }
            if (s.authenticated) {
                // An in-session hello is a snapshot barrier, not a reload from disk.
                // TCP order guarantees the preceding final SyncSelf has been applied.
                restoreSelf(uuid, s);
                return;
            }
            s.authenticated = true; s.revision = ++version;
            if (!players.containsKey(uuid)) players.put(uuid, storage.loadPlayer(uuid));
            restoreSelf(uuid, s);
            bridge.logInfo("DirtyShoe handshake complete: " + uuid);
            reconcileVisuals();
        } else if (s.authenticated && message instanceof SyncSelf) {
            applySyncSelf(uuid, s, (SyncSelf) message, true);
        } else if (s.authenticated && message instanceof CommandAction) {
            CommandAction a = (CommandAction) message;
            DirtyPermission perm = DirtyPermission.forAction(a.actionType);
            boolean known = perm != null;
            boolean allowed = known && canUse(uuid, perm);
            if (allowed && a.actionType == ACTION_ARMOR_CHECK) {
                PlayerPersistenceData p = players.get(uuid);
                players.put(uuid, new PlayerPersistenceData(p.inner, p.outer, p.climate, a.boolValue, p.contacts, p.dustBudget, p.stain0, p.stain1));
                dirtyPlayers.add(uuid); s.revision = ++version;
            }
            send(uuid, new CommandResult(allowed, a.actionType, a.doubleValue, a.intValue, a.boolValue,
                allowed ? "" : known ? DENIED : "Unknown DirtyShoe action"));
            if (allowed && a.actionType == ACTION_ARMOR_CHECK) reconcileVisuals();
        }
    }
    private void applySyncSelf(UUID uuid, Session s, SyncSelf sync, boolean broadcast) {
        try { players.put(uuid, PlayerPersistenceData.copyAndValidate(sync.playerData)); }
        catch (IOException ex) { bridge.logWarn("Invalid player state from " + uuid, ex); return; }
        dirtyPlayers.add(uuid); s.dead = false; s.revision = ++version; updateEquipment(uuid, s);
        acceptArmor(uuid, s, s.bootsId, sync.bootsId, sync.boots);
        acceptArmor(uuid, s, s.leggingsId, sync.leggingsId, sync.leggings);
        if (broadcast) reconcileVisuals();
    }
    private void restoreSelf(UUID uuid, Session s) {
        updateEquipment(uuid, s);
        Map<String, SoilLayer> equipped = new LinkedHashMap<String, SoilLayer>();
        for (String id : new String[] {s.bootsId, s.leggingsId}) if (id != null && armorSoil.containsKey(id)) {
            equipped.put(id, copyLayer(armorSoil.get(id)));
        }
        if (send(uuid, new RestoreSelf(players.get(uuid), equipped, bridge.isMultiplayer(), canAdmin(uuid))))
            s.hydratedArmorIds.addAll(equipped.keySet());
    }
    private void acceptArmor(UUID uuid, Session s, String equippedId, String suppliedId, SoilLayer incoming) {
        if (equippedId == null || !equippedId.equals(suppliedId) || incoming == null) return;
        SoilLayer existing = armorSoil.get(equippedId);
        if (existing != null && !existing.isEmpty() && !s.hydratedArmorIds.contains(equippedId)) {
            // The first upload may precede hydration. Never let it erase authoritative armor.
            hydrate(uuid, s, equippedId); return;
        }
        s.hydratedArmorIds.add(equippedId);
        if (incoming.isEmpty()) armorSoil.remove(equippedId);
        else armorSoil.put(equippedId, copyLayer(incoming));
        armorDirty = true;
        armorChanged(equippedId);
    }
    private void armorChanged(String id) {
        for (Session other : sessions.values()) if (id.equals(other.bootsId) || id.equals(other.leggingsId)) other.revision = ++version;
    }
    private void updateEquipment(UUID uuid, Session s) {
        String[] ids = bridge.getEquippedArmorIds(uuid);
        String b = ids != null && ids.length > 0 ? ids[0] : null;
        String l = ids != null && ids.length > 1 ? ids[1] : null;
        if (!Objects.equals(b, s.bootsId) || !Objects.equals(l, s.leggingsId)) {
            s.bootsId = b; s.leggingsId = l; s.revision = ++version;
        }
    }
    private void hydrate(UUID uuid, Session s, String id) {
        if (id != null && armorSoil.containsKey(id) && !s.hydratedArmorIds.contains(id)) {
            if (send(uuid, new ArmorData(id, copyLayer(armorSoil.get(id))))) {
                s.hydratedArmorIds.add(id); s.revision = ++version;
            }
        }
    }
    public void tick() {
        ticks++;
        Set<UUID> online = new HashSet<UUID>(bridge.getOnlinePlayers());
        for (UUID uuid : new ArrayList<UUID>(sessions.keySet())) {
            Session s = sessions.get(uuid);
            if (!online.contains(uuid) || !bridge.isRealPlayer(uuid)) { onPlayerLeave(uuid); continue; }
            if (!s.authenticated) {
                if (--s.pending <= 0) { onPlayerLeave(uuid); bridge.disconnectPlayer(uuid, REQUIRED_MOD_REASON); }
            } else {
                updateEquipment(uuid, s); hydrate(uuid, s, s.bootsId); hydrate(uuid, s, s.leggingsId);
            }
        }
        reconcileVisuals();
        if (ticks % 600 == 0) saveDirty();
    }
    private static boolean nearby(PlayerSnapshot a, PlayerSnapshot b) {
        if (a == null || b == null || !a.validPos || !b.validPos || a.dimension == null || !a.dimension.equals(b.dimension)) return false;
        double dx = a.x - b.x, dy = a.y - b.y, dz = a.z - b.z;
        return dx * dx + dy * dy + dz * dz <= 96 * 96;
    }
    private byte[] encodedVisual(UUID uuid, Session s) throws IOException {
        if (s.cachedVisualBytes != null && s.cachedVisualRevision == s.revision) return s.cachedVisualBytes;
        PlayerPersistenceData p = players.get(uuid);
        RemoteVisual v = new RemoteVisual(uuid, p.armorCheck, p.inner, p.outer,
            s.bootsId, s.bootsId == null ? null : armorSoil.get(s.bootsId),
            s.leggingsId, s.leggingsId == null ? null : armorSoil.get(s.leggingsId));
        byte[] bytes = DirtyShoeProtocol.encode(v);
        s.cachedVisualRevision = s.revision;
        s.cachedVisualBytes = bytes;
        return bytes;
    }
    private void reconcileVisuals() {
        int authCount = 0;
        for (Session s : sessions.values()) if (s.authenticated) authCount++;
        if (authCount <= 1) {
            if (authCount == 1) {
                for (Map.Entry<UUID, Session> viewer : sessions.entrySet()) {
                    if (!viewer.getValue().authenticated || viewer.getValue().seen.isEmpty()) continue;
                    Map<UUID, Long> seen = viewer.getValue().seen;
                    for (UUID old : new ArrayList<UUID>(seen.keySet())) {
                        if (send(viewer.getKey(), new RemoteClear(old))) seen.remove(old);
                    }
                }
            }
            return;
        }
        Map<UUID, PlayerSnapshot> snapshots = new HashMap<UUID, PlayerSnapshot>(authCount * 2);
        for (Map.Entry<UUID, Session> e : sessions.entrySet()) {
            if (e.getValue().authenticated) {
                snapshots.put(e.getKey(), new PlayerSnapshot(bridge.getDimensionKey(e.getKey()), bridge.getPlayerPos(e.getKey())));
            }
        }
        for (Map.Entry<UUID, Session> viewer : sessions.entrySet()) {
            if (!viewer.getValue().authenticated) continue;
            PlayerSnapshot viewerSnap = snapshots.get(viewer.getKey());
            Map<UUID, Long> seen = viewer.getValue().seen;
            if (!seen.isEmpty()) {
                for (UUID old : new ArrayList<UUID>(seen.keySet())) {
                    Session target = sessions.get(old);
                    if (target == null || !target.authenticated || target.dead || !nearby(viewerSnap, snapshots.get(old))) {
                        if (send(viewer.getKey(), new RemoteClear(old))) seen.remove(old);
                    }
                }
            }
            for (Map.Entry<UUID, Session> target : sessions.entrySet()) {
                if (viewer.getKey().equals(target.getKey()) || !target.getValue().authenticated || target.getValue().dead
                        || !nearby(viewerSnap, snapshots.get(target.getKey()))) continue;
                Long sent = seen.get(target.getKey());
                if (sent == null || sent.longValue() != target.getValue().revision) {
                    try {
                        if (sendRaw(viewer.getKey(), encodedVisual(target.getKey(), target.getValue())))
                            seen.put(target.getKey(), target.getValue().revision);
                    } catch (IOException ex) {
                        bridge.logWarn("Cannot encode RemoteVisual for " + target.getKey(), ex);
                    }
                }
            }
        }
    }
    public void onPlayerDeath(UUID uuid) {
        Session s = sessions.get(uuid); if (s == null || !s.authenticated) return;
        PlayerPersistenceData old = players.get(uuid);
        players.put(uuid, new PlayerPersistenceData(new SoilLayer(), new SoilLayer(), new Climate().snapshot(), old.armorCheck, 0, 0, 0, 0));
        s.dead = true; s.revision = ++version; dirtyPlayers.add(uuid); reconcileVisuals();
    }
    public void onPlayerRespawn(UUID uuid) {
        Session s = sessions.get(uuid);
        if (s == null || !s.authenticated || !bridge.isRealPlayer(uuid)) return;
        s.dead = false; s.revision = ++version;
        restoreSelf(uuid, s);
        reconcileVisuals();
    }
    public void onDimensionChanged(UUID uuid) {
        Session s = sessions.get(uuid); if (s != null) { s.revision = ++version; reconcileVisuals(); }
    }
    public void onPlayerLeave(UUID uuid) {
        sessions.remove(uuid);
        reconcileVisuals();
        if (dirtyPlayers.contains(uuid)) {
            PlayerPersistenceData p = players.get(uuid);
            if (p != null && storage.savePlayer(uuid, p)) dirtyPlayers.remove(uuid);
        }
        if (armorDirty && storage.saveArmor(armorSoil)) armorDirty = false;
        // Retain a failed write for the next autosave rather than losing data on logout.
        if (!dirtyPlayers.contains(uuid)) players.remove(uuid);
    }
    public void onPlayerLogout(UUID uuid) { onPlayerLeave(uuid); }
    public void saveDirty() {
        for (UUID uuid : new ArrayList<UUID>(dirtyPlayers)) {
            PlayerPersistenceData p = players.get(uuid);
            if (p != null && storage.savePlayer(uuid, p)) {
                dirtyPlayers.remove(uuid);
                if (!sessions.containsKey(uuid)) players.remove(uuid);
            }
        }
        if (armorDirty && storage.saveArmor(armorSoil)) armorDirty = false;
    }
    public void saveAll() {
        dirtyPlayers.addAll(players.keySet()); armorDirty = true; saveDirty();
    }
}
