package io.github.bingkkni.dirtyshoe.core.server;

import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyPermission;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.session.CommandInput;
import io.github.bingkkni.dirtyshoe.core.storage.WorldDirtyStorage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

// 服务端单线程核心状态机（零 Minecraft 依赖），管理握手认证、护甲水合、视野内视觉同步与世界持久化
public final class DirtyShoeServerCore {
    // 握手超时、自动保存周期、可见距离与拒绝文案常量
    public static final class Const {
        public static final int HANDSHAKE_TIMEOUT_TICKS = 100; // 未完成握手被踢出的超时 tick 数
        public static final int AUTOSAVE_INTERVAL_TICKS = 600; // 定期脏数据落盘间隔 tick 数
        public static final double VISUAL_RANGE_SQ = 96.0 * 96.0; // 玩家间相互可见同步的最大距离平方
        public static final String REQUIRED_MOD_REASON =
            "This server requires DirtyShoe mod (protocol v1). / 此服务器需要安装对应版本的 DirtyShoe（物理灰尘）模组才能加入。"; // 缺装模组或协议不匹配踢出提示
        public static final String DENIED = "§c需要管理员权限（OP 等级 2）才能使用此指令。"; // 指令鉴权拒绝提示
        public static final String UNKNOWN_ACTION = "Unknown DirtyShoe action"; // 未知指令动作错误文本
        public static final String INVALID_ARGUMENTS = "Invalid DirtyShoe command arguments"; // 非法指令参数错误文本

        private Const() {}
    }

    // 各加载器服务端适配器实现的平台桥接接口
    public interface ServerBridge {
        // 向指定玩家发送已编码的协议字节
        void sendToPlayer(UUID player, byte[] payload);

        // 因缺装模组或协议不匹配断开玩家连接
        void disconnectPlayer(UUID player, String reason);

        // 判断当前是否为多人联机环境
        boolean isMultiplayer();

        // 判断玩家是否具备管理员权限
        boolean hasOpPermission(UUID player);

        // 判断 UUID 是否对应有效真人玩家（排除假人）
        boolean isRealPlayer(UUID player);

        // 获取当前全部在线真人玩家 UUID
        Collection<UUID> getOnlinePlayers();

        // 获取玩家当前所在维度的注册名
        String getDimensionKey(UUID player);

        // 获取玩家当前三维坐标
        double[] getPlayerPos(UUID player);

        // 获取玩家当前穿戴的靴子与护腿 ID
        String[] getEquippedArmorIds(UUID player);

        // 输出服务端普通日志
        void logInfo(String message);

        // 输出服务端警告日志
        void logWarn(String message, Throwable error);

        // 查询指定玩家对某权限节点的权限结果
        default boolean hasPermission(UUID player, DirtyPermission permission) {
            return hasOpPermission(player) || (permission != null && permission.defaultAllowInMultiplayer);
        }

        // 检查服务端是否可向目标玩家发送通道包
        default boolean canSend(UUID player) {
            return true;
        }
    }

    // 单个在线玩家的会话状态与视觉广播缓存
    private static final class Session {
        int pending = Const.HANDSHAKE_TIMEOUT_TICKS;
        boolean authenticated;
        boolean dead;
        long revision;
        String bootsId;
        String leggingsId;
        final Set<String> hydratedArmorIds = new HashSet<>();
        final Map<UUID, Long> seen = new HashMap<>();
        long cachedVisualRevision = -1L;
        byte[] cachedVisualBytes;
    }

    // 单次视野对账期间缓存的玩家维度与位置快照
    private record PlayerSnapshot(String dimension, double x, double y, double z, boolean validPos) {
        // 从维度名与坐标数组构造位置快照
        static PlayerSnapshot of(String dimension, double[] pos) {
            if (pos != null && pos.length >= 3) {
                return new PlayerSnapshot(dimension, pos[0], pos[1], pos[2], true);
            }
            return new PlayerSnapshot(dimension, 0.0, 0.0, 0.0, false);
        }
    }

    private final ServerBridge bridge;
    private final WorldDirtyStorage storage;
    private final Map<UUID, Session> sessions = new LinkedHashMap<>();
    private final Map<UUID, DirtyShoeCodec.PlayerPersistenceData> players = new HashMap<>();
    private final Map<String, SoilLayer> armorSoil;
    private final Set<UUID> dirtyPlayers = new HashSet<>();
    private boolean armorDirty;
    private long version;
    private int ticks;

    // 构造服务端状态机并加载世界级护甲脏污字典
    public DirtyShoeServerCore(ServerBridge bridge, WorldDirtyStorage storage) {
        this.bridge = bridge;
        this.storage = storage;
        this.armorSoil = storage.loadArmor();
    }

    // 判断玩家是否已完成协议握手认证
    public boolean isAuthenticated(UUID uuid) {
        Session session = sessions.get(uuid);

        return session != null && session.authenticated;
    }

    // 获取指定玩家当前驻留在内存中的权威持久化数据
    public DirtyShoeCodec.PlayerPersistenceData playerData(UUID uuid) {
        return players.get(uuid);
    }

    // 获取指定护甲 ID 对应脏污层的独立拷贝
    public SoilLayer armorData(String id) {
        SoilLayer soil = armorSoil.get(id);

        return soil == null ? null : DirtyShoeCodec.copyLayer(soil);
    }

    // 玩家加入时建立待认证会话并下发握手包启动超时倒计时
    public void onPlayerJoin(UUID uuid) {
        if (uuid == null || !bridge.isRealPlayer(uuid)) return;
        if (sessions.containsKey(uuid)) onPlayerLeave(uuid);
        sessions.put(uuid, new Session());
        if (bridge.canSend(uuid)) {
            send(uuid, new DirtyShoeProtocol.ServerHello(
                DirtyShoeProtocol.Const.PROTOCOL_VERSION,
                bridge.isMultiplayer(),
                canAdmin(uuid)
            ));
        }
    }

    // 判断玩家是否有权执行指定权限节点对应的操作（单人模式和管理员始终放行）
    private boolean canUse(UUID uuid, DirtyPermission permission) {
        if (permission == null) return false;
        if (!bridge.isMultiplayer() || bridge.hasOpPermission(uuid)) return true;
        return bridge.hasPermission(uuid, permission);
    }

    // 汇总玩家是否具备全部管理类指令权限
    private boolean canAdmin(UUID uuid) {
        return canUse(uuid, DirtyPermission.SET)
            && canUse(uuid, DirtyPermission.EFFECT)
            && canUse(uuid, DirtyPermission.ARMOR_CHECK);
    }

    // 编码并发送协议消息给指定玩家，失败时记录警告并返回 false
    private boolean send(UUID uuid, DirtyShoeProtocol.Message message) {
        try {
            return sendRaw(uuid, DirtyShoeProtocol.encode(message));
        } catch (IOException | RuntimeException ex) {
            bridge.logWarn("Cannot send DirtyShoe message to " + uuid, ex);
            return false;
        }
    }

    // 发送已预编码的字节数组给指定玩家（供多名观察者复用视觉包字节缓存）
    private boolean sendRaw(UUID uuid, byte[] encoded) {
        try {
            bridge.sendToPlayer(uuid, encoded);
            return true;
        } catch (RuntimeException ex) {
            bridge.logWarn("Cannot send DirtyShoe message to " + uuid, ex);
            return false;
        }
    }

    // 接收来自网络的原始字节负载并解码分发
    public void onPayload(UUID uuid, byte[] payload) {
        if (uuid == null || !bridge.isRealPlayer(uuid) || !sessions.containsKey(uuid)) return;
        try {
            onMessage(uuid, DirtyShoeProtocol.decode(payload));
        } catch (IOException | RuntimeException ex) {
            bridge.logWarn("Invalid DirtyShoe packet from " + uuid, ex);
        }
    }

    // 接收单人集成服本地玩家在通道关闭后直接投递的最终状态包，防止退世界丢失末尾进度
    public void onFinalPlayerSync(UUID uuid, byte[] payload) {
        Session session = uuid == null ? null : sessions.get(uuid);

        if (session == null || !session.authenticated) return;
        try {
            if (DirtyShoeProtocol.decode(payload) instanceof DirtyShoeProtocol.SyncSelf sync) {
                applySyncSelf(uuid, session, sync, false);
            }
        } catch (IOException | RuntimeException ex) {
            bridge.logWarn("Invalid final DirtyShoe packet from " + uuid, ex);
        }
    }

    // 分发已解码的客户端消息（握手认证、状态同步、指令鉴权与参数合法性检查）
    public void onMessage(UUID uuid, DirtyShoeProtocol.Message message) {
        boolean known;
        boolean allowed;
        boolean validArgs;
        boolean ok;
        String errorMessage;
        Session session = sessions.get(uuid);
        DirtyPermission permission;
        DirtyShoeCodec.PlayerPersistenceData current;

        if (session == null || !bridge.isRealPlayer(uuid)) return;
        if (message instanceof DirtyShoeProtocol.ClientHello hello) {
            if (hello.protocolVersion() != DirtyShoeProtocol.Const.PROTOCOL_VERSION) {
                onPlayerLeave(uuid);
                bridge.disconnectPlayer(uuid, Const.REQUIRED_MOD_REASON);
                return;
            }
            if (session.authenticated) {
                // 已认证会话再次发来握手包属于断线屏障探测，直接回传当前内存快照而非重新读盘
                restoreSelf(uuid, session);
                return;
            }
            session.authenticated = true;
            session.revision = ++version;
            if (!players.containsKey(uuid)) players.put(uuid, storage.loadPlayer(uuid));
            restoreSelf(uuid, session);
            bridge.logInfo("DirtyShoe handshake complete: " + uuid);
            reconcileVisuals();
        } else if (session.authenticated && message instanceof DirtyShoeProtocol.SyncSelf sync) {
            applySyncSelf(uuid, session, sync, true);
        } else if (session.authenticated && message instanceof DirtyShoeProtocol.CommandAction action) {
            permission = DirtyPermission.forAction(action.actionType());
            known = permission != null;
            allowed = known && canUse(uuid, permission);
            // 服务端对所有指令数值做二次合法性校验，拒绝未经验证的客户端参数
            validArgs = allowed && CommandInput.isValidAction(action.actionType(), action.doubleValue(), action.intValue());
            ok = allowed && validArgs;
            if (ok && action.actionType() == DirtyShoeProtocol.Action.ARMOR_CHECK) {
                current = players.get(uuid);
                players.put(uuid, new DirtyShoeCodec.PlayerPersistenceData(
                    current.inner(), current.outer(), current.climate(), action.boolValue(),
                    current.contacts(), current.dustBudget(), current.stain0(), current.stain1()
                ));
                dirtyPlayers.add(uuid);
                session.revision = ++version;
            }
            errorMessage = ok ? "" : !known ? Const.UNKNOWN_ACTION : !allowed ? Const.DENIED : Const.INVALID_ARGUMENTS;
            send(uuid, new DirtyShoeProtocol.CommandResult(
                ok, action.actionType(), action.doubleValue(), action.intValue(), action.boolValue(), errorMessage
            ));
            if (ok && action.actionType() == DirtyShoeProtocol.Action.ARMOR_CHECK) reconcileVisuals();
        }
    }

    // 校验并采纳客户端上报的皮肤、气候与已穿戴护甲状态
    private void applySyncSelf(UUID uuid, Session session, DirtyShoeProtocol.SyncSelf sync, boolean broadcast) {
        try {
            players.put(uuid, DirtyShoeCodec.PlayerPersistenceData.copyAndValidate(sync.playerData()));
        } catch (IOException ex) {
            bridge.logWarn("Invalid player state from " + uuid, ex);
            return;
        }
        dirtyPlayers.add(uuid);
        session.dead = false;
        session.revision = ++version;
        updateEquipment(uuid, session);
        acceptArmor(uuid, session, session.bootsId, sync.bootsId(), sync.boots());
        acceptArmor(uuid, session, session.leggingsId, sync.leggingsId(), sync.leggings());
        if (broadcast) reconcileVisuals();
    }

    // 向客户端下发当前权威玩家数据与已穿戴护甲脏污，仅发送成功时标记护甲已水合
    private void restoreSelf(UUID uuid, Session session) {
        Map<String, SoilLayer> equipped = new LinkedHashMap<>();

        updateEquipment(uuid, session);
        for (String id : new String[]{session.bootsId, session.leggingsId}) {
            if (id != null && armorSoil.containsKey(id)) {
                equipped.put(id, DirtyShoeCodec.copyLayer(armorSoil.get(id)));
            }
        }
        if (send(uuid, new DirtyShoeProtocol.RestoreSelf(players.get(uuid), equipped, bridge.isMultiplayer(), canAdmin(uuid)))) {
            session.hydratedArmorIds.addAll(equipped.keySet());
        }
    }

    // 采纳客户端上传的单件护甲脏污；仅允许写入玩家当前穿戴的护甲 ID，并防止未水合前被空白层抹除
    private void acceptArmor(UUID uuid, Session session, String equippedId, String suppliedId, SoilLayer incoming) {
        SoilLayer existing;

        if (equippedId == null || !equippedId.equals(suppliedId) || incoming == null) return;
        existing = armorSoil.get(equippedId);
        // 换上他人或箱中的脏护甲时，客户端首次上报可能早于水合包到达，此时绝不允许空层覆盖服务端权威数据
        if (existing != null && !existing.isEmpty() && !session.hydratedArmorIds.contains(equippedId)) {
            hydrate(uuid, session, equippedId);
            return;
        }
        session.hydratedArmorIds.add(equippedId);
        if (incoming.isEmpty()) armorSoil.remove(equippedId);
        else armorSoil.put(equippedId, DirtyShoeCodec.copyLayer(incoming));
        armorDirty = true;
        armorChanged(equippedId);
    }

    // 标记所有正在穿戴同一护甲 ID 的会话修订号过期以触发视觉重发
    private void armorChanged(String id) {
        for (Session other : sessions.values()) {
            if (id.equals(other.bootsId) || id.equals(other.leggingsId)) other.revision = ++version;
        }
    }

    // 刷新玩家当前穿戴的靴子与护腿 ID，变动时递增修订号
    private void updateEquipment(UUID uuid, Session session) {
        String[] ids = bridge.getEquippedArmorIds(uuid);
        String boots = ids != null && ids.length > 0 ? ids[0] : null;
        String leggings = ids != null && ids.length > 1 ? ids[1] : null;

        if (!Objects.equals(boots, session.bootsId) || !Objects.equals(leggings, session.leggingsId)) {
            session.bootsId = boots;
            session.leggingsId = leggings;
            session.revision = ++version;
        }
    }

    // 若服务端持有某穿戴护甲的脏污记录且尚未下发给该客户端，立即下发增量水合包
    private void hydrate(UUID uuid, Session session, String id) {
        if (id != null && armorSoil.containsKey(id) && !session.hydratedArmorIds.contains(id)) {
            if (send(uuid, new DirtyShoeProtocol.ArmorData(id, DirtyShoeCodec.copyLayer(armorSoil.get(id))))) {
                session.hydratedArmorIds.add(id);
                session.revision = ++version;
            }
        }
    }

    // 每服务端 tick 推进握手超时踢出、新穿戴护甲水合、视野内视觉对账与定期脏数据落盘
    public void tick() {
        Session session;
        Set<UUID> online = new HashSet<>(bridge.getOnlinePlayers());

        ticks++;
        for (UUID uuid : List.copyOf(sessions.keySet())) {
            session = sessions.get(uuid);
            if (!online.contains(uuid) || !bridge.isRealPlayer(uuid)) {
                onPlayerLeave(uuid);
                continue;
            }
            if (!session.authenticated) {
                if (--session.pending <= 0) {
                    onPlayerLeave(uuid);
                    bridge.disconnectPlayer(uuid, Const.REQUIRED_MOD_REASON);
                }
            } else {
                updateEquipment(uuid, session);
                hydrate(uuid, session, session.bootsId);
                hydrate(uuid, session, session.leggingsId);
            }
        }
        reconcileVisuals();
        if (ticks % Const.AUTOSAVE_INTERVAL_TICKS == 0) saveDirty();
    }

    // 判断两名玩家是否处于同一维度且欧氏距离在同步范围内
    private static boolean nearby(PlayerSnapshot a, PlayerSnapshot b) {
        double dx;
        double dy;
        double dz;

        if (a == null || b == null || !a.validPos() || !b.validPos()
                || a.dimension() == null || !a.dimension().equals(b.dimension())) {
            return false;
        }
        // 计算三维坐标差并比较距离平方以避免开方开销
        dx = a.x() - b.x();
        dy = a.y() - b.y();
        dz = a.z() - b.z();
        return dx * dx + dy * dy + dz * dz <= Const.VISUAL_RANGE_SQ;
    }

    // 按会话修订号缓存编码后的视觉包字节，同一版本向多名观察者广播只需压缩一次
    private byte[] encodedVisual(UUID uuid, Session session) throws IOException {
        byte[] bytes;
        DirtyShoeCodec.PlayerPersistenceData data;

        if (session.cachedVisualBytes != null && session.cachedVisualRevision == session.revision) {
            return session.cachedVisualBytes;
        }
        data = players.get(uuid);
        bytes = DirtyShoeProtocol.encode(new DirtyShoeProtocol.RemoteVisual(
            uuid,
            data.armorCheck(),
            data.inner(),
            data.outer(),
            session.bootsId,
            session.bootsId == null ? null : armorSoil.get(session.bootsId),
            session.leggingsId,
            session.leggingsId == null ? null : armorSoil.get(session.leggingsId)
        ));
        session.cachedVisualRevision = session.revision;
        session.cachedVisualBytes = bytes;
        return bytes;
    }

    // 增量对账全体已认证玩家的相互可见状态：离场/死亡/跨维/超距发清除包，版本变动发视觉包
    private void reconcileVisuals() {
        int authCount = 0;
        Long sentRevision;
        Session targetSession;
        PlayerSnapshot viewerSnap;
        Map<UUID, Long> seen;
        Map<UUID, PlayerSnapshot> snapshots;

        for (Session session : sessions.values()) {
            if (session.authenticated) authCount++;
        }
        if (authCount <= 1) {
            if (authCount == 1) {
                for (var viewer : sessions.entrySet()) {
                    if (!viewer.getValue().authenticated || viewer.getValue().seen.isEmpty()) continue;
                    seen = viewer.getValue().seen;
                    for (UUID old : new ArrayList<>(seen.keySet())) {
                        if (send(viewer.getKey(), new DirtyShoeProtocol.RemoteClear(old))) seen.remove(old);
                    }
                }
            }
            return;
        }
        snapshots = new HashMap<>(authCount * 2);
        for (var entry : sessions.entrySet()) {
            if (entry.getValue().authenticated) {
                snapshots.put(
                    entry.getKey(),
                    PlayerSnapshot.of(bridge.getDimensionKey(entry.getKey()), bridge.getPlayerPos(entry.getKey()))
                );
            }
        }
        for (var viewer : sessions.entrySet()) {
            if (!viewer.getValue().authenticated) continue;
            viewerSnap = snapshots.get(viewer.getKey());
            seen = viewer.getValue().seen;
            if (!seen.isEmpty()) {
                for (UUID old : new ArrayList<>(seen.keySet())) {
                    targetSession = sessions.get(old);
                    if (targetSession == null || !targetSession.authenticated || targetSession.dead
                            || !nearby(viewerSnap, snapshots.get(old))) {
                        if (send(viewer.getKey(), new DirtyShoeProtocol.RemoteClear(old))) seen.remove(old);
                    }
                }
            }
            for (var target : sessions.entrySet()) {
                targetSession = target.getValue();
                if (viewer.getKey().equals(target.getKey()) || !targetSession.authenticated || targetSession.dead
                        || !nearby(viewerSnap, snapshots.get(target.getKey()))) {
                    continue;
                }
                sentRevision = seen.get(target.getKey());
                // 仅当传输成功才记录已发送版本，发包失败会在后续 tick 自动重试
                if (sentRevision == null || sentRevision != targetSession.revision) {
                    try {
                        if (sendRaw(viewer.getKey(), encodedVisual(target.getKey(), targetSession))) {
                            seen.put(target.getKey(), targetSession.revision);
                        }
                    } catch (IOException ex) {
                        bridge.logWarn("Cannot encode RemoteVisual for " + target.getKey(), ex);
                    }
                }
            }
        }
    }

    // 玩家死亡时清空皮肤脏污与气候状态（保留护甲数据与护甲开关），并清除附近玩家视野中的旧脏污
    public void onPlayerDeath(UUID uuid) {
        Session session = sessions.get(uuid);
        DirtyShoeCodec.PlayerPersistenceData old;

        if (session == null || !session.authenticated) return;
        old = players.get(uuid);
        players.put(uuid, new DirtyShoeCodec.PlayerPersistenceData(
            new SoilLayer(), new SoilLayer(), new Climate().snapshot(), old.armorCheck(), 0L, 0.0, 0.0, 0.0
        ));
        session.dead = true;
        session.revision = ++version;
        dirtyPlayers.add(uuid);
        reconcileVisuals();
    }

    // 玩家死亡重生后取消死亡屏蔽并下发全新干净快照与可能保留的护甲脏污
    public void onPlayerRespawn(UUID uuid) {
        Session session = sessions.get(uuid);

        if (session == null || !session.authenticated || !bridge.isRealPlayer(uuid)) return;
        session.dead = false;
        session.revision = ++version;
        restoreSelf(uuid, session);
        reconcileVisuals();
    }

    // 玩家切换维度时立即触发视觉对账，清除旧维度观察者的远端缓存
    public void onDimensionChanged(UUID uuid) {
        Session session = sessions.get(uuid);

        if (session != null) {
            session.revision = ++version;
            reconcileVisuals();
        }
    }

    // 玩家离场时移除会话、通知观察者清理缓存并即时落盘，写盘失败时保留在内存待重试
    public void onPlayerLeave(UUID uuid) {
        DirtyShoeCodec.PlayerPersistenceData data;

        sessions.remove(uuid);
        reconcileVisuals();
        if (dirtyPlayers.contains(uuid)) {
            data = players.get(uuid);
            if (data != null && storage.savePlayer(uuid, data)) dirtyPlayers.remove(uuid);
        }
        if (armorDirty && storage.saveArmor(armorSoil)) armorDirty = false;
        if (!dirtyPlayers.contains(uuid)) players.remove(uuid);
    }

    // 玩家登出事件入口，委托至统一离场处理
    public void onPlayerLogout(UUID uuid) {
        onPlayerLeave(uuid);
    }

    // 将全部带脏标记的玩家与护甲数据落盘，保存成功后再释放离线玩家的内存记录
    public void saveDirty() {
        DirtyShoeCodec.PlayerPersistenceData data;

        for (UUID uuid : List.copyOf(dirtyPlayers)) {
            data = players.get(uuid);
            if (data != null && storage.savePlayer(uuid, data)) {
                dirtyPlayers.remove(uuid);
                if (!sessions.containsKey(uuid)) players.remove(uuid);
            }
        }
        if (armorDirty && storage.saveArmor(armorSoil)) armorDirty = false;
    }

    // 关服或强制世界保存时全量写出所有内存中的玩家与护甲数据
    public void saveAll() {
        dirtyPlayers.addAll(players.keySet());
        armorDirty = true;
        saveDirty();
    }
}
