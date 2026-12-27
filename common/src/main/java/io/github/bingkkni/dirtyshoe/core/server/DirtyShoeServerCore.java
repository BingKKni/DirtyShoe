package io.github.bingkkni.dirtyshoe.core.server;

import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.LegKinematics;
import io.github.bingkkni.dirtyshoe.core.physics.MediumContact;
import io.github.bingkkni.dirtyshoe.core.physics.PlayerSimulation;
import io.github.bingkkni.dirtyshoe.core.physics.SkinMask;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyPermission;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.session.CommandInput;
import io.github.bingkkni.dirtyshoe.core.session.DirtyMessages;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig;
import io.github.bingkkni.dirtyshoe.core.storage.WorldDirtyStorage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

// 服务端单线程权威状态机（零游戏依赖），驱动全部在线玩家物理模拟、护甲生命周期、命令执行与视野视觉同步
public final class DirtyShoeServerCore {
    // 握手超时、自动保存周期、状态节流间隔与踢出文案常量
    public static final class Const {
        public static final double TICK_SECONDS = PlayerSimulation.Const.TICK_SECONDS; // 服务端单步模拟秒数
        public static final int HANDSHAKE_TIMEOUT_TICKS = 100; // 开启强制装端时未握手踢出超时 tick 数
        public static final int AUTOSAVE_INTERVAL_TICKS = 600; // 定期异步落盘间隔 tick 数
        public static final int SELF_STATE_INTERVAL_TICKS = 10; // 自身气候指标节流同步间隔 tick 数
        public static final double VISUAL_RANGE_SQ = 96.0 * 96.0; // 未接跟踪事件时的回退同步距离平方
        public static final String REQUIRED_MOD_REASON =
            "This server requires DirtyShoe mod (protocol v2). / 此服务器需要安装对应版本的 DirtyShoe（物理灰尘）模组才能加入。"; // 强制装端缺装踢出文案

        private Const() {}
    }

    // 追踪脏污的护甲槽位编号定义
    public static final class Slot {
        public static final int BOOTS = 0; // 脚部靴子槽位
        public static final int LEGGINGS = 1; // 腿部护腿槽位

        private Slot() {}
    }

    // 单个玩家每服务端 tick 的物理与环境采样输入
    public record PlayerTickInput(
        double x,
        double y,
        double z,
        float bodyRot,
        float xRot,
        float walkPos,
        float walkSpeed,
        boolean onGround,
        boolean jumping,
        boolean sprinting,
        boolean swimming,
        boolean crouching,
        boolean spectator,
        boolean canMove,
        boolean dead,
        boolean leftOuter,
        boolean rightOuter,
        float swimAmount,
        float scale,
        double groundFactor,
        double rain,
        double dimensionFactor,
        boolean checkFluid,
        boolean checkSnow,
        boolean hasBoots,
        boolean hasLeggings,
        LegKinematics.BlockLookup mediumLookup
    ) {}

    // 各加载器服务端适配器实现的平台桥接接口
    public interface ServerBridge {
        // 向指定玩家发送已编码的协议字节
        void sendToPlayer(UUID player, byte[] payload);

        // 向指定玩家发送可包含颜色代码的聊天消息
        void sendChatMessage(UUID player, String legacyText);

        // 在显式开启强制装端时断开玩家连接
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

        // 获取玩家当前穿戴的靴子与护腿 ID（无标签时对应元素为 null）
        String[] getEquippedArmorIds(UUID player);

        // 为指定穿戴槽位的合格护甲懒分配并写入唯一 ID，失败返回 null
        String assignArmorId(UUID player, int slot);

        // 移除指定穿戴槽位护甲上的唯一 ID 标签
        void clearArmorId(UUID player, int slot);

        // 采样指定玩家本 tick 的物理环境输入快照，返回 null 时跳过物理步进
        PlayerTickInput samplePlayer(UUID player);

        // 获取玩家客户端语言代码（如 zh_cn、en_us）
        String getPlayerLocale(UUID player);

        // 输出服务端普通日志
        void logInfo(String message);

        // 输出服务端警告日志
        void logWarn(String message, Throwable error);

        // 查询指定玩家对某权限节点的授权结果
        default boolean hasPermission(UUID player, DirtyPermission permission) {
            return hasOpPermission(player) || (permission != null && permission.defaultAllowInMultiplayer);
        }

        // 检查服务端当前是否可向目标玩家发送通道包
        default boolean canSend(UUID player) {
            return true;
        }

        // 返回服务端当前生效的全局配置
        default DirtyShoeConfig getConfig() {
            return DEFAULT_CONFIG;
        }
    }

    // 单个在线玩家的服务端权威会话、物理模拟与视野同步缓存
    private static final class Session {
        int pending = Const.HANDSHAKE_TIMEOUT_TICKS;
        int lastSelfStateTick = Integer.MIN_VALUE;
        int lastWetLevel = -1;
        int lastDryLevel = -1;
        int lastWetManual = -1;
        int lastDryManual = -1;
        boolean lastWetPermanent;
        boolean lastDryPermanent;
        boolean helloSent;
        boolean authenticated;
        boolean protocolMismatch;
        boolean dead;
        boolean hasBoots;
        boolean hasLeggings;
        long revision;
        long selfSentRevision = -1L;
        long lastInnerVersion = -1L;
        long lastOuterVersion = -1L;
        long lastBootsVersion = -1L;
        long lastLeggingsVersion = -1L;
        long cachedVisualRevision = -1L;
        double lastGround = Double.NaN;
        double lastMultiplier = Double.NaN;
        double lastDirtRate = Double.NaN;
        String bootsId;
        String leggingsId;
        SkinMask lastSkinMask;
        byte[] cachedVisualBytes;
        final SoilState soil;
        final Climate climate = new Climate();
        final PlayerSimulation simulation;
        final SoilLayer bootsTempLayer = new SoilLayer();
        final SoilLayer leggingsTempLayer = new SoilLayer();
        final Set<UUID> tracked = new LinkedHashSet<>();
        final Map<UUID, Long> seen = new HashMap<>();

        // 初始化玩家会话并预先应用标准 64x32 护甲默认遮罩
        Session(long seed) {
            this.soil = new SoilState(seed);
            this.simulation = new PlayerSimulation(soil, climate, seed ^ 0x9e3779b97f4a7c15L);
            SkinMask.applyStandardArmorMask(bootsTempLayer, true);
            SkinMask.applyStandardArmorMask(leggingsTempLayer, false);
        }
    }

    // 未接跟踪事件时距离回退使用的玩家维度与坐标快照
    private record PlayerSnapshot(String dimension, double x, double y, double z, boolean validPos) {
        // 从维度名与坐标数组构造位置快照
        static PlayerSnapshot of(String dimension, double[] pos) {
            if (pos != null && pos.length >= 3) {
                return new PlayerSnapshot(dimension, pos[0], pos[1], pos[2], true);
            }
            return new PlayerSnapshot(dimension, 0.0, 0.0, 0.0, false);
        }
    }

    private static final DirtyShoeConfig DEFAULT_CONFIG = new DirtyShoeConfig(); // 适配器未提供配置时的默认只读回退

    private final ServerBridge bridge;
    private final WorldDirtyStorage storage;
    private final Map<UUID, Session> sessions = new LinkedHashMap<>();
    private final Map<UUID, DirtyShoeCodec.PlayerPersistenceData> pendingFailedPlayers = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<UUID> failedPlayers = new ConcurrentLinkedQueue<>();
    private final Map<String, SoilLayer> armorSoil;
    private final Set<UUID> dirtyPlayers = new HashSet<>();
    private boolean explicitTracking;
    private long version;
    private int ticks;

    // 构造服务端核心状态机并加载世界级护甲脏污字典
    public DirtyShoeServerCore(ServerBridge bridge, WorldDirtyStorage storage) {
        this.bridge = bridge;
        this.storage = storage;
        this.armorSoil = storage.loadArmor();
    }

    // 统计当前全部在线会话数（含纯净原版客户端）
    public int sessionCount() {
        return sessions.size();
    }

    // 统计当前已完成 v2 协议握手的模组客户端数
    public int authenticatedCount() {
        int count = 0;

        for (Session session : sessions.values()) {
            if (session.authenticated && !session.protocolMismatch) count++;
        }
        return count;
    }

    // 判断指定玩家是否已完成有效协议握手且未降级
    public boolean isAuthenticated(UUID uuid) {
        Session session = sessions.get(uuid);

        return session != null && session.authenticated && !session.protocolMismatch;
    }

    // 判断指定玩家是否因协议版本不匹配软降级为纯净客户端模式
    public boolean isProtocolMismatch(UUID uuid) {
        Session session = sessions.get(uuid);

        return session != null && session.protocolMismatch;
    }

    // 获取玩家当前权威持久化数据快照（在线取实时会话，离线取待重试快照）
    public DirtyShoeCodec.PlayerPersistenceData playerData(UUID uuid) {
        Session session = sessions.get(uuid);

        if (session != null) return DirtyShoeCodec.PlayerPersistenceData.capture(session.soil, session.climate);
        return pendingFailedPlayers.get(uuid);
    }

    // 获取指定护甲 ID 对应脏污层的独立拷贝
    public SoilLayer armorData(String id) {
        SoilLayer soil = armorSoil.get(id);

        return soil == null ? null : DirtyShoeCodec.copyLayer(soil);
    }

    // 构造绑定玩家当前语言的聊天翻译器
    public DirtyMessages.Translator translator(UUID uuid) {
        return DirtyMessages.translator(bridge.getPlayerLocale(uuid));
    }

    // 判断玩家是否有权执行指定权限节点对应的命令
    public boolean hasPermission(UUID uuid, DirtyPermission permission) {
        if (permission == null || uuid == null) return false;
        if (!bridge.isMultiplayer() || bridge.hasOpPermission(uuid)) return true;
        return bridge.hasPermission(uuid, permission);
    }

    // 玩家加入时立即加载存档并建立权威会话，通道就绪时下发服务端握手包
    public void onPlayerJoin(UUID uuid) {
        Session session;
        DirtyShoeCodec.PlayerPersistenceData loaded;

        if (uuid == null || !bridge.isRealPlayer(uuid)) return;
        if (sessions.containsKey(uuid)) onPlayerLeave(uuid);
        session = new Session(uuid.getMostSignificantBits() ^ uuid.getLeastSignificantBits() ^ System.nanoTime());
        loaded = pendingFailedPlayers.containsKey(uuid) ? pendingFailedPlayers.get(uuid) : storage.loadPlayer(uuid);
        loaded.applyTo(session.soil, session.climate);
        session.lastInnerVersion = session.soil.inner.version;
        session.lastOuterVersion = session.soil.outer.version;
        session.revision = ++version;
        sessions.put(uuid, session);
        refreshArmorBindings(uuid, session, false, false);
        if (bridge.canSend(uuid) && send(uuid, new DirtyShoeProtocol.ServerHello(DirtyShoeProtocol.Const.PROTOCOL_VERSION))) {
            session.helloSent = true;
        }
    }

    // 记录玩家起跳起点以支持显式跳跃事件接入
    public void onPlayerJump(UUID uuid) {
        Session session = sessions.get(uuid);

        if (session != null && !session.dead) session.simulation.jump();
    }

    // 观察者开始跟踪目标实体时建立视野关系并按需立即推送视觉包
    public void onStartTracking(UUID viewer, UUID target) {
        Session viewerSession = sessions.get(viewer);
        Session targetSession = sessions.get(target);

        if (viewer == null || target == null || viewer.equals(target) || viewerSession == null) return;
        explicitTracking = true;
        viewerSession.tracked.add(target);
        if (viewerSession.authenticated && !viewerSession.protocolMismatch && targetSession != null && !targetSession.dead) {
            sendVisualTo(viewer, viewerSession, target, targetSession);
        }
    }

    // 观察者停止跟踪目标实体时解除视野关系并发送清除包
    public void onStopTracking(UUID viewer, UUID target) {
        Session viewerSession = sessions.get(viewer);

        if (viewer == null || target == null || viewerSession == null) return;
        explicitTracking = true;
        viewerSession.tracked.remove(target);
        if (viewerSession.authenticated && !viewerSession.protocolMismatch && viewerSession.seen.containsKey(target)) {
            if (send(viewer, new DirtyShoeProtocol.RemoteClear(target))) {
                viewerSession.seen.remove(target);
            }
        }
    }

    // 接收来自网络的原始字节负载并按严格方向白名单解码分发
    public void onPayload(UUID uuid, byte[] payload) {
        if (uuid == null || !bridge.isRealPlayer(uuid) || !sessions.containsKey(uuid)) return;
        try {
            onMessage(uuid, DirtyShoeProtocol.decodeClient(payload));
        } catch (IOException | RuntimeException ex) {
            bridge.logWarn("Invalid DirtyShoe packet from " + uuid, ex);
        }
    }

    // 分发客户端上行消息：仅处理握手响应与皮肤遮罩更新
    public void onMessage(UUID uuid, DirtyShoeProtocol.Message message) {
        Session session = sessions.get(uuid);

        if (session == null || !bridge.isRealPlayer(uuid) || session.protocolMismatch) return;
        if (message instanceof DirtyShoeProtocol.ClientHello hello) {
            if (hello.protocolVersion() != DirtyShoeProtocol.Const.PROTOCOL_VERSION) {
                // 协议版本不一致时软降级为纯净客户端，不踢出玩家也不下发自定义包
                session.protocolMismatch = true;
                session.authenticated = false;
                bridge.sendChatMessage(uuid, DirtyMessages.protocolMismatch(translator(uuid)));
                return;
            }
            if (!session.authenticated) {
                if (!session.helloSent && bridge.canSend(uuid)
                        && send(uuid, new DirtyShoeProtocol.ServerHello(DirtyShoeProtocol.Const.PROTOCOL_VERSION))) {
                    session.helloSent = true;
                }
                session.authenticated = true;
                session.protocolMismatch = false;
                session.revision = ++version;
                applySkinMask(session, hello.skinMask());
                maybeSendSelfState(uuid, session, true);
                reconcileVisuals();
                bridge.logInfo("DirtyShoe handshake complete: " + uuid);
            } else if (applySkinMask(session, hello.skinMask())) {
                reconcileVisuals();
            }
        } else if (session.authenticated && !session.protocolMismatch && message instanceof DirtyShoeProtocol.SkinUpdate update) {
            if (applySkinMask(session, update.skinMask())) reconcileVisuals();
        }
    }

    // 应用客户端上报的轻量皮肤遮罩，变化时递增视觉修订号
    private boolean applySkinMask(Session session, SkinMask mask) {
        if (mask == null || mask.equals(session.lastSkinMask)) return false;
        session.lastSkinMask = mask;
        mask.applyTo(session.soil);
        session.revision = ++version;
        return true;
    }

    // 每服务端 tick 补发延迟握手、模拟全部在线玩家物理、维护护甲标签生命周期、对账视觉与定期异步落盘
    public void tick() {
        Session session;
        PlayerTickInput input;
        Set<UUID> online = new HashSet<>(bridge.getOnlinePlayers());
        DirtyShoeConfig config = bridge.getConfig();

        ticks++;
        drainFailedPlayers();
        for (UUID uuid : List.copyOf(sessions.keySet())) {
            session = sessions.get(uuid);
            if (!online.contains(uuid) || !bridge.isRealPlayer(uuid)) {
                onPlayerLeave(uuid);
                continue;
            }
            if (!session.authenticated && !session.protocolMismatch) {
                // 兼容代理层延迟注册通道：一旦可发送立即补发服务端握手包
                if (!session.helloSent && bridge.canSend(uuid)
                        && send(uuid, new DirtyShoeProtocol.ServerHello(DirtyShoeProtocol.Const.PROTOCOL_VERSION))) {
                    session.helloSent = true;
                }
                if (config.requireClientMod && --session.pending <= 0) {
                    onPlayerLeave(uuid);
                    bridge.disconnectPlayer(uuid, Const.REQUIRED_MOD_REASON);
                    continue;
                }
            }
            if (!session.dead) {
                input = bridge.samplePlayer(uuid);
                if (input != null) {
                    if (input.dead()) {
                        onPlayerDeath(uuid);
                        continue;
                    }
                    stepSession(uuid, session, input, config.dirtRateMultiplier);
                } else {
                    tickManualEffectsOnly(uuid, session);
                }
            }
            if (session.authenticated && !session.protocolMismatch && !session.dead) {
                maybeSendSelfState(uuid, session, false);
            }
        }
        reconcileVisuals();
        if (ticks % Const.AUTOSAVE_INTERVAL_TICKS == 0) saveDirty();
    }

    // 执行单个玩家会话的权威物理步进并检查皮肤与护甲变更
    private void stepSession(UUID uuid, Session session, PlayerTickInput input, double dirtRateMultiplier) {
        long contactsBefore = session.soil.contacts();
        double dustBefore = session.soil.dustBudget();
        double stain0Before = session.soil.stainBudget(SoilState.Const.CHANNEL_LOW);
        double stain1Before = session.soil.stainBudget(SoilState.Const.CHANNEL_HIGH);
        boolean moving;
        boolean hadWetManual = session.climate.wetCommand.level > 0;
        boolean hadDryManual = session.climate.dryCommand.level > 0;
        boolean wetExpired;
        boolean dryExpired;
        LegKinematics.Pose pose;
        MediumContact contact;

        session.hasBoots = input.hasBoots();
        session.hasLeggings = input.hasLeggings();
        refreshArmorBindings(uuid, session, input.hasBoots(), input.hasLeggings());
        moving = input.walkSpeed() > PlayerSimulation.Const.MOVE_EPSILON;
        if ((input.checkFluid() || input.checkSnow()) && input.mediumLookup() != null) {
            pose = new LegKinematics.Pose(
                input.x(), input.y(), input.z(),
                input.bodyRot(), input.xRot(), input.walkPos(), input.walkSpeed(),
                input.crouching(), input.swimming(), input.checkFluid(), input.swimAmount(), input.scale()
            );
            contact = LegKinematics.sample(pose, moving, input.checkSnow(), input.checkFluid(), input.mediumLookup());
        } else {
            contact = MediumContact.Const.EMPTY;
        }
        session.simulation.step(new PlayerSimulation.StepInput(
            input.x(), input.y(), input.z(),
            input.onGround(), input.jumping(), input.sprinting(), input.swimming(),
            input.spectator(), input.canMove(), input.leftOuter(), input.rightOuter(),
            input.groundFactor(), input.rain(), input.dimensionFactor(), dirtRateMultiplier, contact
        ));
        if (session.soil.inner.version != session.lastInnerVersion || session.soil.outer.version != session.lastOuterVersion) {
            session.lastInnerVersion = session.soil.inner.version;
            session.lastOuterVersion = session.soil.outer.version;
            session.revision = ++version;
            dirtyPlayers.add(uuid);
        }
        wetExpired = hadWetManual && session.climate.wetCommand.level == 0;
        dryExpired = hadDryManual && session.climate.dryCommand.level == 0;
        if (contactsBefore != session.soil.contacts()
                || dustBefore != session.soil.dustBudget()
                || stain0Before != session.soil.stainBudget(SoilState.Const.CHANNEL_LOW)
                || stain1Before != session.soil.stainBudget(SoilState.Const.CHANNEL_HIGH)
                || wetExpired || dryExpired) {
            dirtyPlayers.add(uuid);
        }
        syncArmorSlot(uuid, session, Slot.BOOTS, input.hasBoots());
        syncArmorSlot(uuid, session, Slot.LEGGINGS, input.hasLeggings());
    }

    // 缺少物理输入快照时仅推进手动效果倒计时
    private void tickManualEffectsOnly(UUID uuid, Session session) {
        if (session.climate.wetCommand.remaining <= 0.0 && session.climate.dryCommand.remaining <= 0.0) return;
        session.climate.wetCommand.tick(Const.TICK_SECONDS);
        session.climate.dryCommand.tick(Const.TICK_SECONDS);
        session.climate.refresh();
        dirtyPlayers.add(uuid);
    }

    // 同步当前穿戴护甲的槽位 ID 与脏污层绑定
    private void refreshArmorBindings(UUID uuid, Session session, boolean hasBoots, boolean hasLeggings) {
        String[] ids = bridge.getEquippedArmorIds(uuid);
        String boots = ids != null && ids.length > Slot.BOOTS ? ids[Slot.BOOTS] : null;
        String leggings = ids != null && ids.length > Slot.LEGGINGS ? ids[Slot.LEGGINGS] : null;
        boolean changed = false;

        if (boots != null && boots.isBlank()) boots = null;
        if (leggings != null && leggings.isBlank()) leggings = null;
        if (!Objects.equals(boots, session.bootsId) || (hasBoots != (session.soil.boots != null))) {
            session.bootsId = boots;
            session.soil.boots = bindArmorLayer(boots, hasBoots, session.bootsTempLayer, true);
            session.lastBootsVersion = session.soil.boots == null ? -1L : session.soil.boots.version;
            changed = true;
        } else if (boots != null) {
            storage.touchArmor(boots);
        }
        if (!Objects.equals(leggings, session.leggingsId) || (hasLeggings != (session.soil.leggings != null))) {
            session.leggingsId = leggings;
            session.soil.leggings = bindArmorLayer(leggings, hasLeggings, session.leggingsTempLayer, false);
            session.lastLeggingsVersion = session.soil.leggings == null ? -1L : session.soil.leggings.version;
            changed = true;
        } else if (leggings != null) {
            storage.touchArmor(leggings);
        }
        if (changed) session.revision = ++version;
    }

    // 根据护甲标签与穿戴状态绑定权威层或干净临时层
    private SoilLayer bindArmorLayer(String id, boolean hasArmor, SoilLayer tempLayer, boolean boots) {
        SoilLayer existing;

        if (id != null) {
            existing = armorSoil.get(id);
            if (existing != null) {
                storage.touchArmor(id);
                if (!existing.sampled) SkinMask.applyStandardArmorMask(existing, boots);
                return existing;
            }
        }
        if (!hasArmor && id == null) {
            tempLayer.clear();
            return null;
        }
        tempLayer.clear();
        SkinMask.applyStandardArmorMask(tempLayer, boots);
        return tempLayer;
    }

    // 执行护甲懒分配 ID、脏分片登记与洗净自动清除标签
    private void syncArmorSlot(UUID uuid, Session session, int slot, boolean hasArmor) {
        boolean isBoots = slot == Slot.BOOTS;
        String currentId = isBoots ? session.bootsId : session.leggingsId;
        long lastVersion = isBoots ? session.lastBootsVersion : session.lastLeggingsVersion;
        SoilLayer temp = isBoots ? session.bootsTempLayer : session.leggingsTempLayer;
        SoilLayer active = isBoots ? session.soil.boots : session.soil.leggings;
        String assigned;
        SoilLayer stored;

        if (active == null) return;
        if (currentId == null) {
            if (!hasArmor || active.isEmpty()) return;
            // 仅在首次产生污渍时才懒分配并写入护甲 UUID 标签
            assigned = bridge.assignArmorId(uuid, slot);
            if (assigned == null || assigned.isBlank()) {
                if (active.version != lastVersion) {
                    setArmorVersion(session, isBoots, active.version);
                    session.revision = ++version;
                }
                return;
            }
            stored = DirtyShoeCodec.copyLayer(active);
            SkinMask.applyStandardArmorMask(stored, isBoots);
            armorSoil.put(assigned, stored);
            removeEvicted(storage.markArmorDirty(assigned, stored));
            temp.clear();
            if (isBoots) {
                session.bootsId = assigned;
                session.soil.boots = stored;
                session.lastBootsVersion = stored.version;
            } else {
                session.leggingsId = assigned;
                session.soil.leggings = stored;
                session.lastLeggingsVersion = stored.version;
            }
            session.revision = ++version;
            return;
        }
        if (active.isEmpty()) {
            // 护甲彻底洗净后立即清除物品标签并移除存储记录
            bridge.clearArmorId(uuid, slot);
            armorSoil.remove(currentId);
            storage.markArmorDirty(currentId, null);
            temp.clear();
            SkinMask.applyStandardArmorMask(temp, isBoots);
            if (isBoots) {
                session.bootsId = null;
                session.soil.boots = hasArmor ? temp : null;
                session.lastBootsVersion = hasArmor ? temp.version : -1L;
            } else {
                session.leggingsId = null;
                session.soil.leggings = hasArmor ? temp : null;
                session.lastLeggingsVersion = hasArmor ? temp.version : -1L;
            }
            armorChanged(currentId);
            session.revision = ++version;
            return;
        }
        if (active.version != lastVersion) {
            if (active == temp) {
                stored = DirtyShoeCodec.copyLayer(active);
                SkinMask.applyStandardArmorMask(stored, isBoots);
                armorSoil.put(currentId, stored);
                if (isBoots) session.soil.boots = stored;
                else session.soil.leggings = stored;
                active = stored;
            }
            removeEvicted(storage.markArmorDirty(currentId, active));
            setArmorVersion(session, isBoots, active.version);
            armorChanged(currentId);
            session.revision = ++version;
        }
    }

    // 记录护甲层最新已同步版本号
    private static void setArmorVersion(Session session, boolean isBoots, long layerVersion) {
        if (isBoots) session.lastBootsVersion = layerVersion;
        else session.lastLeggingsVersion = layerVersion;
    }

    // 同步移除存储层因 LRU 容量上限淘汰的护甲条目
    private void removeEvicted(List<String> evicted) {
        for (String id : evicted) armorSoil.remove(id);
    }

    // 通知所有穿戴同一护甲 ID 且启用护甲检查的会话刷新视觉修订号
    private void armorChanged(String id) {
        Session other;

        for (Session value : sessions.values()) {
            other = value;
            if ((id.equals(other.bootsId) || id.equals(other.leggingsId)) && other.soil.armorCheck) {
                other.revision = ++version;
            }
        }
    }

    // 节流向已认证客户端同步自身气候快照与倍率指标
    private void maybeSendSelfState(UUID uuid, Session session, boolean force) {
        int wetLevel = Climate.level(session.climate.wet);
        int dryLevel = Climate.level(session.climate.dry);
        int wetManual = session.climate.wetCommand.level;
        int dryManual = session.climate.dryCommand.level;
        double ground = session.simulation.ground;
        double multiplier = session.simulation.currentMultiplier;
        double dirtRate = bridge.getConfig().dirtRateMultiplier;
        boolean wetPermanent = session.climate.remaining(true) < 0.0;
        boolean dryPermanent = session.climate.remaining(false) < 0.0;
        boolean discreteChanged;
        boolean metricChanged;

        discreteChanged = wetLevel != session.lastWetLevel
            || dryLevel != session.lastDryLevel
            || wetManual != session.lastWetManual
            || dryManual != session.lastDryManual
            || wetPermanent != session.lastWetPermanent
            || dryPermanent != session.lastDryPermanent
            || Double.compare(dirtRate, session.lastDirtRate) != 0;
        metricChanged = Double.compare(ground, session.lastGround) != 0
            || Double.compare(multiplier, session.lastMultiplier) != 0;
        if (!force && !discreteChanged
                && (!metricChanged || ticks - session.lastSelfStateTick < Const.SELF_STATE_INTERVAL_TICKS)) {
            return;
        }
        if (send(uuid, new DirtyShoeProtocol.SelfState(session.climate.snapshot(), ground, multiplier, dirtRate))) {
            session.lastSelfStateTick = ticks;
            session.lastWetLevel = wetLevel;
            session.lastDryLevel = dryLevel;
            session.lastWetManual = wetManual;
            session.lastDryManual = dryManual;
            session.lastWetPermanent = wetPermanent;
            session.lastDryPermanent = dryPermanent;
            session.lastGround = ground;
            session.lastMultiplier = multiplier;
            session.lastDirtRate = dirtRate;
        }
    }

    // 判断两名玩家在回退距离模式下是否同维度且位于可见同步范围内
    private static boolean nearby(PlayerSnapshot a, PlayerSnapshot b) {
        double dx;
        double dy;
        double dz;

        if (a == null || b == null || !a.validPos() || !b.validPos()
                || a.dimension() == null || !a.dimension().equals(b.dimension())) {
            return false;
        }
        // 比较三维坐标距离平方以避免开方开销
        dx = a.x() - b.x();
        dy = a.y() - b.y();
        dz = a.z() - b.z();
        return dx * dx + dy * dy + dz * dz <= Const.VISUAL_RANGE_SQ;
    }

    // 按会话修订号缓存已编码视觉字节，供自身与多名观察者零重复压缩复用
    private byte[] encodedVisual(UUID uuid, Session session) throws IOException {
        byte[] bytes;

        if (session.cachedVisualBytes != null && session.cachedVisualRevision == session.revision) {
            return session.cachedVisualBytes;
        }
        bytes = DirtyShoeProtocol.encode(new DirtyShoeProtocol.RemoteVisual(
            uuid,
            session.soil.armorCheck,
            session.soil.inner,
            session.soil.outer,
            session.bootsId,
            session.bootsId == null ? session.soil.boots : armorSoil.get(session.bootsId),
            session.leggingsId,
            session.leggingsId == null ? session.soil.leggings : armorSoil.get(session.leggingsId)
        ));
        session.cachedVisualRevision = session.revision;
        session.cachedVisualBytes = bytes;
        return bytes;
    }

    // 向指定观察者发送目标玩家的可视脏污包并更新已发修订号
    private void sendVisualTo(UUID viewer, Session viewerSession, UUID target, Session targetSession) {
        try {
            if (sendRaw(viewer, encodedVisual(target, targetSession))) {
                if (viewer.equals(target)) viewerSession.selfSentRevision = targetSession.revision;
                else viewerSession.seen.put(target, targetSession.revision);
            }
        } catch (IOException ex) {
            bridge.logWarn("Cannot encode RemoteVisual for " + target, ex);
        }
    }

    // 统一对账所有已认证客户端的自身与视野内玩家（含纯净客户端）视觉状态
    private void reconcileVisuals() {
        Long sentRevision;
        Session viewerSession;
        Session targetSession;
        PlayerSnapshot viewerSnap;
        Map<UUID, PlayerSnapshot> snapshots = null;

        if (!explicitTracking && sessions.size() > 1) {
            snapshots = new HashMap<>(sessions.size() * 2);
            for (UUID uuid : sessions.keySet()) {
                snapshots.put(uuid, PlayerSnapshot.of(bridge.getDimensionKey(uuid), bridge.getPlayerPos(uuid)));
            }
        }
        for (var viewerEntry : sessions.entrySet()) {
            viewerSession = viewerEntry.getValue();
            if (!viewerSession.authenticated || viewerSession.protocolMismatch) continue;
            if (!viewerSession.dead && viewerSession.selfSentRevision != viewerSession.revision) {
                sendVisualTo(viewerEntry.getKey(), viewerSession, viewerEntry.getKey(), viewerSession);
            }
            if (!viewerSession.seen.isEmpty()) {
                viewerSnap = snapshots == null ? null : snapshots.get(viewerEntry.getKey());
                for (UUID old : new ArrayList<>(viewerSession.seen.keySet())) {
                    targetSession = sessions.get(old);
                    if (targetSession == null || targetSession.dead
                            || (explicitTracking ? !viewerSession.tracked.contains(old)
                                : !nearby(viewerSnap, snapshots == null ? null : snapshots.get(old)))) {
                        if (send(viewerEntry.getKey(), new DirtyShoeProtocol.RemoteClear(old))) {
                            viewerSession.seen.remove(old);
                        }
                    }
                }
            }
            if (explicitTracking) {
                for (UUID target : viewerSession.tracked) {
                    targetSession = sessions.get(target);
                    if (targetSession == null || targetSession.dead) continue;
                    sentRevision = viewerSession.seen.get(target);
                    if (sentRevision == null || sentRevision != targetSession.revision) {
                        sendVisualTo(viewerEntry.getKey(), viewerSession, target, targetSession);
                    }
                }
            } else if (snapshots != null) {
                viewerSnap = snapshots.get(viewerEntry.getKey());
                for (var targetEntry : sessions.entrySet()) {
                    if (viewerEntry.getKey().equals(targetEntry.getKey())) continue;
                    targetSession = targetEntry.getValue();
                    if (targetSession.dead || !nearby(viewerSnap, snapshots.get(targetEntry.getKey()))) continue;
                    sentRevision = viewerSession.seen.get(targetEntry.getKey());
                    if (sentRevision == null || sentRevision != targetSession.revision) {
                        sendVisualTo(viewerEntry.getKey(), viewerSession, targetEntry.getKey(), targetSession);
                    }
                }
            }
        }
    }

    // 处理 /dirtyshoe help（无标题无前缀五条帮助行）
    public boolean commandHelp(UUID uuid) {
        DirtyMessages.Translator tr = translator(uuid);

        if (!sessions.containsKey(uuid)) {
            bridge.sendChatMessage(uuid, DirtyMessages.notInWorld(tr));
            return false;
        }
        if (!hasPermission(uuid, DirtyPermission.HELP)) {
            bridge.sendChatMessage(uuid, DirtyMessages.denied(tr));
            return false;
        }
        for (String line : DirtyMessages.help(tr)) bridge.sendChatMessage(uuid, line);
        return true;
    }

    // 处理 /dirtyshoe current 输出当前综合倍率、护甲开关、图层数据与手动效果
    public boolean commandCurrent(UUID uuid) {
        Session session = sessions.get(uuid);
        DirtyMessages.Translator tr = translator(uuid);

        if (session == null) {
            bridge.sendChatMessage(uuid, DirtyMessages.notInWorld(tr));
            return false;
        }
        if (!hasPermission(uuid, DirtyPermission.CURRENT)) {
            bridge.sendChatMessage(uuid, DirtyMessages.denied(tr));
            return false;
        }
        for (String line : DirtyMessages.current(tr, session.soil, session.climate,
                session.simulation.ground, session.simulation.currentMultiplier)) {
            bridge.sendChatMessage(uuid, line);
        }
        return true;
    }

    // 处理 /dirtyshoe armorcheck <enable|disable>
    public boolean commandArmorCheck(UUID uuid, boolean enabled) {
        Session session = sessions.get(uuid);
        DirtyMessages.Translator tr = translator(uuid);

        if (session == null || session.dead) {
            bridge.sendChatMessage(uuid, DirtyMessages.notInWorld(tr));
            return false;
        }
        if (!hasPermission(uuid, DirtyPermission.ARMOR_CHECK)) {
            bridge.sendChatMessage(uuid, DirtyMessages.denied(tr));
            return false;
        }
        session.simulation.setArmorCheck(enabled);
        session.revision = ++version;
        dirtyPlayers.add(uuid);
        bridge.sendChatMessage(uuid, DirtyMessages.armorChanged(tr, enabled));
        reconcileVisuals();
        return true;
    }

    // 处理 /dirtyshoe set coverage <ratio>
    public boolean commandSetCoverage(UUID uuid, double ratio) {
        Session session = sessions.get(uuid);
        DirtyMessages.Translator tr = translator(uuid);

        if (session == null || session.dead) {
            bridge.sendChatMessage(uuid, DirtyMessages.notInWorld(tr));
            return false;
        }
        if (!hasPermission(uuid, DirtyPermission.SET)) {
            bridge.sendChatMessage(uuid, DirtyMessages.denied(tr));
            return false;
        }
        if (!CommandInput.validRatio(ratio)) {
            bridge.sendChatMessage(uuid, DirtyMessages.invalidPercent(tr));
            return false;
        }
        refreshCommandArmor(uuid, session);
        session.soil.setCoverage(ratio);
        syncArmorSlot(uuid, session, Slot.BOOTS, session.hasBoots);
        syncArmorSlot(uuid, session, Slot.LEGGINGS, session.hasLeggings);
        session.lastInnerVersion = session.soil.inner.version;
        session.lastOuterVersion = session.soil.outer.version;
        session.revision = ++version;
        dirtyPlayers.add(uuid);
        bridge.sendChatMessage(uuid, DirtyMessages.setCoverage(tr, ratio));
        reconcileVisuals();
        return true;
    }

    // 指令修改污渍前尽量同步最新穿戴槽位，确保未运行首帧时也能识别无标签护甲
    private void refreshCommandArmor(UUID uuid, Session session) {
        PlayerTickInput input = bridge.samplePlayer(uuid);

        if (input != null) {
            session.hasBoots = input.hasBoots();
            session.hasLeggings = input.hasLeggings();
        }
        refreshArmorBindings(uuid, session, session.hasBoots, session.hasLeggings);
    }

    // 处理 /dirtyshoe set concentration <ratio>
    public boolean commandSetConcentration(UUID uuid, double ratio) {
        Session session = sessions.get(uuid);
        DirtyMessages.Translator tr = translator(uuid);

        if (session == null || session.dead) {
            bridge.sendChatMessage(uuid, DirtyMessages.notInWorld(tr));
            return false;
        }
        if (!hasPermission(uuid, DirtyPermission.SET)) {
            bridge.sendChatMessage(uuid, DirtyMessages.denied(tr));
            return false;
        }
        if (!CommandInput.validRatio(ratio)) {
            bridge.sendChatMessage(uuid, DirtyMessages.invalidPercent(tr));
            return false;
        }
        refreshCommandArmor(uuid, session);
        if (!session.soil.setConcentration(ratio)) {
            bridge.sendChatMessage(uuid, DirtyMessages.noStain(tr));
            return false;
        }
        syncArmorSlot(uuid, session, Slot.BOOTS, session.hasBoots);
        syncArmorSlot(uuid, session, Slot.LEGGINGS, session.hasLeggings);
        session.lastInnerVersion = session.soil.inner.version;
        session.lastOuterVersion = session.soil.outer.version;
        session.revision = ++version;
        dirtyPlayers.add(uuid);
        bridge.sendChatMessage(uuid, DirtyMessages.setConcentration(tr, ratio));
        reconcileVisuals();
        return true;
    }

    // 处理 /dirtyshoe effect <wet|dry> <level> <seconds>
    public boolean commandEffect(UUID uuid, boolean wet, int level, double seconds) {
        Session session = sessions.get(uuid);
        DirtyMessages.Translator tr = translator(uuid);

        if (session == null || session.dead) {
            bridge.sendChatMessage(uuid, DirtyMessages.notInWorld(tr));
            return false;
        }
        if (!hasPermission(uuid, DirtyPermission.EFFECT)) {
            bridge.sendChatMessage(uuid, DirtyMessages.denied(tr));
            return false;
        }
        if (level < CommandInput.Const.MIN_LEVEL || level > CommandInput.Const.MAX_LEVEL) {
            bridge.sendChatMessage(uuid, DirtyMessages.invalidLevel(tr));
            return false;
        }
        if (!Climate.Manual.valid(level, seconds)) {
            bridge.sendChatMessage(uuid, DirtyMessages.invalidDuration(tr));
            return false;
        }
        (wet ? session.climate.wetCommand : session.climate.dryCommand).set(level, seconds);
        session.climate.refresh();
        dirtyPlayers.add(uuid);
        if (session.authenticated && !session.protocolMismatch) maybeSendSelfState(uuid, session, true);
        bridge.sendChatMessage(uuid, DirtyMessages.effectResult(tr, wet, level, seconds));
        return true;
    }

    // 玩家死亡时清空皮肤脏污与气候（保留护甲脏污与护甲开关）并清除他人视野中的旧脏污
    public void onPlayerDeath(UUID uuid) {
        Session session = sessions.get(uuid);

        if (session == null || session.dead) return;
        session.simulation.clearForDeath();
        session.lastInnerVersion = session.soil.inner.version;
        session.lastOuterVersion = session.soil.outer.version;
        session.dead = true;
        session.revision = ++version;
        dirtyPlayers.add(uuid);
        reconcileVisuals();
    }

    // 玩家死亡重生后取消屏蔽并重新下发自身状态与视野内视觉包
    public void onPlayerRespawn(UUID uuid) {
        Session session = sessions.get(uuid);

        if (session == null || !bridge.isRealPlayer(uuid)) return;
        session.dead = false;
        session.simulation.teleport();
        session.revision = ++version;
        refreshArmorBindings(uuid, session, session.hasBoots, session.hasLeggings);
        if (session.authenticated && !session.protocolMismatch) maybeSendSelfState(uuid, session, true);
        reconcileVisuals();
    }

    // 玩家切换维度时重置位移参考点并立即触发视觉对账
    public void onDimensionChanged(UUID uuid) {
        Session session = sessions.get(uuid);

        if (session == null) return;
        session.simulation.teleport();
        session.revision = ++version;
        reconcileVisuals();
    }

    // 玩家离场时移除会话、清理观察者缓存并同步落盘（写盘失败保留待重试快照）
    public void onPlayerLeave(UUID uuid) {
        Session session = sessions.remove(uuid);
        DirtyShoeCodec.PlayerPersistenceData snapshot;

        for (Session viewer : sessions.values()) viewer.tracked.remove(uuid);
        reconcileVisuals();
        if (session != null && (dirtyPlayers.contains(uuid) || pendingFailedPlayers.containsKey(uuid))) {
            snapshot = DirtyShoeCodec.PlayerPersistenceData.capture(session.soil, session.climate);
            if (storage.savePlayer(uuid, snapshot)) {
                dirtyPlayers.remove(uuid);
                pendingFailedPlayers.remove(uuid);
            } else {
                pendingFailedPlayers.put(uuid, snapshot);
            }
        }
        storage.saveDirtyArmor();
    }

    // 玩家登出入口，委托统一离场流程
    public void onPlayerLogout(UUID uuid) {
        onPlayerLeave(uuid);
    }

    // 将后台异步写盘失败的玩家 ID 回填至待保存集合
    private void drainFailedPlayers() {
        UUID failed;

        while ((failed = failedPlayers.poll()) != null) {
            dirtyPlayers.add(failed);
        }
    }

    // 定期异步批量提交带脏标记的玩家与护甲分片快照
    public void saveDirty() {
        DirtyShoeCodec.PlayerPersistenceData snapshot;
        Session session;

        drainFailedPlayers();
        for (UUID uuid : List.copyOf(dirtyPlayers)) {
            session = sessions.get(uuid);
            snapshot = session != null
                ? DirtyShoeCodec.PlayerPersistenceData.capture(session.soil, session.climate)
                : pendingFailedPlayers.get(uuid);
            if (snapshot == null) {
                dirtyPlayers.remove(uuid);
                continue;
            }
            dirtyPlayers.remove(uuid);
            submitPlayerSave(uuid, snapshot);
        }
        storage.saveDirtyArmorAsync();
    }

    // 提交单个玩家的异步落盘任务并在失败时记录待重试快照（后台线程不访问主线程会话表）
    private void submitPlayerSave(UUID uuid, DirtyShoeCodec.PlayerPersistenceData snapshot) {
        storage.savePlayerAsync(uuid, snapshot).thenAccept(ok -> {
            if (ok) {
                pendingFailedPlayers.remove(uuid, snapshot);
            } else {
                pendingFailedPlayers.put(uuid, snapshot);
                failedPlayers.add(uuid);
            }
        });
    }

    // 关服或强制保存时同步等待全部挂起异步任务完成并确保所有脏数据落盘
    public void saveAll() {
        DirtyShoeCodec.PlayerPersistenceData snapshot;
        Session session;

        dirtyPlayers.addAll(sessions.keySet());
        dirtyPlayers.addAll(pendingFailedPlayers.keySet());
        storage.flushPending();
        drainFailedPlayers();
        for (UUID uuid : List.copyOf(dirtyPlayers)) {
            session = sessions.get(uuid);
            snapshot = session != null
                ? DirtyShoeCodec.PlayerPersistenceData.capture(session.soil, session.climate)
                : pendingFailedPlayers.get(uuid);
            if (snapshot == null) {
                dirtyPlayers.remove(uuid);
                continue;
            }
            if (storage.savePlayer(uuid, snapshot)) {
                dirtyPlayers.remove(uuid);
                if (!sessions.containsKey(uuid)) pendingFailedPlayers.remove(uuid);
            } else {
                pendingFailedPlayers.put(uuid, snapshot);
            }
        }
        storage.saveDirtyArmor();
    }

    // 编码并发送协议消息给指定玩家
    private boolean send(UUID uuid, DirtyShoeProtocol.Message message) {
        try {
            return sendRaw(uuid, DirtyShoeProtocol.encode(message));
        } catch (IOException | RuntimeException ex) {
            bridge.logWarn("Cannot send DirtyShoe message to " + uuid, ex);
            return false;
        }
    }

    // 发送已预编码的字节数组给指定玩家
    private boolean sendRaw(UUID uuid, byte[] encoded) {
        try {
            bridge.sendToPlayer(uuid, encoded);
            return true;
        } catch (RuntimeException ex) {
            bridge.logWarn("Cannot send DirtyShoe message to " + uuid, ex);
            return false;
        }
    }
}
