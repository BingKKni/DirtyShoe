package io.github.bingkkni.dirtyshoe.core.server;

import io.github.bingkkni.dirtyshoe.api.DirtyShoeApi;
import io.github.bingkkni.dirtyshoe.api.environment.WaterDecision;
import io.github.bingkkni.dirtyshoe.api.event.StateChange;
import io.github.bingkkni.dirtyshoe.api.event.WashContext;
import io.github.bingkkni.dirtyshoe.api.event.WashDecision;
import io.github.bingkkni.dirtyshoe.api.modifier.ModifierContext;
import io.github.bingkkni.dirtyshoe.api.state.PlayerSnapshot;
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
import io.github.bingkkni.dirtyshoe.core.storage.DirtyStorage;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeoutException;
import java.util.function.BiFunction;
import java.util.function.Consumer;

// 服务端单线程权威状态机（零游戏依赖），驱动全部在线玩家物理模拟、护甲生命周期、命令执行与视野视觉同步
public final class DirtyShoeServerCore {
    // 握手超时、自动保存周期、状态节流间隔与踢出文案常量
    public static final class Const {
        public static final int HANDSHAKE_TIMEOUT_TICKS = 100; // 开启强制装端时未握手踢出超时 tick 数
        public static final int AUTOSAVE_INTERVAL_TICKS = 600; // 定期异步落盘间隔 tick 数
        public static final int SELF_STATE_INTERVAL_TICKS = 10; // 自身气候指标节流同步间隔 tick 数
        public static final int VISUAL_INTERVAL_TICKS = 5; // 连续物理变化合并为视觉快照的最短间隔
        public static final int LOAD_TIMEOUT_TICKS = 400; // 玩家和护甲加载等待上限
        public static final int ARMOR_CACHE_LIMIT = 256; // 懒加载护甲缓存容量
        public static final int EMPTY_ARMOR_LIMIT = 256; // 缺失护甲缓存容量
        public static final int EMPTY_ARMOR_TICKS = 600; // 缺失记录有效期
        public static final int ARMOR_RETRY_TICKS = 200; // 单件护甲查询异常后的退避时间
        private static final int ARMOR_ID_ATTEMPTS = 16; // 单批护甲标识候选次数上限
        private static final int ARMOR_ID_RETRY_TICKS = 20; // 持续无法分配护甲标识时的全局重试间隔
        public static final double TICK_SECONDS = PlayerSimulation.Const.TICK_SECONDS; // 服务端单步模拟秒数
        public static final double VISUAL_RANGE_SQ = 96.0 * 96.0; // 未接跟踪事件时的回退同步距离平方
        public static final String REQUIRED_MOD_REASON =
            "This server requires DirtyShoe mod (protocol v2). / 此服务器需要安装对应版本的 DirtyShoe（物理灰尘）模组才能加入。"; // 强制装端缺装踢出文案
        private static final DirtyShoeConfig DEFAULT_CONFIG = new DirtyShoeConfig(); // 适配器未提供配置时的默认只读回退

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
        double dimensionWet,
        double dimensionDry,
        DirtyShoeConfig.RainSettings rainSettings,
        DirtyShoeConfig.ActionSettings actions,
        boolean checkFluid,
        boolean checkSnow,
        boolean hasBoots,
        boolean hasLeggings,
        LegKinematics.BlockLookup mediumLookup,
        boolean inWater,
        boolean visuallySwimming,
        boolean onFire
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
        boolean clearArmorId(UUID player, int slot);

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

        // 获取反馈中使用的玩家游戏名
        default String getPlayerName(UUID player) {
            return player.toString();
        }

        // 刷新玩家客户端可见的命令树
        default void syncCommands(UUID player) {}

        // 检查服务端当前是否可向目标玩家发送通道包
        default boolean canSend(UUID player) {
            return true;
        }

        // 实体追踪事件可用时必须以其为准，未接入的平台才按距离回退
        default boolean usesTrackingEvents() {
            return true;
        }

        // 判断潜行姿态是否使用旧版腿部旋转支点
        default boolean legacyCrouchPivot() {
            return false;
        }

        // 热重载配置及语言资源
        default boolean reloadConfig() {
            return false;
        }

        // 是否以客户端皮肤遮罩决定外层开关
        default boolean usesSkinMaskParts() {
            return false;
        }

        // 获取当前消息资源
        default ServerI18n getI18n() {
            return ServerI18n.DEFAULT;
        }

        // 获取消息模式
        default String getMessageMode() {
            DirtyShoeConfig config = getConfig();

            return config == null || config.messageMode == null ? DirtyShoeConfig.MessageMode.FOLLOW_CLIENT : config.messageMode;
        }

        // 获取控制台语言
        default String getServerLocale() {
            DirtyShoeConfig config = getConfig();

            return config == null || config.serverLocale == null ? ServerI18n.Const.FALLBACK_LOCALE : config.serverLocale;
        }

        // 返回服务端当前生效的全局配置
        default DirtyShoeConfig getConfig() {
            return Const.DEFAULT_CONFIG;
        }

        // 判断当前调用是否位于平台主线程
        default boolean isPrimaryThread() {
            return true;
        }

        // 获取供公开 API 使用的语义维度标识
        default String getSemanticDimensionKey(UUID player) {
            return getDimensionKey(player);
        }

        // 失效服务端静态方块倍率缓存
        default void invalidateGroundCache() {}

        // 判断平台事件总线是否存在清洗事件监听器
        default boolean hasPlatformWashListeners() {
            return false;
        }

        // 触发平台原生清洗事件并返回决策
        default WashDecision firePlatformWash(WashContext context) {
            return WashDecision.Const.DEFAULT;
        }

        // 判断平台事件总线是否存在状态变化监听器
        default boolean hasPlatformStateListeners() {
            return false;
        }

        // 分发平台原生状态变化事件
        default void firePlatformStateChange(StateChange change) {}

        // 判断平台事件总线是否存在玩家就绪监听器
        default boolean hasPlatformReadyListeners() {
            return false;
        }

        // 分发平台原生玩家就绪事件
        default void firePlatformPlayerReady(UUID playerId, PlayerSnapshot snapshot) {}

        // 判断平台事件总线是否存在玩家卸载监听器
        default boolean hasPlatformUnloadListeners() {
            return false;
        }

        // 分发平台原生玩家卸载事件
        default void firePlatformPlayerUnload(UUID playerId) {}
    }

    // 单个在线玩家的服务端权威会话、物理模拟与视野同步缓存
    static final class Session {
        int pending = Const.HANDSHAKE_TIMEOUT_TICKS;
        int loadRemaining = Const.LOAD_TIMEOUT_TICKS;
        int lastSelfStateTick;
        int lastVisualTick;
        int lastWetParticleLevel;
        int lastWetLevel = -1;
        int lastDryLevel = -1;
        int lastWetManual = -1;
        int lastDryManual = -1;
        int clientFeatures;
        int sentAllowedFeatures;
        int featurePolicyRevision;
        int lastPermissionTick = -1;
        int lastPolicyTick = -1;
        long revision;
        long stateRevision;
        long permissionVisibility;
        long selfSentRevision = -1L;
        long lastInnerVersion = -1L;
        long lastOuterVersion = -1L;
        long lastBootsVersion = -1L;
        long lastLeggingsVersion = -1L;
        final long sessionId; // 当前会话的单调唯一编号，用于自动失效旧会话作用域修饰器
        double lastGround = Double.NaN;
        double lastMultiplier = Double.NaN;
        double lastDirtRate = Double.NaN;
        double lastScopedWet = Double.NaN;
        double lastScopedDry = Double.NaN;
        boolean lastWetPermanent;
        boolean lastDryPermanent;
        boolean lastShowHudEffects;
        boolean featurePolicySent;
        boolean awaitingFeatureDeclaration;
        boolean loading;
        boolean readyNotified;
        boolean permissionsInitialized;
        boolean frozen;
        boolean pendingDeath;
        boolean helloSent;
        boolean helloReceived;
        boolean authenticated;
        boolean protocolMismatch;
        boolean dead;
        boolean abortedStep;
        boolean hasBoots;
        boolean hasLeggings;
        boolean visualDirty = true;
        String bootsId;
        String leggingsId;
        String dimension;
        double[] position;
        byte[] cachedVisualBytes;
        Object generation;
        final Object loadToken = new Object(); // 区分同一玩家的不同异步加载会话，避免回调持有整份会话
        SkinMask lastSkinMask;
        SkinMask pendingMask;
        Climate.Snapshot savedClimate;
        Climate.Snapshot sentClimate;
        PlayerSnapshot lastObservedSnapshot;
        final SoilState soil;
        final Climate climate = new Climate();
        final PlayerSimulation simulation;
        final LegKinematics.Sampler sampler;
        final SoilLayer bootsTempLayer = new SoilLayer();
        final SoilLayer leggingsTempLayer = new SoilLayer();
        final Map<UUID, Long> seen = new HashMap<>();

        // 初始化玩家会话并预先应用标准 64x32 护甲默认遮罩
        Session(long sessionId, long seed, boolean legacyCrouchPivot) {
            this.sessionId = sessionId;
            this.soil = new SoilState(seed);
            // 将物理步进与皮肤沉积的随机序列分开
            this.simulation = new PlayerSimulation(soil, climate, seed ^ 0x9e3779b97f4a7c15L);
            this.sampler = new LegKinematics.Sampler(legacyCrouchPivot);
            SkinMask.applyStandardArmorMask(bootsTempLayer, true);
            SkinMask.applyStandardArmorMask(leggingsTempLayer, false);
        }
    }

    // 后台线程仅投递写盘结果，主线程依据快照身份判断是否已被新写入取代
    private record PlayerWrite(UUID uuid, DirtyShoeCodec.PlayerPersistenceData snapshot, boolean success) {}

    // 以对象身份区分同一护甲的连续请求
    private record ArmorRequest(int deadline) {}

    int ticks;
    private int armorIdCooldown;
    private long armorRevision;
    private long version;
    private long nextSessionId;
    private boolean batchingVisuals;
    private boolean armorSaving;
    private UUID samplingId;
    private Session samplingSession;
    private LegKinematics.BlockLookup samplingLookup;
    private final LegKinematics.BlockLookup guardedLookup = (x, y, z, cell) -> {
        if (samplingActive()) samplingLookup.lookup(x, y, z, cell);
    };
    final ServerBridge bridge;
    private final DirtyStorage storage;
    private final ServerApiImpl api;
    final Map<UUID, Session> sessions = new LinkedHashMap<>();
    private final Map<UUID, DirtyShoeProtocol.ClientHello> earlyHellos = new HashMap<>();
    private final Map<UUID, Integer> earlyFeatures = new HashMap<>();
    private final Map<UUID, Set<UUID>> tracked = new HashMap<>();
    private final Map<UUID, Object> pendingGenerations = new HashMap<>();
    private final Map<UUID, DirtyShoeCodec.PlayerPersistenceData> pendingPlayers = new HashMap<>();
    private final Map<String, ArmorRequest> pendingArmor = new HashMap<>();
    private final Map<String, Integer> failedArmor = new HashMap<>();
    private final Map<String, Integer> emptyArmor = new LinkedHashMap<>();
    private final Map<String, Long> dirtyArmor = new HashMap<>();
    private final Map<String, SoilLayer> armorSoil;
    private final Map<UUID, Boolean> unloading = new HashMap<>();
    private final ConcurrentLinkedQueue<PlayerWrite> completedWrites = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<Runnable> completedLoads = new ConcurrentLinkedQueue<>();
    final Set<UUID> dirtyPlayers = new HashSet<>();

    // 构造服务端核心状态机并加载世界级护甲脏污字典
    public DirtyShoeServerCore(ServerBridge bridge, DirtyStorage storage) {
        this.bridge = bridge;
        this.storage = storage;
        this.api = new ServerApiImpl(this);
        this.armorSoil = storage.supportsLazyArmorLoad() ? new LinkedHashMap<>(16, 0.75f, true) : storage.loadArmor();
    }

    // 返回绑定本核心实例的服务端公开 API
    public DirtyShoeApi api() {
        return api;
    }

    // 停服时关闭公开 API 并释放外部注册对象引用
    public void close() {
        api.close();
    }

    // 查询指定方块是否存在 API 静态倍率覆写
    public Double customGroundFactor(String blockId) {
        return api.customGroundFactor(blockId);
    }

    // 判断当前是否存在动态水体分类规则
    public boolean hasWaterRules() {
        return api.hasWaterRules();
    }

    // 按方块格求值动态水体分类规则
    public WaterDecision evaluateWater(String dimensionKey, String worldKey, int bx, int by, int bz,
                                       boolean defaultDirty, int defaultWaterColor) {
        return api.evaluateWater(dimensionKey, worldKey, bx, by, bz, defaultDirty, defaultWaterColor);
    }

    // 应用动态水体分类结果到单格流体采样槽位
    public void applyWaterDecision(String dimensionKey, String worldKey, int bx, int by, int bz,
                                   boolean defaultDirty, int defaultColor, LegKinematics.Cell out) {
        int color = defaultColor;
        boolean dirty = defaultDirty;
        WaterDecision decision = api.evaluateWater(dimensionKey, worldKey, bx, by, bz, defaultDirty, defaultColor);

        if (decision.mode() == WaterDecision.Mode.CLEAN) {
            dirty = false;
            color = 0;
        } else if (decision.mode() == WaterDecision.Mode.DIRTY) {
            dirty = true;
            color = decision.waterColor();
        }
        if (dirty) {
            // 同时标记水体与浑水位，使接触采样区分浸染与清洗
            out.fluid = LegKinematics.Medium.WATER | LegKinematics.Medium.DIRTY_WATER;
            out.waterColor = color;
        } else {
            out.fluid = LegKinematics.Medium.WATER;
        }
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

    // 代理通道只信任本会话已经校验过的上行握手，允许在完整认证前重试下行
    public boolean hasValidClientHello(UUID uuid) {
        Session session = sessions.get(uuid);

        return session != null && session.helloReceived && !session.protocolMismatch;
    }

    // 判断当前会话是否因协议版本不匹配暂停同步
    public boolean isProtocolMismatch(UUID uuid) {
        Session session = sessions.get(uuid);

        return session != null && session.protocolMismatch;
    }

    // 获取玩家当前权威数据快照，离线时只暴露尚未写入成功的数据
    public DirtyShoeCodec.PlayerPersistenceData playerData(UUID uuid) {
        Session session = sessions.get(uuid);

        if (session != null && session.loading) return null;
        if (session != null) return DirtyShoeCodec.PlayerPersistenceData.capture(session.soil, session.climate);
        drainPlayerWrites();
        return pendingPlayers.get(uuid);
    }

    // 平台去重与核心绑定共用分片可用性判定，未知装备的原标签必须保留
    public boolean isArmorUnavailable(String id) {
        id = DirtyShoeCodec.normalizeArmorId(id);
        if (id == null) return true;
        return pendingArmor.containsKey(id) || failedArmor.containsKey(id) || storage.isArmorUnavailable(id);
    }

    // 写入物品前选择未占用且可保存的 UUID，分片大范围损坏时统一退避
    public String newArmorId() {
        String id;

        if (armorIdCooldown > 0) return null;
        for (int i = 0; i < Const.ARMOR_ID_ATTEMPTS; i++) {
            id = UUID.randomUUID().toString();
            if (!armorSoil.containsKey(id) && !isArmorUnavailable(id)) return id;
        }
        armorIdCooldown = Const.ARMOR_ID_RETRY_TICKS;
        return null;
    }

    // 跨服入场时丢弃闲置的旧护甲快照，保留当前穿戴和待写入的记录
    public void invalidateIdleArmor(String id) {
        id = DirtyShoeCodec.normalizeArmorId(id);
        if (id == null || !storage.supportsLazyArmorLoad() || dirtyArmor.containsKey(id) && storage.pendingArmorWrite(id)) return;
        for (Session session : sessions.values()) {
            if (id.equals(session.bootsId) || id.equals(session.leggingsId)) return;
        }
        pendingArmor.remove(id);
        emptyArmor.remove(id);
        armorSoil.remove(id);
        storage.forgetArmor(id);
    }

    // 获取指定护甲 ID 对应脏污层的独立拷贝
    public SoilLayer armorData(String id) {
        SoilLayer soil = armorSoil.get(DirtyShoeCodec.normalizeArmorId(id));

        return soil == null ? null : DirtyShoeCodec.copyLayer(soil);
    }

    // 构造绑定玩家当前语言的聊天翻译器
    public DirtyMessages.Translator translator(UUID uuid) {
        String locale = uuid == null || DirtyShoeConfig.MessageMode.SERVER_ONLY.equals(bridge.getMessageMode())
            ? bridge.getServerLocale() : bridge.getPlayerLocale(uuid);
        ServerI18n messages = bridge.getI18n();

        return (key, args) -> messages.format(locale, key, args);
    }

    // 查询平台权限前后均确认核心处于开放状态
    public boolean hasPermission(UUID uuid, DirtyPermission permission) {
        boolean multiplayer;
        boolean allowed;

        if (api.isClosed() || permission == null || uuid == null) return false;
        multiplayer = bridge.isMultiplayer();
        if (api.isClosed()) return false;
        allowed = !multiplayer || bridge.hasPermission(uuid, permission);
        return !api.isClosed() && allowed;
    }

    // 刷新在线玩家权限位图并在可见性变化时同步客户端命令树，全程防护关闭态与会话替换
    private void refreshPermissions(UUID uuid, Session session, boolean force) {
        long visibility;

        if (api.isClosed() || sessions.get(uuid) != session) return;
        visibility = bridge.isMultiplayer() ? 1L : 0L;
        if (api.isClosed() || sessions.get(uuid) != session) return;
        for (DirtyPermission permission : DirtyPermission.values()) {
            // 将当前权限编码写入可见性位图
            if (hasPermission(uuid, permission)) visibility |= 1L << permission.code;
            if (api.isClosed() || sessions.get(uuid) != session) return;
        }
        if (force || session.permissionsInitialized && visibility != session.permissionVisibility) {
            bridge.syncCommands(uuid);
            if (api.isClosed() || sessions.get(uuid) != session) return;
        }
        session.permissionVisibility = visibility;
        session.permissionsInitialized = true;
        session.lastPermissionTick = ticks;
    }

    // 重登优先恢复最新待写快照，不能让尚在队列中的离场存档被旧磁盘数据覆盖
    public void onPlayerJoin(UUID uuid) {
        Integer earlyFeature;
        Session session;
        DirtyShoeCodec.PlayerPersistenceData loaded;

        if (uuid == null || api.isClosed() || !bridge.isRealPlayer(uuid)) return;
        // 卸载监听器重入登录时延迟到旧会话全部卸载通知完成后再执行，防止就绪早于卸载
        if (unloading.replace(uuid, true) != null) return;
        if (sessions.containsKey(uuid)) {
            onPlayerLeave(uuid);
            // 卸载回调可能已重入建立同玩家新会话或关闭核心，禁止覆盖旧表项
            if (sessions.containsKey(uuid) || api.isClosed() || !bridge.isRealPlayer(uuid)) return;
        }
        drainPlayerWrites();
        // 混合玩家标识与本次入场时间生成独立随机种子，并分配单调会话编号
        session = new Session(++nextSessionId,
            uuid.getMostSignificantBits() ^ uuid.getLeastSignificantBits() ^ System.nanoTime(),
            bridge.legacyCrouchPivot());
        sessions.put(uuid, session);
        earlyFeature = earlyFeatures.remove(uuid);
        if (earlyFeature != null) session.clientFeatures = earlyFeature;
        loaded = pendingPlayers.get(uuid);
        session.loading = true;
        if (earlyHellos.containsKey(uuid)) onMessage(uuid, earlyHellos.remove(uuid));
        if (storage.supportsAsyncPlayerLoad()) {
            // 待写且未标脏表示离场写入尚未返回，等待其释放租约或确认失败
            if (loaded == null || dirtyPlayers.contains(uuid)) resumeJoin(uuid, session);
            return;
        }
        applyPlayer(uuid, session, loaded == null ? storage.loadPlayer(uuid, bridge.getConfig().armorCheck) : loaded);
    }

    // 写入失败且租约仍有效时沿用本地进度，保留脏标记供下次重试
    private void resumeJoin(UUID uuid, Session session) {
        Object loadToken = session.loadToken;
        DirtyShoeCodec.PlayerPersistenceData snapshot = pendingPlayers.get(uuid);

        if (snapshot != null && storage.ownsPlayerLock(uuid) && pendingGenerations.get(uuid) == storage.lockGeneration(uuid)) {
            finishLoad(uuid, session, new DirtyStorage.PlayerLoad(snapshot, pendingGenerations.get(uuid)), null);
            return;
        }
        if (snapshot != null) discardSnapshot(uuid);
        try {
            storage.loadWithLease(uuid, bridge.getConfig().armorCheck).whenComplete((data, error) ->
                completedLoads.add(() -> finishCurrentLoad(uuid, loadToken, data, error)));
        } catch (RuntimeException ex) {
            finishLoad(uuid, session, null, ex);
        }
    }

    // 仅在当前仍等待同一加载令牌时恢复会话，防止超时或离场后异步回调滞留整份会话引用
    private void finishCurrentLoad(UUID uuid, Object loadToken, DirtyStorage.PlayerLoad load, Throwable error) {
        Session session = sessions.get(uuid);

        if (session == null || !session.loading || session.loadToken != loadToken) return;
        finishLoad(uuid, session, load, error);
    }

    // 仅允许原会话接收结果，加载失败时禁止以空数据继续
    private void finishLoad(UUID uuid, Session session, DirtyStorage.PlayerLoad load, Throwable error) {
        DirtyShoeCodec.PlayerPersistenceData data = null;

        // 每次加入创建独立会话，超时或重连后旧请求失效
        if (sessions.get(uuid) != session || !session.loading) return;
        if (!bridge.isRealPlayer(uuid) || !bridge.getOnlinePlayers().contains(uuid)) {
            onPlayerLeave(uuid);
            return;
        }
        if (error == null) {
            try {
                data = DirtyShoeCodec.PlayerPersistenceData.copyAndValidate(load.data());
            } catch (IOException ex) {
                error = ex;
            }
        }
        if (error != null) {
            bridge.logWarn("Cannot load player " + uuid, error);
            onPlayerLeave(uuid);
            bridge.disconnectPlayer(uuid, "DirtyShoe player data unavailable");
            return;
        }
        // 主线程排队期间可能已经过期或由同一实例重新抢锁
        session.generation = load.generation();
        if (sessions.get(uuid) != session) return;
        if (session.generation == null || session.generation != storage.lockGeneration(uuid) || !storage.ownsPlayerLock(uuid)) {
            session.frozen = true;
            onPlayerLeave(uuid);
            bridge.disconnectPlayer(uuid, "DirtyShoe player lease lost");
            return;
        }
        applyPlayer(uuid, session, data);
    }

    // 主线程恢复玩家完整数据并在就绪后开放平台命令树同步回调
    private void applyPlayer(UUID uuid, Session session, DirtyShoeCodec.PlayerPersistenceData loaded) {
        loaded.applyTo(session.soil, session.climate);
        syncArmorCheck(session);
        session.savedClimate = loaded.climate();
        if (session.pendingDeath) {
            session.simulation.clearForDeath();
            session.pendingDeath = false;
            dirtyPlayers.add(uuid);
        }
        session.lastWetParticleLevel = session.climate.wetParticleLevel();
        session.lastInnerVersion = session.soil.inner.version;
        session.lastOuterVersion = session.soil.outer.version;
        session.loading = false;
        if (!refreshCommandArmor(uuid, session)) return;
        refreshPermissions(uuid, session, false);
        if (sessions.get(uuid) != session || api.isClosed() || !writable(uuid)) return;
        advanceHandshake(uuid, session);
        if (session.authenticated && !storage.supportsAsyncPlayerLoad()) reconcileVisuals();
        session.readyNotified = true;
        api.onPlayerReady(uuid, session);
        if (storage.supportsAsyncPlayerLoad()
                && sessions.get(uuid) == session
                && !api.isClosed()
                && writable(uuid)) {
            bridge.syncCommands(uuid);
        }
    }

    // 记录玩家起跳起点以支持显式跳跃事件接入
    public void onPlayerJump(UUID uuid) {
        Session session = sessions.get(uuid);

        if (api.isClosed()) return;
        if (session != null && !session.loading && !session.dead && writable(uuid)) session.simulation.jump();
    }

    // 追踪事件可能早于任一侧入场，按观察者独立登记关系，不切换其他观察者的可见性策略
    public void onStartTracking(UUID viewer, UUID target) {
        Session viewerSession = sessions.get(viewer);
        Session targetSession = sessions.get(target);
        String dimension;

        if (api.isClosed()) return;
        if (viewer == null || target == null || viewer.equals(target)) return;
        if (viewerSession != null && targetSession != null) {
            dimension = bridge.getDimensionKey(viewer);
            if (dimension == null || !dimension.equals(bridge.getDimensionKey(target))) return;
        }
        tracked.computeIfAbsent(viewer, ignored -> new LinkedHashSet<>()).add(target);
        if (viewerSession != null && viewerSession.authenticated && targetSession != null && !targetSession.dead) {
            sendVisualTo(viewer, viewerSession, target, targetSession);
        }
    }

    // 离场后迟到的停止事件不能重建观察者，显式回退平台则保留已接入事件的空集合
    public void onStopTracking(UUID viewer, UUID target) {
        Session viewerSession = sessions.get(viewer);
        Set<UUID> targets = tracked.get(viewer);

        if (api.isClosed()) return;
        if (viewer == null || target == null || viewer.equals(target)) return;
        if (targets != null) {
            targets.remove(target);
            if (targets.isEmpty() && bridge.usesTrackingEvents()) tracked.remove(viewer);
        } else if (!bridge.usesTrackingEvents() && viewerSession != null) {
            tracked.put(viewer, new LinkedHashSet<>());
        }
        if (viewerSession != null) clearVisual(viewer, viewerSession, target);
    }

    // 只清除确实投递过的目标，发送失败时留给下一轮对账重试
    private void clearVisual(UUID viewer, Session session, UUID target) {
        if (session.authenticated && session.seen.containsKey(target)
                && send(viewer, new DirtyShoeProtocol.RemoteClear(target))) {
            session.seen.remove(target);
        }
    }

    // 接收来自网络的原始字节负载并按严格方向白名单解码分发
    public void onPayload(UUID uuid, byte[] payload) {
        if (api.isClosed()) return;
        if (uuid == null || !bridge.isRealPlayer(uuid) || isProtocolMismatch(uuid)) return;
        try {
            onMessage(uuid, DirtyShoeProtocol.decodeClient(payload));
        } catch (IOException | RuntimeException ex) {
            bridge.logWarn("Invalid DirtyShoe packet from " + uuid, ex);
        }
    }

    // 分发客户端上行消息：处理握手响应、皮肤遮罩更新与扩展能力声明
    public void onMessage(UUID uuid, DirtyShoeProtocol.Message message) {
        int flags;
        Session session = sessions.get(uuid);
        DirtyShoeProtocol.ClientHello early;

        if (api.isClosed()) return;
        if (uuid == null || !bridge.isRealPlayer(uuid) || session != null && (session.protocolMismatch || !session.loading && !writable(uuid))) return;
        if (message instanceof DirtyShoeProtocol.ClientHello hello) {
            if (hello.protocolVersion() <= 0) return;
            if (session == null) {
                // 玩家索引可能先于入场事件就绪，首次失配后不能被迟到的兼容握手覆盖
                early = earlyHellos.get(uuid);
                if (early != null && early.protocolVersion() != DirtyShoeProtocol.Const.PROTOCOL_VERSION) return;
                if (hello.protocolVersion() != DirtyShoeProtocol.Const.PROTOCOL_VERSION) {
                    earlyHellos.put(uuid, new DirtyShoeProtocol.ClientHello(hello.protocolVersion(), null));
                    earlyFeatures.remove(uuid);
                } else if (early == null || hello.skinMask() != null) {
                    earlyHellos.put(uuid, hello);
                }
                return;
            }
            if (hello.protocolVersion() != DirtyShoeProtocol.Const.PROTOCOL_VERSION) {
                // 撤销上行握手，只补发尚未送达的本端版本通告，强制装端仍走统一超时
                session.protocolMismatch = true;
                session.authenticated = false;
                session.helloReceived = false;
                session.pendingMask = null;
                session.clientFeatures = DirtyShoeProtocol.Feature.NONE;
                session.sentAllowedFeatures = DirtyShoeProtocol.Feature.NONE;
                session.featurePolicySent = false;
                session.seen.clear();
                advanceHandshake(uuid, session);
                return;
            }
            if (session.authenticated) {
                applySkinMask(session, hello.skinMask());
            } else {
                session.helloReceived = true;
                if (hello.skinMask() != null) session.pendingMask = hello.skinMask();
                advanceHandshake(uuid, session);
                if (session.authenticated) reconcileVisuals();
            }
        } else if (message instanceof DirtyShoeProtocol.SkinUpdate update && update.skinMask() != null) {
            if (session == null) {
                early = earlyHellos.get(uuid);
                if (early != null && early.protocolVersion() == DirtyShoeProtocol.Const.PROTOCOL_VERSION) {
                    earlyHellos.put(uuid, new DirtyShoeProtocol.ClientHello(early.protocolVersion(), update.skinMask()));
                }
                return;
            }
            if (session.authenticated) applySkinMask(session, update.skinMask());
            // 认证前只暂存最新遮罩，首次握手可能晚于换肤消息
            else session.pendingMask = update.skinMask();
        } else if (message instanceof DirtyShoeProtocol.ClientFeatures features) {
            flags = features.flags();
            // 拒绝包含未知能力位的声明，避免截断后误作有效能力
            if ((flags & ~DirtyShoeProtocol.Feature.KNOWN_MASK) != 0) return;
            if (session == null) {
                early = earlyHellos.get(uuid);
                if (early == null || early.protocolVersion() == DirtyShoeProtocol.Const.PROTOCOL_VERSION) {
                    earlyFeatures.put(uuid, flags);
                }
                return;
            }
            session.awaitingFeatureDeclaration = false;
            if (session.clientFeatures == flags) return;
            // 能力集合发生变化后作废旧策略送达记录，确保同刻回摆仍能收敛至最新授权
            session.featurePolicySent = false;
            session.clientFeatures = flags;
            if (session.authenticated) maybeSendFeaturePolicy(uuid, session);
        }
    }

    // 握手双向独立到达，首份权威状态与自身视觉发送成功前不能标记认证完成
    private void advanceHandshake(UUID uuid, Session session) {
        if (session.loading || !writable(uuid) || (session.helloSent && !session.helloReceived) || !bridge.canSend(uuid)) return;
        if (!session.helloSent) {
            session.helloSent = send(uuid, new DirtyShoeProtocol.ServerHello(DirtyShoeProtocol.Const.PROTOCOL_VERSION));
            if (!session.helloSent) return;
        }
        if (session.protocolMismatch || !session.helloReceived || !maybeSendSelfState(uuid, session, false)) return;
        if (!session.dead && !sendVisualTo(uuid, session, uuid, session)) return;
        if (!writable(uuid)) return;
        applySkinMask(session, session.pendingMask);
        session.pendingMask = null;
        session.authenticated = true;
        bridge.logInfo("DirtyShoe handshake complete: " + uuid);
        maybeSendFeaturePolicy(uuid, session);
    }

    // 按发送时的实时权限计算能力策略，并合并同一游戏刻的重复发送
    private void maybeSendFeaturePolicy(UUID uuid, Session session) {
        int allowed = DirtyShoeProtocol.Feature.NONE;
        int nextRevision;
        boolean canSet;

        if (session.clientFeatures == DirtyShoeProtocol.Feature.NONE
                && session.sentAllowedFeatures == DirtyShoeProtocol.Feature.NONE) return;
        if (!session.authenticated || session.protocolMismatch || session.lastPolicyTick == ticks) return;
        session.lastPolicyTick = ticks;
        canSet = hasPermission(uuid, DirtyPermission.SET);
        if (api.isClosed() || sessions.get(uuid) != session || !session.authenticated || session.protocolMismatch) return;
        // 通道恢复后保留仍有效的旧授权，失权时立即发送撤销策略
        if (session.awaitingFeatureDeclaration && canSet) return;
        // 查权返回后再按当前声明过滤可授权能力，防止回调重入撤回能力后仍发出旧授权
        if (canSet) allowed = session.clientFeatures & DirtyShoeProtocol.Feature.BLOOD_COMMANDS;
        if (session.featurePolicySent && allowed == session.sentAllowedFeatures) return;
        // 仅成功提交后递增修订号，发送失败留待下一游戏刻重试
        nextRevision = session.featurePolicyRevision == Integer.MAX_VALUE ? 1 : session.featurePolicyRevision + 1;
        if (!send(uuid, new DirtyShoeProtocol.ClientFeaturePolicy(allowed, nextRevision))) return;
        session.awaitingFeatureDeclaration = false;
        session.sentAllowedFeatures = allowed;
        session.featurePolicyRevision = nextRevision;
        session.featurePolicySent = true;
    }

    // 应用客户端皮肤遮罩前同步动态监听器的状态基线，并在平台权威控制裤腿显隐时保留平台状态
    private void applySkinMask(Session session, SkinMask mask) {
        boolean left = session.soil.leftOuter;
        boolean right = session.soil.rightOuter;

        if (mask == null || mask.equals(session.lastSkinMask)) return;
        api.syncStateBaseline();
        session.lastSkinMask = mask;
        mask.applyTo(session.soil);
        if (!bridge.usesSkinMaskParts()) {
            session.soil.leftOuter = left;
            session.soil.rightOuter = right;
        }
    }

    // 同步存储无需租约，异步会话只能在开放且持锁期间修改装备
    public boolean writable(UUID uuid) {
        Session session = sessions.get(uuid);

        return !api.isClosed() && session != null && !session.loading && hasLease(uuid, session);
    }

    // 判定目标会话是否仍为当前在线、未中止、未死亡、未关闭且可写的有效步进上下文
    boolean isStepActive(UUID uuid, Session session) {
        return session != null
            && !session.abortedStep
            && !api.isClosed()
            && sessions.get(uuid) == session
            && !session.loading
            && !session.dead
            && writable(uuid);
    }

    // 独立环境查询不绑定玩家会话，玩家介质采样期间逐条复核当前会话存活状态
    boolean samplingActive() {
        return samplingSession == null || isStepActive(samplingId, samplingSession);
    }

    // 失锁后永久冻结本次会话，重新获得同一玩家租约也不能复用旧状态
    private boolean hasLease(UUID uuid, Session session) {
        if (!storage.supportsAsyncPlayerLoad()) return true;
        if (!session.frozen && (!storage.ownsPlayerLock(uuid) || session.generation != storage.lockGeneration(uuid))) {
            session.frozen = true;
            session.authenticated = false;
            api.onSessionDestroyed(session.sessionId);
        }
        return !session.frozen;
    }

    // 通道变动后重新确认首帧已下发
    public void channelChanged(UUID uuid, boolean registered) {
        Session session = sessions.get(uuid);

        if (api.isClosed()) return;
        if (session == null || !session.loading && !writable(uuid)) return;
        // 保留尚未确认撤销的旧授权，等待客户端重新声明能力
        if (session.featurePolicySent) {
            session.awaitingFeatureDeclaration = session.sentAllowedFeatures != DirtyShoeProtocol.Feature.NONE;
            session.clientFeatures = DirtyShoeProtocol.Feature.NONE;
        }
        session.authenticated = false;
        session.helloSent = false;
        session.selfSentRevision = -1L;
        session.lastWetLevel = -1;
        session.lastScopedWet = Double.NaN;
        session.lastScopedDry = Double.NaN;
        session.featurePolicySent = false;
        session.seen.clear();
        if (registered) advanceHandshake(uuid, session);
    }

    // 每服务端 tick 补发延迟握手、模拟全部在线玩家物理、维护护甲标签生命周期、对账视觉与定期异步落盘
    public void tick() {
        Runnable completion;
        Session session;
        PlayerTickInput input;
        PlayerSimulation.RuntimeModifiers modifiers;
        Set<UUID> online;
        DirtyShoeConfig config;

        if (api.isClosed()) return;
        // 本帧所有会话在平台回调前统一复位，保留异步就绪或跨玩家回调写入的中止标记
        for (Session active : sessions.values()) active.abortedStep = false;
        online = new HashSet<>(bridge.getOnlinePlayers());
        if (api.isClosed()) return;
        config = bridge.getConfig();
        if (api.isClosed()) return;
        ticks++;
        api.syncStateBaseline();
        if (api.isClosed()) return;
        // 查询失败仅临时冻结，退避结束后由仍穿戴该物品的玩家触发重试
        if (!failedArmor.isEmpty()) failedArmor.values().removeIf(deadline -> ticks - deadline >= 0);
        while ((completion = completedLoads.poll()) != null) {
            completion.run();
            if (api.isClosed()) return;
        }
        for (String id : storage.drainArmorConflicts()) {
            removeEvicted(List.of(id));
            for (var entry : sessions.entrySet()) {
                if (!writable(entry.getKey())) continue;
                session = entry.getValue();
                if (id.equals(session.bootsId)) session.soil.boots = null;
                if (id.equals(session.leggingsId)) session.soil.leggings = null;
            }
        }
        expireArmorLoads();
        if (armorIdCooldown > 0) armorIdCooldown--;
        drainPlayerWrites();
        earlyHellos.keySet().retainAll(online);
        if (!earlyFeatures.isEmpty()) earlyFeatures.keySet().retainAll(online);
        for (UUID uuid : List.copyOf(sessions.keySet())) {
            if (api.isClosed()) return;
            session = sessions.get(uuid);
            if (session == null) continue;
            if (!online.contains(uuid) || !bridge.isRealPlayer(uuid)) {
                onPlayerLeave(uuid);
                continue;
            }
            if (session.loading) {
                if (--session.loadRemaining <= 0) finishLoad(uuid, session, null, new TimeoutException("Player load"));
                continue;
            }
            if (!writable(uuid)) {
                onPlayerLeave(uuid);
                bridge.disconnectPlayer(uuid, "DirtyShoe player lease lost");
                continue;
            }
            if (session.lastPermissionTick != ticks) refreshPermissions(uuid, session, false);
            if (api.isClosed()) return;
            if (sessions.get(uuid) != session || !writable(uuid)) continue;
            if (!session.authenticated) {
                advanceHandshake(uuid, session);
                // 所有未完成握手的真实玩家共用超时预算，重复敲门不能续期
                if (!session.authenticated && config.requireClientMod && --session.pending <= 0) {
                    onPlayerLeave(uuid);
                    bridge.disconnectPlayer(uuid, Const.REQUIRED_MOD_REASON);
                    continue;
                }
            }
            syncArmorCheck(session);
            if (!session.dead && !session.abortedStep) {
                input = bridge.samplePlayer(uuid);
                if (!isStepActive(uuid, session)) continue;
                if (input != null) {
                    if (input.dead()) {
                        onPlayerDeath(uuid);
                        continue;
                    }
                    stepSession(uuid, session, input, config);
                    // 外部回调可能触发离场、死亡、失锁或重登，跳过失效会话的后续粒子与同步
                    if (!isStepActive(uuid, session)) continue;
                } else {
                    // 未采到环境输入时仅按仍挂载的会话修饰器刷新临时气候
                    modifiers = api.buildRuntimeModifiers(uuid, session, null, null);
                    session.climate.setScoped(modifiers.scopedWet(), modifiers.scopedDry());
                    tickManualEffectsOnly(session);
                }
                updateParticles(session);
                if (input == null && api.hasStateListeners()) {
                    api.notifyStateChangeIfChanged(uuid, session, StateChange.Cause.CONFIG, false);
                    if (!isStepActive(uuid, session)) continue;
                }
            }
            if (session.authenticated && !session.protocolMismatch) {
                maybeSendFeaturePolicy(uuid, session);
                if (api.isClosed()) return;
                if (current(uuid, session) && !session.dead) maybeSendSelfState(uuid, session, false);
            }
        }
        if (api.isClosed()) return;
        reconcileVisuals();
        // 加载中仅为等待离场写入的重登会话续租，首次读取尚未取得租约
        storage.renewLocks(sessions.entrySet().stream()
            .filter(entry -> !entry.getValue().loading || pendingPlayers.containsKey(entry.getKey()))
            .map(Map.Entry::getKey).filter(storage::ownsPlayerLock).toList());
        trimArmorCache();
        if (ticks % Const.AUTOSAVE_INTERVAL_TICKS == 0) saveDirty();
    }

    // 执行单个玩家会话的权威物理步进并检查皮肤与护甲变更
    private void stepSession(UUID uuid, Session session, PlayerTickInput input, DirtyShoeConfig config) {
        long contactsBefore = session.soil.contacts();
        double dustBefore = session.soil.dustBudget();
        double stain0Before = session.soil.stainBudget(SoilState.Const.CHANNEL_LOW);
        double stain1Before = session.soil.stainBudget(SoilState.Const.CHANNEL_HIGH);
        double groundFactor = input.groundFactor();
        boolean moving;
        boolean needContext;
        UUID previousSamplingId = samplingId;
        Session previousSamplingSession = samplingSession;
        LegKinematics.BlockLookup previousLookup = samplingLookup;
        SkinMask mask = bridge.usesSkinMaskParts() ? session.lastSkinMask : null;
        LegKinematics.Pose pose;
        MediumContact contact;
        ModifierContext modifierContext;
        PlayerSimulation.RuntimeModifiers modifiers;

        session.hasBoots = input.hasBoots();
        session.hasLeggings = input.hasLeggings();
        refreshArmorBindings(uuid, session, input.hasBoots(), input.hasLeggings());
        if (!isStepActive(uuid, session)) return;
        if ((input.checkFluid() || input.checkSnow()) && input.mediumLookup() != null) {
            moving = session.simulation.isMovingTo(input.x(), input.y(), input.z());
            pose = new LegKinematics.Pose(
                input.x(), input.y(), input.z(),
                input.bodyRot(), input.xRot(), input.walkPos(), input.walkSpeed(),
                input.crouching(), input.swimming(), input.inWater(), input.swimAmount(), input.scale(), input.visuallySwimming()
            );
            samplingId = uuid;
            samplingSession = session;
            samplingLookup = input.mediumLookup();
            try {
                contact = session.sampler.sample(pose, moving, input.checkSnow(), input.checkFluid(), guardedLookup);
            } finally {
                // 恢复外层采样上下文，避免重入覆盖查询对象
                samplingLookup = previousLookup;
                samplingId = previousSamplingId;
                samplingSession = previousSamplingSession;
            }
            if (!isStepActive(uuid, session)) return;
        } else {
            contact = MediumContact.Const.EMPTY;
        }
        needContext = api.hasGroundRules() || api.hasModifiersFor(session.sessionId);
        modifierContext = needContext ? api.buildModifierContext(uuid, input) : null;
        if (api.hasGroundRules()) {
            groundFactor = api.evaluateGroundFactor(uuid, session, modifierContext, groundFactor);
            if (!isStepActive(uuid, session)) return;
        }
        modifiers = api.buildRuntimeModifiers(uuid, session, input, modifierContext);
        if (!isStepActive(uuid, session)) return;
        session.simulation.step(new PlayerSimulation.StepInput(
            input.x(), input.y(), input.z(),
            input.onGround(), input.jumping(), input.sprinting(), input.swimming(),
            input.spectator(), input.canMove(), mask == null ? input.leftOuter() : mask.leftOuter,
            mask == null ? input.rightOuter() : mask.rightOuter,
            groundFactor, input.rain(), input.dimensionWet(), input.dimensionDry(), input.rainSettings(), input.actions(),
            config.dirtRateMultiplier, contact, input.onFire(), modifiers
        ));
        if (!isStepActive(uuid, session)) return;
        markSkinChanges(uuid, session);
        if (contactsBefore != session.soil.contacts()
                || dustBefore != session.soil.dustBudget()
                || stain0Before != session.soil.stainBudget(SoilState.Const.CHANNEL_LOW)
                || stain1Before != session.soil.stainBudget(SoilState.Const.CHANNEL_HIGH)) {
            dirtyPlayers.add(uuid);
        }
        syncArmorSlot(uuid, session, Slot.BOOTS, input.hasBoots());
        syncArmorSlot(uuid, session, Slot.LEGGINGS, input.hasLeggings());
        if (api.hasStateListeners()) api.notifyStateChangeIfChanged(uuid, session, StateChange.Cause.PHYSICS, false);
    }

    // 皮肤污渍确有变更才登记玩家存档，护甲独立保存
    private void markSkinChanges(UUID uuid, Session session) {
        if (session.soil.inner.version == session.lastInnerVersion && session.soil.outer.version == session.lastOuterVersion) return;
        session.lastInnerVersion = session.soil.inner.version;
        session.lastOuterVersion = session.soil.outer.version;
        session.visualDirty = true;
        dirtyPlayers.add(uuid);
    }

    // 缺少物理输入快照时仅推进手动效果倒计时
    private static void tickManualEffectsOnly(Session session) {
        if (session.climate.wetCommand.remaining <= 0.0 && session.climate.dryCommand.remaining <= 0.0) return;
        session.climate.wetCommand.tick(Const.TICK_SECONDS);
        session.climate.dryCommand.tick(Const.TICK_SECONDS);
        session.climate.refresh();
    }

    // 同步当前穿戴护甲的槽位 ID 与脏污层绑定
    private void refreshArmorBindings(UUID uuid, Session session, boolean hasBoots, boolean hasLeggings) {
        boolean changed = false;
        String[] ids;
        String boots;
        String leggings;

        if (!current(uuid, session)) return;
        ids = bridge.getEquippedArmorIds(uuid);
        if (!current(uuid, session)) return;
        boots = ids != null && ids.length > Slot.BOOTS ? DirtyShoeCodec.normalizeArmorId(ids[Slot.BOOTS]) : null;
        leggings = ids != null && ids.length > Slot.LEGGINGS ? DirtyShoeCodec.normalizeArmorId(ids[Slot.LEGGINGS]) : null;
        if (!Objects.equals(boots, session.bootsId)
                || (boots == null && hasBoots != (session.soil.boots != null))
                || (boots != null && session.soil.boots == null && !isArmorUnavailable(boots))) {
            if (!Objects.equals(boots, session.bootsId)) invalidateIdleArmor(boots);
            session.bootsId = boots;
            session.soil.boots = bindArmorLayer(boots, hasBoots, session.bootsTempLayer, true);
            session.lastBootsVersion = session.soil.boots == null ? -1L : session.soil.boots.version;
            changed = true;
        } else if (boots != null && session.soil.boots != null) {
            storage.touchArmor(boots);
        }
        if (!Objects.equals(leggings, session.leggingsId)
                || (leggings == null && hasLeggings != (session.soil.leggings != null))
                || (leggings != null && session.soil.leggings == null && !isArmorUnavailable(leggings))) {
            if (!Objects.equals(leggings, session.leggingsId)) invalidateIdleArmor(leggings);
            session.leggingsId = leggings;
            session.soil.leggings = bindArmorLayer(leggings, hasLeggings, session.leggingsTempLayer, false);
            session.lastLeggingsVersion = session.soil.leggings == null ? -1L : session.soil.leggings.version;
            changed = true;
        } else if (leggings != null && session.soil.leggings != null) {
            storage.touchArmor(leggings);
        }
        if (changed) session.visualDirty = true;
    }

    // 超时按读取失败处理，绝不当作不存在的装备
    private void expireArmorLoads() {
        if (!emptyArmor.isEmpty()) emptyArmor.values().removeIf(deadline -> ticks - deadline >= 0);
        if (pendingArmor.isEmpty()) return;
        for (var entry : List.copyOf(pendingArmor.entrySet())) {
            if (ticks - entry.getValue().deadline() >= 0) {
                finishArmorLoad(entry.getKey(), entry.getValue(), null, new TimeoutException("Armor load"));
            }
        }
    }

    // 按访问顺序淘汰已落盘且没有会话绑定的护甲
    private void trimArmorCache() {
        Set<String> pinned;
        Iterator<String> ids;
        String id;

        if (!storage.supportsLazyArmorLoad() || armorSoil.size() <= Const.ARMOR_CACHE_LIMIT) return;
        pinned = new HashSet<>(dirtyArmor.keySet());
        for (Session session : sessions.values()) {
            pinned.add(session.bootsId);
            pinned.add(session.leggingsId);
        }
        ids = armorSoil.keySet().iterator();
        while (armorSoil.size() > Const.ARMOR_CACHE_LIMIT && ids.hasNext()) {
            id = ids.next();
            if (pinned.contains(id)) continue;
            ids.remove();
            storage.forgetArmor(id);
        }
    }

    // 每次修改独立编号，写入期间的再次修改仍需保留
    private void markArmorDirty(UUID uuid, String id, SoilLayer layer) {
        emptyArmor.remove(id);
        if (storage.supportsLazyArmorLoad()) dirtyArmor.put(id, ++armorRevision);
        removeEvicted(storage.markArmorDirty(uuid, id, layer));
    }

    // 懒加载缓存只允许一个在途批次，避免空批次提前解除保护
    private void saveArmorAsync() {
        long revision = armorRevision;
        Map<String, Long> batch;

        if (!storage.supportsLazyArmorLoad()) {
            storage.saveDirtyArmorAsync();
            return;
        }
        if (armorSaving) return;
        armorSaving = true;
        batch = Map.copyOf(dirtyArmor);
        try {
            storage.saveDirtyArmorAsync().whenComplete((ok, error) -> completedLoads.add(() -> {
                armorSaving = false;
                // 仅解除本批成功且修订号未变的护甲，期间新增的修改立即续写
                if (error == null && Boolean.TRUE.equals(ok)) batch.forEach(dirtyArmor::remove);
                if (armorRevision != revision) saveArmorAsync();
            }));
        } catch (RuntimeException ex) {
            armorSaving = false;
            bridge.logWarn("Cannot queue armor save", ex);
        }
    }

    // 查询失败时保持槽位冻结，只有明确缺失才允许清理物品标识
    private void finishArmorLoad(String id, ArmorRequest request, SoilLayer layer, Throwable error) {
        if (pendingArmor.get(id) != request) return;
        pendingArmor.remove(id);
        if (error != null) {
            // 按主线程时钟计算下次允许查询的时刻
            failedArmor.put(id, ticks + Const.ARMOR_RETRY_TICKS);
            bridge.logWarn("Cannot load armor " + id, error);
            return;
        }
        emptyArmor.remove(id);
        if (layer == null) {
            // 按写入时间依次过期，命中不会延长有效期
            emptyArmor.put(id, ticks + Const.EMPTY_ARMOR_TICKS);
            if (emptyArmor.size() > Const.EMPTY_ARMOR_LIMIT) emptyArmor.remove(emptyArmor.keySet().iterator().next());
        } else {
            armorSoil.put(id, DirtyShoeCodec.PlayerPersistenceData.sanitizeLayer(layer));
        }
        for (var entry : List.copyOf(sessions.entrySet())) {
            if (api.isClosed()) return;
            if (sessions.get(entry.getKey()) != entry.getValue()) continue;
            rebindLoadedArmor(entry.getKey(), entry.getValue(), id);
        }
    }

    // 只重新绑定仍佩戴该物品的会话
    private void rebindLoadedArmor(UUID uuid, Session session, String id) {
        if (!writable(uuid) || !bridge.isRealPlayer(uuid) || (!id.equals(session.bootsId) && !id.equals(session.leggingsId))) return;
        api.syncStateBaseline();
        if (!refreshCommandArmor(uuid, session)) return;
        session.visualDirty = true;
        // 护甲加载完成后将刷新时刻移出节流窗口
        session.lastVisualTick = ticks - Const.VISUAL_INTERVAL_TICKS;
        if (api.hasStateListeners()) api.notifyStateChangeIfChanged(uuid, session, StateChange.Cause.ARMOR, false);
    }

    // 根据护甲标签与穿戴状态绑定权威层或干净临时层
    private SoilLayer bindArmorLayer(String id, boolean hasArmor, SoilLayer tempLayer, boolean boots) {
        ArmorRequest request;
        SoilLayer existing;

        if (id != null) {
            // 分片无法可靠加载时冻结该槽，不能把未知护甲当成干净临时层清除标签
            if (isArmorUnavailable(id)) return null;
            if (storage.supportsLazyArmorLoad() && !armorSoil.containsKey(id) && !emptyArmor.containsKey(id)) {
                // 请求身份独立于截止时刻，防止迟到的空结果清除新装备
                request = new ArmorRequest(ticks + Const.LOAD_TIMEOUT_TICKS);
                pendingArmor.put(id, request);
                try {
                    storage.loadArmorAsync(id).whenComplete((layer, error) ->
                        completedLoads.add(() -> finishArmorLoad(id, request, layer, error)));
                } catch (RuntimeException ex) {
                    finishArmorLoad(id, request, null, ex);
                }
                return null;
            }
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
        long lastVersion;
        boolean isBoots = slot == Slot.BOOTS;
        String currentId = isBoots ? session.bootsId : session.leggingsId;
        String assigned;
        SoilLayer temp = isBoots ? session.bootsTempLayer : session.leggingsTempLayer;
        SoilLayer active = isBoots ? session.soil.boots : session.soil.leggings;
        SoilLayer stored;

        lastVersion = isBoots ? session.lastBootsVersion : session.lastLeggingsVersion;

        if (!writable(uuid) || active == null || (currentId != null && isArmorUnavailable(currentId))) return;
        if (currentId == null) {
            if (!hasArmor || active.isEmpty()) return;
            // 仅在首次产生污渍时才懒分配并写入护甲 UUID 标签
            assigned = DirtyShoeCodec.normalizeArmorId(bridge.assignArmorId(uuid, slot));
            if (assigned == null || isArmorUnavailable(assigned)) return;
            stored = DirtyShoeCodec.copyLayer(active);
            SkinMask.applyStandardArmorMask(stored, isBoots);
            armorSoil.put(assigned, stored);
            markArmorDirty(uuid, assigned, stored);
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
            session.visualDirty = true;
            return;
        }
        if (active.isEmpty()) {
            // 护甲彻底洗净后立即清除物品标签并移除存储记录
            if (!bridge.clearArmorId(uuid, slot)) return;
            armorSoil.remove(currentId);
            emptyArmor.remove(currentId);
            markArmorDirty(uuid, currentId, null);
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
            session.visualDirty = true;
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
            markArmorDirty(uuid, currentId, active);
            setArmorVersion(session, isBoots, active.version);
            armorChanged(currentId);
            session.visualDirty = true;
        }
    }

    // 记录护甲层最新已同步版本号
    private static void setArmorVersion(Session session, boolean isBoots, long layerVersion) {
        if (isBoots) session.lastBootsVersion = layerVersion;
        else session.lastLeggingsVersion = layerVersion;
    }

    // 同步移除存储层因 LRU 容量上限淘汰的护甲条目
    private void removeEvicted(List<String> evicted) {
        for (String id : evicted) {
            armorSoil.remove(id);
            storage.forgetArmor(id);
            emptyArmor.remove(id);
            dirtyArmor.remove(id);
            pendingArmor.remove(id);
        }
    }

    // 通知所有穿戴同一护甲 ID 的会话合并下次视觉更新
    private void armorChanged(String id) {
        Session other;

        for (var entry : sessions.entrySet()) {
            other = entry.getValue();
            if ((id.equals(other.bootsId) || id.equals(other.leggingsId)) && writable(entry.getKey())) other.visualDirty = true;
        }
    }

    // 等级与手动命令立即同步，活动倒计时及连续倍率按间隔更新，失败时保留上次成功记录
    boolean maybeSendSelfState(UUID uuid, Session session, boolean force) {
        int wetLevel = session.climate.effectiveWetLevel();
        int dryLevel = session.climate.effectiveDryLevel();
        int wetManual = session.climate.wetCommand.level;
        int dryManual = session.climate.dryCommand.level;
        double ground = session.simulation.ground;
        double multiplier = session.simulation.currentMultiplier;
        double dirtRate = bridge.getConfig().dirtRateMultiplier;
        double scopedWet = session.climate.scopedWet();
        double scopedDry = session.climate.scopedDry();
        double wetRemaining = session.climate.remaining(true);
        double dryRemaining = session.climate.remaining(false);
        boolean wetPermanent = wetRemaining < 0.0;
        boolean dryPermanent = dryRemaining < 0.0;
        boolean showHudEffects = bridge.getConfig().showHudEffects;
        boolean discreteChanged;
        boolean periodic;
        Climate.Snapshot snapshot;

        discreteChanged = session.climate.sourceChanged(session.sentClimate)
            || wetLevel != session.lastWetLevel
            || showHudEffects != session.lastShowHudEffects
            || dryLevel != session.lastDryLevel
            || wetManual != session.lastWetManual
            || dryManual != session.lastDryManual
            || wetPermanent != session.lastWetPermanent
            || dryPermanent != session.lastDryPermanent
            || Double.compare(dirtRate, session.lastDirtRate) != 0
            || Double.compare(scopedWet, session.lastScopedWet) != 0
            || Double.compare(scopedDry, session.lastScopedDry) != 0;
        // 权威客户端不自行扣减时钟，环境遮盖下的有限手动效果也需同步剩余量
        periodic = wetRemaining > 0.0 || dryRemaining > 0.0 || session.climate.heatChanged(session.sentClimate)
            || session.climate.wetCommand.remaining > 0.0 || session.climate.dryCommand.remaining > 0.0
            || Double.compare(ground, session.lastGround) != 0
            || Double.compare(multiplier, session.lastMultiplier) != 0;
        // 连续变化按上次成功发送时间节流，离散变化立即下发
        if (!force && !discreteChanged
                && (!periodic || ticks - session.lastSelfStateTick < Const.SELF_STATE_INTERVAL_TICKS)) return true;
        snapshot = session.climate.snapshot();
        if (!send(uuid, new DirtyShoeProtocol.SelfState(snapshot, ground, multiplier, dirtRate, showHudEffects, scopedWet, scopedDry))) {
            return false;
        }
        session.sentClimate = snapshot;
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
        session.lastShowHudEffects = showHudEffects;
        session.lastScopedWet = scopedWet;
        session.lastScopedDry = scopedDry;
        return true;
    }

    // 追踪和距离回退共用维度与存活检查，只有无事件来源时才比较坐标
    private static boolean visible(Session viewer, Session target, UUID id, Set<UUID> targets) {
        double dx;
        double dy;
        double dz;
        double[] a = viewer.position;
        double[] b;

        if (target == null || target.loading || target == viewer || target.dead || viewer.dimension == null
                || !viewer.dimension.equals(target.dimension)) return false;
        if (targets != null) return targets.contains(id);
        b = target.position;
        if (a == null || b == null || a.length < 3 || b.length < 3) return false;
        // 比较三维坐标距离平方以避免开方开销
        dx = a[0] - b[0];
        dy = a[1] - b[1];
        dz = a[2] - b[2];
        return dx * dx + dy * dy + dz * dz <= Const.VISUAL_RANGE_SQ;
    }

    // 按最终量化字节去重，同一份视觉快照供自身与所有观察者复用
    private void refreshVisual(UUID uuid, Session session) throws IOException {
        byte[] bytes = DirtyShoeProtocol.encode(new DirtyShoeProtocol.RemoteVisual(
            uuid,
            session.soil.armorCheck,
            session.soil.inner,
            session.soil.outer,
            session.bootsId,
            session.soil.boots,
            session.leggingsId,
            session.soil.leggings,
            session.climate.wetParticleLevel()
        ));

        session.lastVisualTick = ticks;
        session.visualDirty = false;
        if (Arrays.equals(bytes, session.cachedVisualBytes)) return;
        session.cachedVisualBytes = bytes;
        session.revision = ++version;
    }

    // 首次追踪直接发送最新内容，连续物理变化按目标合并，失败时不推进观察者修订号
    private boolean sendVisualTo(UUID viewer, Session viewerSession, UUID target, Session targetSession) {
        long sent;
        boolean self = viewer.equals(target);

        sent = self ? viewerSession.selfSentRevision : viewerSession.seen.getOrDefault(target, -1L);

        if (!writable(viewer) || !writable(target)) return false;
        // 首次可见立即编码，后续更新按目标的刷新间隔合并
        if (targetSession.visualDirty && (sent < 0 || ticks - targetSession.lastVisualTick >= Const.VISUAL_INTERVAL_TICKS)) {
            try {
                refreshVisual(target, targetSession);
            } catch (IOException ex) {
                bridge.logWarn("Cannot encode RemoteVisual for " + target, ex);
                return false;
            }
        }
        if (sent == targetSession.revision) return true;
        if (!sendRaw(viewer, targetSession.cachedVisualBytes)) return false;
        if (self) viewerSession.selfSentRevision = targetSession.revision;
        else viewerSession.seen.put(target, targetSession.revision);
        return true;
    }

    // 水花档位改变时绕过常规视觉节流
    void updateParticles(Session session) {
        int level = session.climate.wetParticleLevel();

        if (level == session.lastWetParticleLevel) return;
        session.lastWetParticleLevel = level;
        session.visualDirty = true;
        // 水花换档后将刷新时刻移出节流窗口
        session.lastVisualTick = ticks - Const.VISUAL_INTERVAL_TICKS;
    }

    // 服务端配置与玩家覆写共同决定护甲检测并立即放行视觉同步
    boolean syncArmorCheck(Session session) {
        boolean effective = SoilState.ArmorOverride.resolve(session.soil.armorOverride, bridge.getConfig().armorCheck);

        if (session.soil.armorCheck == effective) return false;
        api.syncStateBaseline();
        session.simulation.setArmorCheck(effective);
        session.visualDirty = true;
        // 将生效值变更的同步时钟移出节流窗口
        session.lastVisualTick = ticks - Const.VISUAL_INTERVAL_TICKS;
        return true;
    }

    // 命令修改须立即可见，不等待下一次物理变化的合并窗口
    void publishCommandVisual(Session session) {
        if (!session.visualDirty) return;
        // 将上次刷新时间移出节流窗口，仅对本次操作的目标放行
        session.lastVisualTick = ticks - Const.VISUAL_INTERVAL_TICKS;
        if (!batchingVisuals) reconcileVisuals();
    }

    // 统一对账自身与有追踪关系的目标，未接入事件的观察者独立按距离回退
    private void reconcileVisuals() {
        boolean events = bridge.usesTrackingEvents();
        UUID viewer;
        UUID target;
        Session viewerSession;
        Session targetSession;
        Set<UUID> targets;
        Iterator<UUID> seen;

        for (var entry : sessions.entrySet()) {
            if (!writable(entry.getKey())) continue;
            entry.getValue().dimension = bridge.getDimensionKey(entry.getKey());
            if (!events) entry.getValue().position = bridge.getPlayerPos(entry.getKey());
        }
        for (var entry : sessions.entrySet()) {
            viewerSession = entry.getValue();
            if (!viewerSession.authenticated || !writable(entry.getKey())) continue;
            viewer = entry.getKey();
            if (!viewerSession.dead) sendVisualTo(viewer, viewerSession, viewer, viewerSession);
            targets = tracked.get(viewer);
            if (events && targets == null) targets = Set.of();
            seen = viewerSession.seen.keySet().iterator();
            while (seen.hasNext()) {
                target = seen.next();
                if (!visible(viewerSession, sessions.get(target), target, targets)
                        && send(viewer, new DirtyShoeProtocol.RemoteClear(target))) seen.remove();
            }
            for (UUID id : targets != null ? targets : sessions.keySet()) {
                targetSession = sessions.get(id);
                if (visible(viewerSession, targetSession, id, targets)) {
                    sendVisualTo(viewer, viewerSession, id, targetSession);
                }
            }
        }
    }

    // 分派已去除根命令的参数，空玩家标识仅供控制台使用
    public boolean command(UUID uuid, String... args) {
        CommandInput.Effect effect;

        if (api.isClosed()) return false;
        if (args.length == 1 && "reload".equals(args[0])) return commandReload(uuid);
        if (uuid == null) {
            bridge.logInfo(DirtyMessages.playerOnly(translator(null)));
            return false;
        }
        if (args.length == 0 || args.length == 1 && "help".equals(args[0])) return commandHelp(uuid);
        if (args.length == 1 && "current".equals(args[0])) return commandCurrent(uuid);
        if (args.length >= 3 && "set".equals(args[0])) {
            if ("effect".equals(args[1])) {
                effect = CommandInput.parseEffect(args);
                if (effect != null) return commandEffect(uuid, effect.wet(), effect.level(), effect.seconds(), effect.hideParticles());
            } else if (args.length == 3) {
                switch (args[1]) {
                    case "armorcheck" -> {
                        if ("enable".equals(args[2])) return commandArmorCheck(uuid, true);
                        if ("disable".equals(args[2])) return commandArmorCheck(uuid, false);
                        if ("default".equals(args[2])) return commandArmorCheck(uuid, SoilState.ArmorOverride.FOLLOW);
                    }
                    case "coverage" -> {
                        return commandSetCoverage(uuid, CommandInput.parsePercent(args[2]).orElse(Double.NaN));
                    }
                    case "concentration" -> {
                        return commandSetConcentration(uuid, CommandInput.parsePercent(args[2]).orElse(Double.NaN));
                    }
                }
            }
        }
        bridge.sendChatMessage(uuid, DirtyMessages.invalidSyntax(translator(uuid)));
        return false;
    }

    // 权限校验后重载，控制台始终按服务器语言反馈
    public boolean commandReload(UUID uuid) {
        return commandReload(uuid, message -> {
            if (uuid == null) bridge.logInfo(message);
            else bridge.sendChatMessage(uuid, message);
        });
    }

    // 重载反馈交给实际执行来源并主动刷新在线玩家命令树
    public boolean commandReload(UUID uuid, Consumer<String> reply) {
        boolean denied;
        boolean success;
        String message;

        if (api.isClosed()) return false;
        denied = uuid != null && (!writable(uuid) || !hasPermission(uuid, DirtyPermission.RELOAD));
        if (api.isClosed()) return false;
        if (denied) {
            reply.accept(DirtyMessages.denied(translator(uuid)));
            return false;
        }
        try {
            success = bridge.reloadConfig();
        } catch (RuntimeException ex) {
            bridge.logWarn("DirtyShoe reload failed", ex);
            success = false;
        }
        if (success) {
            if (api.isClosed()) return false;
            api.syncStateBaseline();
            for (var entry : List.copyOf(sessions.entrySet())) {
                if (sessions.get(entry.getKey()) != entry.getValue()) continue;
                if (!entry.getValue().loading) refreshPermissions(entry.getKey(), entry.getValue(), true);
                if (api.isClosed()) return false;
                if (sessions.get(entry.getKey()) != entry.getValue() || !writable(entry.getKey())) continue;
                syncArmorCheck(entry.getValue());
                if (entry.getValue().authenticated && !entry.getValue().protocolMismatch) {
                    maybeSendFeaturePolicy(entry.getKey(), entry.getValue());
                    if (api.isClosed()) return false;
                    if (current(entry.getKey(), entry.getValue())) maybeSendSelfState(entry.getKey(), entry.getValue(), true);
                }
            }
            if (api.isClosed()) return false;
            reconcileVisuals();
            if (api.hasStateListeners()) {
                for (var entry : List.copyOf(sessions.entrySet())) {
                    if (api.isClosed()) return false;
                    if (sessions.get(entry.getKey()) != entry.getValue()) continue;
                    if (writable(entry.getKey())) {
                        api.notifyStateChangeIfChanged(entry.getKey(), entry.getValue(), StateChange.Cause.CONFIG, false);
                    }
                }
            }
        }
        if (api.isClosed()) return false;
        message = success ? DirtyMessages.reloaded(translator(uuid)) : DirtyMessages.reloadFailed(translator(uuid));
        reply.accept(message);
        return success;
    }

    // 处理指令帮助请求
    public boolean commandHelp(UUID uuid) {
        boolean allowedHelp;
        boolean canSet;
        boolean showBlood;
        Session session = sessions.get(uuid);
        DirtyMessages.Translator tr;
        List<String> lines;

        if (api.isClosed()) return false;
        tr = translator(uuid);
        if (session == null) {
            bridge.sendChatMessage(uuid, DirtyMessages.notInWorld(tr));
            return false;
        }
        allowedHelp = hasPermission(uuid, DirtyPermission.HELP);
        if (api.isClosed() || sessions.get(uuid) != session) return false;
        if (!allowedHelp) {
            bridge.sendChatMessage(uuid, DirtyMessages.denied(tr));
            return false;
        }
        // 复用单次设置权限查询，避免血渍菜单判定与帮助过滤重复查权
        canSet = hasPermission(uuid, DirtyPermission.SET);
        if (api.isClosed() || sessions.get(uuid) != session) return false;
        // 仅向已完成认证并已成功下发授权策略的客户端展示血渍指令帮助
        showBlood = session.authenticated
            && !session.loading
            && !session.protocolMismatch
            && writable(uuid)
            && session.featurePolicySent
            // 客户端声明和已下发策略都必须包含血渍指令位
            && (session.clientFeatures & DirtyShoeProtocol.Feature.BLOOD_COMMANDS) != 0
            && (session.sentAllowedFeatures & DirtyShoeProtocol.Feature.BLOOD_COMMANDS) != 0
            && canSet;
        lines = DirtyMessages.help(tr, true,
            permission -> permission == DirtyPermission.SET ? canSet : hasPermission(uuid, permission), showBlood);
        if (api.isClosed() || sessions.get(uuid) != session) return false;
        for (String line : lines) {
            if (api.isClosed()) return false;
            bridge.sendChatMessage(uuid, line);
        }
        return true;
    }

    // 处理 /dirtyshoe current 输出当前综合倍率、护甲开关、图层数据与手动效果
    public boolean commandCurrent(UUID uuid) {
        boolean allowedCurrent;
        Session session = sessions.get(uuid);
        DirtyMessages.Translator tr;

        if (api.isClosed()) return false;
        tr = translator(uuid);
        if (session == null || session.loading) {
            bridge.sendChatMessage(uuid, session == null ? DirtyMessages.notInWorld(tr) : DirtyMessages.waitSync(tr));
            return false;
        }
        allowedCurrent = hasPermission(uuid, DirtyPermission.CURRENT);
        if (api.isClosed() || sessions.get(uuid) != session) return false;
        if (!allowedCurrent) {
            bridge.sendChatMessage(uuid, DirtyMessages.denied(tr));
            return false;
        }
        if (writable(uuid) && syncArmorCheck(session)) publishCommandVisual(session);
        if (api.isClosed() || sessions.get(uuid) != session) return false;
        for (String line : DirtyMessages.current(tr, session.soil, session.climate,
                session.simulation.ground, session.simulation.currentMultiplier)) {
            if (api.isClosed()) return false;
            bridge.sendChatMessage(uuid, line);
        }
        return true;
    }

    // 兼容单目标布尔指令入口
    public boolean commandArmorCheck(UUID uuid, boolean enabled) {
        return commandArmorCheck(uuid, enabled ? SoilState.ArmorOverride.ENABLE : SoilState.ArmorOverride.DISABLE);
    }

    // 保留玩家自身三态覆写入口
    public boolean commandArmorCheck(UUID uuid, int override) {
        return commandArmorCheck(uuid, List.of(uuid), override, message -> bridge.sendChatMessage(uuid, message));
    }

    // 在任何目标变更前统一裁决整组授权，再独立检查目标就绪状态
    private boolean applyTargets(UUID executor, Collection<UUID> targets, DirtyPermission base, DirtyPermission others,
                                 Consumer<String> reply, BiFunction<UUID, Session, String> operation) {
        int applied = 0;
        int unavailable = 0;
        int unstained = 0;
        boolean denied;
        boolean self;
        boolean visualsChanged = false;
        String result = null;
        String failure = null;
        Session session;
        LinkedHashSet<UUID> unique;
        DirtyMessages.Translator tr;

        if (api.isClosed()) return false;
        tr = translator(executor);
        unique = new LinkedHashSet<>(targets);

        if (unique.isEmpty()) {
            reply.accept(tr.tr("dirtyshoe.command.no_targets"));
            return false;
        }
        self = unique.size() == 1 && unique.contains(executor);
        denied = executor != null && (unique.contains(executor) && !hasPermission(executor, base)
                || unique.stream().anyMatch(target -> !target.equals(executor)) && !hasPermission(executor, others));
        if (api.isClosed()) return false;
        if (denied) {
            reply.accept(DirtyMessages.denied(tr));
            return false;
        }
        batchingVisuals = true;
        try {
            for (UUID target : unique) {
                if (api.isClosed()) return false;
                session = sessions.get(target);
                if (session == null || session.loading || session.dead || !bridge.isRealPlayer(target) || !writable(target)) {
                    unavailable++;
                    failure = session != null && session.loading ? DirtyMessages.waitSync(tr) : DirtyMessages.notInWorld(tr);
                    continue;
                }
                if (api.isClosed()) return false;
                result = operation.apply(target, session);
                if (api.isClosed()) return false;
                if (!current(target, session) || session.dead) {
                    unavailable++;
                    failure = DirtyMessages.notInWorld(tr);
                    continue;
                }
                if (result == null) {
                    unstained++;
                    failure = DirtyMessages.noStain(tr);
                    continue;
                }
                // 汇总各目标的视觉变化以便批量同步
                visualsChanged |= session.visualDirty;
                applied++;
            }
        } finally {
            batchingVisuals = false;
        }
        if (api.isClosed()) return false;
        if (visualsChanged) reconcileVisuals();
        if (api.isClosed()) return false;
        if (unique.size() == 1) {
            result = applied > 0 ? result : failure;
            reply.accept(self ? result : tr.tr("dirtyshoe.command.target_result", bridge.getPlayerName(unique.iterator().next()), result));
        } else {
            reply.accept(tr.tr(applied > 0 ? "dirtyshoe.command.targets_result" : "dirtyshoe.command.targets_failed",
                applied, unavailable, unstained));
        }
        return applied > 0;
    }

    // 设置目标集合的护甲检测覆写并立即同步视觉与存档
    public boolean commandArmorCheck(UUID executor, Collection<UUID> targets, int override, Consumer<String> reply) {
        DirtyMessages.Translator tr;

        if (api.isClosed()) return false;
        tr = translator(executor);

        if (!SoilState.ArmorOverride.valid(override)) {
            reply.accept(DirtyMessages.invalidSyntax(tr));
            return false;
        }
        return applyTargets(executor, targets, DirtyPermission.ARMOR_CHECK, DirtyPermission.ARMOR_CHECK_OTHERS, reply, (target, session) -> {
            applyArmorOverride(target, session, override, StateChange.Cause.COMMAND);
            return override == SoilState.ArmorOverride.FOLLOW
                ? tr.tr("dirtyshoe.command.armor_default", tr.tr(session.soil.armorCheck ? "dirtyshoe.status.enabled" : "dirtyshoe.status.disabled"))
                : DirtyMessages.armorChanged(tr, session.soil.armorCheck);
        });
    }

    // 共享护甲检测覆写逻辑供指令与公开 API 复用
    boolean applyArmorOverride(UUID target, Session session, int override, int cause) {
        if (session.soil.armorOverride == override) return false;
        api.syncStateBaseline();
        session.soil.armorOverride = override;
        dirtyPlayers.add(target);
        syncArmorCheck(session);
        session.visualDirty = true;
        publishCommandVisual(session);
        if (session.authenticated && !session.protocolMismatch) maybeSendSelfState(target, session, true);
        if (api.hasStateListeners()) api.notifyStateChangeIfChanged(target, session, cause, false);
        return true;
    }

    // 保留玩家自身覆盖率入口
    public boolean commandSetCoverage(UUID uuid, double ratio) {
        return commandSetCoverage(uuid, List.of(uuid), ratio, message -> bridge.sendChatMessage(uuid, message));
    }

    // 为目标集合设置覆盖率
    public boolean commandSetCoverage(UUID executor, Collection<UUID> targets, double ratio, Consumer<String> reply) {
        DirtyMessages.Translator tr;

        if (api.isClosed()) return false;
        tr = translator(executor);

        if (!CommandInput.validRatio(ratio)) {
            reply.accept(DirtyMessages.invalidPercent(tr));
            return false;
        }
        return applyTargets(executor, targets, DirtyPermission.SET, DirtyPermission.SET_OTHERS, reply, (target, session) -> {
            if (!prepareSoilChange(target, session)) return null;
            applySetCoverage(target, session, ratio, StateChange.Cause.COMMAND);
            return DirtyMessages.setCoverage(tr, ratio);
        });
    }

    // 共享覆盖率修改逻辑供指令与公开 API 复用，返回是否产生实际图层变化
    boolean applySetCoverage(UUID target, Session session, double ratio, int cause) {
        long innerBefore;
        long outerBefore;
        long bootsBefore;
        long leggingsBefore;
        boolean changed;

        innerBefore = session.soil.inner.version;
        outerBefore = session.soil.outer.version;
        bootsBefore = session.soil.boots == null ? -1L : session.soil.boots.version;
        leggingsBefore = session.soil.leggings == null ? -1L : session.soil.leggings.version;
        session.soil.setCoverage(ratio);
        changed = innerBefore != session.soil.inner.version
            || outerBefore != session.soil.outer.version
            || bootsBefore != (session.soil.boots == null ? -1L : session.soil.boots.version)
            || leggingsBefore != (session.soil.leggings == null ? -1L : session.soil.leggings.version);
        if (!changed) return false;
        finishSoilCommand(target, session);
        if (api.hasStateListeners()) api.notifyStateChangeIfChanged(target, session, cause, false);
        return true;
    }

    // 平台回调后核对目标仍指向同一会话且具备有效写入租约
    private boolean current(UUID uuid, Session session) {
        return sessions.get(uuid) == session && writable(uuid);
    }

    // 同步状态基线与最新装备绑定，并确认会话未关闭、未替换且未死亡
    boolean prepareSoilChange(UUID uuid, Session session) {
        api.syncStateBaseline();
        return refreshCommandArmor(uuid, session) && !session.dead;
    }

    // 指令或公开接口修改污渍前同步最新穿戴槽位与裤腿显隐，全程复核当前会话一致性
    private boolean refreshCommandArmor(UUID uuid, Session session) {
        boolean maskParts;
        PlayerTickInput input;

        if (!current(uuid, session)) return false;
        input = bridge.samplePlayer(uuid);
        if (!current(uuid, session)) return false;
        if (input != null) {
            maskParts = bridge.usesSkinMaskParts();
            if (!current(uuid, session)) return false;
            session.hasBoots = input.hasBoots();
            session.hasLeggings = input.hasLeggings();
            if (!maskParts) {
                session.soil.leftOuter = input.leftOuter();
                session.soil.rightOuter = input.rightOuter();
            }
        }
        refreshArmorBindings(uuid, session, session.hasBoots, session.hasLeggings);
        return current(uuid, session);
    }

    // 指令完成后同步实际发生变化的皮肤与护甲槽位
    void finishSoilCommand(UUID uuid, Session session) {
        syncArmorSlot(uuid, session, Slot.BOOTS, session.hasBoots);
        syncArmorSlot(uuid, session, Slot.LEGGINGS, session.hasLeggings);
        markSkinChanges(uuid, session);
        publishCommandVisual(session);
        if (session.authenticated && !session.protocolMismatch) maybeSendSelfState(uuid, session, true);
    }

    // 保留玩家自身浓度入口
    public boolean commandSetConcentration(UUID uuid, double ratio) {
        return commandSetConcentration(uuid, List.of(uuid), ratio, message -> bridge.sendChatMessage(uuid, message));
    }

    // 独立跳过没有污渍的目标并汇总实际修改数量
    public boolean commandSetConcentration(UUID executor, Collection<UUID> targets, double ratio, Consumer<String> reply) {
        DirtyMessages.Translator tr;

        if (api.isClosed()) return false;
        tr = translator(executor);

        if (!CommandInput.validRatio(ratio)) {
            reply.accept(DirtyMessages.invalidPercent(tr));
            return false;
        }
        return applyTargets(executor, targets, DirtyPermission.SET, DirtyPermission.SET_OTHERS, reply, (target, session) -> {
            if (!prepareSoilChange(target, session)) return null;
            if (applySetConcentration(target, session, ratio, StateChange.Cause.COMMAND) < 0) return null;
            return DirtyMessages.setConcentration(tr, ratio);
        });
    }

    // 共享浓度修改逻辑供指令与公开 API 复用（负值无污渍、零值无变化、正值已修改）
    int applySetConcentration(UUID target, Session session, double ratio, int cause) {
        long innerBefore;
        long outerBefore;
        long bootsBefore;
        long leggingsBefore;
        boolean changed;

        innerBefore = session.soil.inner.version;
        outerBefore = session.soil.outer.version;
        bootsBefore = session.soil.boots == null ? -1L : session.soil.boots.version;
        leggingsBefore = session.soil.leggings == null ? -1L : session.soil.leggings.version;
        if (!session.soil.setConcentration(ratio)) return -1;
        changed = innerBefore != session.soil.inner.version
            || outerBefore != session.soil.outer.version
            || bootsBefore != (session.soil.boots == null ? -1L : session.soil.boots.version)
            || leggingsBefore != (session.soil.leggings == null ? -1L : session.soil.leggings.version);
        if (!changed) return 0;
        finishSoilCommand(target, session);
        if (api.hasStateListeners()) api.notifyStateChangeIfChanged(target, session, cause, false);
        return 1;
    }

    // 保留玩家自身手动效果入口
    public boolean commandEffect(UUID uuid, boolean wet, int level, double seconds, boolean hideParticles) {
        return commandEffect(uuid, List.of(uuid), wet, level, seconds, hideParticles, message -> bridge.sendChatMessage(uuid, message));
    }

    // 校验手动效果后为各目标同步气候与视觉快照
    public boolean commandEffect(UUID executor, Collection<UUID> targets, boolean wet, int level, double seconds,
                                 boolean hideParticles, Consumer<String> reply) {
        int appliedLevel = seconds == 0.0 ? 0 : level;
        double appliedSeconds = appliedLevel == 0 ? 0.0 : seconds;
        DirtyMessages.Translator tr;

        if (api.isClosed()) return false;
        tr = translator(executor);

        if (level < CommandInput.Const.MIN_LEVEL || level > CommandInput.Const.MAX_LEVEL) {
            reply.accept(DirtyMessages.invalidLevel(tr));
            return false;
        }
        if (seconds != 0.0 && !Climate.Manual.validDuration(seconds)) {
            reply.accept(DirtyMessages.invalidDuration(tr));
            return false;
        }
        return applyTargets(executor, targets, DirtyPermission.EFFECT, DirtyPermission.EFFECT_OTHERS, reply, (target, session) -> {
            applyEffect(target, session, wet, appliedLevel, appliedSeconds, hideParticles, StateChange.Cause.COMMAND);
            return DirtyMessages.effectResult(tr, wet, appliedLevel, appliedSeconds);
        });
    }

    // 共享手动气候效果逻辑供指令与公开 API 复用
    boolean applyEffect(UUID target, Session session, boolean wet, int level, double seconds, boolean hideParticles, int cause) {
        int appliedLevel = seconds == 0.0 ? 0 : level;
        double appliedSeconds = appliedLevel == 0 ? 0.0 : seconds;
        boolean appliedHide = appliedLevel > 0 && hideParticles;
        Climate.Manual manual = wet ? session.climate.wetCommand : session.climate.dryCommand;

        if (manual.level == appliedLevel
                && Double.compare(manual.remaining, appliedSeconds) == 0
                && manual.hideParticles == appliedHide) {
            return false;
        }
        api.syncStateBaseline();
        manual.set(appliedLevel, appliedSeconds, appliedHide);
        session.climate.refresh();
        updateParticles(session);
        publishCommandVisual(session);
        dirtyPlayers.add(target);
        if (session.authenticated && !session.protocolMismatch) maybeSendSelfState(target, session, true);
        if (api.hasStateListeners()) api.notifyStateChangeIfChanged(target, session, cause, true);
        return true;
    }

    // 玩家死亡时清空皮肤脏污与气候（保留护甲脏污与护甲开关）并清除他人视野中的旧脏污
    public void onPlayerDeath(UUID uuid) {
        Session session = sessions.get(uuid);

        if (api.isClosed()) return;
        if (session == null || session.dead || !session.loading && !writable(uuid)) return;
        session.abortedStep = true;
        if (session.loading) {
            session.pendingDeath = true;
            session.dead = true;
            return;
        }
        api.syncStateBaseline();
        session.simulation.clearForDeath();
        updateParticles(session);
        session.lastInnerVersion = session.soil.inner.version;
        session.lastOuterVersion = session.soil.outer.version;
        session.dead = true;
        session.visualDirty = true;
        dirtyPlayers.add(uuid);
        api.onSessionDestroyed(session.sessionId);
        reconcileVisuals();
        if (api.hasStateListeners()) api.notifyStateChangeIfChanged(uuid, session, StateChange.Cause.DEATH, false);
    }

    // 玩家死亡重生后取消屏蔽并重新下发自身状态与视野内视觉包
    public void onPlayerRespawn(UUID uuid) {
        Session session = sessions.get(uuid);

        if (api.isClosed()) return;
        if (session == null || !bridge.isRealPlayer(uuid) || !session.loading && !writable(uuid)) return;
        session.abortedStep = true;
        session.dead = false;
        if (session.loading) return;
        api.syncStateBaseline();
        session.simulation.teleport();
        session.visualDirty = true;
        session.selfSentRevision = -1L;
        if (!refreshCommandArmor(uuid, session)) return;
        if (session.authenticated && !session.protocolMismatch) maybeSendSelfState(uuid, session, true);
        reconcileVisuals();
        if (api.hasStateListeners()) api.notifyStateChangeIfChanged(uuid, session, StateChange.Cause.RESPAWN, false);
    }

    // 玩家切换维度时重置位移参考点并立即触发视觉对账
    public void onDimensionChanged(UUID uuid) {
        Session session = sessions.get(uuid);
        String dimension;
        Set<UUID> targets = tracked.get(uuid);

        if (api.isClosed()) return;
        if (!writable(uuid)) return;
        session.abortedStep = true;
        session.simulation.teleport();
        dimension = bridge.getDimensionKey(uuid);
        // 切维度通知可能晚于新世界的开始追踪，只清掉已经确认跨维度的旧关系
        if (targets != null) {
            targets.removeIf(id -> sessions.containsKey(id) && !Objects.equals(dimension, bridge.getDimensionKey(id)));
        }
        for (var entry : tracked.entrySet()) {
            if (entry.getValue().contains(uuid) && sessions.containsKey(entry.getKey())
                    && !Objects.equals(dimension, bridge.getDimensionKey(entry.getKey()))) entry.getValue().remove(uuid);
        }
        reconcileVisuals();
    }

    // 离场只提交本人的最新快照和脏护甲分片，不能阻塞主线程等待其他玩家的写盘队列
    public void onPlayerLeave(UUID uuid) {
        Session session = sessions.remove(uuid);

        earlyHellos.remove(uuid);
        earlyFeatures.remove(uuid);
        tracked.remove(uuid);
        for (Set<UUID> targets : tracked.values()) targets.remove(uuid);
        if (session == null) return;
        api.onSessionDestroyed(session.sessionId);
        session.pendingMask = null;
        for (var entry : sessions.entrySet()) clearVisual(entry.getKey(), entry.getValue(), uuid);
        if (session.loading) {
            // 等待离场写入期间再次离场，仍由该次写入决定是否释放租约
            if (!session.frozen && !pendingPlayers.containsKey(uuid)) storage.releasePlayerLockAsync(uuid);
            return;
        }
        if (!hasLease(uuid, session)) {
            discardSnapshot(uuid);
            removeEvicted(storage.discardPlayerArmor(uuid));
            if (session.readyNotified) notifyUnload(uuid);
            return;
        }
        drainPlayerWrites();
        if (dirtyPlayers.contains(uuid) || climateChanged(session) || pendingPlayers.containsKey(uuid)) {
            submitPlayerSave(uuid, session);
        } else {
            storage.releasePlayerLockAsync(uuid);
        }
        saveArmorAsync();
        if (session.readyNotified) notifyUnload(uuid);
    }

    // 确保同一玩家的全部卸载监听器完成后再执行回调内重入的登录请求
    private void notifyUnload(UUID uuid) {
        unloading.put(uuid, false);
        try {
            api.onPlayerUnload(uuid);
        } finally {
            if (Boolean.TRUE.equals(unloading.remove(uuid))) {
                onPlayerJoin(uuid);
            }
        }
    }

    // 玩家登出入口，委托统一离场流程
    public void onPlayerLogout(UUID uuid) {
        onPlayerLeave(uuid);
    }

    // 仅在保存边界检查气候，忽略无残留时空转的离水时钟与无效果的结算相位
    private static boolean climateChanged(Session session) {
        Climate.Snapshot before = session.savedClimate;
        Climate.Snapshot now = session.climate.snapshot();

        return session.climate.sourceChanged(before)
            || before.wetManualHideParticles() != now.wetManualHideParticles()
            || before.dryManualHideParticles() != now.dryManualHideParticles()
            || before.wetManualLevel() != now.wetManualLevel() || before.dryManualLevel() != now.dryManualLevel()
            || before.wetManualRemaining() != now.wetManualRemaining() || before.dryManualRemaining() != now.dryManualRemaining()
            || before.rainBonus() != now.rainBonus() || before.snowBonus() != now.snowBonus()
            || session.climate.heatChanged(before)
            || before.automaticWet() != now.automaticWet() || before.automaticDry() != now.automaticDry()
            || before.waterAge() != now.waterAge() && Math.min(before.waterAge(), now.waterAge()) < Climate.Const.WATER_DECAY_SECONDS
            || (now.rainBonus() > 0.0 || now.snowBonus() > 0.0 || now.lavaProtection() > 0.0 || now.fireProtection() > 0.0)
                && (before.interval() != now.interval() || before.activity() != now.activity());
    }

    // 过期任务不能清除新快照，也不能把一次旧失败重新塞回待保存集合
    private void drainPlayerWrites() {
        PlayerWrite write;
        Session session;

        while ((write = completedWrites.poll()) != null) {
            if (pendingPlayers.get(write.uuid()) != write.snapshot()) continue;
            if (write.success()) {
                pendingPlayers.remove(write.uuid());
                pendingGenerations.remove(write.uuid());
            }
            else if (storage.ownsPlayerLock(write.uuid())) dirtyPlayers.add(write.uuid());
            else discardSnapshot(write.uuid());
            session = sessions.get(write.uuid());
            if (session != null && session.loading) resumeJoin(write.uuid(), session);
        }
    }

    // 记录静止时的自然气候和有限手动效果变化，未变化的在线会话不重复落盘
    public void saveDirty() {
        drainPlayerWrites();
        for (var entry : sessions.entrySet()) {
            if (entry.getValue().loading) continue;
            if (!dirtyPlayers.contains(entry.getKey()) && climateChanged(entry.getValue())) dirtyPlayers.add(entry.getKey());
        }
        for (UUID uuid : List.copyOf(dirtyPlayers)) submitPlayerSave(uuid, sessions.get(uuid));
        saveArmorAsync();
    }

    // 提交前即在主线程登记最新快照，异步完成回调不直接访问玩家或存储索引
    private void submitPlayerSave(UUID uuid, Session session) {
        DirtyShoeCodec.PlayerPersistenceData snapshot;

        if (session != null && (session.loading || !hasLease(uuid, session))) return;
        snapshot = session != null
            ? DirtyShoeCodec.PlayerPersistenceData.capture(session.soil, session.climate)
            : pendingPlayers.get(uuid);

        dirtyPlayers.remove(uuid);
        if (snapshot == null) return;
        if (!storage.ownsPlayerLock(uuid) || session == null && pendingGenerations.get(uuid) != storage.lockGeneration(uuid)) {
            discardSnapshot(uuid);
            return;
        }
        if (session != null) session.savedClimate = snapshot.climate();
        pendingGenerations.put(uuid, storage.lockGeneration(uuid));
        pendingPlayers.put(uuid, snapshot);
        try {
            storage.savePlayerAsync(uuid, snapshot, !sessions.containsKey(uuid)).whenComplete((ok, error) ->
                completedWrites.add(new PlayerWrite(uuid, snapshot, error == null && Boolean.TRUE.equals(ok))));
        } catch (RuntimeException ex) {
            bridge.logWarn("Cannot queue player save " + uuid, ex);
            completedWrites.add(new PlayerWrite(uuid, snapshot, false));
        }
    }

    // 失去租约后不得再用旧快照覆盖其他服务器的写入
    private void discardSnapshot(UUID uuid) {
        pendingGenerations.remove(uuid);
        pendingPlayers.remove(uuid);
        dirtyPlayers.remove(uuid);
        bridge.logWarn("Discarding player snapshot without lease " + uuid, null);
    }

    // 关服等待有序队列完成，再对最新的失败快照和分片进行最后一次重试
    public void saveAll() {
        saveDirty();
        storage.flushPending();
        drainPlayerWrites();
        if (!dirtyPlayers.isEmpty()) {
            for (UUID uuid : List.copyOf(dirtyPlayers)) submitPlayerSave(uuid, sessions.get(uuid));
            storage.flushPending();
            drainPlayerWrites();
        }
        for (UUID uuid : dirtyPlayers) bridge.logWarn("Unsaved player snapshot " + uuid, null);
        if (storage.saveDirtyArmor()) dirtyArmor.clear();
        else bridge.logWarn("Unsaved armor " + dirtyArmor.keySet(), null);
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
        if (api.isClosed() || !writable(uuid)) return false;
        try {
            bridge.sendToPlayer(uuid, encoded);
            return true;
        } catch (RuntimeException ex) {
            bridge.logWarn("Cannot send DirtyShoe message to " + uuid, ex);
            return false;
        }
    }
}
