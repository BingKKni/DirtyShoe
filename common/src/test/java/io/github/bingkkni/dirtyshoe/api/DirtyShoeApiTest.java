package io.github.bingkkni.dirtyshoe.api;

import io.github.bingkkni.dirtyshoe.api.action.ActionResult;
import io.github.bingkkni.dirtyshoe.api.action.SoilActions;
import io.github.bingkkni.dirtyshoe.api.action.StainSpec;
import io.github.bingkkni.dirtyshoe.api.environment.WaterDecision;
import io.github.bingkkni.dirtyshoe.api.event.StateChange;
import io.github.bingkkni.dirtyshoe.api.event.WashContext;
import io.github.bingkkni.dirtyshoe.api.event.WashDecision;
import io.github.bingkkni.dirtyshoe.api.modifier.ModifierSet;
import io.github.bingkkni.dirtyshoe.api.state.PlayerSnapshot;
import io.github.bingkkni.dirtyshoe.api.state.StateResult;
import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.LegKinematics;
import io.github.bingkkni.dirtyshoe.core.physics.LegPixel;
import io.github.bingkkni.dirtyshoe.core.physics.PlayerSimulation;
import io.github.bingkkni.dirtyshoe.core.physics.SkinMask;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import io.github.bingkkni.dirtyshoe.core.physics.SurfaceRules;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyPermission;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.server.DirtyShoeServerCore;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyStorage;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// 覆盖服务端公开 API 的五大真实场景、主动操作、环境规则、线程安全与生命周期边界
class DirtyShoeApiTest {
    // 测试用内存桥接器，支持多玩家坐标、装备、介质格、主线程开关与协议包采集
    private static final class TestBridge implements DirtyShoeServerCore.ServerBridge {
        int groundInvalidations;
        int playerSamples;
        int permissionQueries;
        int syncCommandsCalls;
        int reloadCalls;
        int configReads;
        boolean primaryThread = true;
        boolean platformStateListeners;
        boolean platformReadyListeners;
        boolean platformUnloadListeners;
        boolean toggleArmorOnReload;
        boolean returnNullSample;
        final DirtyShoeConfig config = new DirtyShoeConfig();
        final Map<UUID, PlayerState> players = new HashMap<>();
        final Map<UUID, List<DirtyShoeProtocol.Message>> sent = new HashMap<>();
        final List<String> warnings = new ArrayList<>();
        final List<String> chat = new ArrayList<>();
        final List<StateChange> platformStateEvents = new ArrayList<>();
        final List<PlayerSnapshot> platformReadyEvents = new ArrayList<>();
        final List<UUID> platformUnloadEvents = new ArrayList<>();
        Consumer<UUID> syncCommandsHook;
        Consumer<DirtyPermission> permissionHook;
        Runnable sampleHook;
        Runnable onlinePlayersHook;

        // 单个测试玩家的可变环境输入
        static final class PlayerState {
            double x;
            double y;
            double z;
            double groundFactor = 1.0;
            boolean onGround = true;
            boolean inWater;
            boolean leftOuter = true;
            boolean rightOuter = true;
            boolean hasBoots;
            boolean hasLeggings;
            boolean dead;
            boolean op;
            String dimensionKey = "minecraft:overworld";
            String worldKey = "world-overworld";
            String[] armorIds = new String[2];
            LegKinematics.BlockLookup mediumLookup;
        }

        // 添加并登记测试在线玩家
        PlayerState addPlayer(UUID id) {
            PlayerState state = new PlayerState();

            players.put(id, state);
            return state;
        }

        // 采集并解码发向目标玩家的下行协议消息
        @Override
        public void sendToPlayer(UUID player, byte[] payload) {
            try {
                sent.computeIfAbsent(player, ignored -> new ArrayList<>()).add(DirtyShoeProtocol.decodeServer(payload));
            } catch (Exception ex) {
                throw new AssertionError(ex);
            }
        }

        // 收集指令聊天回显
        @Override
        public void sendChatMessage(UUID player, String legacyText) {
            chat.add(legacyText);
        }

        // 忽略断连请求
        @Override
        public void disconnectPlayer(UUID player, String reason) {}

        // 固定按多人模式运行
        @Override
        public boolean isMultiplayer() {
            return true;
        }

        // 按测试玩家的当前状态判定管理员权限
        @Override
        public boolean hasOpPermission(UUID player) {
            PlayerState state = players.get(player);

            return state != null && state.op;
        }

        // 统计权限查询并允许回调在权限返回前关闭核心
        @Override
        public boolean hasPermission(UUID player, DirtyPermission permission) {
            permissionQueries++;
            if (permissionHook != null) permissionHook.accept(permission);
            return DirtyShoeServerCore.ServerBridge.super.hasPermission(player, permission);
        }

        // 仅登记的玩家视作真人
        @Override
        public boolean isRealPlayer(UUID player) {
            return players.containsKey(player);
        }

        // 返回全部在线玩家标识
        @Override
        public Collection<UUID> getOnlinePlayers() {
            if (onlinePlayersHook != null) onlinePlayersHook.run();
            return List.copyOf(players.keySet());
        }

        // 返回平台唯一世界键
        @Override
        public String getDimensionKey(UUID player) {
            PlayerState state = players.get(player);

            return state == null ? null : state.worldKey;
        }

        // 返回语义维度键
        @Override
        public String getSemanticDimensionKey(UUID player) {
            PlayerState state = players.get(player);

            return state == null ? null : state.dimensionKey;
        }

        // 返回玩家三维坐标
        @Override
        public double[] getPlayerPos(UUID player) {
            PlayerState state = players.get(player);

            return state == null ? null : new double[]{state.x, state.y, state.z};
        }

        // 返回穿戴护甲标识数组
        @Override
        public String[] getEquippedArmorIds(UUID player) {
            PlayerState state = players.get(player);

            return state == null ? new String[2] : state.armorIds.clone();
        }

        // 懒分配测试护甲标识
        @Override
        public String assignArmorId(UUID player, int slot) {
            PlayerState state = players.get(player);
            String id = UUID.randomUUID().toString();

            if (state == null) return null;
            state.armorIds[slot] = id;
            return id;
        }

        // 清除测试护甲标识
        @Override
        public boolean clearArmorId(UUID player, int slot) {
            PlayerState state = players.get(player);

            if (state == null || state.armorIds[slot] == null) return false;
            state.armorIds[slot] = null;
            return true;
        }

        // 构造单 tick 玩家环境输入快照
        @Override
        public DirtyShoeServerCore.PlayerTickInput samplePlayer(UUID player) {
            PlayerState s = players.get(player);

            playerSamples++;
            if (sampleHook != null) sampleHook.run();
            if (returnNullSample || s == null) return null;
            return new DirtyShoeServerCore.PlayerTickInput(
                s.x, s.y, s.z, 0.0f, 0.0f, 0.0f, 0.0f,
                s.onGround, false, false, false, false, false, true, s.dead,
                s.leftOuter, s.rightOuter, 0.0f, 1.0f,
                s.groundFactor, 0.0, 0.0, 0.0, config.rain, config.actions,
                s.mediumLookup != null, false, s.hasBoots, s.hasLeggings,
                s.mediumLookup, s.inWater, false, false
            );
        }

        // 固定使用默认语言
        @Override
        public String getPlayerLocale(UUID player) {
            return "en_us";
        }

        // 忽略普通日志
        @Override
        public void logInfo(String message) {}

        // 记录警告消息用于断言异常隔离
        @Override
        public void logWarn(String message, Throwable error) {
            warnings.add(message);
        }

        // 返回可切换的主线程检查结果
        @Override
        public boolean isPrimaryThread() {
            return primaryThread;
        }

        // 统计静态方块缓存失效次数
        @Override
        public void invalidateGroundCache() {
            groundInvalidations++;
        }

        // 返回可调节测试配置
        @Override
        public DirtyShoeConfig getConfig() {
            configReads++;
            return config;
        }

        // 模拟配置重载并按需切换护甲检测开关以触发配置变更事件
        @Override
        public boolean reloadConfig() {
            reloadCalls++;
            if (toggleArmorOnReload) config.armorCheck = !config.armorCheck;
            return true;
        }

        // 返回可切换的平台原生状态监听器挂载状态
        @Override
        public boolean hasPlatformStateListeners() {
            return platformStateListeners;
        }

        // 记录平台原生状态变化事件供时序回归断言
        @Override
        public void firePlatformStateChange(StateChange change) {
            platformStateEvents.add(change);
        }

        // 返回可切换的平台原生玩家就绪监听器挂载状态
        @Override
        public boolean hasPlatformReadyListeners() {
            return platformReadyListeners;
        }

        // 记录平台原生玩家就绪事件快照供回归断言
        @Override
        public void firePlatformPlayerReady(UUID playerId, PlayerSnapshot snapshot) {
            platformReadyEvents.add(snapshot);
        }

        // 返回可切换的平台原生玩家卸载监听器挂载状态
        @Override
        public boolean hasPlatformUnloadListeners() {
            return platformUnloadListeners;
        }

        // 记录平台原生玩家卸载事件供关闭态回归断言
        @Override
        public void firePlatformPlayerUnload(UUID playerId) {
            platformUnloadEvents.add(playerId);
        }

        // 刷新命令树时按需触发测试注入的重入回调
        @Override
        public void syncCommands(UUID player) {
            syncCommandsCalls++;
            if (syncCommandsHook != null) syncCommandsHook.accept(player);
        }
    }

    // 内存同步/异步可配置存储桩，用于验证加载中、冻结、懒加载护甲与零落盘
    private static final class MemoryStorage implements DirtyStorage {
        int playerSaves;
        boolean asyncPlayer;
        boolean lazyArmor;
        boolean ownsLock = true;
        final Object generation = new Object();
        CompletableFuture<DirtyShoeCodec.PlayerPersistenceData> pendingPlayer = new CompletableFuture<>();
        CompletableFuture<SoilLayer> pendingArmor = new CompletableFuture<>();

        // 是否启用玩家异步加载
        @Override
        public boolean supportsAsyncPlayerLoad() {
            return asyncPlayer;
        }

        // 返回等待中的玩家异步加载句柄
        @Override
        public CompletableFuture<DirtyShoeCodec.PlayerPersistenceData> loadPlayerAsync(UUID uuid, boolean defaultArmorCheck) {
            return pendingPlayer;
        }

        // 是否启用护甲懒加载
        @Override
        public boolean supportsLazyArmorLoad() {
            return lazyArmor;
        }

        // 返回等待中的护甲加载句柄
        @Override
        public CompletableFuture<SoilLayer> loadArmorAsync(String id) {
            return pendingArmor;
        }

        // 返回当前租约持有状态
        @Override
        public boolean ownsPlayerLock(UUID uuid) {
            return ownsLock;
        }

        // 返回稳定租约代次
        @Override
        public Object lockGeneration(UUID uuid) {
            return ownsLock ? generation : new Object();
        }

        // 返回空默认玩家存档
        @Override
        public DirtyShoeCodec.PlayerPersistenceData loadPlayer(UUID uuid, boolean defaultArmorCheck) {
            return DirtyShoeCodec.PlayerPersistenceData.empty();
        }

        // 统计同步玩家存档写入次数
        @Override
        public boolean savePlayer(UUID uuid, DirtyShoeCodec.PlayerPersistenceData data) {
            playerSaves++;
            return true;
        }

        // 统计玩家存档写入次数
        @Override
        public CompletableFuture<Boolean> savePlayerAsync(UUID uuid, DirtyShoeCodec.PlayerPersistenceData data, boolean releaseLock) {
            playerSaves++;
            return CompletableFuture.completedFuture(true);
        }

        // 返回空护甲字典
        @Override
        public Map<String, SoilLayer> loadArmor() {
            return new HashMap<>();
        }

        // 内存桩中护甲记录默认可用
        @Override
        public boolean isArmorUnavailable(String id) {
            return false;
        }

        // 内存桩无需维护护甲 LRU 访问时间
        @Override
        public void touchArmor(String id) {}

        // 标记护甲脏污但不触发淘汰
        @Override
        public List<String> markArmorDirty(String id, SoilLayer layer) {
            return List.of();
        }

        // 模拟护甲异步保存成功
        @Override
        public CompletableFuture<Boolean> saveDirtyArmorAsync() {
            return CompletableFuture.completedFuture(true);
        }

        // 模拟护甲同步保存成功
        @Override
        public boolean saveDirtyArmor() {
            return true;
        }

        // 内存桩无后台写入队列需等待
        @Override
        public void flushPending() {}
    }

    // 查权期间撤回客户端能力后只能收到空授权
    @Test
    void withdrawingClientFeaturesInsidePermissionQueryDoesNotSendGrant() {
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());

        bridge.addPlayer(id).op = true;
        core.onPlayerJoin(id);
        authenticate(core, id);
        bridge.permissionHook = permission -> {
            if (permission == DirtyPermission.SET) {
                core.onMessage(id, new DirtyShoeProtocol.ClientFeatures(DirtyShoeProtocol.Feature.NONE));
            }
        };
        core.onMessage(id, new DirtyShoeProtocol.ClientFeatures(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
        assertEquals(List.of(DirtyShoeProtocol.Feature.NONE), bridge.sent.get(id).stream()
            .filter(DirtyShoeProtocol.ClientFeaturePolicy.class::isInstance)
            .map(DirtyShoeProtocol.ClientFeaturePolicy.class::cast)
            .map(DirtyShoeProtocol.ClientFeaturePolicy::allowedFlags).toList());
    }

    // 异步就绪与其他玩家刷新权限时触发的重生都只中止当前帧
    @Test
    void asyncReadyAndCrossPlayerRespawnAbortStepForCurrentTickOnly() {
        verifyRespawnStep(true);
        verifyRespawnStep(false);
    }

    // 分别从加载完成与先入场玩家的命令树同步回调触发目标重生
    private static void verifyRespawnStep(boolean async) {
        UUID first = UUID.randomUUID();
        UUID target = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        MemoryStorage storage = new MemoryStorage();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        AtomicInteger providers = new AtomicInteger();
        AtomicBoolean respawned = new AtomicBoolean();

        storage.asyncPlayer = async;
        if (!async) {
            bridge.addPlayer(first);
            core.onPlayerJoin(first);
            bridge.players.get(first).op = true;
        }
        bridge.addPlayer(target);
        core.onPlayerJoin(target);
        core.api().modifiers().register(bridge, "wet", ctx -> {
            if (target.equals(ctx.playerId())) providers.incrementAndGet();
            return ModifierSet.wetBonus(0.75);
        });
        bridge.syncCommandsHook = player -> {
            if (!player.equals(async ? target : first)) return;
            core.onPlayerDeath(target);
            core.onPlayerRespawn(target);
            respawned.set(true);
        };
        if (async) storage.pendingPlayer.complete(DirtyShoeCodec.PlayerPersistenceData.empty());
        core.tick();
        assertTrue(respawned.get());
        assertEquals(0, providers.get());
        assertEquals(0.0, core.api().state(target).snapshot().climate().scopedWet());
        core.tick();
        assertEquals(1, providers.get());
        assertEquals(0.75, core.api().state(target).snapshot().climate().scopedWet());
    }

    // 采样期间关闭或离场必须中止覆盖率写入并区分失败原因
    @Test
    void samplePlayerClosingOrLeavingDuringApiMutationReturnsClosedOrOffline() {
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore closing = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeServerCore leaving = new DirtyShoeServerCore(bridge, new MemoryStorage());

        bridge.addPlayer(id);
        closing.onPlayerJoin(id);
        leaving.onPlayerJoin(id);
        bridge.sampleHook = closing::close;
        assertEquals(ActionResult.Status.CLOSED, closing.api().actions().setCoverage(id, 0.5).status());
        assertNoCoverage(closing.playerData(id));
        bridge.sampleHook = () -> leaving.onPlayerLeave(id);
        assertEquals(ActionResult.Status.OFFLINE, leaving.api().actions().setCoverage(id, 0.5).status());
        assertEquals(0, leaving.sessionCount());
    }

    // 查权期间关闭核心应拒绝授权并跳过自身状态的配置读取
    @Test
    void permissionCallbackClosingCoreReturnsFalseAndSkipsSelfStateConfigRead() {
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore direct = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeServerCore policy = new DirtyShoeServerCore(bridge, new MemoryStorage());

        bridge.addPlayer(id).op = true;
        bridge.permissionHook = permission -> direct.close();
        assertFalse(direct.hasPermission(id, DirtyPermission.SET));
        assertFalse(direct.api().isOpen());

        bridge.permissionHook = null;
        bridge.players.get(id).op = false;
        policy.onPlayerJoin(id);
        prepareRevocation(policy, bridge, id);
        // 在常规查权完成后安装回调，限定关闭发生在策略查询期间
        bridge.syncCommandsHook = player -> bridge.permissionHook = permission -> {
            if (permission != DirtyPermission.SET) return;
            policy.close();
            bridge.configReads = 0;
        };
        policy.tick();
        assertFalse(policy.api().isOpen());
        assertEquals(0, bridge.configReads);
    }

    // 关闭后的迟到死亡事件不得清空已有污渍
    @Test
    void closedCoreRejectsLifecycleDeathAndWritable() {
        double coverage;
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());

        bridge.addPlayer(id);
        core.onPlayerJoin(id);
        assertTrue(core.api().actions().setCoverage(id, 0.5).isSuccess());
        coverage = core.playerData(id).inner().coverage(index -> true);
        assertEquals(0.5, coverage);
        core.close();
        assertFalse(core.writable(id));
        core.onPlayerDeath(id);
        assertEquals(coverage, core.playerData(id).inner().coverage(index -> true));
    }

    // 装备检查开关只影响护甲浮尘，内外层均应继续抖落
    @Test
    void soilStateShakeMatchesArmorCheckWithoutThrowing() {
        // 按单次抖落比例推导剩余浮尘
        float remaining = 0.5f - 0.5f * SoilLayer.Const.SHAKE_DECAY;
        SoilState soil = new SoilState(1L);

        soil.boots = new SoilLayer();
        soil.leggings = new SoilLayer();
        soil.outer.original[0] = SoilLayer.Const.DEFAULT_ORIGINAL_ARGB;
        for (SoilLayer layer : List.of(soil.boots, soil.leggings, soil.outer, soil.inner)) {
            layer.restorePixel(0, 0.75f, 0.5f, SoilLayer.Const.DEFAULT_TINT_RGB, 1);
        }
        soil.armorCheck = true;
        soil.shake(1.0);
        assertEquals(remaining, soil.boots.loose[0]);
        assertEquals(remaining, soil.leggings.loose[0]);
        assertEquals(remaining, soil.outer.loose[0]);
        assertEquals(remaining, soil.inner.loose[0]);
        soil.armorCheck = false;
        soil.shake(1.0);
        assertEquals(remaining, soil.boots.loose[0]);
        assertEquals(remaining, soil.leggings.loose[0]);
        // 再次抖落仅扣减内外层剩余浮尘
        remaining -= remaining * SoilLayer.Const.SHAKE_DECAY;
        assertEquals(remaining, soil.outer.loose[0]);
        assertEquals(remaining, soil.inner.loose[0]);
    }

    // 执行玩家握手认证以便核查 SelfState 与视觉包下发
    private static void authenticate(DirtyShoeServerCore core, UUID id) {
        core.onMessage(id, new DirtyShoeProtocol.ClientHello(DirtyShoeProtocol.Const.PROTOCOL_VERSION, null));
    }

    // 场景 1：同维度区域动态沾灰加速与 ScopedModifier 覆写句柄安全
    @Test
    void regionDirtAccelerationAndScopedOverrideSafety() {
        Object owner = new Object();
        UUID fastId = UUID.randomUUID();
        UUID baseId = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        MemoryStorage storage = new MemoryStorage();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        DirtyShoeApi api = core.api();
        TestBridge.PlayerState fast = bridge.addPlayer(fastId);
        TestBridge.PlayerState base = bridge.addPlayer(baseId);
        Registration oldScoped;
        Registration newScoped;
        PlayerSnapshot fastSnap;
        PlayerSnapshot baseSnap;

        fast.z = 20.0;
        base.z = 0.0;
        core.onPlayerJoin(fastId);
        core.onPlayerJoin(baseId);
        api.modifiers().register(owner, "hot_zone",
            ctx -> ctx.z() >= 10.0 ? ModifierSet.walkDirt(3.0) : ModifierSet.Const.NONE);
        core.tick();
        for (int i = 0; i < 40; i++) {
            fast.x += 0.5;
            base.x += 0.5;
            core.tick();
        }
        fastSnap = api.state(fastId).snapshot();
        baseSnap = api.state(baseId).snapshot();
        assertEquals(3.0, fastSnap.currentMultiplier(), 1e-9);
        assertEquals(1.0, baseSnap.currentMultiplier(), 1e-9);
        // 以基准玩家的累计深度验证区域沾灰加速
        assertTrue(fastSnap.inner().totalDepth() > baseSnap.inner().totalDepth() * 1.5);

        // 离开区域后立即恢复基础倍率
        fast.z = 0.0;
        core.tick();
        assertEquals(1.0, api.state(fastId).snapshot().currentMultiplier(), 1e-9);

        // 重复挂载同键覆写旧值且关闭旧句柄不影响新挂载
        oldScoped = api.modifiers().attach(owner, fastId, "buff", ModifierSet.walkDirt(2.0));
        newScoped = api.modifiers().attach(owner, fastId, "buff", ModifierSet.walkDirt(4.0));
        assertFalse(oldScoped.isActive());
        assertTrue(newScoped.isActive());
        oldScoped.close();
        core.tick();
        assertEquals(4.0, api.state(fastId).snapshot().currentMultiplier(), 1e-9);
        newScoped.close();
        core.tick();
        assertEquals(1.0, api.state(fastId).snapshot().currentMultiplier(), 1e-9);

        // 叠乘超上限时安全钳制不溢出
        api.modifiers().attach(owner, fastId, "a", ModifierSet.dirtRate(50.0));
        api.modifiers().attach(owner, fastId, "b", ModifierSet.dirtRate(50.0));
        core.tick();
        assertEquals(ModifierSet.Const.MAX_WALK_DIRT, api.state(fastId).snapshot().currentMultiplier(), 1e-9);
    }

    // 场景 2：区域临时潮湿离开即消失、不覆盖手动倒计时、不触发存档写入，且随死亡/离场自动失效
    @Test
    void regionScopedWetDoesNotOverrideManualOrPersist() {
        Object owner = new Object();
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        MemoryStorage storage = new MemoryStorage();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        DirtyShoeApi api = core.api();
        TestBridge.PlayerState state = bridge.addPlayer(id);
        DirtyShoeProtocol.SelfState lastSelf;
        PlayerSnapshot snap;

        core.onPlayerJoin(id);
        authenticate(core, id);
        bridge.sent.get(id).clear();
        api.modifiers().register(owner, "swamp_mist",
            ctx -> ctx.x() >= 5.0 ? ModifierSet.wetLevel(2) : ModifierSet.Const.NONE);
        state.x = 10.0;
        core.tick();
        snap = api.state(id).snapshot();
        assertEquals(0.5, snap.climate().scopedWet(), 1e-9);
        assertEquals(2, snap.climate().effectiveWetLevel());
        assertTrue(snap.climate().moist());
        lastSelf = bridge.sent.get(id).stream()
            .filter(DirtyShoeProtocol.SelfState.class::isInstance)
            .map(DirtyShoeProtocol.SelfState.class::cast)
            .reduce((first, second) -> second).orElseThrow();
        assertEquals(0.5, lastSelf.scopedWet(), 1e-9);

        // 仅产生临时气候变化不触发玩家落盘
        core.saveDirty();
        assertEquals(0, storage.playerSaves);

        // 手动低级潮湿效果在区域内仍保留自身等级与倒计时
        assertTrue(api.actions().setWetEffect(id, 1, 30.0, false).isSuccess());
        core.tick();
        snap = api.state(id).snapshot();
        assertEquals(2, snap.climate().effectiveWetLevel());
        assertEquals(1, snap.climate().manualWetLevel());
        assertTrue(snap.climate().manualWetRemaining() > 29.0);

        // 离开区域后临时潮湿立即归零，手动效果保持生效
        state.x = 0.0;
        core.tick();
        snap = api.state(id).snapshot();
        assertEquals(0.0, snap.climate().scopedWet(), 1e-9);
        assertEquals(1, snap.climate().effectiveWetLevel());
        assertEquals(1, snap.climate().manualWetLevel());

        // 死亡与离场自动清理绑定的作用域修饰器
        api.modifiers().attach(owner, id, "temp", ModifierSet.wetLevel(3));
        core.tick();
        assertEquals(0.75, api.state(id).snapshot().climate().scopedWet(), 1e-9);
        core.onPlayerDeath(id);
        core.onPlayerRespawn(id);
        core.tick();
        assertEquals(0.0, api.state(id).snapshot().climate().scopedWet(), 1e-9);
        api.modifiers().attach(owner, id, "temp2", ModifierSet.wetLevel(3));
        core.onPlayerLeave(id);
        core.onPlayerJoin(id);
        core.tick();
        assertEquals(0.0, api.state(id).snapshot().climate().scopedWet(), 1e-9);
    }

    // 场景 3：状态查询区分全部生命周期码、未握手可读、固定基数覆盖率与护甲可用性区分
    @Test
    void dimensionThresholdSnapshotStatesAndArmorAvailability() {
        UUID offlineId = UUID.randomUUID();
        UUID vanillaId = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        MemoryStorage storage = new MemoryStorage();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        DirtyShoeApi api = core.api();
        TestBridge.PlayerState vanilla;
        PlayerSnapshot snap;

        storage.asyncPlayer = true;
        storage.lazyArmor = true;
        assertEquals(StateResult.Status.OFFLINE, api.state(offlineId).status());
        vanilla = bridge.addPlayer(vanillaId);
        core.onPlayerJoin(vanillaId);
        assertEquals(StateResult.Status.LOADING, api.state(vanillaId).status());
        storage.pendingPlayer.complete(DirtyShoeCodec.PlayerPersistenceData.empty());
        core.tick();
        assertEquals(StateResult.Status.READY, api.state(vanillaId).status());
        snap = api.state(vanillaId).snapshot();
        assertFalse(snap.authenticated());
        assertFalse(snap.hasBoots());
        assertFalse(snap.bootsAvailable());
        assertNull(snap.boots());

        // 穿戴未打标签新靴子：可用且快照非空
        vanilla.hasBoots = true;
        core.tick();
        snap = api.state(vanillaId).snapshot();
        assertTrue(snap.hasBoots());
        assertTrue(snap.bootsAvailable());
        assertNotNull(snap.boots());

        // 穿戴异步加载中的护甲 ID：区分未穿与不可用
        vanilla.armorIds[SoilActions.SlotKind.BOOTS] = UUID.randomUUID().toString();
        core.tick();
        snap = api.state(vanillaId).snapshot();
        assertTrue(snap.hasBoots());
        assertFalse(snap.bootsAvailable());
        assertNull(snap.boots());

        // 关闭外层裤腿显隐不影响 bodyCoverage 固定分母统计
        assertEquals(ActionResult.Status.APPLIED, api.actions().setCoverage(vanillaId, 0.5).status());
        vanilla.leftOuter = false;
        vanilla.rightOuter = false;
        core.tick();
        snap = api.state(vanillaId).snapshot();
        assertTrue(snap.bodyCoverage() > 0.45 && snap.bodyCoverage() < 0.55);

        // 死亡、租约丢失与停服状态码区分
        core.onPlayerDeath(vanillaId);
        assertEquals(StateResult.Status.DEAD, api.state(vanillaId).status());
        core.onPlayerRespawn(vanillaId);
        assertEquals(StateResult.Status.READY, api.state(vanillaId).status());
        storage.ownsLock = false;
        assertEquals(StateResult.Status.FROZEN, api.state(vanillaId).status());
        core.close();
        assertFalse(api.isOpen());
        assertEquals(StateResult.Status.CLOSED, api.state(vanillaId).status());
    }

    // 场景 4：裸脚进水取消清洗且不累计历史步距，随后穿靴微移不得瞬洗
    @Test
    void beforeWashCancelsBarefootAndPreventsDeferredWash() {
        double initialDepth;
        double afterBootsTiny;
        double afterBootsWalk;
        Object owner = new Object();
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();
        TestBridge.PlayerState state = bridge.addPlayer(id);
        AtomicInteger calls = new AtomicInteger();

        state.mediumLookup = (bx, by, bz, out) -> {
            out.fluid = LegKinematics.Medium.WATER;
            out.fluidBottom = by;
            out.fluidTop = by + 1.0;
        };
        state.inWater = true;
        core.onPlayerJoin(id);
        api.actions().setCoverage(id, 0.8);
        initialDepth = api.state(id).snapshot().inner().totalDepth();
        api.events().beforeWash(owner, ctx -> {
            calls.incrementAndGet();
            return ctx.isCleanWater() && !ctx.hasLegArmor() ? WashDecision.Const.CANCEL : WashDecision.Const.DEFAULT;
        });

        // 裸脚在清水中大幅移动不应洗掉任何污渍
        for (int i = 0; i < 15; i++) {
            state.x += 0.5;
            core.tick();
        }
        assertTrue(calls.get() > 0);
        assertEquals(initialDepth, api.state(id).snapshot().inner().totalDepth(), 1e-9);

        // 穿上靴子并微移不足清洗步距时不得触发历史预算瞬洗
        state.hasBoots = true;
        state.x += 0.05;
        core.tick();
        afterBootsTiny = api.state(id).snapshot().inner().totalDepth();
        assertEquals(initialDepth, afterBootsTiny, 1e-9);

        // 穿靴继续涉水超过清洗步距后正常清洗
        for (int i = 0; i < 6; i++) {
            state.x += 0.5;
            core.tick();
        }
        afterBootsWalk = api.state(id).snapshot().inner().totalDepth();
        assertTrue(afterBootsWalk < initialDepth);
        assertEquals(WashDecision.Const.CANCEL, WashDecision.scale(Double.NaN));
        assertEquals(WashDecision.Const.CANCEL, WashDecision.scale(0.0));
    }

    // 场景 5：阈值跨越精确触发、异常隔离、前置钩子防重入、后置事件递归保护与就绪/卸载顺序
    @Test
    void stateChangeThresholdIsolationReentrancyAndLifecycleEvents() {
        Object owner = new Object();
        UUID id = UUID.randomUUID();
        UUID earlyLeaveId = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        MemoryStorage storage = new MemoryStorage();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        DirtyShoeApi api = core.api();
        AtomicInteger crossings = new AtomicInteger();
        AtomicInteger healthyCalls = new AtomicInteger();
        AtomicInteger readyCalls = new AtomicInteger();
        AtomicInteger unloadCalls = new AtomicInteger();
        AtomicInteger reentrantStatus = new AtomicInteger(-1);
        AtomicInteger recursiveEvents = new AtomicInteger();
        AtomicBoolean recursiveGuard = new AtomicBoolean();
        TestBridge.PlayerState state = bridge.addPlayer(id);

        api.events().onPlayerReady(owner, uuid -> readyCalls.incrementAndGet());
        api.events().onPlayerUnload(owner, uuid -> unloadCalls.incrementAndGet());
        api.events().onStateChanged(owner, change -> {
            if (change.previous().bodyCoverage() <= 0.5 && change.current().bodyCoverage() > 0.5) {
                crossings.incrementAndGet();
            }
        });
        api.events().onStateChanged(owner, change -> {
            throw new IllegalStateException("boom");
        });
        api.events().onStateChanged(owner, change -> healthyCalls.incrementAndGet());

        core.onPlayerJoin(id);
        assertEquals(1, readyCalls.get());
        api.actions().setCoverage(id, 0.4);
        api.actions().setCoverage(id, 0.45);
        api.actions().setCoverage(id, 0.6);
        api.actions().setCoverage(id, 0.8);
        assertEquals(1, crossings.get());
        assertEquals(4, healthyCalls.get());
        assertFalse(bridge.warnings.isEmpty());

        // 静止无变化 tick 不重复派发状态事件
        healthyCalls.set(0);
        core.tick();
        assertEquals(0, healthyCalls.get());

        // 前置钩子中禁止重入调用主动修改 API
        api.modifiers().register(owner, "reentrant", ctx -> {
            reentrantStatus.set(api.actions().setCoverage(id, 0.1).status());
            return ModifierSet.Const.NONE;
        });
        core.tick();
        assertEquals(ActionResult.Status.REENTRANT, reentrantStatus.get());
        api.unregisterOwner(owner);

        // 后置状态事件递归修改受最大深度保护不会栈溢出
        api.events().onStateChanged(owner, change -> {
            recursiveEvents.incrementAndGet();
            if (recursiveGuard.get()) {
                api.actions().setCoverage(id, change.current().bodyCoverage() > 0.5 ? 0.2 : 0.8);
            }
        });
        recursiveGuard.set(true);
        api.actions().setCoverage(id, 0.1);
        assertTrue(recursiveEvents.get() >= 1 && recursiveEvents.get() <= 4);

        // 未完成加载就离场的玩家不触发 onPlayerUnload
        api.unregisterOwner(owner);
        api.events().onPlayerUnload(owner, uuid -> unloadCalls.incrementAndGet());
        storage.asyncPlayer = true;
        bridge.addPlayer(earlyLeaveId);
        core.onPlayerJoin(earlyLeaveId);
        core.onPlayerLeave(earlyLeaveId);
        assertEquals(0, unloadCalls.get());
        core.onPlayerLeave(id);
        assertEquals(1, unloadCalls.get());
        assertEquals(0.0, state.x);
    }

    // 验证全部主动修改操作、自定义彩色污渍隔离、静态/动态地表规则与动态水体规则
    @Test
    void actionsAndEnvironmentRules() {
        Object ownerA = new Object();
        Object ownerB = new Object();
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();
        TestBridge.PlayerState state = bridge.addPlayer(id);
        LegKinematics.Cell cell = new LegKinematics.Cell();
        ActionResult res;
        Registration groundA;
        Registration groundB;
        AtomicReference<ModifierContextRef> seenGround = new AtomicReference<>();

        state.hasBoots = true;
        core.onPlayerJoin(id);
        assertEquals(ActionResult.Status.NO_STAIN, api.actions().setConcentration(id, 0.5).status());
        assertEquals(ActionResult.Status.INVALID_ARGUMENT, api.actions().setCoverage(id, 1.5).status());
        assertEquals(ActionResult.Status.INVALID_ARGUMENT, api.actions().clearSlot(id, 99).status());
        assertEquals(ActionResult.Status.INVALID_ARGUMENT, api.actions().setWetEffect(id, 300, 10.0, false).status());
        assertEquals(ActionResult.Status.INVALID_ARGUMENT, api.actions().setArmorOverride(id, 99).status());

        // 施加自定义彩色不可抖落污渍并确认色调与护甲 ID 同步
        res = api.actions().applyStain(id, new StainSpec(0xcc1122, 60, 4.0, false, StainSpec.TargetMask.SKIN));
        assertEquals(ActionResult.Status.APPLIED, res.status());
        assertTrue(res.changed());
        assertEquals(res.revision(), api.state(id).snapshot().revision());
        assertEquals(0xcc1122, api.state(id).snapshot().inner().averageTint());
        assertEquals(0.0, api.state(id).snapshot().inner().looseDepth(), 1e-9);
        assertEquals(ActionResult.Status.APPLIED, api.actions().setConcentration(id, 0.6).status());
        assertEquals(ActionResult.Status.APPLIED, api.actions().applyStain(id,
            new StainSpec(0x1144cc, 40, 4.0, false, StainSpec.TargetMask.BOOTS)).status());
        assertNotNull(state.armorIds[SoilActions.SlotKind.BOOTS]);
        assertEquals(ActionResult.Status.APPLIED, api.actions().clearSlot(id, SoilActions.SlotKind.BOOTS).status());
        assertNull(state.armorIds[SoilActions.SlotKind.BOOTS]);
        assertEquals(ActionResult.Status.APPLIED, api.actions().clearSkin(id).status());
        assertEquals(ActionResult.Status.UNCHANGED, api.actions().clearSkin(id).status());
        assertEquals(ActionResult.Status.APPLIED, api.actions().setWetEffect(id, 2, 20.0, true).status());
        assertEquals(ActionResult.Status.APPLIED, api.actions().clearWetEffect(id).status());
        assertEquals(ActionResult.Status.APPLIED, api.actions().setDryEffect(id, 1, 10.0, false).status());
        assertEquals(ActionResult.Status.APPLIED, api.actions().clearDryEffect(id).status());
        assertEquals(ActionResult.Status.APPLIED, api.actions().setArmorOverride(id, SoilActions.ArmorOverride.DISABLE).status());
        assertFalse(api.state(id).snapshot().armorCheck());

        // 静态方块覆写栈与缓存失效
        groundA = api.environment().registerGroundFactor(ownerA, "minecraft:stone", 2.5);
        assertEquals(1, bridge.groundInvalidations);
        assertEquals(2.5, core.customGroundFactor("minecraft:stone"));
        groundB = api.environment().registerGroundFactor(ownerB, "minecraft:stone", 0.5);
        assertEquals(2, bridge.groundInvalidations);
        assertEquals(0.5, core.customGroundFactor("minecraft:stone"));
        groundB.close();
        assertEquals(3, bridge.groundInvalidations);
        assertEquals(2.5, core.customGroundFactor("minecraft:stone"));
        groundA.close();
        assertNull(core.customGroundFactor("minecraft:stone"));

        // 动态地表规则不污染缓存且允许突破静态配置上限
        bridge.groundInvalidations = 0;
        api.environment().registerGroundRule(ownerA, "mud_boost", (ctx, base) -> {
            seenGround.set(new ModifierContextRef(ctx.dimensionKey(), base));
            return ctx.x() > 1.0 ? 25.0 : Double.NaN;
        });
        assertEquals(0, bridge.groundInvalidations);
        state.x = 2.0;
        core.tick();
        assertEquals(25.0, api.state(id).snapshot().groundFactor(), 1e-9);
        assertEquals("minecraft:overworld", seenGround.get().dimensionKey());
        state.x = 0.0;
        core.tick();
        assertEquals(1.0, api.state(id).snapshot().groundFactor(), 1e-9);

        // 动态水体分类规则覆盖清水/浑水与颜色
        assertFalse(core.hasWaterRules());
        api.environment().registerWaterRule(ownerA, "toxic_pool", ctx ->
            ctx.blockX() > 0 ? WaterDecision.dirty(0x22aa55) : WaterDecision.clean());
        assertTrue(core.hasWaterRules());
        core.applyWaterDecision("minecraft:overworld", "world-overworld", 5, 64, 0, false, 0, cell);
        // 验证浑水采样同时保留水体标记
        assertEquals(LegKinematics.Medium.WATER | LegKinematics.Medium.DIRTY_WATER, cell.fluid);
        assertEquals(0x22aa55, cell.waterColor);
        core.applyWaterDecision("minecraft:overworld", "world-overworld", -5, 64, 0, true, 0x112233, cell);
        assertEquals(LegKinematics.Medium.WATER, cell.fluid);
    }

    // 验证主线程校验、按归属批量注销与关闭态不可用语义
    @Test
    void primaryThreadUnregisterOwnerAndClose() {
        Object ownerA = new Object();
        Object ownerB = new Object();
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();
        Registration reg;

        bridge.addPlayer(id);
        core.onPlayerJoin(id);
        api.modifiers().register(ownerA, "m", ctx -> ModifierSet.walkDirt(2.0));
        api.modifiers().attach(ownerA, id, "s", ModifierSet.wetLevel(1));
        api.events().beforeWash(ownerA, ctx -> WashDecision.Const.DEFAULT);
        api.events().onStateChanged(ownerA, change -> {});
        api.environment().registerGroundFactor(ownerA, "minecraft:dirt", 3.0);
        api.environment().registerGroundRule(ownerA, "g", (ctx, base) -> base);
        api.environment().registerWaterRule(ownerA, "w", ctx -> WaterDecision.Const.DEFAULT);
        api.modifiers().register(ownerB, "keep", ctx -> ModifierSet.walkDirt(1.5));

        assertEquals(0, api.unregisterOwner(null));
        assertEquals(7, api.unregisterOwner(ownerA));
        assertNull(core.customGroundFactor("minecraft:dirt"));
        assertFalse(core.hasWaterRules());
        core.tick();
        assertEquals(1.5, api.state(id).snapshot().currentMultiplier(), 1e-9);

        bridge.primaryThread = false;
        assertThrows(IllegalStateException.class, () -> api.state(id));
        assertThrows(IllegalStateException.class, () -> api.actions().clearAll(id));
        assertThrows(IllegalStateException.class, () -> api.unregisterOwner(ownerB));
        bridge.primaryThread = true;

        core.close();
        reg = api.modifiers().register(ownerB, "late", ctx -> ModifierSet.Const.NONE);
        assertFalse(reg.isActive());
        assertEquals(ActionResult.Status.CLOSED, api.actions().setCoverage(id, 0.5).status());
        assertEquals(StateResult.Status.CLOSED, api.state(id).status());
        assertEquals(0, api.unregisterOwner(ownerB));
    }

    // 关闭全部状态监听器并发生移动变化后重挂监听器，静止 tick 不得发出虚假状态事件
    @Test
    void stateListenerReattachDoesNotEmitStaleChange() {
        Object owner = new Object();
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();
        TestBridge.PlayerState state = bridge.addPlayer(id);
        AtomicInteger events = new AtomicInteger();
        Registration reg;

        core.onPlayerJoin(id);
        reg = api.events().onStateChanged(owner, change -> events.incrementAndGet());
        assertEquals(ActionResult.Status.APPLIED, api.actions().setCoverage(id, 0.2).status());
        assertEquals(1, events.get());
        events.set(0);

        reg.close();
        for (int i = 0; i < 20; i++) {
            state.x += 0.5;
            core.tick();
        }
        assertTrue(api.state(id).snapshot().inner().totalDepth() > 0.0);

        api.events().onStateChanged(owner, change -> events.incrementAndGet());
        core.tick();
        assertEquals(0, events.get());
        assertEquals(ActionResult.Status.APPLIED, api.actions().setCoverage(id, 0.8).status());
        assertEquals(1, events.get());
    }

    // 启用护甲检测且任一穿戴槽处于异步加载不可用时，EXPOSED 染污不得穿透到皮肤
    @Test
    void applyStainExposedRejectsUnavailableArmor() {
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        MemoryStorage storage = new MemoryStorage();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        DirtyShoeApi api = core.api();
        TestBridge.PlayerState state = bridge.addPlayer(id);
        ActionResult res;

        storage.lazyArmor = true;
        state.hasBoots = true;
        state.armorIds[SoilActions.SlotKind.BOOTS] = UUID.randomUUID().toString();
        core.onPlayerJoin(id);
        core.tick();
        assertTrue(api.state(id).snapshot().armorCheck());
        assertFalse(api.state(id).snapshot().bootsAvailable());

        res = api.actions().applyStain(id, new StainSpec(0xcc1122, 60, 4.0, false, StainSpec.TargetMask.EXPOSED));
        assertEquals(ActionResult.Status.ARMOR_UNAVAILABLE, res.status());
        assertFalse(res.changed());
        assertEquals(0.0, api.state(id).snapshot().inner().totalDepth(), 1e-9);
        assertEquals(0.0, api.state(id).snapshot().outer().totalDepth(), 1e-9);
    }

    // 玩家本无效果时传入负零秒数应归一化并返回未变化状态
    @Test
    void setWetEffectNegativeZeroIsUnchanged() {
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();
        ActionResult res;

        bridge.addPlayer(id);
        core.onPlayerJoin(id);
        res = api.actions().setWetEffect(id, 2, -0.0, false);
        assertEquals(ActionResult.Status.UNCHANGED, res.status());
        assertFalse(res.changed());
        assertEquals(0, api.state(id).snapshot().climate().manualWetLevel());
    }

    // 时序 A：入服时存在平台监听且首帧 tick 前卸载，后续再挂载静止 tick 不得滞留陈旧基线
    @Test
    void platformListenerRemovedBeforeFirstTickClearsBaseline() {
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();

        bridge.addPlayer(id);
        bridge.platformStateListeners = true;
        core.onPlayerJoin(id);
        bridge.platformStateListeners = false;
        core.tick();

        assertEquals(ActionResult.Status.APPLIED, api.actions().setCoverage(id, 0.4).status());
        assertTrue(bridge.platformStateEvents.isEmpty());

        bridge.platformStateListeners = true;
        core.tick();
        assertTrue(bridge.platformStateEvents.isEmpty());

        assertEquals(ActionResult.Status.APPLIED, api.actions().setCoverage(id, 0.8).status());
        assertEquals(1, bridge.platformStateEvents.size());
    }

    // 时序 B：玩家已在线且无监听时动态挂接平台监听，不经 tick 直接修改须立即触发首帧事件
    @Test
    void platformListenerAttachedWithoutTickCapturesFirstChange() {
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();
        StateChange change;

        bridge.addPlayer(id);
        core.onPlayerJoin(id);
        bridge.platformStateListeners = true;

        assertEquals(ActionResult.Status.APPLIED, api.actions().setCoverage(id, 0.5).status());
        assertEquals(1, bridge.platformStateEvents.size());
        change = bridge.platformStateEvents.get(0);
        assertEquals(0.0, change.previous().exposedCoverage(), 1e-9);
        assertTrue(change.current().exposedCoverage() > 0.0);
    }

    // 时序 C：卸载最后平台监听后立即修改并于同 tick 重新挂接，静止 tick 不得发出虚假事件
    @Test
    void platformListenerBounceAroundImmediateActionDoesNotEmitSpuriousChange() {
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();

        bridge.addPlayer(id);
        bridge.platformStateListeners = true;
        core.onPlayerJoin(id);
        bridge.platformStateListeners = false;

        assertEquals(ActionResult.Status.APPLIED, api.actions().setCoverage(id, 0.5).status());
        assertTrue(bridge.platformStateEvents.isEmpty());

        bridge.platformStateListeners = true;
        core.tick();
        assertTrue(bridge.platformStateEvents.isEmpty());
    }

    // 动态挂接平台状态监听后、下次 tick 前收到有效 SkinUpdate 改变外层掩码，下一 tick 必须派发前后快照变更
    @Test
    void platformListenerCapturesSkinUpdateBeforeNextTick() {
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        SoilState maskState = new SoilState(1L);
        SkinMask mask;
        StateChange change;

        bridge.addPlayer(id);
        core.onPlayerJoin(id);
        authenticate(core, id);
        bridge.platformStateListeners = true;

        maskState.leftOuter = true;
        maskState.rightOuter = true;
        Arrays.fill(maskState.outer.original, SoilLayer.Const.DEFAULT_ORIGINAL_ARGB);
        mask = SkinMask.capture(maskState);
        core.onMessage(id, new DirtyShoeProtocol.SkinUpdate(mask));
        assertTrue(bridge.platformStateEvents.isEmpty());

        core.tick();
        assertEquals(1, bridge.platformStateEvents.size());
        change = bridge.platformStateEvents.get(0);
        assertEquals(0, change.previous().outer().validPixels());
        assertEquals(LegPixel.Const.COUNT, change.current().outer().validPixels());
    }

    // 注册所有者 toString 抛异常且其监听器抛异常时，日志格式化不得二次抛错且后续监听器须继续执行
    @Test
    void throwingOwnerToStringDoesNotBreakListenerIsolation() {
        Object badOwner = new Object() {
            // 故意抛出异常以验证安全所有者标识不会破坏异常隔离
            @Override
            public String toString() {
                throw new IllegalStateException("bad toString");
            }
        };
        Object goodOwner = new Object();
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();
        AtomicInteger healthyCalls = new AtomicInteger();
        String expectedLabel = badOwner.getClass().getName() + "@" + Integer.toHexString(System.identityHashCode(badOwner));

        bridge.addPlayer(id);
        core.onPlayerJoin(id);
        api.events().onStateChanged(badOwner, change -> {
            throw new IllegalStateException("listener boom");
        });
        api.events().onStateChanged(goodOwner, change -> healthyCalls.incrementAndGet());

        assertEquals(ActionResult.Status.APPLIED, api.actions().setCoverage(id, 0.5).status());
        assertEquals(1, healthyCalls.get());
        assertEquals(1, bridge.warnings.size());
        assertTrue(bridge.warnings.get(0).contains(expectedLabel));
    }

    // 玩家首次就绪回调应立即反映已穿戴护甲状态，且未换装的首帧 tick 不得误发状态变化事件
    @Test
    void playerReadyReportsEquippedArmorWithoutTickOneSpuriousEvent() {
        Object owner = new Object();
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();
        TestBridge.PlayerState state = bridge.addPlayer(id);
        AtomicInteger stateEvents = new AtomicInteger();
        AtomicReference<PlayerSnapshot> readySnapshot = new AtomicReference<>();

        state.hasBoots = true;
        state.hasLeggings = true;
        api.events().onPlayerReady(owner, pid -> readySnapshot.set(api.state(pid).snapshot()));
        api.events().onStateChanged(owner, change -> stateEvents.incrementAndGet());

        core.onPlayerJoin(id);
        assertNotNull(readySnapshot.get());
        assertTrue(readySnapshot.get().hasBoots());
        assertTrue(readySnapshot.get().hasLeggings());
        assertTrue(readySnapshot.get().bootsAvailable());
        assertTrue(readySnapshot.get().leggingsAvailable());

        core.tick();
        assertEquals(0, stateEvents.get());
        assertTrue(api.state(id).snapshot().hasBoots());
        assertTrue(api.state(id).snapshot().hasLeggings());
    }

    // 修饰器回调移除另一名玩家会话且桥接列表尚未更新时，主循环不得抛出空指针异常
    @Test
    void modifierCallbackLeavingOtherPlayerDoesNotCrashTick() {
        Object owner = new Object();
        UUID playerA = UUID.randomUUID();
        UUID playerB = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();
        AtomicBoolean left = new AtomicBoolean();

        bridge.addPlayer(playerA);
        bridge.addPlayer(playerB);
        core.onPlayerJoin(playerA);
        core.onPlayerJoin(playerB);
        api.modifiers().register(owner, "leave_other", ctx -> {
            if (ctx.playerId().equals(playerA) && left.compareAndSet(false, true)) {
                core.onPlayerLeave(playerB);
            }
            return ModifierSet.Const.NONE;
        });

        core.tick();
        assertTrue(left.get());
        assertEquals(StateResult.Status.READY, api.state(playerA).status());
        assertEquals(StateResult.Status.OFFLINE, api.state(playerB).status());
        assertEquals(1, core.sessionCount());
    }

    // 配置重载派发变更事件时监听器移除其他玩家会话不得触发并发修改异常
    @Test
    void reloadStateListenerLeavingOtherPlayerDoesNotThrowCme() {
        Object owner = new Object();
        UUID playerA = UUID.randomUUID();
        UUID playerB = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();
        AtomicBoolean left = new AtomicBoolean();

        bridge.addPlayer(playerA);
        bridge.addPlayer(playerB);
        bridge.toggleArmorOnReload = true;
        core.onPlayerJoin(playerA);
        core.onPlayerJoin(playerB);
        api.events().onStateChanged(owner, change -> {
            if (change.cause() == StateChange.Cause.CONFIG
                    && change.current().playerId().equals(playerA)
                    && left.compareAndSet(false, true)) {
                core.onPlayerLeave(playerB);
            }
        });

        assertTrue(core.commandReload(null));
        assertTrue(left.get());
        assertEquals(StateResult.Status.READY, api.state(playerA).status());
        assertEquals(StateResult.Status.OFFLINE, api.state(playerB).status());
    }

    // 地表规则回调触发当前玩家离场后，后续修饰器回调不得继续执行
    @Test
    void groundRuleLeavingPlayerSkipsModifierProviders() {
        Object owner = new Object();
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();
        AtomicInteger modifierCalls = new AtomicInteger();

        bridge.addPlayer(id);
        core.onPlayerJoin(id);
        api.environment().registerGroundRule(owner, "leave_self", (ctx, base) -> {
            core.onPlayerLeave(id);
            return base;
        });
        api.modifiers().register(owner, "never_called", ctx -> {
            modifierCalls.incrementAndGet();
            return ModifierSet.Const.NONE;
        });

        core.tick();
        assertEquals(0, modifierCalls.get());
        assertEquals(StateResult.Status.OFFLINE, api.state(id).status());
    }

    // 清洗钩子触发玩家离场后须立即中止剩余介质询问与浑水浸染，不得污染共享护甲层
    @Test
    void washHookLeavingPlayerAbortsContactsWithoutMutatingSharedArmor() {
        double beforeDepth;
        double afterArmorDepth;
        String bootsId;
        Object owner = new Object();
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();
        TestBridge.PlayerState state = bridge.addPlayer(id);
        AtomicInteger hook1Calls = new AtomicInteger();
        AtomicInteger hook2Calls = new AtomicInteger();
        AtomicBoolean seenNullDim = new AtomicBoolean();

        state.hasBoots = true;
        state.z = -0.6;
        core.onPlayerJoin(id);
        assertEquals(ActionResult.Status.APPLIED, api.actions().applyStain(
            id, new StainSpec(0x885522, 100, 8.0, false, StainSpec.TargetMask.BOOTS)
        ).status());
        bootsId = state.armorIds[SoilActions.SlotKind.BOOTS];
        assertNotNull(bootsId);
        beforeDepth = api.state(id).snapshot().boots().totalDepth();
        assertTrue(beforeDepth > 0.0);
        // 先完成一次无接触定位，确保下一步位移足以同时触发清洗与浑水浸染
        core.tick();

        state.mediumLookup = (bx, by, bz, out) -> {
            if (by != 0) return;
            if (bx >= 0) {
                out.setFire(by);
                out.fluid = LegKinematics.Medium.WATER;
            } else {
                // 组合水体与浑水标记以模拟浸染接触
                out.fluid = LegKinematics.Medium.WATER | LegKinematics.Medium.DIRTY_WATER;
            }
            out.fluidBottom = by;
            out.fluidTop = by + 1.0;
        };
        state.inWater = true;
        state.z = 0.0;
        api.events().beforeWash(owner, ctx -> {
            hook1Calls.incrementAndGet();
            if (ctx.dimensionKey() == null) seenNullDim.set(true);
            core.onPlayerLeave(id);
            return WashDecision.Const.DEFAULT;
        });
        api.events().beforeWash(owner, ctx -> {
            hook2Calls.incrementAndGet();
            return WashDecision.Const.DEFAULT;
        });

        core.tick();
        assertEquals(1, hook1Calls.get());
        assertEquals(0, hook2Calls.get());
        assertFalse(seenNullDim.get());
        assertEquals(StateResult.Status.OFFLINE, api.state(id).status());
        assertNotNull(core.armorData(bootsId));

        state.mediumLookup = null;
        state.inWater = false;
        core.onPlayerJoin(id);
        afterArmorDepth = api.state(id).snapshot().boots().totalDepth();
        assertEquals(beforeDepth, afterArmorDepth, 1e-9);
    }

    // 前置地表规则与修饰器回调触发离场或死亡后，须立即截断剩余规则与物理步进
    @Test
    void preHooksAndStepAbortImmediatelyOnLeaveOrDeath() {
        Object owner = new Object();
        UUID leaveId = UUID.randomUUID();
        UUID deadId = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();
        TestBridge.PlayerState deadState;
        AtomicInteger groundRule2Calls = new AtomicInteger();
        AtomicInteger modifierCalls = new AtomicInteger();
        AtomicInteger provider2Calls = new AtomicInteger();

        bridge.addPlayer(leaveId);
        core.onPlayerJoin(leaveId);
        api.environment().registerGroundRule(owner, "leave_first", (ctx, base) -> {
            core.onPlayerLeave(leaveId);
            return base;
        });
        api.environment().registerGroundRule(owner, "leave_second", (ctx, base) -> {
            groundRule2Calls.incrementAndGet();
            return base;
        });
        api.modifiers().register(owner, "never_modifier", ctx -> {
            modifierCalls.incrementAndGet();
            return ModifierSet.Const.NONE;
        });
        core.tick();
        assertEquals(0, groundRule2Calls.get());
        assertEquals(0, modifierCalls.get());
        assertEquals(StateResult.Status.OFFLINE, api.state(leaveId).status());

        api.unregisterOwner(owner);
        deadState = bridge.addPlayer(deadId);
        core.onPlayerJoin(deadId);
        core.tick();
        api.modifiers().register(owner, "kill_first", ctx -> {
            core.onPlayerDeath(deadId);
            return ModifierSet.walkDirt(5.0);
        });
        api.modifiers().register(owner, "kill_second", ctx -> {
            provider2Calls.incrementAndGet();
            return ModifierSet.Const.NONE;
        });
        deadState.x += 1.0;
        core.tick();
        assertEquals(0, provider2Calls.get());
        assertEquals(StateResult.Status.DEAD, api.state(deadId).status());
        assertEquals(0, core.playerData(deadId).inner().dirtyCount());
        core.onPlayerRespawn(deadId);
        assertEquals(0, api.state(deadId).snapshot().inner().dirtyPixels());
    }

    // 就绪监听器触发离场卸载后，剩余就绪监听器与平台就绪事件不得继续派发
    @Test
    void playerReadyStopsRemainingListenersAfterUnload() {
        Object owner = new Object();
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();
        AtomicInteger listener2Calls = new AtomicInteger();
        AtomicInteger unloadCalls = new AtomicInteger();

        bridge.addPlayer(id);
        bridge.platformReadyListeners = true;
        api.events().onPlayerReady(owner, pid -> core.onPlayerLeave(pid));
        api.events().onPlayerReady(owner, pid -> listener2Calls.incrementAndGet());
        api.events().onPlayerUnload(owner, pid -> unloadCalls.incrementAndGet());

        core.onPlayerJoin(id);
        assertEquals(1, unloadCalls.get());
        assertEquals(0, listener2Calls.get());
        assertTrue(bridge.platformReadyEvents.isEmpty());
        assertEquals(StateResult.Status.OFFLINE, api.state(id).status());
    }

    // 存在 Java 就绪监听器且在回调内修改状态时，平台就绪事件必须拿到修改后的最新快照
    @Test
    void platformReadyReceivesUpdatedSnapshotAfterJavaReadyMutation() {
        Object owner = new Object();
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();
        PlayerSnapshot readySnapshot;

        bridge.addPlayer(id);
        bridge.platformReadyListeners = true;
        api.events().onStateChanged(owner, change -> {});
        api.events().onPlayerReady(owner, pid -> api.actions().setCoverage(pid, 0.6));

        core.onPlayerJoin(id);
        assertEquals(1, bridge.platformReadyEvents.size());
        readySnapshot = bridge.platformReadyEvents.get(0);
        assertTrue(readySnapshot.exposedCoverage() > 0.0);
        assertTrue(readySnapshot.revision() > 0L);
    }

    // 一次性 Java 就绪监听器注销自身并修改状态后，平台就绪事件必须拿到修改后的最新快照
    @Test
    void platformReadyReceivesUpdatedSnapshotAfterOneShotJavaReadyListenerClosesSelf() {
        Object owner = new Object();
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();
        AtomicReference<Registration> reg = new AtomicReference<>();
        PlayerSnapshot readySnapshot;

        bridge.addPlayer(id);
        bridge.platformReadyListeners = true;
        api.events().onStateChanged(owner, change -> {});
        reg.set(api.events().onPlayerReady(owner, pid -> {
            reg.get().close();
            api.actions().setCoverage(pid, 0.6);
        }));

        core.onPlayerJoin(id);
        assertEquals(1, bridge.platformReadyEvents.size());
        readySnapshot = bridge.platformReadyEvents.get(0);
        assertTrue(readySnapshot.exposedCoverage() > 0.0);
        assertTrue(readySnapshot.revision() > 0L);
    }

    // Java 监听器内关闭核心后，后续平台状态与卸载事件均不得再派发
    @Test
    void closingApiInsideJavaListenersSuppressesPlatformUnloadAndStateEvents() {
        Object stateOwner = new Object();
        Object unloadOwner = new Object();
        UUID statePlayer = UUID.randomUUID();
        UUID unloadPlayer = UUID.randomUUID();
        TestBridge stateBridge = new TestBridge();
        TestBridge unloadBridge = new TestBridge();
        DirtyShoeServerCore stateCore = new DirtyShoeServerCore(stateBridge, new MemoryStorage());
        DirtyShoeServerCore unloadCore = new DirtyShoeServerCore(unloadBridge, new MemoryStorage());

        stateBridge.addPlayer(statePlayer);
        stateBridge.platformStateListeners = true;
        stateCore.onPlayerJoin(statePlayer);
        stateCore.api().events().onStateChanged(stateOwner, change -> stateCore.close());
        stateCore.api().actions().setCoverage(statePlayer, 0.5);
        assertTrue(stateBridge.platformStateEvents.isEmpty());

        unloadBridge.addPlayer(unloadPlayer);
        unloadBridge.platformUnloadListeners = true;
        unloadCore.onPlayerJoin(unloadPlayer);
        unloadCore.api().events().onPlayerUnload(unloadOwner, pid -> unloadCore.close());
        unloadCore.onPlayerLeave(unloadPlayer);
        assertTrue(unloadBridge.platformUnloadEvents.isEmpty());
    }

    // 所有公开 API 入口在非主线程调用时均须抛出状态异常
    @Test
    void allPublicApiEntryPointsEnforcePrimaryThread() {
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();

        bridge.primaryThread = false;
        assertThrows(IllegalStateException.class, api::apiVersion);
        assertThrows(IllegalStateException.class, api::isOpen);
        assertThrows(IllegalStateException.class, api::actions);
        assertThrows(IllegalStateException.class, api::modifiers);
        assertThrows(IllegalStateException.class, api::events);
        assertThrows(IllegalStateException.class, api::environment);
    }

    // 清洗钩子内死亡并立即重生须中止剩余介质与浑水浸染，不得修改共享护甲层
    @Test
    void washHookDeathAndImmediateRespawnAbortsRemainingContactsWithoutMutatingArmor() {
        double beforeDepth;
        String bootsId;
        Object owner = new Object();
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();
        TestBridge.PlayerState state = bridge.addPlayer(id);
        AtomicInteger hook1Calls = new AtomicInteger();
        AtomicInteger hook2Calls = new AtomicInteger();

        state.hasBoots = true;
        state.z = -0.6;
        core.onPlayerJoin(id);
        assertEquals(ActionResult.Status.APPLIED, api.actions().applyStain(
            id, new StainSpec(0x885522, 100, 8.0, false, StainSpec.TargetMask.BOOTS)
        ).status());
        bootsId = state.armorIds[SoilActions.SlotKind.BOOTS];
        assertNotNull(bootsId);
        beforeDepth = api.state(id).snapshot().boots().totalDepth();
        assertTrue(beforeDepth > 0.0);
        // 先完成一次无接触定位，确保下一步位移足以同时触发清洗与浑水浸染
        core.tick();

        state.mediumLookup = (bx, by, bz, out) -> {
            if (by != 0) return;
            if (bx >= 0) {
                out.setFire(by);
                out.fluid = LegKinematics.Medium.WATER;
            } else {
                // 组合水体与浑水标记以模拟浸染接触
                out.fluid = LegKinematics.Medium.WATER | LegKinematics.Medium.DIRTY_WATER;
            }
            out.fluidBottom = by;
            out.fluidTop = by + 1.0;
        };
        state.inWater = true;
        state.z = 0.0;
        api.events().beforeWash(owner, ctx -> {
            hook1Calls.incrementAndGet();
            core.onPlayerDeath(id);
            core.onPlayerRespawn(id);
            return WashDecision.Const.DEFAULT;
        });
        api.events().beforeWash(owner, ctx -> {
            hook2Calls.incrementAndGet();
            return WashDecision.Const.DEFAULT;
        });

        core.tick();
        assertEquals(1, hook1Calls.get());
        assertEquals(0, hook2Calls.get());
        assertEquals(beforeDepth, api.state(id).snapshot().boots().totalDepth(), 1e-9);
        assertEquals(beforeDepth, totalDepth(core.armorData(bootsId)), 1e-9);
    }

    // 清洗钩子内关闭核心 API 须中止剩余介质与浑水浸染，不得修改共享护甲层
    @Test
    void washHookClosingApiAbortsRemainingContactsWithoutMutatingArmor() {
        double beforeDepth;
        String bootsId;
        Object owner = new Object();
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();
        TestBridge.PlayerState state = bridge.addPlayer(id);
        AtomicInteger hook1Calls = new AtomicInteger();
        AtomicInteger hook2Calls = new AtomicInteger();

        state.hasBoots = true;
        state.z = -0.6;
        core.onPlayerJoin(id);
        assertEquals(ActionResult.Status.APPLIED, api.actions().applyStain(
            id, new StainSpec(0x885522, 100, 8.0, false, StainSpec.TargetMask.BOOTS)
        ).status());
        bootsId = state.armorIds[SoilActions.SlotKind.BOOTS];
        assertNotNull(bootsId);
        beforeDepth = api.state(id).snapshot().boots().totalDepth();
        assertTrue(beforeDepth > 0.0);
        core.tick();

        state.mediumLookup = (bx, by, bz, out) -> {
            if (by != 0) return;
            if (bx >= 0) {
                out.setFire(by);
                out.fluid = LegKinematics.Medium.WATER;
            } else {
                // 组合水体与浑水标记以模拟浸染接触
                out.fluid = LegKinematics.Medium.WATER | LegKinematics.Medium.DIRTY_WATER;
            }
            out.fluidBottom = by;
            out.fluidTop = by + 1.0;
        };
        state.inWater = true;
        state.z = 0.0;
        api.events().beforeWash(owner, ctx -> {
            hook1Calls.incrementAndGet();
            core.close();
            return WashDecision.Const.DEFAULT;
        });
        api.events().beforeWash(owner, ctx -> {
            hook2Calls.incrementAndGet();
            return WashDecision.Const.DEFAULT;
        });

        core.tick();
        assertEquals(1, hook1Calls.get());
        assertEquals(0, hook2Calls.get());
        assertEquals(0, core.playerData(id).inner().dirtyCount());
        assertEquals(beforeDepth, totalDepth(core.armorData(bootsId)), 1e-9);
    }

    // 配置重载第一轮同步命令树期间移除另一名玩家不得抛出并发修改异常
    @Test
    void commandReloadSyncCommandsLeavingOtherPlayerDoesNotThrowCme() {
        UUID playerA = UUID.randomUUID();
        UUID playerB = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();
        AtomicBoolean left = new AtomicBoolean();

        bridge.addPlayer(playerA);
        bridge.addPlayer(playerB);
        core.onPlayerJoin(playerA);
        core.onPlayerJoin(playerB);
        bridge.syncCommandsHook = uuid -> {
            if (uuid.equals(playerA) && left.compareAndSet(false, true)) {
                core.onPlayerLeave(playerB);
            }
        };

        assertTrue(core.commandReload(null));
        assertTrue(left.get());
        assertEquals(StateResult.Status.READY, api.state(playerA).status());
        assertEquals(StateResult.Status.OFFLINE, api.state(playerB).status());
    }

    // 水体规则回调使当前会话失效后须立即停止后续规则与剩余方块格采样
    @Test
    void waterRuleSessionInvalidationStopsRemainingRulesAndBlocks() {
        Object owner = new Object();
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();
        TestBridge.PlayerState state = bridge.addPlayer(id);
        AtomicInteger rule1Calls = new AtomicInteger();
        AtomicInteger rule2Calls = new AtomicInteger();

        state.inWater = true;
        state.mediumLookup = (bx, by, bz, out) -> {
            if (by != 0) return;
            core.applyWaterDecision("minecraft:overworld", "world-overworld", bx, by, bz, false, 0, out);
            out.fluidBottom = by;
            out.fluidTop = by + 1.0;
        };
        core.onPlayerJoin(id);
        api.environment().registerWaterRule(owner, "leave_self", ctx -> {
            rule1Calls.incrementAndGet();
            core.onPlayerLeave(id);
            return WaterDecision.dirty(0x334455);
        });
        api.environment().registerWaterRule(owner, "never_called", ctx -> {
            rule2Calls.incrementAndGet();
            return WaterDecision.Const.DEFAULT;
        });

        core.tick();
        assertEquals(1, rule1Calls.get());
        assertEquals(0, rule2Calls.get());
        assertEquals(StateResult.Status.OFFLINE, api.state(id).status());
    }

    // 水体规则首次回调动态注册修饰器提供者时必须收到非空上下文且本步倍率生效
    @Test
    void waterRuleDynamicallyRegisteringModifierProviderReceivesNonNullContext() {
        double baseMultiplier;
        Object owner = new Object();
        UUID baseId = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();
        TestBridge.PlayerState baseState = bridge.addPlayer(baseId);
        TestBridge.PlayerState state = bridge.addPlayer(id);
        AtomicBoolean registered = new AtomicBoolean();
        AtomicBoolean seenNull = new AtomicBoolean();
        AtomicInteger providerCalls = new AtomicInteger();

        // 先在无动态修饰器状态下采集同款水体环境的基础倍率作为精确对照
        baseState.inWater = true;
        baseState.mediumLookup = (bx, by, bz, out) -> {
            if (by != 0) return;
            core.applyWaterDecision("minecraft:overworld", "world-overworld", bx, by, bz, false, 0, out);
            out.fluidBottom = by;
            out.fluidTop = by + 1.0;
        };
        core.onPlayerJoin(baseId);
        core.tick();
        baseMultiplier = api.state(baseId).snapshot().currentMultiplier();
        core.onPlayerLeave(baseId);

        state.inWater = true;
        state.mediumLookup = (bx, by, bz, out) -> {
            if (by != 0) return;
            core.applyWaterDecision("minecraft:overworld", "world-overworld", bx, by, bz, false, 0, out);
            out.fluidBottom = by;
            out.fluidTop = by + 1.0;
        };
        core.onPlayerJoin(id);
        api.environment().registerWaterRule(owner, "dynamic_register", ctx -> {
            if (registered.compareAndSet(false, true)) {
                api.modifiers().register(owner, "late_provider", modCtx -> {
                    providerCalls.incrementAndGet();
                    if (modCtx == null) seenNull.set(true);
                    return ModifierSet.walkDirt(2.0);
                });
            }
            return WaterDecision.Const.DEFAULT;
        });

        core.tick();
        assertTrue(registered.get());
        assertTrue(providerCalls.get() > 0);
        assertFalse(seenNull.get());
        assertTrue(bridge.warnings.isEmpty());
        // 按基础倍率核对动态修饰后的结果
        assertEquals(baseMultiplier * 2.0, api.state(id).snapshot().currentMultiplier(), 1e-9);
    }

    // 卸载回调内重入登录时不得覆盖新会话或泄漏旧作用域修饰器句柄
    @Test
    void reentrantJoinInsidePlayerUnloadDoesNotLeakOrphanedScope() {
        Object owner = new Object();
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();
        List<Registration> scopes = new ArrayList<>();
        AtomicReference<Registration> unloadReg = new AtomicReference<>();

        bridge.addPlayer(id);
        api.events().onPlayerReady(owner, pid ->
            scopes.add(api.modifiers().attach(owner, pid, "scoped", ModifierSet.walkDirt(2.0))));
        unloadReg.set(api.events().onPlayerUnload(owner, pid -> {
            unloadReg.get().close();
            core.onPlayerJoin(pid);
        }));

        core.onPlayerJoin(id);
        assertEquals(1, scopes.size());
        core.onPlayerJoin(id);
        core.onPlayerLeave(id);
        assertEquals(0, core.sessionCount());
        assertEquals(2, scopes.size());
        for (Registration scope : scopes) {
            assertFalse(scope.isActive());
        }
    }

    // 嵌套触发状态变化事件时须按修订号先后顺序向全部后续监听器与平台总线派发
    @Test
    void nestedStateChangeDeliversEventsInChronologicalRevisionOrder() {
        Object owner = new Object();
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();
        List<Long> listener2Revisions = new ArrayList<>();
        List<Long> platformRevisions = new ArrayList<>();
        List<Double> listener2Coverages = new ArrayList<>();
        List<Double> platformCoverages = new ArrayList<>();

        bridge.addPlayer(id);
        bridge.platformStateListeners = true;
        api.events().onStateChanged(owner, change -> {
            if (change.current().exposedCoverage() >= 0.5) {
                api.actions().clearSkin(id);
            }
        });
        api.events().onStateChanged(owner, change -> {
            listener2Revisions.add(change.current().revision());
            listener2Coverages.add(change.current().exposedCoverage());
        });

        core.onPlayerJoin(id);
        assertEquals(ActionResult.Status.APPLIED, api.actions().setCoverage(id, 0.5).status());
        for (StateChange event : bridge.platformStateEvents) {
            platformRevisions.add(event.current().revision());
            platformCoverages.add(event.current().exposedCoverage());
        }
        assertEquals(List.of(1L, 2L), listener2Revisions);
        assertEquals(List.of(1L, 2L), platformRevisions);
        assertTrue(listener2Coverages.get(0) >= 0.5);
        assertEquals(0.0, listener2Coverages.get(1), 1e-9);
        assertTrue(platformCoverages.get(0) >= 0.5);
        assertEquals(0.0, platformCoverages.get(1), 1e-9);
    }

    // 后续清洗介质回调触发离场时不得提前改动共享护甲或写入行走沾灰
    @Test
    void washHookLaterMediumLeaveDoesNotMutateSharedArmorFromEarlierMedium() {
        double beforeDepth;
        String bootsId;
        Object owner = new Object();
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();
        TestBridge.PlayerState state = bridge.addPlayer(id);
        AtomicBoolean sawFire = new AtomicBoolean();
        AtomicBoolean sawWaterWalk = new AtomicBoolean();

        state.hasBoots = true;
        state.groundFactor = 50.0;
        state.z = -0.6;
        core.onPlayerJoin(id);
        assertEquals(ActionResult.Status.APPLIED, api.actions().applyStain(
            id, new StainSpec(0x885522, 100, 8.0, false, StainSpec.TargetMask.BOOTS)
        ).status());
        bootsId = state.armorIds[SoilActions.SlotKind.BOOTS];
        assertNotNull(bootsId);
        beforeDepth = api.state(id).snapshot().boots().totalDepth();
        assertTrue(beforeDepth > 0.0);
        // 先完成定位，使下一步同时触发火焰、清水行走与高倍率地面位移
        core.tick();

        state.mediumLookup = (bx, by, bz, out) -> {
            if (by != 0) return;
            if (bx >= 0) {
                out.setFire(by);
                out.fluid = LegKinematics.Medium.WATER;
            } else {
                out.fluid = LegKinematics.Medium.WATER;
            }
            out.fluidBottom = by;
            out.fluidTop = by + 1.0;
        };
        state.inWater = true;
        state.z = 0.0;
        api.events().beforeWash(owner, ctx -> {
            if (ctx.medium() == WashContext.Medium.FIRE) {
                sawFire.set(true);
            } else if (ctx.medium() == WashContext.Medium.WATER_WALK) {
                sawWaterWalk.set(true);
                core.onPlayerLeave(id);
            }
            return WashDecision.Const.DEFAULT;
        });

        core.tick();
        assertTrue(sawFire.get());
        assertTrue(sawWaterWalk.get());
        assertEquals(StateResult.Status.OFFLINE, api.state(id).status());
        assertEquals(beforeDepth, totalDepth(core.armorData(bootsId)), 1e-9);
        assertNull(core.playerData(id));
    }

    // 卸载回调内重入登录必须延迟到全部卸载监听器完成后执行，确保顺序严格为先卸载后就绪
    @Test
    void reentrantJoinInsidePlayerUnloadDeliversUnloadBeforeReady() {
        Object ownerA = new Object();
        Object ownerB = new Object();
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();
        List<String> events = new ArrayList<>();
        AtomicReference<Registration> unloadRegA = new AtomicReference<>();
        AtomicReference<Registration> scopeRef = new AtomicReference<>();

        bridge.addPlayer(id);
        unloadRegA.set(api.events().onPlayerUnload(ownerA, pid -> {
            unloadRegA.get().close();
            core.onPlayerJoin(pid);
        }));
        api.events().onPlayerReady(ownerB, pid -> {
            events.add("ready");
            scopeRef.set(api.modifiers().attach(ownerB, pid, "wet", ModifierSet.wetLevel(3)));
        });
        api.events().onPlayerUnload(ownerB, pid -> {
            events.add("unload");
            if (scopeRef.get() != null) scopeRef.get().close();
        });

        core.onPlayerJoin(id);
        events.clear();
        core.onPlayerJoin(id);
        assertEquals(List.of("unload", "ready"), events);
        assertNotNull(scopeRef.get());
        assertTrue(scopeRef.get().isActive());
        core.tick();
        assertTrue(api.state(id).snapshot().climate().scopedWet() > 0.0);
        core.onPlayerLeave(id);
        assertFalse(scopeRef.get().isActive());
    }

    // SelfState 编解码必须拒绝越界、负数与非有限倍率并放行合法边界值
    @Test
    void selfStateProtocolRejectsOutOfRangeMetrics() throws IOException {
        double maxGround = PlayerSimulation.RuntimeModifiers.Const.MAX_DIRT_MULTIPLIER;
        double maxDirtRate = SurfaceRules.Const.MAX_FACTOR;
        double[] badGrounds = {Double.MAX_VALUE, maxGround + 1.0, -0.01, Double.NaN, Double.POSITIVE_INFINITY};
        double[] badCurrents = {Double.MAX_VALUE, 1e15, -0.01, Double.NaN, Double.POSITIVE_INFINITY};
        double[] badDirtRates = {Double.MAX_VALUE, maxDirtRate + 1.0, -0.01, Double.NaN, Double.POSITIVE_INFINITY};
        Climate.Snapshot climate = new Climate().snapshot();
        DirtyShoeProtocol.SelfState valid;
        DirtyShoeProtocol.SelfState decoded;

        for (double bad : badGrounds) {
            assertThrows(IOException.class, () -> DirtyShoeProtocol.encode(
                new DirtyShoeProtocol.SelfState(climate, bad, 1.0, 1.0, true, 0.0, 0.0)
            ));
            assertThrows(IOException.class, () -> DirtyShoeProtocol.decodeServer(
                rawSelfStateFrame(climate, bad, 1.0, 1.0)
            ));
        }
        for (double bad : badCurrents) {
            assertThrows(IOException.class, () -> DirtyShoeProtocol.encode(
                new DirtyShoeProtocol.SelfState(climate, 1.0, bad, 1.0, true, 0.0, 0.0)
            ));
            assertThrows(IOException.class, () -> DirtyShoeProtocol.decodeServer(
                rawSelfStateFrame(climate, 1.0, bad, 1.0)
            ));
        }
        for (double bad : badDirtRates) {
            assertThrows(IOException.class, () -> DirtyShoeProtocol.encode(
                new DirtyShoeProtocol.SelfState(climate, 1.0, 1.0, bad, true, 0.0, 0.0)
            ));
            assertThrows(IOException.class, () -> DirtyShoeProtocol.decodeServer(
                rawSelfStateFrame(climate, 1.0, 1.0, bad)
            ));
        }

        valid = new DirtyShoeProtocol.SelfState(climate, maxGround, 1.0, maxDirtRate, true, 0.0, 0.0);
        decoded = (DirtyShoeProtocol.SelfState) DirtyShoeProtocol.decodeServer(DirtyShoeProtocol.encode(valid));
        assertEquals(maxGround, decoded.ground(), 1e-9);
        assertEquals(1.0, decoded.currentMultiplier(), 1e-9);
        assertEquals(maxDirtRate, decoded.dirtRateMultiplier(), 1e-9);
    }

    // 异步加载完成开放命令树同步回调时，回调内的 API 写入须完整保留不被存档覆盖
    @Test
    void asyncLoadSyncCommandsApiMutationsArePreserved() {
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        MemoryStorage storage = new MemoryStorage();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        DirtyShoeApi api = core.api();
        TestBridge.PlayerState state = bridge.addPlayer(id);
        AtomicBoolean hookCalled = new AtomicBoolean();
        PlayerSnapshot snap;

        storage.asyncPlayer = true;
        state.hasBoots = true;
        bridge.syncCommandsHook = uuid -> {
            assertEquals(StateResult.Status.READY, api.state(uuid).status());
            assertTrue(api.state(uuid).snapshot().hasBoots());
            assertTrue(api.actions().setCoverage(uuid, 0.8).isSuccess());
            assertTrue(api.actions().setWetEffect(uuid, 2, 20.0, false).isSuccess());
            hookCalled.set(true);
        };
        core.onPlayerJoin(id);
        storage.pendingPlayer.complete(DirtyShoeCodec.PlayerPersistenceData.empty());
        core.tick();

        assertTrue(hookCalled.get());
        snap = api.state(id).snapshot();
        assertTrue(snap.bodyCoverage() > 0.75);
        assertEquals(2, snap.climate().manualWetLevel());
    }

    // 死亡脱装重生后无需等待下一 tick，当帧快照须立即反映无护甲状态
    @Test
    void nakedRespawnImmediatelyReportsNoArmorBeforeNextTick() {
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();
        TestBridge.PlayerState state = bridge.addPlayer(id);
        PlayerSnapshot snap;

        state.hasBoots = true;
        state.hasLeggings = true;
        core.onPlayerJoin(id);
        core.tick();
        core.onPlayerDeath(id);
        state.hasBoots = false;
        state.hasLeggings = false;
        core.onPlayerRespawn(id);

        snap = api.state(id).snapshot();
        assertFalse(snap.hasBoots());
        assertFalse(snap.bootsAvailable());
        assertFalse(snap.hasLeggings());
        assertFalse(snap.leggingsAvailable());
    }

    // 异步护甲分片加载完成前已脱下护甲时，重绑不得发出旧的已穿戴中间事件
    @Test
    void lazyArmorLoadCompletionReflectsUnequippedSlotWithoutSpuriousEvent() {
        Object owner = new Object();
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        MemoryStorage storage = new MemoryStorage();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        DirtyShoeApi api = core.api();
        TestBridge.PlayerState state = bridge.addPlayer(id);
        List<StateChange> events = new ArrayList<>();
        PlayerSnapshot snap;

        storage.lazyArmor = true;
        state.hasBoots = true;
        state.armorIds[SoilActions.SlotKind.BOOTS] = UUID.randomUUID().toString();
        core.onPlayerJoin(id);
        core.tick();
        state.hasBoots = false;
        state.armorIds[SoilActions.SlotKind.BOOTS] = null;
        api.events().onStateChanged(owner, change -> {
            if (change.cause() == StateChange.Cause.ARMOR || change.cause() == StateChange.Cause.PHYSICS) {
                events.add(change);
            }
        });
        storage.pendingArmor.complete(new SoilLayer());
        core.tick();

        assertFalse(events.isEmpty());
        for (StateChange change : events) {
            assertFalse(change.current().hasBoots());
        }
        snap = api.state(id).snapshot();
        assertFalse(snap.hasBoots());
        assertFalse(snap.bootsAvailable());
    }

    // 无监听器时入服后再挂接平台监听，经 commandCurrent 切换护甲开关须捕获状态基线
    @Test
    void commandCurrentArmorCheckChangeCapturesPlatformStateBaseline() {
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        StateChange change;

        bridge.addPlayer(id);
        core.onPlayerJoin(id);
        core.tick();
        bridge.platformStateListeners = true;
        bridge.config.armorCheck = false;
        assertTrue(core.commandCurrent(id));
        core.tick();

        assertEquals(1, bridge.platformStateEvents.size());
        change = bridge.platformStateEvents.get(0);
        assertTrue(change.previous().armorCheck());
        assertFalse(change.current().armorCheck());
    }

    // 未认证玩家权限变化触发命令树同步时关闭核心，禁止后续握手与状态发包
    @Test
    void closingApiInsideTickPermissionSyncSuppressesSubsequentPackets() {
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        TestBridge.PlayerState state = bridge.addPlayer(id);

        core.onPlayerJoin(id);
        core.tick();
        assertFalse(core.api().state(id).snapshot().authenticated());
        state.op = true;
        bridge.syncCommandsHook = uuid -> {
            core.close();
            bridge.sent.clear();
        };
        core.tick();

        assertFalse(core.api().isOpen());
        assertTrue(bridge.sent.isEmpty());
    }

    // 重载期间同步命令树时关闭核心，重载应中止且不再发包
    @Test
    void closingApiInsideCommandReloadSyncSuppressesSubsequentPackets() {
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());

        bridge.addPlayer(id);
        core.onPlayerJoin(id);
        authenticate(core, id);
        assertTrue(core.api().state(id).snapshot().authenticated());
        bridge.syncCommandsHook = uuid -> {
            core.close();
            bridge.sent.clear();
        };

        assertFalse(core.commandReload(null));
        assertFalse(core.api().isOpen());
        assertTrue(bridge.sent.isEmpty());
    }

    // 核心关闭后重新注册通道不得触发握手发包
    @Test
    void channelChangedAfterCloseDoesNotSendPackets() {
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());

        bridge.addPlayer(id);
        core.onPlayerJoin(id);
        authenticate(core, id);
        assertTrue(core.api().state(id).snapshot().authenticated());
        core.close();
        bridge.sent.clear();
        core.channelChanged(id, true);

        assertTrue(bridge.sent.isEmpty());
    }

    // 所有者注销后，连续空采样也应清除会话临时干湿效果
    @Test
    void nullSampleClearsUnregisteredScopedClimate() {
        Object owner = new Object();
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();
        PlayerSnapshot snap;

        bridge.addPlayer(id);
        core.onPlayerJoin(id);
        api.modifiers().attach(owner, id, "wet", ModifierSet.wetBonus(0.75));
        api.modifiers().attach(owner, id, "dry", ModifierSet.dryBonus(0.5));
        core.tick();
        snap = api.state(id).snapshot();
        assertTrue(snap.climate().scopedWet() > 0.0);
        assertTrue(snap.climate().scopedDry() > 0.0);

        api.unregisterOwner(owner);
        bridge.returnNullSample = true;
        for (int i = 0; i < 3; i++) {
            core.tick();
            snap = api.state(id).snapshot();
            assertEquals(0.0, snap.climate().scopedWet());
            assertEquals(0.0, snap.climate().scopedDry());
        }
    }

    // 空采样保留仍挂载的会话修饰器并跳过动态提供器
    @Test
    void nullSamplePreservesActiveScopedModifiersWithoutCallingProviders() {
        Object owner = new Object();
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();
        AtomicInteger providerCalls = new AtomicInteger();

        bridge.addPlayer(id);
        core.onPlayerJoin(id);
        api.modifiers().register(owner, "global", ctx -> {
            providerCalls.incrementAndGet();
            assertNotNull(ctx);
            return ModifierSet.Const.NONE;
        });
        api.modifiers().attach(owner, id, "wet", ModifierSet.wetBonus(0.75));
        bridge.returnNullSample = true;
        core.tick();

        assertEquals(0, providerCalls.get());
        assertEquals(0.75, api.state(id).snapshot().climate().scopedWet());
    }

    // 空采样状态监听器关闭 API 后，后续不得继续发送自身状态或远端视觉同步包
    @Test
    void nullSampleStateListenerClosingApiSuppressesSubsequentSyncPackets() {
        Object owner = new Object();
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();
        AtomicBoolean closed = new AtomicBoolean();
        List<DirtyShoeProtocol.Message> messages;

        bridge.addPlayer(id);
        core.onPlayerJoin(id);
        authenticate(core, id);
        assertEquals(ActionResult.Status.APPLIED, api.actions().setWetEffect(id, 2, 0.05, false).status());
        bridge.returnNullSample = true;
        api.events().onStateChanged(owner, change -> {
            if (closed.compareAndSet(false, true)) {
                core.close();
                bridge.sent.get(id).clear();
            }
        });
        core.tick();

        assertTrue(closed.get());
        assertFalse(api.isOpen());
        messages = bridge.sent.get(id);
        assertTrue(messages.stream().noneMatch(msg ->
            msg instanceof DirtyShoeProtocol.SelfState || msg instanceof DirtyShoeProtocol.RemoteVisual));
    }

    // 平台权威控制裤腿显隐时，入服前携带开启裤腿的握手遮罩不得导致首帧虚假外层变更
    @Test
    void platformAuthorityPantsVisibilityDoesNotEmitSpuriousFirstTickChange() {
        Object owner = new Object();
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();
        TestBridge.PlayerState state = bridge.addPlayer(id);
        SoilState maskState = new SoilState(1L);
        SkinMask mask;
        AtomicInteger events = new AtomicInteger();

        state.leftOuter = false;
        state.rightOuter = false;
        maskState.leftOuter = true;
        maskState.rightOuter = true;
        Arrays.fill(maskState.outer.original, SoilLayer.Const.DEFAULT_ORIGINAL_ARGB);
        mask = SkinMask.capture(maskState);
        core.onMessage(id, new DirtyShoeProtocol.ClientHello(DirtyShoeProtocol.Const.PROTOCOL_VERSION, mask));
        api.events().onStateChanged(owner, change -> events.incrementAndGet());
        core.onPlayerJoin(id);

        assertEquals(0, api.state(id).snapshot().outer().validPixels());
        core.tick();
        assertEquals(0, events.get());
    }

    // 传入空降雨配置连续步进模拟应复用默认只读参数并正常推进沾灰
    @Test
    void nullRainSettingsStepSucceedsWithDefaultReuse() {
        SoilState soil = new SoilState(1L);
        Climate climate = new Climate();
        PlayerSimulation sim = new PlayerSimulation(soil, climate, 2L);
        DirtyShoeConfig.ActionSettings actions = new DirtyShoeConfig.ActionSettings();
        PlayerSimulation.StepInput first = new PlayerSimulation.StepInput(
            0.0, 0.0, 0.0, true, false, false, false, false, true, true, true,
            1.0, 0.0, 0.0, 0.0, null, actions, 1.0, null, false, null
        );
        PlayerSimulation.StepInput second = new PlayerSimulation.StepInput(
            2.0, 0.0, 0.0, true, false, false, false, false, true, true, true,
            1.0, 1.0, 0.0, 0.0, null, actions, 1.0, null, false, null
        );

        sim.step(first);
        sim.step(second);
        assertEquals(1.0, sim.rain, 1e-9);
        assertTrue(soil.dustBudget() > 0.0 || soil.inner.dirtyCount() > 0);
    }

    // 构造未压缩 SelfState 原始协议帧以绕过发送端校验直测解码上界
    private static byte[] rawSelfStateFrame(Climate.Snapshot climate, double ground, double current, double dirtRate) throws IOException {
        byte[] body;
        byte[] frame;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);

        DirtyShoeCodec.writeClimate(out, climate);
        out.writeDouble(ground);
        out.writeDouble(current);
        out.writeDouble(dirtRate);
        out.writeBoolean(true);
        out.writeDouble(0.0);
        out.writeDouble(0.0);
        out.flush();
        body = bytes.toByteArray();
        frame = new byte[2 + body.length];
        frame[0] = (byte) DirtyShoeProtocol.Opcode.SELF_STATE;
        frame[1] = (byte) DirtyShoeProtocol.Const.COMPRESS_OFF;
        System.arraycopy(body, 0, frame, 2, body.length);
        return frame;
    }

    // 累加单层脏污像素深度用于护甲未改动断言
    private static double totalDepth(SoilLayer layer) {
        double sum = 0.0;

        assertNotNull(layer);
        for (float d : layer.depth) {
            // 累计当前像素深度
            sum += d;
        }
        return sum;
    }

    // 临时捕获动态地表规则入参供断言
    private record ModifierContextRef(String dimensionKey, double baseFactor) {}

    // 先收到拒绝策略，再临时提权以触发权限刷新
    private static void prepareRevocation(DirtyShoeServerCore core, TestBridge bridge, UUID id) {
        authenticate(core, id);
        core.onMessage(id, new DirtyShoeProtocol.ClientFeatures(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
        assertTrue(bridge.sent.get(id).stream().anyMatch(message ->
            message instanceof DirtyShoeProtocol.ClientFeaturePolicy policy
                && policy.allowedFlags() == DirtyShoeProtocol.Feature.NONE));
        bridge.sent.get(id).clear();
        bridge.players.get(id).op = true;
    }

    // 确认回调已撤权且后续下行没有任何授权策略
    private static void assertNoGrant(TestBridge bridge, UUID id) {
        assertFalse(bridge.players.get(id).op);
        assertFalse(bridge.sent.get(id).stream().anyMatch(message ->
            message instanceof DirtyShoeProtocol.ClientFeaturePolicy policy
                && policy.allowedFlags() != DirtyShoeProtocol.Feature.NONE));
    }

    // 命令树同步回调撤权后不得沿用旧授权
    @Test
    void syncCommandsCallbackRevokingPermissionDoesNotSendGrantPolicy() {
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        TestBridge.PlayerState state = bridge.addPlayer(id);

        core.onPlayerJoin(id);
        prepareRevocation(core, bridge, id);
        bridge.syncCommandsHook = uuid -> state.op = false;
        core.tick();
        assertNoGrant(bridge, id);
    }

    // 修饰器回调撤权后不得沿用旧授权
    @Test
    void modifierProviderRevokingPermissionDoesNotSendGrantPolicy() {
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        TestBridge.PlayerState state = bridge.addPlayer(id);

        core.onPlayerJoin(id);
        prepareRevocation(core, bridge, id);
        core.api().modifiers().register(bridge, "revoke", ctx -> {
            state.op = false;
            return ModifierSet.Const.NONE;
        });
        core.tick();
        assertNoGrant(bridge, id);
    }

    // 权限刷新时死亡重生应中止本帧物理并在下一帧恢复
    @Test
    void permissionCallbackDeathRespawnAbortsStepWithoutCallingProviders() {
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        TestBridge.PlayerState state = bridge.addPlayer(id);
        AtomicInteger providers = new AtomicInteger();

        core.onPlayerJoin(id);
        core.api().modifiers().register(bridge, "wet", ctx -> {
            providers.incrementAndGet();
            return ModifierSet.wetBonus(0.75);
        });
        state.op = true;
        bridge.syncCommandsHook = uuid -> {
            core.onPlayerDeath(uuid);
            core.onPlayerRespawn(uuid);
        };
        core.tick();
        assertEquals(0, providers.get());
        assertEquals(0.0, core.api().state(id).snapshot().climate().scopedWet());
        core.tick();
        assertEquals(1, providers.get());
    }

    // 覆盖水体规则内离场、关闭和死亡重生导致的采样中止
    @Test
    void waterRuleInvalidationStopsRemainingBlockLookups() {
        verifyLookupStops(DirtyShoeServerCore::onPlayerLeave);
        verifyLookupStops((core, id) -> core.close());
        verifyLookupStops((core, id) -> {
            core.onPlayerDeath(id);
            core.onPlayerRespawn(id);
        });
    }

    // 在首条规则中记录平台查询次数，失效后不得继续查询
    private static void verifyLookupStops(BiConsumer<DirtyShoeServerCore, UUID> invalidate) {
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        TestBridge.PlayerState state = bridge.addPlayer(id);
        AtomicInteger lookups = new AtomicInteger();
        AtomicInteger atInvalidation = new AtomicInteger();

        state.inWater = true;
        state.mediumLookup = (x, y, z, cell) -> {
            lookups.incrementAndGet();
            core.applyWaterDecision(state.dimensionKey, state.worldKey, x, y, z, false, 0, cell);
        };
        core.onPlayerJoin(id);
        core.api().environment().registerWaterRule(bridge, "invalidate", ctx -> {
            assertTrue(atInvalidation.compareAndSet(0, lookups.get()));
            invalidate.accept(core, id);
            return WaterDecision.Const.DEFAULT;
        });
        core.tick();
        assertTrue(atInvalidation.get() > 0);
        assertEquals(atInvalidation.get(), lookups.get());
    }

    // 嵌套清除皮肤时各操作回执应对应各自的状态事件
    @Test
    void nestedApiActionResultRevisionMatchesOwnEvent() {
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        DirtyShoeApi api = core.api();
        List<Long> revisions = new ArrayList<>();
        AtomicReference<ActionResult> inner = new AtomicReference<>();
        ActionResult outer;

        bridge.addPlayer(id);
        core.onPlayerJoin(id);
        api.events().onStateChanged(bridge, change -> {
            revisions.add(change.current().revision());
            if (revisions.size() == 1) inner.set(api.actions().clearSkin(id));
        });
        outer = api.actions().setCoverage(id, 0.5);
        assertEquals(List.of(1L, 2L), revisions);
        assertEquals(1L, outer.revision());
        assertEquals(2L, inner.get().revision());
    }

    // 同等级手动效果切换时长时，连续操作和嵌套操作都应保留各自的修订号
    @Test
    void nestedManualDurationChangePublishesOwnRevision() {
        verifyManualDuration(true, false);
        verifyManualDuration(false, false);
        verifyManualDuration(true, true);
        verifyManualDuration(false, true);
    }

    // 对照有限时长与永久效果的事件快照和操作结果
    private static void verifyManualDuration(boolean wet, boolean nested) {
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        SoilActions actions = core.api().actions();
        List<StateChange> events = new ArrayList<>();
        AtomicReference<ActionResult> inner = new AtomicReference<>();
        ActionResult outer;
        ActionResult cleared;
        StateChange duration;

        bridge.addPlayer(id);
        core.onPlayerJoin(id);
        core.api().events().onStateChanged(bridge, change -> {
            events.add(change);
            if (nested && events.size() == 1) {
                inner.set(wet ? actions.setWetEffect(id, 2, -1.0, false) : actions.setDryEffect(id, 2, -1.0, false));
            }
        });
        outer = wet ? actions.setWetEffect(id, 2, 10.0, false) : actions.setDryEffect(id, 2, 10.0, false);
        if (!nested) {
            inner.set(wet ? actions.setWetEffect(id, 2, -1.0, false) : actions.setDryEffect(id, 2, -1.0, false));
        }
        assertEquals(1L, outer.revision());
        assertNotNull(inner.get());
        assertEquals(2L, inner.get().revision());
        assertEquals(List.of(1L, 2L), events.stream().map(change -> change.current().revision()).toList());
        duration = events.get(1);
        assertEquals(10.0, wet ? duration.previous().climate().manualWetRemaining() : duration.previous().climate().manualDryRemaining());
        assertEquals(-1.0, wet ? duration.current().climate().manualWetRemaining() : duration.current().climate().manualDryRemaining());
        cleared = wet ? actions.clearWetEffect(id) : actions.clearDryEffect(id);
        assertEquals(3L, cleared.revision());
        assertEquals(List.of(1L, 2L, 3L), events.stream().map(change -> change.current().revision()).toList());
    }

    // 首个目标的状态回调关闭核心后应停止批量写入和回复
    @Test
    void closingInsideBatchCommandStopsRemainingTargets() {
        UUID playerA = UUID.randomUUID();
        UUID playerB = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        List<String> replies = new ArrayList<>();

        bridge.addPlayer(playerA);
        bridge.addPlayer(playerB);
        core.onPlayerJoin(playerA);
        core.onPlayerJoin(playerB);
        assertEquals(0.0, core.api().state(playerA).snapshot().bodyCoverage());
        assertEquals(0.0, core.api().state(playerB).snapshot().bodyCoverage());
        core.api().events().onStateChanged(bridge, change -> {
            if (playerA.equals(change.current().playerId())) core.close();
        });
        assertFalse(core.commandSetCoverage(null, List.of(playerA, playerB), 1.0, replies::add));
        assertFalse(core.api().isOpen());
        assertTrue(replies.isEmpty());
        assertNoCoverage(core.playerData(playerB));
        assertFalse(core.commandSetCoverage(null, List.of(playerB), 1.0, replies::add));
        assertTrue(replies.isEmpty());
        assertNoCoverage(core.playerData(playerB));
    }

    // 核心关闭后直接核对持久化快照中的内外层覆盖率
    private static void assertNoCoverage(DirtyShoeCodec.PlayerPersistenceData data) {
        assertEquals(0.0, data.inner().coverage(index -> true));
        assertEquals(0.0, data.outer().coverage(index -> true));
    }

    // 已认证且获得血渍授权的玩家在核心关闭后也不能查询或修改状态
    @Test
    void closedCoreRejectsCommandHelpAndStateMutation() {
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());

        bridge.addPlayer(id).op = true;
        core.onPlayerJoin(id);
        authenticate(core, id);
        core.onMessage(id, new DirtyShoeProtocol.ClientFeatures(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
        assertTrue(core.isAuthenticated(id));
        assertTrue(bridge.sent.get(id).stream().anyMatch(message ->
            message instanceof DirtyShoeProtocol.ClientFeaturePolicy policy
                && policy.allowedFlags() == DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
        bridge.chat.clear();
        assertTrue(core.commandHelp(id));
        assertFalse(bridge.chat.isEmpty());
        core.close();
        bridge.chat.clear();
        assertFalse(core.commandHelp(id));
        assertTrue(bridge.chat.isEmpty());
        assertFalse(core.commandCurrent(id));
        assertTrue(bridge.chat.isEmpty());
        assertFalse(core.command(id, "set", "coverage", "100"));
        assertNoCoverage(core.playerData(id));
        assertTrue(bridge.chat.isEmpty());
    }

    // 首次查权期间关闭核心应立即停止权限遍历和客户端同步
    @Test
    void closingInsidePermissionQueryStopsRemainingPermissions() {
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());

        bridge.addPlayer(id);
        core.onPlayerJoin(id);
        bridge.players.get(id).op = true;
        bridge.permissionQueries = 0;
        bridge.syncCommandsCalls = 0;
        bridge.sent.clear();
        bridge.permissionHook = permission -> core.close();
        core.tick();
        assertFalse(core.api().isOpen());
        assertEquals(1, bridge.permissionQueries);
        assertEquals(0, bridge.syncCommandsCalls);
        assertTrue(bridge.sent.isEmpty());
    }

    // 无论玩家是否有权限，查权期间关闭核心都应取消重载和回复
    @Test
    void closingInsideReloadPermissionCheckSuppressesReloadAndReply() {
        verifyReloadPermissionClose(false);
        verifyReloadPermissionClose(true);
    }

    // 分别验证重载授权和拒绝路径的关闭边界
    private static void verifyReloadPermissionClose(boolean op) {
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        List<String> replies = new ArrayList<>();

        bridge.addPlayer(id).op = op;
        core.onPlayerJoin(id);
        bridge.permissionHook = permission -> {
            if (permission == DirtyPermission.RELOAD) core.close();
        };
        assertFalse(core.commandReload(id, replies::add));
        assertFalse(core.api().isOpen());
        assertEquals(0, bridge.reloadCalls);
        assertTrue(replies.isEmpty());
    }

    // 获取在线玩家时关闭核心应阻止本帧继续读取配置
    @Test
    void closingInsideOnlinePlayerQueryStopsConfigRead() {
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());

        bridge.onlinePlayersHook = () -> {
            core.close();
            bridge.configReads = 0;
        };
        core.tick();
        assertFalse(core.api().isOpen());
        assertEquals(0, bridge.configReads);
    }

    // 最后一个配置状态回调关闭接口后不得回复重载结果
    @Test
    void commandReloadLastListenerClosingApiSuppressesReply() {
        UUID id = UUID.randomUUID();
        TestBridge bridge = new TestBridge();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new MemoryStorage());
        List<String> replies = new ArrayList<>();

        bridge.addPlayer(id);
        core.onPlayerJoin(id);
        bridge.toggleArmorOnReload = true;
        core.api().events().onStateChanged(bridge, change -> {
            if (change.cause() == StateChange.Cause.CONFIG) core.close();
        });
        assertFalse(core.commandReload(null, replies::add));
        assertFalse(core.api().isOpen());
        assertTrue(replies.isEmpty());
    }

    // 共享护甲加载完成时首个回调关闭接口应阻止其他玩家重新采样
    @Test
    void finishArmorLoadClosingApiStopsRebindingOtherPlayers() {
        String armorId = UUID.randomUUID().toString();
        TestBridge bridge = new TestBridge();
        MemoryStorage storage = new MemoryStorage();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        TestBridge.PlayerState state;
        AtomicInteger samplesAtClose = new AtomicInteger();

        storage.lazyArmor = true;
        for (UUID id : List.of(UUID.randomUUID(), UUID.randomUUID())) {
            state = bridge.addPlayer(id);
            state.hasBoots = true;
            state.armorIds[SoilActions.SlotKind.BOOTS] = armorId;
            core.onPlayerJoin(id);
        }
        core.tick();
        core.api().events().onStateChanged(bridge, change -> {
            if (change.cause() == StateChange.Cause.ARMOR) {
                core.close();
                samplesAtClose.set(bridge.playerSamples);
            }
        });
        assertTrue(storage.pendingArmor.complete(new SoilLayer()));
        core.tick();
        assertFalse(core.api().isOpen());
        assertEquals(samplesAtClose.get(), bridge.playerSamples);
    }
}
