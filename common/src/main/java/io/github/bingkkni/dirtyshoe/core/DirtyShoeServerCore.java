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
        boolean isRealPlayer(UUID player);
        Collection<UUID> getOnlinePlayers();
        String getDimensionKey(UUID player);
        double[] getPlayerPos(UUID player);
        String[] getEquippedArmorIds(UUID player);
        void logInfo(String message);
        void logWarn(String message, Throwable error);
    }
    public static final String REQUIRED_MOD_REASON = "This server requires DirtyShoe mod (protocol v1). / 此服务器需要安装对应版本的 DirtyShoe（物理灰尘）模组才能加入。";
    private static final String DENIED = "§c需要管理员权限（OP 等级 2）才能使用此指令。";
    private static final class Session {
        int pending = 100; boolean authenticated, dead;
        long revision;
        String bootsId, leggingsId;
        final Set<String> hydratedArmorIds = new HashSet<String>();
        final Map<UUID, Long> seen = new HashMap<UUID, Long>();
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
        send(uuid, new ServerHello(PROTOCOL_VERSION, bridge.isMultiplayer(), canAdmin(uuid)));
    }
    private boolean canAdmin(UUID uuid) { return !bridge.isMultiplayer() || bridge.hasOpPermission(uuid); }
    private boolean send(UUID uuid, Message message) {
        try { bridge.sendToPlayer(uuid, DirtyShoeProtocol.encode(message)); return true; }
        catch (IOException | RuntimeException ex) { bridge.logWarn("Cannot send DirtyShoe message to " + uuid, ex); return false; }
    }
    public void onPayload(UUID uuid, byte[] payload) {
        if (uuid == null || !bridge.isRealPlayer(uuid) || !sessions.containsKey(uuid)) return;
        try { onMessage(uuid, DirtyShoeProtocol.decode(payload)); }
        catch (IOException | RuntimeException ex) { bridge.logWarn("Invalid DirtyShoe packet from " + uuid, ex); }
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
            SyncSelf sync = (SyncSelf) message;
            // Round-trip detaches caller-owned mutable pixel arrays and validates scalar data.
            try { players.put(uuid, decodePlayerData(encodePlayerData(sync.playerData))); }
            catch (IOException ex) { bridge.logWarn("Invalid player state from " + uuid, ex); return; }
            dirtyPlayers.add(uuid); s.dead = false; s.revision = ++version; updateEquipment(uuid, s);
            acceptArmor(uuid, s, s.bootsId, sync.bootsId, sync.boots);
            acceptArmor(uuid, s, s.leggingsId, sync.leggingsId, sync.leggings);
            reconcileVisuals();
        } else if (s.authenticated && message instanceof CommandAction) {
            CommandAction a = (CommandAction) message;
            boolean known = a.actionType >= ACTION_SET_COVERAGE && a.actionType <= ACTION_ARMOR_CHECK;
            boolean allowed = known && (a.actionType == ACTION_ARMOR_CHECK || canAdmin(uuid));
            if (allowed && a.actionType == ACTION_ARMOR_CHECK) {
                PlayerPersistenceData p = players.get(uuid);
                players.put(uuid, new PlayerPersistenceData(p.inner, p.outer, p.climate, a.boolValue, p.contacts, p.dustBudget, p.stain0, p.stain1));
                dirtyPlayers.add(uuid); s.revision = ++version;
            }
            send(uuid, new CommandResult(allowed, a.actionType, a.doubleValue, a.intValue, a.boolValue,
                allowed ? "" : known ? DENIED : "Unknown DirtyShoe action"));
            reconcileVisuals();
        }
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
    private boolean nearby(UUID a, UUID b) {
        String dimension = bridge.getDimensionKey(a);
        if (dimension == null || !dimension.equals(bridge.getDimensionKey(b))) return false;
        double[] p = bridge.getPlayerPos(a), q = bridge.getPlayerPos(b);
        if (p == null || q == null || p.length < 3 || q.length < 3) return false;
        double dx = p[0]-q[0], dy = p[1]-q[1], dz = p[2]-q[2];
        return dx*dx + dy*dy + dz*dz <= 96*96;
    }
    private RemoteVisual visual(UUID uuid, Session s) {
        PlayerPersistenceData p = players.get(uuid);
        return new RemoteVisual(uuid, p.armorCheck, p.inner, p.outer,
            s.bootsId, s.bootsId == null ? null : armorSoil.get(s.bootsId),
            s.leggingsId, s.leggingsId == null ? null : armorSoil.get(s.leggingsId));
    }
    private void reconcileVisuals() {
        for (Map.Entry<UUID, Session> viewer : sessions.entrySet()) {
            if (!viewer.getValue().authenticated) continue;
            Map<UUID, Long> seen = viewer.getValue().seen;
            for (UUID old : new ArrayList<UUID>(seen.keySet())) {
                Session target = sessions.get(old);
                if (target == null || !target.authenticated || target.dead || !nearby(viewer.getKey(), old)) {
                    if (send(viewer.getKey(), new RemoteClear(old))) seen.remove(old);
                }
            }
            for (Map.Entry<UUID, Session> target : sessions.entrySet()) {
                if (viewer.getKey().equals(target.getKey()) || !target.getValue().authenticated || target.getValue().dead
                        || !nearby(viewer.getKey(), target.getKey())) continue;
                Long sent = seen.get(target.getKey());
                if (sent == null || sent.longValue() != target.getValue().revision) {
                    if (send(viewer.getKey(), visual(target.getKey(), target.getValue())))
                        seen.put(target.getKey(), target.getValue().revision);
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
    public void onDimensionChanged(UUID uuid) {
        Session s = sessions.get(uuid); if (s != null) { s.revision = ++version; reconcileVisuals(); }
    }
    public void onPlayerLeave(UUID uuid) {
        sessions.remove(uuid); reconcileVisuals(); saveAll();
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
