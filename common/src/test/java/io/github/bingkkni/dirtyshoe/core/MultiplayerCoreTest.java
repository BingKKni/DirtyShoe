package io.github.bingkkni.dirtyshoe.core;

import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.LegKinematics;
import io.github.bingkkni.dirtyshoe.core.physics.LegPixel;
import io.github.bingkkni.dirtyshoe.core.physics.RemotePlayerState;
import io.github.bingkkni.dirtyshoe.core.physics.SkinMask;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyPermission;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.server.DirtyShoeServerCore;
import io.github.bingkkni.dirtyshoe.core.server.PermissionBridge;
import io.github.bingkkni.dirtyshoe.core.server.ServerI18n;
import io.github.bingkkni.dirtyshoe.core.session.ClientSessionState;
import io.github.bingkkni.dirtyshoe.core.session.DirtyMessages;
import io.github.bingkkni.dirtyshoe.core.session.PluginArmorMemory;
import io.github.bingkkni.dirtyshoe.core.storage.AtomicFiles;
import io.github.bingkkni.dirtyshoe.core.storage.ClientLocalStorage;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.RainSettings;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyStorage;
import io.github.bingkkni.dirtyshoe.core.storage.WorldDirtyStorage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.zip.DeflaterOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import static io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec.ClientServerPersistenceData;
import static io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec.EquippedArmorSnapshot;
import static io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec.PlayerPersistenceData;
import static io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol.ClientFeaturePolicy;
import static io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol.ClientFeatures;
import static io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol.ClientHello;
import static io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol.Message;
import static io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol.RemoteClear;
import static io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol.RemoteVisual;
import static io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol.SelfState;
import static io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol.ServerHello;
import static io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol.SkinUpdate;
import static io.github.bingkkni.dirtyshoe.core.session.PluginArmorMemory.SlotKind;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// 验证服务端权威核心 v2、线协议、多语言消息、护甲生命周期与异步分片持久化边界
class MultiplayerCoreTest {
    // 异版握手测试边界与模拟已加载区块
    private static final class Const {
        private static final int LOWER = DirtyShoeProtocol.Const.PROTOCOL_VERSION - 1; // 低于本端的有效协议号
        private static final int HIGHER = DirtyShoeProtocol.Const.PROTOCOL_VERSION + 1; // 高于本端的有效协议号
        private static final Set<Long> LOADED = Set.of(PluginArmorMemory.chunkKey(0, 0)); // 附近可见区块

        private Const() {}
    }

    // 手动控制数据库读取完成时机，禁止同步查询
    private static final class AsyncStorage implements DirtyStorage {
        int writes;
        int playerReads;
        int armorWrites;
        int reads;
        int releases;
        boolean owned = true;
        boolean failSave;
        Collection<UUID> renewed = List.of();
        List<String> evicted = List.of();
        CompletableFuture<Boolean> playerSave = CompletableFuture.completedFuture(true);
        CompletableFuture<Boolean> armorSave = CompletableFuture.completedFuture(true);
        CompletableFuture<PlayerPersistenceData> player = new CompletableFuture<>();
        CompletableFuture<SoilLayer> armor = new CompletableFuture<>();

        // 启用玩家异步读取
        @Override
        public boolean supportsAsyncPlayerLoad() {
            return true;
        }

        // 等待模拟数据库返回玩家
        @Override
        public CompletableFuture<PlayerPersistenceData> loadPlayerAsync(UUID uuid, boolean defaultArmorCheck) {
            playerReads++;
            return player;
        }

        // 启用单件查询
        @Override
        public boolean supportsLazyArmorLoad() {
            return true;
        }

        // 统计护甲读取请求
        @Override
        public CompletableFuture<SoilLayer> loadArmorAsync(String armorId) {
            reads++;
            return armor;
        }

        // 统计离场租约释放
        @Override
        public void releasePlayerLockAsync(UUID uuid) {
            releases++;
        }

        // 捕获意外同步查询
        @Override
        public PlayerPersistenceData loadPlayer(UUID uuid, boolean defaultArmorCheck) {
            throw new AssertionError();
        }

        // 捕获意外全表读取
        @Override
        public Map<String, SoilLayer> loadArmor() {
            throw new AssertionError();
        }

        // 捕获意外同步写入
        @Override
        public boolean savePlayer(UUID uuid, PlayerPersistenceData data) {
            throw new AssertionError();
        }

        // 统计异步写入
        @Override
        public CompletableFuture<Boolean> savePlayerAsync(UUID uuid, PlayerPersistenceData data, boolean releaseLock) {
            writes++;
            if (!owned || failSave) return CompletableFuture.completedFuture(false);
            return playerSave.thenApply(ok -> {
                if (ok && releaseLock) releasePlayerLockAsync(uuid);
                return ok;
            });
        }

        // 模拟数据库可用
        @Override
        public boolean ownsPlayerLock(UUID uuid) {
            return owned;
        }

        // 记录本轮实际续约玩家
        @Override
        public void renewLocks(Collection<UUID> onlinePlayers) {
            renewed = List.copyOf(onlinePlayers);
        }

        // 模拟可访问的装备
        @Override
        public boolean isArmorUnavailable(String id) {
            return false;
        }

        // 忽略访问时间
        @Override
        public void touchArmor(String id) {}

        // 本测试不淘汰护甲
        @Override
        public List<String> markArmorDirty(String id, SoilLayer layer) {
            return evicted;
        }

        // 模拟同步提交
        @Override
        public boolean saveDirtyArmor() {
            return true;
        }

        // 模拟后台提交
        @Override
        public CompletableFuture<Boolean> saveDirtyArmorAsync() {
            armorWrites++;
            return armorSave;
        }

        // 模拟写入立即完成
        @Override
        public void flushPending() {}
    }

    @TempDir
    Path temp;

    // 模拟在线玩家、物理输入、护甲标签操作、权限、语言与消息投递
    private static final class FakeBridge implements DirtyShoeServerCore.ServerBridge {
        int dimensionReads;
        int nextArmorSerial = 1;
        int failOpcode;
        int samples;
        int setPermissionReads;
        boolean multiplayer = true;
        boolean reload;
        boolean distanceFallback;
        boolean rejectClear;
        final Set<UUID> online = new LinkedHashSet<>();
        final Set<UUID> fake = new HashSet<>();
        final Set<UUID> ops = new HashSet<>();
        final Set<UUID> cannotSend = new HashSet<>();
        final Set<UUID> failSends = new HashSet<>();
        DirtyShoeServerCore proxyCore;
        final Map<UUID, Map<DirtyPermission, Boolean>> perms = new HashMap<>();
        final Map<UUID, String> dimensions = new HashMap<>();
        final Map<UUID, double[]> positions = new HashMap<>();
        final Map<UUID, String[]> equipped = new HashMap<>();
        final Map<UUID, String> locales = new HashMap<>();
        final Map<UUID, DirtyShoeServerCore.PlayerTickInput> inputs = new HashMap<>();
        final Map<UUID, List<Message>> sent = new HashMap<>();
        final Map<UUID, List<String>> chats = new HashMap<>();
        final Map<UUID, String> disconnected = new HashMap<>();
        final List<UUID> commandSyncs = new ArrayList<>();
        final List<String> warnings = new ArrayList<>();
        final List<String> assignedIds = new ArrayList<>();
        final List<String> clearedIds = new ArrayList<>();
        final DirtyShoeConfig config = new DirtyShoeConfig();
        String console;

        // 添加模拟在线玩家并初始化默认位置与装备槽
        UUID add() {
            UUID id = UUID.randomUUID();

            online.add(id);
            dimensions.put(id, "minecraft:overworld");
            positions.put(id, new double[]{0.5, 64.0, 0.5});
            equipped.put(id, new String[2]);
            locales.put(id, "en_us");
            sent.put(id, new ArrayList<>());
            chats.put(id, new ArrayList<>());
            return id;
        }

        // 设置玩家当前坐标并同步更新默认物理输入
        void move(UUID id, double x, double y, double z, boolean hasBoots, boolean hasLeggings,
                  LegKinematics.BlockLookup lookup, boolean checkFluid, boolean checkSnow) {
            positions.put(id, new double[]{x, y, z});
            inputs.put(id, new DirtyShoeServerCore.PlayerTickInput(
                x, y, z, 0.0f, 0.0f, 0.0f, 0.5f,
                true, false, false, false, false, false, true, false,
                true, true, 0.0f, 1.0f, 1.5, 0.0, 0.0, 0.0, config.rain, config.actions,
                checkFluid, checkSnow, hasBoots, hasLeggings, lookup, false, false, false
            ));
        }

        // 在相同坐标采样环境，确保测试中没有行走引起的额外脏标记
        void stand(UUID id, double rain) {
            inputs.put(id, new DirtyShoeServerCore.PlayerTickInput(
                0.5, 64.0, 0.5, 0.0f, 0.0f, 0.0f, 0.0f,
                true, false, false, false, false, false, true, false,
                true, true, 0.0f, 1.0f, 1.0, rain, 0.0, 0.0, config.rain, config.actions,
                false, false, false, false, null, false, false, false
            ));
        }

        // 按真实协议解码下行包并记录投递结果
        @Override
        public void sendToPlayer(UUID id, byte[] bytes) {
            if (failSends.contains(id) || cannotSend.contains(id) || bytes[0] == failOpcode) {
                throw new IllegalStateException("simulated network failure");
            }
            try {
                sent.get(id).add(DirtyShoeProtocol.decodeServer(bytes));
            } catch (IOException ex) {
                throw new AssertionError(ex);
            }
        }

        // 记录下发给玩家的聊天消息行
        @Override
        public void sendChatMessage(UUID id, String legacyText) {
            chats.computeIfAbsent(id, ignored -> new ArrayList<>()).add(legacyText);
        }

        // 保存断开原因并移除在线状态
        @Override
        public void disconnectPlayer(UUID id, String reason) {
            disconnected.put(id, reason);
            online.remove(id);
        }

        // 区分单人与多人环境
        @Override
        public boolean isMultiplayer() {
            return multiplayer;
        }

        // 查询模拟管理员名单
        @Override
        public boolean hasOpPermission(UUID id) {
            return ops.contains(id);
        }

        // 记录客户端命令树刷新请求
        @Override
        public void syncCommands(UUID id) {
            commandSyncs.add(id);
        }

        // 显式节点先于管理员和默认值裁决权限
        @Override
        public boolean hasPermission(UUID id, DirtyPermission p) {
            Map<DirtyPermission, Boolean> map;

            if (p == DirtyPermission.SET) setPermissionReads++;
            map = perms.get(id);
            if (map != null && map.containsKey(p)) return map.get(p);
            return ops.contains(id) || p.defaultAllowInMultiplayer;
        }

        // 检查目标是否在线且非假玩家
        @Override
        public boolean isRealPlayer(UUID id) {
            return online.contains(id) && !fake.contains(id);
        }

        // 检查目标当前是否允许发送自定义通道包
        @Override
        public boolean canSend(UUID id) {
            return online.contains(id) && !cannotSend.contains(id)
                && (proxyCore == null || proxyCore.hasValidClientHello(id) || proxyCore.isProtocolMismatch(id));
        }

        // 默认验证真实平台的追踪策略，只有专门测试距离模式时才显式选择回退
        @Override
        public boolean usesTrackingEvents() {
            return !distanceFallback && DirtyShoeServerCore.ServerBridge.super.usesTrackingEvents();
        }

        // 获取在线玩家集合副本
        @Override
        public Collection<UUID> getOnlinePlayers() {
            return new ArrayList<>(online);
        }

        // 获取玩家当前维度名
        @Override
        public String getDimensionKey(UUID id) {
            dimensionReads++;
            return dimensions.get(id);
        }

        // 获取玩家当前三维坐标
        @Override
        public double[] getPlayerPos(UUID id) {
            return positions.get(id);
        }

        // 获取玩家当前穿戴护甲标签 ID
        @Override
        public String[] getEquippedArmorIds(UUID id) {
            return equipped.get(id);
        }

        // 模拟懒分配并写入物品 UUID 标签
        @Override
        public String assignArmorId(UUID id, int slot) {
            String fresh = new UUID(0, nextArmorSerial++).toString();

            equipped.get(id)[slot] = fresh;
            assignedIds.add(fresh);
            return fresh;
        }

        // 模拟移除护甲物品上的 UUID 标签
        @Override
        public boolean clearArmorId(UUID id, int slot) {
            String old = equipped.get(id)[slot];

            if (rejectClear) return false;
            if (old != null) clearedIds.add(old);
            equipped.get(id)[slot] = null;
            return old != null;
        }

        // 返回该玩家本 tick 的模拟物理输入快照
        @Override
        public DirtyShoeServerCore.PlayerTickInput samplePlayer(UUID id) {
            samples++;
            return inputs.get(id);
        }

        // 获取玩家客户端语言代码
        @Override
        public String getPlayerLocale(UUID id) {
            return locales.getOrDefault(id, "en_us");
        }

        // 返回当前运行期配置
        @Override
        public DirtyShoeConfig getConfig() {
            return config;
        }

        // 控制模拟重载结果
        @Override
        public boolean reloadConfig() {
            return reload;
        }

        // 保存控制台输出
        @Override
        public void logInfo(String message) {
            console = message;
        }

        // 收集警告日志
        @Override
        public void logWarn(String message, Throwable ex) {
            warnings.add(message);
        }

        // 清空已捕获的下行包与聊天记录
        void clear() {
            for (List<Message> list : sent.values()) list.clear();
            for (List<String> list : chats.values()) list.clear();
        }

        // 逆序查找指定类型的最后一条协议消息
        <T extends Message> T last(UUID id, Class<T> type) {
            List<Message> list = sent.get(id);

            for (int i = list.size() - 1; i >= 0; i--) {
                if (type.isInstance(list.get(i))) return type.cast(list.get(i));
            }
            return null;
        }

        // 统计指定类型消息的发送次数
        int count(UUID id, Class<? extends Message> type) {
            int total = 0;

            for (Message message : sent.get(id)) {
                if (type.isInstance(message)) total++;
            }
            return total;
        }
    }

    // 整组授权失败时连自身也不能被部分修改，他人权限独立允许全部设置
    @Test
    void targetsRequireIndependentOthersPermissions() throws Exception {
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        UUID self = bridge.add();
        UUID other = bridge.add();
        List<String> replies = new ArrayList<>();
        Map<DirtyPermission, Boolean> nodes = new EnumMap<>(DirtyPermission.class);

        handshake(core, self, null);
        handshake(core, other, null);
        bridge.perms.put(self, nodes);
        nodes.put(DirtyPermission.SET, true);
        nodes.put(DirtyPermission.ARMOR_CHECK, true);
        nodes.put(DirtyPermission.EFFECT, true);
        assertTrue(core.commandSetCoverage(self, List.of(self), 0.5, replies::add));
        assertFalse(core.commandSetCoverage(self, List.of(self, other), 1.0, replies::add));
        assertTrue(core.playerData(self).inner().coverage(index -> true) < 0.6);
        assertEquals(0.0, core.playerData(other).inner().coverage(index -> true));
        assertFalse(core.commandArmorCheck(self, List.of(other), SoilState.ArmorOverride.DISABLE, replies::add));
        assertFalse(core.commandEffect(self, List.of(other), true, 2, Climate.Const.PERMANENT, false, replies::add));
        nodes.put(DirtyPermission.SET, false);
        nodes.put(DirtyPermission.SET_OTHERS, true);
        nodes.put(DirtyPermission.ARMOR_CHECK, false);
        nodes.put(DirtyPermission.EFFECT, false);
        nodes.put(DirtyPermission.ARMOR_CHECK_OTHERS, true);
        nodes.put(DirtyPermission.EFFECT_OTHERS, true);
        assertFalse(core.commandSetCoverage(self, List.of(self), 1.0, replies::add));
        assertFalse(core.commandSetCoverage(self, List.of(self, other, other), 1.0, replies::add));
        assertFalse(core.commandSetConcentration(self, List.of(self, other), 0.7, replies::add));
        assertFalse(core.commandEffect(self, List.of(self), true, 3, Climate.Const.PERMANENT, true, replies::add));
        assertFalse(core.commandEffect(self, List.of(self, other), true, 3, Climate.Const.PERMANENT, true, replies::add));
        assertFalse(core.commandArmorCheck(self, List.of(self, other), SoilState.ArmorOverride.DISABLE, replies::add));
        assertTrue(core.commandSetCoverage(self, List.of(other), 1.0, replies::add));
        assertTrue(core.commandSetConcentration(self, List.of(other), 0.7, replies::add));
        assertTrue(core.commandEffect(self, List.of(other), true, 3, Climate.Const.PERMANENT, true, replies::add));
        assertEquals(3, core.playerData(other).climate().wetManualLevel());
        assertTrue(core.commandArmorCheck(self, List.of(other), SoilState.ArmorOverride.DISABLE, replies::add));
        assertTrue(replies.get(replies.size() - 1).contains(other.toString()));
        assertFalse(core.playerData(other).armorCheck());
        assertFalse(core.commandArmorCheck(self, List.of(self), SoilState.ArmorOverride.FOLLOW, replies::add));
        nodes.put(DirtyPermission.ARMOR_CHECK, true);
        assertTrue(core.commandArmorCheck(self, List.of(self), SoilState.ArmorOverride.FOLLOW, replies::add));
        assertTrue(replies.get(replies.size() - 1).contains("server default"));
        assertTrue(core.commandArmorCheck(null, List.of(other), SoilState.ArmorOverride.FOLLOW, replies::add));
        assertEquals(SoilState.ArmorOverride.FOLLOW, core.playerData(other).armorOverride());
    }

    // 批量命令处理全部目标后只执行一次全服视觉采样
    @Test
    void batchTargetsReconcileVisualsOnce() throws Exception {
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        UUID first = bridge.add();
        UUID second = bridge.add();
        UUID viewer = bridge.add();
        List<String> replies = new ArrayList<>();

        handshake(core, first, null);
        handshake(core, second, null);
        handshake(core, viewer, null);
        bridge.dimensionReads = 0;
        assertTrue(core.commandEffect(null, List.of(first, second), true, 3, 30, false, replies::add));
        assertEquals(3, bridge.dimensionReads);
        bridge.dimensionReads = 0;
        assertTrue(core.commandSetCoverage(null, List.of(first, second), 0.5, replies::add));
        assertEquals(3, bridge.dimensionReads);
    }

    // 混合就绪状态保留成功目标，全部跳过与空集合返回明确失败
    @Test
    void targetSummariesCountUnavailableDeadAndUnstainedPlayers() throws Exception {
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        UUID dirty = bridge.add();
        UUID clean = bridge.add();
        UUID dead = bridge.add();
        UUID absent = UUID.randomUUID();
        List<String> replies = new ArrayList<>();

        handshake(core, dirty, null);
        handshake(core, clean, null);
        handshake(core, dead, null);
        core.onPlayerDeath(dead);
        assertTrue(core.commandSetCoverage(null, List.of(dirty), 0.5, replies::add));
        assertTrue(core.commandSetConcentration(null, List.of(dirty, clean, dead, absent), 0.8, replies::add));
        assertEquals(core.translator(null).tr("dirtyshoe.command.targets_result", 1, 2, 1), replies.get(replies.size() - 1));
        assertFalse(core.commandSetConcentration(null, List.of(clean, dead), 0.8, replies::add));
        assertEquals(core.translator(null).tr("dirtyshoe.command.targets_failed", 0, 1, 1), replies.get(replies.size() - 1));
        assertFalse(core.commandSetCoverage(null, List.of(), 0.5, replies::add));
        assertEquals(core.translator(null).tr("dirtyshoe.command.no_targets"), replies.get(replies.size() - 1));
    }

    // 显式拒绝覆盖管理员，帮助菜单按权限过滤并跟随联机模式刷新
    @Test
    void permissionVisibilityRefreshesOnChangesLanAndReload() throws Exception {
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        UUID id = bridge.add();
        Map<DirtyPermission, Boolean> nodes = new EnumMap<>(DirtyPermission.class);

        for (DirtyPermission permission : DirtyPermission.values()) nodes.put(permission, false);
        bridge.ops.add(id);
        bridge.perms.put(id, nodes);
        handshake(core, id, null);
        assertFalse(core.hasPermission(id, DirtyPermission.HELP));
        assertTrue(DirtyMessages.help(core.translator(id), true, permission -> core.hasPermission(id, permission), false).isEmpty());
        assertTrue(bridge.commandSyncs.isEmpty());
        core.tick();
        assertTrue(bridge.commandSyncs.isEmpty());
        nodes.put(DirtyPermission.HELP, true);
        core.tick();
        assertEquals(List.of(id), bridge.commandSyncs);
        bridge.clear();
        assertTrue(core.commandHelp(id));
        assertTrue(bridge.chats.get(id).isEmpty());
        nodes.put(DirtyPermission.SET_OTHERS, true);
        core.tick();
        assertEquals(2, bridge.commandSyncs.size());
        assertTrue(core.commandHelp(id));
        assertEquals(2, bridge.chats.get(id).size());
        assertTrue(bridge.chats.get(id).stream().allMatch(line -> line.contains("<targets>")));
        bridge.multiplayer = false;
        core.tick();
        assertEquals(3, bridge.commandSyncs.size());
        assertTrue(core.hasPermission(id, DirtyPermission.RELOAD));
        bridge.multiplayer = true;
        core.tick();
        assertEquals(4, bridge.commandSyncs.size());
        bridge.reload = true;
        assertTrue(core.commandReload(null));
        assertEquals(5, bridge.commandSyncs.size());
        core.tick();
        assertEquals(5, bridge.commandSyncs.size());
    }

    // 每个权限只公开对应菜单，他人节点才显示目标参数
    @Test
    void helpFiltersEveryIndependentPermission() {
        int expected;
        List<String> lines;
        DirtyMessages.Translator tr = DirtyMessages.translator("en_us");

        for (DirtyPermission permission : DirtyPermission.values()) {
            expected = switch (permission) {
                case HELP -> 0;
                case SET, SET_OTHERS, EFFECT, EFFECT_OTHERS -> 2;
                default -> 1;
            };
            lines = DirtyMessages.help(tr, true, candidate -> candidate == permission, false);
            assertEquals(expected, lines.size(), permission.node);
            assertEquals(permission == DirtyPermission.ARMOR_CHECK_OTHERS || permission == DirtyPermission.SET_OTHERS
                || permission == DirtyPermission.EFFECT_OTHERS, lines.stream().anyMatch(line -> line.contains("<targets>")), permission.node);
        }
        lines = DirtyMessages.help(tr, false);
        assertEquals(6, lines.size());
        assertFalse(lines.stream().anyMatch(line -> line.contains("reload") || line.contains("[targets]") || line.contains("default")));
    }

    // 构造局部沾灰图层
    private static SoilLayer dirty() {
        SoilLayer layer = new SoilLayer();

        layer.hit(0, 0x123456, true);
        return layer;
    }

    // 按固定种子生成全像素随机污渍
    private static SoilLayer full(long seed) {
        float d;
        SoilLayer layer = new SoilLayer();
        Random random = new Random(seed);

        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            d = 0.01f + random.nextFloat() * 0.99f;
            layer.restorePixel(i, d, d * random.nextFloat(), random.nextInt(), random.nextInt(256));
        }
        return layer;
    }

    // 构造同时包含手动与自然效果的气候快照
    private static Climate climate() {
        Climate c = new Climate();

        c.wetCommand.set(5, Climate.Const.PERMANENT, false);
        c.dryCommand.set(2, 17.3, false);
        c.tick(0.37, true, true, false, false, true, 1.0, 0.0, 0.65, false, 0.5, new RainSettings());
        c.tick(0.11, false, false, false, false, true, 0.75, 0.0, 0.4, true, 0.3, new RainSettings());
        return c;
    }

    // 构造带非零标量的玩家档案
    private static PlayerPersistenceData player() {
        return new PlayerPersistenceData(full(1), full(2), climate().snapshot(), false, SoilState.ArmorOverride.DISABLE, 9876543210L, 0.1234, 0.5678, 0.9012);
    }

    // 按完整或视觉精度逐像素比对脏污层
    private static void assertLayer(SoilLayer expected, SoilLayer actual, boolean visual) {
        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            assertEquals(expected.dirty(i), actual.dirty(i), "pixel " + i);
            assertEquals(expected.depth[i], actual.depth[i], visual ? 1.0 / 255 : 1.0 / 65535);
            if (expected.dirty(i)) {
                assertEquals(expected.tint[i] & 0xffffff, actual.tint[i]);
                if (visual) {
                    assertTrue(actual.exists(i));
                } else {
                    assertEquals(expected.loose[i], actual.loose[i], 1.0 / 65535);
                    assertEquals(expected.hits(i), actual.hits(i));
                }
            }
        }
    }

    // 比对玩家皮肤与全部气候标量
    private static void assertPlayer(PlayerPersistenceData a, PlayerPersistenceData b) {
        assertLayer(a.inner(), b.inner(), false);
        assertLayer(a.outer(), b.outer(), false);
        assertEquals(a.climate(), b.climate());
        assertEquals(a.armorCheck(), b.armorCheck());
        assertEquals(a.armorOverride(), b.armorOverride());
        assertEquals(a.contacts(), b.contacts());
        assertEquals(a.dustBudget(), b.dustBudget());
        assertEquals(a.stain0(), b.stain0());
        assertEquals(a.stain1(), b.stain1());
    }

    // 比对可选装备快照
    private static void assertArmorSnapshot(EquippedArmorSnapshot a, EquippedArmorSnapshot b) {
        if (a == null) {
            assertNull(b);
        } else {
            assertNotNull(b);
            assertEquals(a.signature(), b.signature());
            assertLayer(a.soil(), b.soil(), false);
        }
    }

    // 构造示例皮肤遮罩
    private static SkinMask sampleMask(boolean leftOuter, boolean rightOuter) {
        SoilState state = new SoilState(5L);

        state.leftOuter = leftOuter;
        state.rightOuter = rightOuter;
        state.inner.original[0] = 0xff151515;
        state.inner.original[1] = 0xffffffff;
        state.outer.original[0] = 0;
        state.outer.original[1] = 0xfff5f5f5;
        return SkinMask.capture(state);
    }

    // 构造指定位置槽位快照
    private static PluginArmorMemory.SlotEntry slot(String key, int slotKind, String signature) {
        return new PluginArmorMemory.SlotEntry(key, slotKind, signature);
    }

    // 在无掉落物情况下推进单边追踪
    private static void memoryTick(PluginArmorMemory memory, boolean open, PluginArmorMemory.SlotEntry... slots) {
        memory.tick(
            Arrays.asList(slots), open, 1, Collections.emptyList(), Collections.emptyList(),
            0, 0, 0, (cx, cz) -> Const.LOADED.contains(PluginArmorMemory.chunkKey(cx, cz))
        );
    }

    // 构造穿戴脏靴的单边追踪器
    private static PluginArmorMemory memoryWithDirtyBoots() {
        PluginArmorMemory m = new PluginArmorMemory();

        memoryTick(m, false, slot("feet", SlotKind.EQUIPPED_FEET, "boots"));
        m.equippedBoots().soil.hit(0, 0, true);
        return m;
    }

    // 构造掉落物快照
    private static PluginArmorMemory.WorldDropSnapshot drop() {
        return new PluginArmorMemory.WorldDropSnapshot(42, "boots", 1, 0, 0, 0, 0);
    }

    // 模拟掉落与拾取周期
    private static void dropTick(
        PluginArmorMemory m,
        boolean visible,
        boolean pickup,
        double selfX,
        Set<Long> chunks,
        List<PluginArmorMemory.OtherPlayerPos> others
    ) {
        m.tick(
            pickup ? List.of(slot("feet", SlotKind.EQUIPPED_FEET, "boots")) : List.of(),
            false, 0,
            visible ? List.of(drop()) : List.of(),
            others, selfX, 0, 0,
            (cx, cz) -> chunks.contains(PluginArmorMemory.chunkKey(cx, cz))
        );
    }

    // 使用独立临时目录构造服务端核心
    private DirtyShoeServerCore core(FakeBridge b) {
        return new DirtyShoeServerCore(b, new WorldDirtyStorage(temp, b::logWarn));
    }

    // 执行 v2 客户端握手认证
    private static void handshake(DirtyShoeServerCore core, UUID id, SkinMask mask) throws Exception {
        core.onPlayerJoin(id);
        core.onPayload(id, DirtyShoeProtocol.encode(new ClientHello(DirtyShoeProtocol.Const.PROTOCOL_VERSION, mask)));
        assertTrue(core.isAuthenticated(id));
    }

    // 验证全部八种 v2 协议消息往返编码、可选遮罩、扩展能力与方向白名单
    @Test
    void protocolV2RoundTripsAllEightMessagesAndRejectsDisallowedOpcodes() throws Exception {
        UUID id = UUID.randomUUID();
        SoilLayer inner = full(1);
        SoilLayer outer = full(2);
        SoilLayer boots = full(3);
        SoilLayer legs = full(4);
        Climate.Snapshot snap = climate().snapshot();
        SkinMask mask = sampleMask(false, true);
        List<Message> messages = List.of(
            new ServerHello(DirtyShoeProtocol.Const.PROTOCOL_VERSION),
            new ClientHello(DirtyShoeProtocol.Const.PROTOCOL_VERSION, mask),
            new SkinUpdate(mask),
            new SelfState(snap, 1.5, 2.25, 1.2, true, 0.75, 0.25),
            new RemoteVisual(id, true, inner, outer, "boots", boots, "legs", legs, 3),
            new RemoteClear(id),
            new ClientFeatures(DirtyShoeProtocol.Feature.BLOOD_COMMANDS),
            new ClientFeaturePolicy(DirtyShoeProtocol.Feature.BLOOD_COMMANDS, 3)
        );
        byte[] encoded;
        byte[] oversized = new byte[DirtyShoeProtocol.Const.MAX_C2S_BYTES];
        Message decoded;
        ClientHello noMask;

        assertEquals(2, DirtyShoeProtocol.Const.PROTOCOL_VERSION);
        assertEquals("dirtyshoe:sync", DirtyShoeProtocol.Const.CHANNEL_ID);
        for (int i = 0; i < messages.size(); i++) {
            encoded = DirtyShoeProtocol.encode(messages.get(i));
            assertEquals(i + 1, encoded[0]);
            decoded = DirtyShoeProtocol.decode(encoded);
            assertEquals(messages.get(i).getClass(), decoded.getClass());
            if (decoded instanceof ServerHello h) {
                assertEquals(2, h.protocolVersion());
            } else if (decoded instanceof ClientHello h) {
                assertEquals(2, h.protocolVersion());
                assertEquals(mask, h.skinMask());
                assertTrue(DirtyShoeProtocol.decodeClient(encoded) instanceof ClientHello);
            } else if (decoded instanceof SkinUpdate u) {
                assertEquals(mask, u.skinMask());
                assertTrue(DirtyShoeProtocol.decodeClient(encoded) instanceof SkinUpdate);
            } else if (decoded instanceof SelfState s) {
                assertEquals(snap, s.climate());
                assertEquals(1.5, s.ground());
                assertEquals(2.25, s.currentMultiplier());
                assertEquals(1.2, s.dirtRateMultiplier());
                assertEquals(0.75, s.scopedWet());
                assertEquals(0.25, s.scopedDry());
            } else if (decoded instanceof RemoteVisual v) {
                assertEquals(id, v.playerUuid());
                assertTrue(v.armorCheck());
                assertLayer(inner, v.innerVisual(), true);
                assertLayer(outer, v.outerVisual(), true);
                assertEquals("boots", v.bootsId());
                assertEquals("legs", v.leggingsId());
                assertLayer(boots, v.bootsVisual(), true);
                assertLayer(legs, v.leggingsVisual(), true);
            } else if (decoded instanceof RemoteClear c) {
                assertEquals(id, c.playerUuid());
            } else if (decoded instanceof ClientFeatures f) {
                assertEquals(DirtyShoeProtocol.Feature.BLOOD_COMMANDS, f.flags());
                assertTrue(DirtyShoeProtocol.decodeClient(encoded) instanceof ClientFeatures);
                assertThrows(IOException.class, () -> DirtyShoeProtocol.decodeServer(DirtyShoeProtocol.encode(f)));
            } else if (decoded instanceof ClientFeaturePolicy p) {
                assertEquals(DirtyShoeProtocol.Feature.BLOOD_COMMANDS, p.allowedFlags());
                assertEquals(3, p.revision());
                assertTrue(DirtyShoeProtocol.decodeServer(encoded) instanceof ClientFeaturePolicy);
                assertThrows(IOException.class, () -> DirtyShoeProtocol.decodeClient(DirtyShoeProtocol.encode(p)));
            }
        }
        noMask = (ClientHello) DirtyShoeProtocol.decodeClient(DirtyShoeProtocol.encode(new ClientHello(2, null)));
        assertNull(noMask.skinMask());
        assertThrows(IOException.class, () -> DirtyShoeProtocol.decodeClient(DirtyShoeProtocol.encode(new ServerHello(2))));
        assertThrows(IOException.class, () -> DirtyShoeProtocol.decodeClient(DirtyShoeProtocol.encode(new RemoteClear(id))));
        assertThrows(IOException.class, () -> DirtyShoeProtocol.decodeClient(DirtyShoeProtocol.encode(new SelfState(snap, 1, 1, 1, true, 0.0, 0.0))));
        oversized[0] = DirtyShoeProtocol.Opcode.SKIN_UPDATE;
        assertThrows(IOException.class, () -> DirtyShoeProtocol.decodeClient(oversized));
        assertThrows(IOException.class, () -> DirtyShoeProtocol.decode(new byte[]{9, 0}));
    }

    // 只构造公共版本头及无法按本版布局解读的任意后缀
    private static byte[] foreignHello(int opcode, int version) {
        return ByteBuffer.allocate(9).put((byte) opcode).put((byte) DirtyShoeProtocol.Const.COMPRESS_OFF)
            .putInt(version).put(new byte[]{-1, 42, 17}).array();
    }

    // 异版握手只保留有效版本号，不解析遮罩、不接纳错误方向，也不能用来回发
    @Test
    void foreignHellosReadOnlyTheBoundedVersionHeader() throws Exception {
        byte[] client;
        byte[] server;
        byte[] compressed;
        byte[] frame;

        for (int version : new int[]{Const.LOWER, Const.HIGHER}) {
            client = foreignHello(DirtyShoeProtocol.Opcode.CLIENT_HELLO, version);
            server = foreignHello(DirtyShoeProtocol.Opcode.SERVER_HELLO, version);
            assertEquals(new ClientHello(version, null), DirtyShoeProtocol.decodeClient(client));
            assertEquals(new ServerHello(version), DirtyShoeProtocol.decodeServer(server));
            assertThrows(IOException.class, () -> DirtyShoeProtocol.encode(new ServerHello(version)));
            assertThrows(IOException.class, () -> DirtyShoeProtocol.encode(new ClientHello(version, null)));
        }
        compressed = DirtyShoeCodec.compress(ByteBuffer.allocate(64).putInt(Const.HIGHER).array());
        frame = ByteBuffer.allocate(2 + compressed.length).put((byte) DirtyShoeProtocol.Opcode.CLIENT_HELLO)
            .put((byte) DirtyShoeProtocol.Const.COMPRESS_ON).put(compressed).array();
        assertEquals(new ClientHello(Const.HIGHER, null), DirtyShoeProtocol.decodeClient(frame));
        assertThrows(IOException.class, () -> DirtyShoeProtocol.decodeServer(frame));
        assertThrows(IOException.class, () -> DirtyShoeProtocol.decodeClient(Arrays.copyOf(frame, frame.length - 1)));
        assertThrows(IOException.class, () -> DirtyShoeProtocol.decodeClient(Arrays.copyOf(frame, frame.length + 1)));
    }

    // 当前版严格校验握手帧边界、方向、开关和遮罩，不把损坏的版本头当成异版
    @Test
    void currentHellosKeepExactBytesAndRejectMalformedFrames() throws Exception {
        byte[] client = DirtyShoeProtocol.encode(new ClientHello(2, null));
        byte[] server = DirtyShoeProtocol.encode(new ServerHello(2));
        byte[] masked = Arrays.copyOf(client, client.length + SkinMask.Const.ENCODED_BYTES);
        byte[][] invalid = {
            {1, 0, 0, 0, 0}, {2, 0, 0, 0, 0}, {1, 2, 0, 0, 0, 2},
            {1, 0, 0, 0, 0, 2}, {2, 0, 0, 0, 0, 2, 1}, {2, 0, 0, 0, 0, 2, 2},
            {1, 0, 0, 0, 0, 2, 2, 0}, {2, 0, 0, 0, 0, 2, 0, 0},
            foreignHello(DirtyShoeProtocol.Opcode.SERVER_HELLO, 0), foreignHello(DirtyShoeProtocol.Opcode.CLIENT_HELLO, -1)
        };

        assertArrayEquals(new byte[]{1, 0, 0, 0, 0, 2, 0, 0}, server);
        assertArrayEquals(new byte[]{2, 0, 0, 0, 0, 2}, client);
        assertThrows(IOException.class, () -> DirtyShoeProtocol.decodeServer(client));
        assertThrows(IOException.class, () -> DirtyShoeProtocol.decodeServer(DirtyShoeProtocol.encode(new SkinUpdate(sampleMask(true, true)))));
        for (byte[] frame : invalid) assertThrows(IOException.class, () -> DirtyShoeProtocol.decode(frame));
        masked[client.length] = -1;
        assertThrows(IOException.class, () -> DirtyShoeProtocol.decodeClient(masked));
        masked[client.length] = 0;
        masked[client.length + 1] = -1;
        assertThrows(IOException.class, () -> DirtyShoeProtocol.decodeClient(masked));
    }

    // 默认模式下纯净原版客户端绝不被踢出，且服务端照常模拟并让模组观察者看见其脏污
    @Test
    void pureVanillaPlayerIsSimulatedAndVisibleToModdedViewerWithoutKick() throws Exception {
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        UUID vanilla = bridge.add();
        UUID viewer = bridge.add();
        RemoteVisual seen;

        assertFalse(bridge.config.requireClientMod);
        core.onPlayerJoin(vanilla);
        core.onStartTracking(viewer, vanilla);
        handshake(core, viewer, sampleMask(true, true));
        assertEquals(2, core.sessionCount());
        assertEquals(1, core.authenticatedCount());
        assertFalse(core.isAuthenticated(vanilla));
        // 增加采样机会，避免少量尝试恰好全部被底色拒绝
        bridge.config.dirtRateMultiplier = 10.0;
        for (int i = 1; i <= 150; i++) {
            bridge.move(vanilla, i * 0.3, 64.0, 0.5, false, false, null, false, false);
            core.tick();
        }
        assertTrue(bridge.disconnected.isEmpty());
        assertFalse(core.playerData(vanilla).inner().isEmpty());
        seen = bridge.last(viewer, RemoteVisual.class);
        assertNotNull(seen);
        assertEquals(vanilla, seen.playerUuid());
        assertFalse(seen.innerVisual().isEmpty());
        bridge.ops.add(vanilla);
        assertTrue(core.command(vanilla, "set", "effect", "wet", "60", "255", "false"));
        assertEquals(5, bridge.last(viewer, RemoteVisual.class).wetParticleLevel());
        assertTrue(core.command(vanilla, "set", "effect", "wet", "60", "255", "true"));
        assertEquals(0, bridge.last(viewer, RemoteVisual.class).wetParticleLevel());
        assertTrue(bridge.sent.get(vanilla).stream().noneMatch(m -> m instanceof RemoteVisual || m instanceof SelfState));
    }

    // 显式开启强制装端时仅在超时后踢出未握手的真实玩家
    @Test
    void requireClientModKicksUnauthenticatedRealPlayerAt100Ticks() {
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        UUID real = bridge.add();
        UUID fake = bridge.add();

        bridge.config.requireClientMod = true;
        bridge.fake.add(fake);
        core.onPlayerJoin(real);
        core.onPlayerJoin(fake);
        for (int i = 0; i < 99; i++) core.tick();
        assertFalse(bridge.disconnected.containsKey(real));
        core.tick();
        assertEquals(DirtyShoeServerCore.Const.REQUIRED_MOD_REASON, bridge.disconnected.get(real));
        assertFalse(bridge.disconnected.containsKey(fake));
    }

    // 兼容 ViaVersion 延迟注册通道：canSend 就绪后自动补发握手包并接受客户端主动敲门
    @Test
    void delayedCanSendRetriesServerHelloAndAuthenticates() throws Exception {
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        UUID delayed = bridge.add();

        bridge.cannotSend.add(delayed);
        core.onPlayerJoin(delayed);
        assertNull(bridge.last(delayed, ServerHello.class));
        for (int i = 0; i < 3; i++) core.tick();
        assertNull(bridge.last(delayed, ServerHello.class));
        bridge.cannotSend.remove(delayed);
        core.tick();
        assertNotNull(bridge.last(delayed, ServerHello.class));
        core.onPayload(delayed, DirtyShoeProtocol.encode(new ClientHello(2, sampleMask(false, true))));
        assertTrue(core.isAuthenticated(delayed));
        assertNotNull(bridge.last(delayed, SelfState.class));
    }

    // 入场前收到不同版本时只补发本端版本通告，失败与通道延迟均可重试，错序消息不能解锁
    @Test
    void earlyMismatchRetriesOnlyServerHelloAndNeverAuthenticates() throws Exception {
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        UUID id = bridge.add();
        byte[] current = DirtyShoeProtocol.encode(new ClientHello(2, sampleMask(false, true)));
        byte[] foreign = foreignHello(DirtyShoeProtocol.Opcode.CLIENT_HELLO, Const.HIGHER);

        bridge.cannotSend.add(id);
        core.onPayload(id, current);
        core.onPayload(id, foreign);
        core.onPayload(id, current);
        core.onPlayerJoin(id);
        assertTrue(core.isProtocolMismatch(id));
        assertFalse(core.hasValidClientHello(id));
        core.tick();
        assertTrue(bridge.sent.get(id).isEmpty());
        bridge.cannotSend.remove(id);
        bridge.failSends.add(id);
        core.tick();
        assertEquals(1, bridge.warnings.size());
        bridge.failSends.remove(id);
        core.tick();
        core.onPayload(id, foreign);
        core.onPayload(id, current);
        core.onPayload(id, DirtyShoeProtocol.encode(new SkinUpdate(sampleMask(true, false))));
        for (int i = 0; i <= DirtyShoeServerCore.Const.HANDSHAKE_TIMEOUT_TICKS; i++) core.tick();
        assertFalse(core.isAuthenticated(id));
        assertTrue(bridge.disconnected.isEmpty());
        assertTrue(bridge.chats.get(id).isEmpty());
        assertEquals(List.of(new ServerHello(2)), bridge.sent.get(id));
        core.onPlayerLeave(id);
        handshake(core, id, null);
        assertFalse(core.isProtocolMismatch(id));
    }

    // 认证后失配时停止自身与追踪同步，已送达的通告和提示不能再发
    @Test
    void lateMismatchStopsAllSyncForTheRestOfTheSession() throws Exception {
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        UUID id = bridge.add();
        UUID other = bridge.add();

        handshake(core, id, null);
        core.onPlayerJoin(other);
        core.onStartTracking(id, other);
        bridge.clear();
        core.onPayload(id, foreignHello(DirtyShoeProtocol.Opcode.CLIENT_HELLO, Const.LOWER));
        assertTrue(core.isProtocolMismatch(id));
        assertFalse(core.hasValidClientHello(id));
        assertFalse(core.isAuthenticated(id));
        core.onMessage(id, new ClientHello(2, null));
        core.onStopTracking(id, other);
        core.onStartTracking(id, other);
        core.onPlayerRespawn(id);
        core.tick();
        assertTrue(bridge.chats.get(id).isEmpty());
        assertTrue(bridge.sent.get(id).isEmpty());
    }

    // 强制装端对错版、坏帧及下行未完成的握手一视同仁，反复敲门不能延长超时
    @Test
    void requiredModTimeoutCoversMismatchMalformedAndUnsendableConnections() throws Exception {
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        UUID mismatch = bridge.add();
        UUID broken = bridge.add();
        UUID blocked = bridge.add();
        UUID good = bridge.add();
        byte[] hello = DirtyShoeProtocol.encode(new ClientHello(2, null));

        bridge.config.requireClientMod = true;
        bridge.cannotSend.add(blocked);
        core.onPlayerJoin(mismatch);
        core.onPlayerJoin(broken);
        core.onPlayerJoin(blocked);
        handshake(core, good, null);
        core.onPayload(mismatch, foreignHello(DirtyShoeProtocol.Opcode.CLIENT_HELLO, Const.LOWER));
        core.onPayload(broken, new byte[]{2, 0, 0, 0, 0});
        assertTrue(core.isProtocolMismatch(mismatch));
        assertFalse(core.isProtocolMismatch(broken));
        for (int i = 1; i < DirtyShoeServerCore.Const.HANDSHAKE_TIMEOUT_TICKS; i++) {
            core.onPayload(mismatch, hello);
            core.onPayload(blocked, hello);
            core.tick();
        }
        assertEquals(List.of(new ServerHello(2)), bridge.sent.get(mismatch));
        assertTrue(bridge.chats.get(mismatch).isEmpty());
        assertTrue(bridge.disconnected.isEmpty());
        assertEquals(1, core.authenticatedCount());
        core.tick();
        assertEquals(Set.of(mismatch, broken, blocked), bridge.disconnected.keySet());
        assertTrue(core.isAuthenticated(good));
    }

    // 客户端早到时逐段重试下行，只有首份自身状态与视觉都成功后才完成认证
    @Test
    void earlyClientHelloSurvivesJoinDelayAndPartialDownlinkFailure() throws Exception {
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        UUID id = bridge.add();
        UUID left = bridge.add();
        byte[] hello = DirtyShoeProtocol.encode(new ClientHello(2, sampleMask(false, true)));

        bridge.cannotSend.add(id);
        core.onPayload(id, hello);
        core.onPlayerJoin(id);
        core.tick();
        assertFalse(core.isAuthenticated(id));
        assertTrue(bridge.sent.get(id).isEmpty());
        bridge.cannotSend.remove(id);
        bridge.failSends.add(id);
        core.tick();
        assertFalse(core.isAuthenticated(id));
        assertTrue(bridge.sent.get(id).isEmpty());
        bridge.failSends.remove(id);
        bridge.failOpcode = DirtyShoeProtocol.Opcode.SELF_STATE;
        core.tick();
        assertFalse(core.isAuthenticated(id));
        assertEquals(List.of(new ServerHello(2)), bridge.sent.get(id));
        bridge.failOpcode = DirtyShoeProtocol.Opcode.REMOTE_VISUAL;
        core.tick();
        assertFalse(core.isAuthenticated(id));
        assertEquals(1, bridge.count(id, SelfState.class));
        bridge.failOpcode = 0;
        core.tick();
        assertTrue(core.isAuthenticated(id));
        assertEquals(id, bridge.last(id, RemoteVisual.class).playerUuid());
        core.onPayload(id, hello);
        assertEquals(3, bridge.sent.get(id).size());
        core.onPayload(left, hello);
        core.onPlayerLeave(left);
        core.onPlayerJoin(left);
        assertFalse(core.isAuthenticated(left));
    }

    // 代理通道仅对有效版本头回应通告，截断帧和上次连接不能启用下行，异版不能认证
    @Test
    void proxyDownlinkRequiresValidatedHelloAndSurvivesInitialFailure() throws Exception {
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        UUID id = bridge.add();
        UUID bad = bridge.add();
        byte[] hello = DirtyShoeProtocol.encode(new ClientHello(2, null));

        bridge.proxyCore = core;
        core.onPayload(bad, new byte[]{2, 0, 0, 0, 0});
        core.onPlayerJoin(bad);
        core.onPayload(bad, foreignHello(DirtyShoeProtocol.Opcode.CLIENT_HELLO, 0));
        core.onMessage(bad, new ClientHello(-1, null));
        assertFalse(core.hasValidClientHello(bad));
        assertFalse(core.isProtocolMismatch(bad));
        assertTrue(bridge.sent.get(bad).isEmpty());
        core.onPayload(bad, foreignHello(DirtyShoeProtocol.Opcode.CLIENT_HELLO, Const.HIGHER));
        core.onPayload(bad, hello);
        assertFalse(core.hasValidClientHello(bad));
        assertTrue(core.isProtocolMismatch(bad));
        assertEquals(List.of(new ServerHello(2)), bridge.sent.get(bad));
        assertTrue(bridge.chats.get(bad).isEmpty());
        core.onPayload(id, hello);
        assertFalse(core.hasValidClientHello(id));
        bridge.failOpcode = DirtyShoeProtocol.Opcode.SELF_STATE;
        core.onPlayerJoin(id);
        assertTrue(core.hasValidClientHello(id));
        assertFalse(core.isAuthenticated(id));
        assertEquals(List.of(new ServerHello(2)), bridge.sent.get(id));
        bridge.failOpcode = 0;
        core.tick();
        assertTrue(core.isAuthenticated(id));
        core.onPlayerLeave(id);
        core.onPlayerJoin(id);
        assertFalse(core.hasValidClientHello(id));
        assertEquals(1, bridge.count(id, ServerHello.class));
    }

    // 护甲在干净穿戴时不写标签，首次沾污懒分配 ID，炼药锅洗净后立即清除标签并删库
    @Test
    void armorLazyIdAssignmentAndCleanRemovalInWaterCauldron() throws Exception {
        double x;
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        UUID player = bridge.add();
        String assignedId;
        LegKinematics.BlockLookup cauldron = (bx, by, bz, out) -> {
            if (bx == 0 && by == 64 && bz == 0) {
                out.fluid = LegKinematics.Medium.WATER;
                out.fluidBottom = 64.0 + LegKinematics.Const.CAULDRON_BOTTOM;
                out.fluidTop = LegKinematics.cauldronTop(64, 3);
                out.fluidInset = LegKinematics.Const.CAULDRON_INSET;
            }
        };

        handshake(core, player, sampleMask(true, true));
        bridge.move(player, 0.5, 64.0, 0.5, true, false, null, false, false);
        core.tick();
        assertTrue(bridge.assignedIds.isEmpty());
        assertNull(bridge.equipped.get(player)[DirtyShoeServerCore.Slot.BOOTS]);
        for (int i = 1; i <= 120; i++) {
            bridge.move(player, 0.5 + i * 0.5, 64.0, 0.5, true, false, null, false, false);
            core.tick();
            if (!bridge.assignedIds.isEmpty()) break;
        }
        assertEquals(1, bridge.assignedIds.size());
        assignedId = bridge.assignedIds.get(0);
        assertEquals(assignedId, bridge.equipped.get(player)[DirtyShoeServerCore.Slot.BOOTS]);
        assertFalse(core.armorData(assignedId).isEmpty());

        // 在装满水的炼药锅内腔中往返小步移动直至靴子彻底洗净（先归位再往返以避开传送阈值）
        bridge.move(player, 0.5, 64.3, 0.5, true, false, cauldron, true, false);
        bridge.inputs.put(player, new DirtyShoeServerCore.PlayerTickInput(
            0.5, 64.3, 0.5, 0.0f, 0.0f, 0.0f, 0.05f,
            true, false, false, false, false, false, true, false,
            true, true, 0.0f, 1.0f, 1.0, 0.0, 0.0, 0.0, bridge.config.rain, bridge.config.actions,
            true, false, true, false, cauldron, false, false, false
        ));
        core.tick();
        for (int i = 0; i < 160 && bridge.clearedIds.isEmpty(); i++) {
            // 交替移动以触发清洗步进
            x = (i % 2 == 0) ? 0.4 : 0.6;
            bridge.positions.put(player, new double[]{x, 64.3, 0.5});
            bridge.inputs.put(player, new DirtyShoeServerCore.PlayerTickInput(
                x, 64.3, 0.5, 0.0f, 0.0f, i * 0.2f, 0.05f,
                true, false, false, false, false, false, true, false,
                true, true, 0.0f, 1.0f, 1.0, 0.0, 0.0, 0.0, bridge.config.rain, bridge.config.actions,
                true, false, true, false, cauldron, false, false, false
            ));
            core.tick();
        }
        assertTrue(bridge.clearedIds.contains(assignedId));
        assertNull(bridge.equipped.get(player)[DirtyShoeServerCore.Slot.BOOTS]);
        assertNull(core.armorData(assignedId));
    }

    // 真实平台首次事件前不按距离泄露近邻，入场前的开始、停止及离场关系必须成对清理
    @Test
    void trackingBeforeJoinDoesNotLeakNeighborsOrResurrectStoppedPairs() throws Exception {
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        UUID viewer = bridge.add();
        UUID newcomer = bridge.add();
        UUID target = bridge.add();
        UUID left = bridge.add();

        core.onPlayerJoin(target);
        handshake(core, viewer, null);
        core.tick();
        assertEquals(1, bridge.count(viewer, RemoteVisual.class));
        assertEquals(viewer, bridge.last(viewer, RemoteVisual.class).playerUuid());
        core.onStartTracking(newcomer, viewer);
        core.onStartTracking(newcomer, target);
        core.onStopTracking(newcomer, target);
        core.onStartTracking(newcomer, left);
        core.onPlayerLeave(left);
        core.onPlayerJoin(left);
        core.onStartTracking(viewer, newcomer);
        handshake(core, newcomer, null);
        core.tick();
        assertEquals(2, bridge.count(newcomer, RemoteVisual.class));
        assertEquals(viewer, bridge.last(newcomer, RemoteVisual.class).playerUuid());
        assertEquals(newcomer, bridge.last(viewer, RemoteVisual.class).playerUuid());
        bridge.clear();
        bridge.dimensions.put(viewer, "minecraft:the_end");
        core.onDimensionChanged(viewer);
        assertEquals(viewer, bridge.last(newcomer, RemoteClear.class).playerUuid());
        assertEquals(newcomer, bridge.last(viewer, RemoteClear.class).playerUuid());
        core.onStartTracking(newcomer, viewer);
        bridge.dimensions.put(viewer, "minecraft:overworld");
        core.onDimensionChanged(viewer);
        assertNull(bridge.last(newcomer, RemoteVisual.class));
        assertNull(bridge.last(viewer, RemoteVisual.class));
        core.onStartTracking(newcomer, viewer);
        core.onStartTracking(viewer, newcomer);
        core.onPlayerLeave(newcomer);
        bridge.clear();
        handshake(core, newcomer, null);
        assertEquals(1, bridge.count(newcomer, RemoteVisual.class));
        assertNull(bridge.last(viewer, RemoteVisual.class));
    }

    // 视觉连续变化合并下发，遮罩不引发无效广播，新观察者与命令结果仍需立即可见
    @Test
    void visualsCoalesceWithoutDelayingCommandsOrFirstTracking() throws Exception {
        int interval = DirtyShoeServerCore.Const.VISUAL_INTERVAL_TICKS;
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        UUID target = bridge.add();
        UUID viewer = bridge.add();
        UUID late = bridge.add();
        RemoteVisual latest;

        bridge.ops.add(target);
        bridge.config.dirtRateMultiplier = 10.0;
        core.onStartTracking(viewer, target);
        handshake(core, target, null);
        handshake(core, viewer, null);
        handshake(core, late, null);
        bridge.clear();
        for (int i = 0; i < interval; i++) core.onMessage(target, new SkinUpdate(sampleMask(i % 2 == 0, true)));
        assertNull(bridge.last(viewer, RemoteVisual.class));
        for (int i = 0; i < interval * 4; i++) {
            bridge.move(target, i * 3.0, 64.0, 0.5, false, false, null, false, false);
            core.tick();
        }
        assertTrue(bridge.count(viewer, RemoteVisual.class) <= 4);
        latest = bridge.last(viewer, RemoteVisual.class);
        assertNotNull(latest);
        assertLayer(core.playerData(target).inner(), latest.innerVisual(), true);
        bridge.clear();
        core.onStartTracking(late, target);
        assertEquals(target, bridge.last(late, RemoteVisual.class).playerUuid());
        assertTrue(core.commandSetCoverage(target, 0.5));
        latest = bridge.last(viewer, RemoteVisual.class);
        assertNotNull(latest);
        assertLayer(core.playerData(target).inner(), latest.innerVisual(), true);
        assertTrue(core.commandSetConcentration(target, 0.8));
        assertEquals(2, bridge.count(target, RemoteVisual.class));
        assertEquals(2, bridge.count(viewer, RemoteVisual.class));
        assertTrue(core.commandSetConcentration(target, 0.8));
        assertEquals(2, bridge.count(viewer, RemoteVisual.class));
    }

    // 实体跟踪事件驱动自身与他人的视觉同步，包括纯净原版目标
    @Test
    void trackingEventsDriveSelfAndRemoteVisualSyncAndClear() throws Exception {
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        UUID viewer = bridge.add();
        UUID target = bridge.add();

        core.onPlayerJoin(target);
        bridge.positions.put(target, new double[]{200.0, 64.0, 200.0});
        handshake(core, viewer, sampleMask(true, true));
        assertEquals(viewer, bridge.last(viewer, RemoteVisual.class).playerUuid());
        bridge.clear();
        core.onStartTracking(viewer, target);
        assertEquals(target, bridge.last(viewer, RemoteVisual.class).playerUuid());
        bridge.clear();
        core.onStopTracking(viewer, target);
        assertEquals(target, bridge.last(viewer, RemoteClear.class).playerUuid());
        core.onPlayerDeath(target);
        core.onPlayerRespawn(target);
        assertTrue(core.playerData(target).inner().isEmpty());
    }

    // 验证距离回退模式下超距、跨维度、死亡、重生与离场清理
    @Test
    void fallbackDistanceTrackingDimensionDeathAndRespawnWork() throws Exception {
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        UUID a = bridge.add();
        UUID b = bridge.add();

        bridge.distanceFallback = true;
        handshake(core, a, null);
        handshake(core, b, null);
        bridge.clear();
        bridge.positions.put(b, new double[]{96.5, 64.0, 0.5});
        core.tick();
        assertNull(bridge.last(a, RemoteClear.class));
        bridge.positions.put(b, new double[]{96.51, 64.0, 0.5});
        core.tick();
        assertEquals(b, bridge.last(a, RemoteClear.class).playerUuid());
        bridge.clear();
        bridge.positions.put(b, new double[]{10.0, 64.0, 0.0});
        core.tick();
        assertEquals(b, bridge.last(a, RemoteVisual.class).playerUuid());
        bridge.clear();
        bridge.dimensions.put(b, "minecraft:the_nether");
        core.onDimensionChanged(b);
        assertEquals(b, bridge.last(a, RemoteClear.class).playerUuid());
        bridge.dimensions.put(b, "minecraft:overworld");
        core.tick();
        bridge.clear();
        core.onPlayerDeath(b);
        assertEquals(b, bridge.last(a, RemoteClear.class).playerUuid());
        core.onPlayerRespawn(b);
        assertEquals(b, bridge.last(a, RemoteVisual.class).playerUuid());
        bridge.clear();
        bridge.online.remove(b);
        core.onPlayerLeave(b);
        assertEquals(b, bridge.last(a, RemoteClear.class).playerUuid());
        core.saveAll();
    }

    // 验证服务端原生命令、权限裁决与 SkinUpdate 生效
    @Test
    void serverCommandsEnforcePermissionsAndUpdateAuthoritativeState() throws Exception {
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        UUID normal = bridge.add();
        UUID op = bridge.add();
        Map<DirtyPermission, Boolean> nodes = new EnumMap<>(DirtyPermission.class);

        bridge.ops.add(op);
        handshake(core, normal, null);
        handshake(core, op, null);
        bridge.clear();
        assertTrue(core.commandHelp(normal));
        assertEquals(1, bridge.chats.get(normal).size());
        for (String line : bridge.chats.get(normal)) {
            assertFalse(line.contains("[DirtyShoe]"));
            assertTrue(line.startsWith("§a/dirtyshoe "));
        }
        assertFalse(core.commandArmorCheck(normal, false));
        assertFalse(core.commandSetCoverage(normal, 0.5));
        assertFalse(core.commandEffect(normal, true, 2, 30.0, false));
        assertTrue(core.commandCurrent(normal));

        nodes.put(DirtyPermission.SET, true);
        bridge.perms.put(normal, nodes);
        assertTrue(core.commandSetCoverage(normal, 0.5));
        assertTrue(core.commandSetConcentration(normal, 0.8));
        assertTrue(core.playerData(normal).inner().concentration() > 0.79);
        assertTrue(core.commandEffect(op, true, 3, Climate.Const.PERMANENT, false));
        assertEquals(3, core.playerData(op).climate().wetManualLevel());
        assertTrue(core.commandEffect(op, true, 0, 0.0, false));
        assertEquals(0, core.playerData(op).climate().wetManualLevel());

        // 客户端上报 SkinUpdate 更新裤腿外层显示开关
        core.onPayload(op, DirtyShoeProtocol.encode(new SkinUpdate(sampleMask(false, true))));
        assertTrue(core.isAuthenticated(op));
    }

    // 验证 ServerI18n 语言归一化、回退、路径穿越防护及 DirtyMessages 无前缀格式
    @Test
    void serverI18nFallbacksAndLiteBansMessagesWork() {
        Map<String, String> en = Map.of(
            "dirtyshoe.menu.current", "View status",
            "dirtyshoe.menu.armorcheck", "Toggle armor",
            "dirtyshoe.menu.coverage", "Set coverage",
            "dirtyshoe.menu.concentration", "Set concentration",
            "dirtyshoe.menu.effect_arg", "<seconds|infinity>",
            "dirtyshoe.menu.effect", "Set effect",
            "dirtyshoe.command.set_coverage", "§fCoverage set to §a%1$s"
        );
        Map<String, String> zh = Map.of(
            "dirtyshoe.command.set_coverage", "§f已将覆盖率设为 §a%1$s"
        );
        ServerI18n i18n = new ServerI18n(path -> {
            String json;
            if (path.endsWith("/en_us.json")) json = toJson(en);
            else if (path.endsWith("/zh_cn.json")) json = toJson(zh);
            else return null;
            return new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8));
        });
        List<String> help = DirtyMessages.help((key, args) -> i18n.format("en_us", key, args), true);
        assertEquals("en_us", ServerI18n.normalizeLocale("../etc/passwd"));
        assertEquals("zh_cn", ServerI18n.normalizeLocale("ZH-cn"));
        assertEquals("§f已将覆盖率设为 §a50%", i18n.format("zh_cn", "dirtyshoe.command.set_coverage", "50%"));
        assertEquals("View status", i18n.format("zh_cn", "dirtyshoe.menu.current"));
        assertEquals("View status", i18n.format("ja_jp", "dirtyshoe.menu.current"));
        assertEquals("missing.key", i18n.format("en_us", "missing.key"));
        assertEquals(7, help.size());
        assertFalse(help.get(0).contains("[DirtyShoe]"));
    }

    // 验证配置新增默认值、钳制与就地热重载
    @Test
    void configReloadsInPlaceAndClampsDirtRate() throws Exception {
        Path cfgDir = temp.resolve("cfg");
        DirtyShoeConfig config = DirtyShoeConfig.load(cfgDir, WorldDirtyStorage::warn);

        assertTrue(config.armorCheck);
        assertTrue(config.showHudEffects);
        assertEquals(1.0, config.dirtRateMultiplier);
        assertFalse(config.requireClientMod);
        assertTrue(config.saveArmorCheckAsync(cfgDir, false, WorldDirtyStorage::warn).join());
        Files.writeString(
            cfgDir.resolve(DirtyShoeConfig.Const.FILE_NAME),
            "{\"armorCheck\":false,\"showHudEffects\":false,\"dirtRateMultiplier\":99.0,\"requireClientMod\":true}",
            StandardCharsets.UTF_8
        );
        config.reload(cfgDir, WorldDirtyStorage::warn);
        assertFalse(config.armorCheck);
        assertFalse(config.showHudEffects);
        assertEquals(10.0, config.dirtRateMultiplier);
        assertTrue(config.requireClientMod);
    }

    // 验证护甲 LRU 容量控制防止超限、按存在分片加载以及有序异步批量落盘
    @Test
    void storageEvictsLruArmorAndSavesBatchesAsynchronously() throws Exception {
        WorldDirtyStorage storage = new WorldDirtyStorage(temp, WorldDirtyStorage::warn);
        List<String> evicted;
        UUID id = UUID.randomUUID();
        Map<String, SoilLayer> loaded;

        storage.setArmorCapacity(3, 2);
        storage.markArmorDirty("a", dirty());
        storage.markArmorDirty("b", dirty());
        storage.markArmorDirty("c", dirty());
        // 访问 a 使其成为最近活跃条目，再插入 d 应淘汰最久未活跃的 b
        storage.touchArmor("a");
        evicted = storage.markArmorDirty("d", dirty());
        assertEquals(List.of("b"), evicted);
        assertTrue(storage.saveDirtyArmorAsync().join());
        assertTrue(storage.savePlayerAsync(id, player()).join());
        storage.flushPending();
        loaded = new WorldDirtyStorage(temp, WorldDirtyStorage::warn).loadArmor();
        assertEquals(Set.of("a", "c", "d"), loaded.keySet());
        assertPlayer(player(), new WorldDirtyStorage(temp, WorldDirtyStorage::warn).loadPlayer(id));
    }

    // 验证旧版单一护甲字典迁移与损坏文件保护
    @Test
    void legacyArmorMigratesAndDamagedFilesStayIntact() throws Exception {
        byte[] bad = {1, 2, 3};
        UUID id = UUID.randomUUID();
        WorldDirtyStorage storage = new WorldDirtyStorage(temp, (message, error) -> {});
        Path shard;

        AtomicFiles.writeAtomic(storage.armorPath(), DirtyShoeCodec.encodeArmorStore(Map.of("shared", dirty())));
        assertTrue(storage.loadArmor().containsKey("shared"));
        storage.markArmorDirty("shared", null);
        assertTrue(storage.saveDirtyArmor());
        assertTrue(storage.loadArmor().isEmpty());
        try (var files = Files.list(temp.resolve("dirtyshoe/armor"))) {
            shard = files.findFirst().orElseThrow();
        }
        Files.write(shard, bad);
        storage.loadArmor();
        storage.markArmorDirty("shared", dirty());
        assertFalse(storage.saveDirtyArmor());
        assertArrayEquals(bad, Files.readAllBytes(shard));
        AtomicFiles.writeAtomic(storage.playerPath(id), bad);
        storage.loadPlayer(id);
        assertFalse(storage.savePlayer(id, PlayerPersistenceData.empty()));
        assertArrayEquals(bad, Files.readAllBytes(storage.playerPath(id)));
    }

    // 离开火格后仍在燃烧，等级不变也应立即同步接触标志
    @Test
    void burningContactSync() throws Exception {
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        UUID id = bridge.add();
        Climate.Snapshot snapshot;

        handshake(core, id, null);
        for (boolean fire : List.of(true, false)) {
            bridge.clear();
            bridge.inputs.put(id, new DirtyShoeServerCore.PlayerTickInput(
                0.5, 64, 0.5, 0, 0, 0, 0,
                true, false, false, false, false, false, true, false,
                true, true, 0, 1, 1, 0, 0, 0, bridge.config.rain, bridge.config.actions,
                fire, false, false, false, (x, y, z, cell) -> cell.setFire(y), false, false, true
            ));
            core.tick();
            snapshot = bridge.last(id, SelfState.class).climate();
            assertEquals(fire, snapshot.wasFire());
            assertTrue(snapshot.wasOnFire());
            assertEquals(0.5, snapshot.fireProtection());
            assertEquals(core.playerData(id).climate(), snapshot);
        }
        bridge.stand(id, 0);
        core.tick();
        assertFalse(bridge.last(id, SelfState.class).climate().wasOnFire());
    }

    // 普通雨和雷暴连续切换时，即使等级不变也要立即下发
    @Test
    void thunderSwitchSyncsBeforePeriodicUpdate() throws Exception {
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        UUID id = bridge.add();
        SelfState state;

        handshake(core, id, null);
        for (double rain : List.of(0.5, 1.0, 0.5)) {
            bridge.clear();
            bridge.stand(id, rain);
            core.tick();
            state = (SelfState) DirtyShoeProtocol.decodeServer(DirtyShoeProtocol.encode(bridge.last(id, SelfState.class)));
            assertTrue(state.climate().wasRain());
            assertEquals(rain == 1, state.climate().wasThunder());
            assertEquals(core.playerData(id).climate(), state.climate());
        }
    }

    // 静止时只保存实际变化的环境或倒计时，干净玩家的空转时钟不能创建无意义存档
    @Test
    void stationaryClimateAndFiniteTimersSurviveAutosaveLogoutAndRestart() throws Exception {
        int interval = DirtyShoeServerCore.Const.SELF_STATE_INTERVAL_TICKS;
        FakeBridge bridge = new FakeBridge();
        WorldDirtyStorage storage = new WorldDirtyStorage(temp, bridge::logWarn);
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        UUID clean = bridge.add();
        UUID rainy = bridge.add();
        UUID manual = bridge.add();
        Climate.Snapshot savedRain;
        Climate.Snapshot savedTimer;

        bridge.config.armorCheck = false;
        bridge.ops.add(manual);
        core.onPlayerJoin(clean);
        core.onPlayerJoin(rainy);
        handshake(core, manual, null);
        assertFalse(core.playerData(manual).armorCheck());
        bridge.stand(clean, 0.0);
        bridge.stand(rainy, 0.5);
        bridge.stand(manual, 0.0);
        core.tick();
        assertTrue(core.commandEffect(manual, true, 3, 60.0, false));
        core.saveDirty();
        bridge.clear();
        // 首个周期允许同步命令改变的综合倍率，后续倍率不变仍要同步时钟
        for (int i = 0; i < interval * 3; i++) core.tick();
        assertEquals(3, bridge.count(manual, SelfState.class));
        assertEquals(core.playerData(manual).climate(), bridge.last(manual, SelfState.class).climate());
        core.saveDirty();
        storage.flushPending();
        assertFalse(Files.exists(storage.playerPath(clean)));
        assertEquals(core.playerData(rainy).climate(), storage.loadPlayer(rainy).climate());
        assertEquals(core.playerData(manual).climate(), storage.loadPlayer(manual).climate());
        // 保证避雨后仍有足够的降雨残留用于验证存盘
        for (int i = 0; i < interval; i++) core.tick();
        bridge.stand(rainy, 0.0);
        for (int i = 0; i < interval; i++) core.tick();
        savedRain = core.playerData(rainy).climate();
        savedTimer = core.playerData(manual).climate();
        assertTrue(savedRain.rainBonus() > 0.0);
        assertFalse(savedRain.wasRain());
        assertTrue(savedTimer.wetManualRemaining() < storage.loadPlayer(manual).climate().wetManualRemaining());
        core.onPlayerLogout(rainy);
        core.onPlayerLogout(manual);
        core.saveAll();
        assertFalse(Files.exists(storage.playerPath(clean)));
        bridge.config.armorCheck = true;
        core = core(bridge);
        core.onPlayerJoin(rainy);
        core.onPlayerJoin(manual);
        assertEquals(savedRain, core.playerData(rainy).climate());
        assertEquals(savedTimer, core.playerData(manual).climate());
        assertEquals(SoilState.ArmorOverride.FOLLOW, core.playerData(manual).armorOverride());
        assertTrue(core.playerData(manual).armorCheck());
    }

    // 有待写任务时离场与重登不得等待全局屏障，关服必须按提交顺序写入最新会话
    @Test
    @Timeout(10)
    void logoutAndImmediateRejoinUseLatestPendingSnapshotWithoutBlocking() {
        FakeBridge bridge = new FakeBridge();
        WorldDirtyStorage storage = new WorldDirtyStorage(temp, bridge::logWarn);
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        UUID id = bridge.add();
        CompletableFuture<Void> release = new CompletableFuture<>();
        CompletableFuture<Void> blocker;

        bridge.ops.add(id);
        core.onPlayerJoin(id);
        // 超时自动释放队列，回归时也不会把后续测试永久卡在共享执行器中
        blocker = AtomicFiles.runIoAsync(() -> release.orTimeout(5, TimeUnit.SECONDS).join());
        try {
            assertTrue(core.commandEffect(id, true, 1, 100.0, false));
            core.saveDirty();
            assertTrue(core.commandEffect(id, true, 2, 90.0, false));
            core.onPlayerLogout(id);
            core.onPlayerJoin(id);
            assertEquals(2, core.playerData(id).climate().wetManualLevel());
            assertTrue(core.commandEffect(id, true, 3, 80.0, false));
            core.onPlayerLeave(id);
            assertFalse(blocker.isDone());
            assertFalse(Files.exists(storage.playerPath(id)));
        } finally {
            release.complete(null);
            core.saveAll();
        }
        assertNull(core.playerData(id));
        assertEquals(3, storage.loadPlayer(id).climate().wetManualLevel());
    }

    // 保存目录暂时不可用后写入新快照，重登不得再恢复先前失败的数据
    @Test
    void successfulLaterWriteSupersedesOldFailureForOfflinePlayer() throws Exception {
        FakeBridge bridge = new FakeBridge();
        WorldDirtyStorage storage = new WorldDirtyStorage(temp, bridge::logWarn);
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        UUID id = bridge.add();
        Path directory = storage.playerPath(id).getParent();

        bridge.ops.add(id);
        core.onPlayerJoin(id);
        Files.createDirectories(directory.getParent());
        Files.write(directory, new byte[]{1});
        assertTrue(core.commandEffect(id, true, 1, 100.0, false));
        core.saveDirty();
        storage.flushPending();
        assertFalse(bridge.warnings.isEmpty());
        Files.delete(directory);
        assertTrue(core.commandEffect(id, true, 2, 90.0, false));
        core.onPlayerLogout(id);
        storage.flushPending();
        assertNull(core.playerData(id));
        core.onPlayerJoin(id);
        assertEquals(2, core.playerData(id).climate().wetManualLevel());
        core.saveAll();
        assertEquals(2, storage.loadPlayer(id).climate().wetManualLevel());
    }

    // 保护损坏分片中的护甲，模拟与命令均不得重绑、洗掉标签或覆盖原始字节
    @Test
    void unavailableArmorIsNotReboundOrClearedByPhysicsAndCommands() throws Exception {
        FakeBridge bridge = new FakeBridge();
        WorldDirtyStorage storage = new WorldDirtyStorage(temp, bridge::logWarn);
        DirtyShoeServerCore core;
        UUID id = bridge.add();
        String armor = armorKey("locked-boots");
        Path shard;
        byte[] broken = {1, 2, 3};

        storage.markArmorDirty(armor, dirty());
        assertTrue(storage.saveDirtyArmor());
        try (var files = Files.list(temp.resolve("dirtyshoe/armor"))) {
            shard = files.findFirst().orElseThrow();
        }
        Files.write(shard, broken);
        core = new DirtyShoeServerCore(bridge, storage);
        assertTrue(core.isArmorUnavailable(armor));
        bridge.ops.add(id);
        bridge.equipped.get(id)[DirtyShoeServerCore.Slot.BOOTS] = armor;
        bridge.move(id, 0.5, 64.0, 0.5, true, false, null, false, false);
        handshake(core, id, null);
        core.tick();
        assertTrue(core.commandSetCoverage(id, 1.0));
        assertNull(core.armorData(armor));
        assertNull(bridge.last(id, RemoteVisual.class).bootsId());
        assertTrue(core.commandSetCoverage(id, 0.0));
        core.saveAll();
        assertEquals(armor, bridge.equipped.get(id)[DirtyShoeServerCore.Slot.BOOTS]);
        assertTrue(bridge.clearedIds.isEmpty());
        assertTrue(bridge.assignedIds.isEmpty());
        assertArrayEquals(broken, Files.readAllBytes(shard));
        Files.write(storage.armorPath(), broken);
        core = core(bridge);
        assertNull(core.newArmorId());
    }

    // 验证异步自动保存、离场保存与关服等待刷新
    @Test
    void serverAutosavesAt600TicksAndLogoutAndForceSavePersist() {
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        WorldDirtyStorage storage = new WorldDirtyStorage(temp, WorldDirtyStorage::warn);
        UUID id = bridge.add();

        core.onPlayerJoin(id);
        for (int i = 1; i <= 599; i++) {
            bridge.move(id, i * 0.25, 64.0, 0.5, false, false, null, false, false);
            core.tick();
        }
        assertFalse(Files.exists(storage.playerPath(id)));
        core.tick();
        core.saveAll();
        assertFalse(storage.loadPlayer(id).inner().isEmpty());
        core.onPlayerLogout(id);
        assertEquals(0, core.sessionCount());
    }

    // 验证皮肤与护甲存档编解码边界及异常输入拒绝
    @Test
    void codecLimitsMalformedPayloadsAndAtomicFilesWork() throws Exception {
        byte[] raw = new byte[DirtyShoeCodec.Const.MAX_DECOMPRESSED_BYTES];
        byte[] framedBomb;
        ByteArrayOutputStream bomb = new ByteArrayOutputStream();
        Path file = temp.resolve("nested/data.dat");

        new Random(42).nextBytes(raw);
        assertArrayEquals(raw, DirtyShoeCodec.decompress(DirtyShoeCodec.compress(raw)));
        try (var zip = new DeflaterOutputStream(bomb)) {
            zip.write(new byte[DirtyShoeCodec.Const.MAX_DECOMPRESSED_BYTES + 1]);
        }
        assertThrows(IOException.class, () -> DirtyShoeCodec.decompress(bomb.toByteArray()));
        framedBomb = new byte[bomb.size() + 2];
        framedBomb[0] = DirtyShoeProtocol.Opcode.SKIN_UPDATE;
        framedBomb[1] = 1;
        System.arraycopy(bomb.toByteArray(), 0, framedBomb, 2, bomb.size());
        assertThrows(IOException.class, () -> DirtyShoeProtocol.decode(framedBomb));
        assertThrows(IOException.class, () -> DirtyShoeCodec.decodeArmorStore(DirtyShoeCodec.encodePlayerData(player())));
        assertEquals("example.org:25565", AtomicFiles.normalizeServerKey(" EXAMPLE.ORG/// "));
        assertEquals("[2001:db8::1]:1234", AtomicFiles.normalizeServerKey(
            AtomicFiles.formatSocketAddress(InetSocketAddress.createUnresolved("2001:DB8::1", 1234))));
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", AtomicFiles.sha256Hex("abc"));
        AtomicFiles.writeAtomic(file, new byte[]{1, 2});
        AtomicFiles.writeAtomicAsync(file, new byte[]{3}).join();
        assertArrayEquals(new byte[]{3}, AtomicFiles.readIfExistsAsync(file).join());
    }

    // 验证单边模式存档隔离与护甲一对一追踪
    @Test
    void pluginArmorMemoryAndClientLocalStorageRemainIntact() {
        UUID id = UUID.randomUUID();
        ClientLocalStorage storage = new ClientLocalStorage(temp, WorldDirtyStorage::warn);
        PluginArmorMemory m = memoryWithDirtyBoots();
        PluginArmorMemory.Piece original = m.equippedBoots();
        EquippedArmorSnapshot[] exported;
        ClientServerPersistenceData loaded;

        memoryTick(m, false,
            slot("feet", SlotKind.EQUIPPED_FEET, "boots"),
            slot("inv", SlotKind.PLAYER_INVENTORY, "boots"));
        assertNotSame(m.equippedBoots(), m.pieceForSlot("inv"));
        assertTrue(m.pieceForSlot("inv").soil.isEmpty());
        exported = m.exportEquipped();
        assertTrue(storage.saveAsync(" EXAMPLE.ORG/ ", id, new ClientServerPersistenceData(player(), exported[0], exported[1])).join());
        loaded = new ClientLocalStorage(temp, WorldDirtyStorage::warn).load("example.org:25565", id, true);
        assertNotNull(loaded);
        assertPlayer(player(), loaded.player());
        assertArmorSnapshot(exported[0], loaded.boots());
        assertNull(storage.load("other.org", id, true));
        dropTick(m, true, false, 0, Const.LOADED, List.of());
        dropTick(m, false, true, 0, Const.LOADED, List.of());
        assertSame(original, m.equippedBoots());
    }

    // 验证远端视觉缓存按变更刷新且换件重置遮罩
    @Test
    void remotePlayerStateUpdatesOnlyOnVisualChanges() {
        long skinVersion;
        UUID id = UUID.randomUUID();
        SoilLayer source = dirty();
        RemoteVisual visual = new RemoteVisual(id, true, source, new SoilLayer(), "old", source, null, null, 3);
        RemotePlayerState remote = new RemotePlayerState(visual);

        remote.soil.inner.sampled = true;
        remote.soil.boots.sampled = true;
        remote.soil.inner.original[1] = 0;
        skinVersion = remote.soil.inner.version;
        remote.update(visual);
        assertEquals(skinVersion, remote.soil.inner.version);
        source.hit(0, 0xabcdef, false);
        remote.update(visual);
        assertEquals(skinVersion + 1, remote.soil.inner.version);
        assertFalse(remote.soil.inner.exists(1));
        remote.update(new RemoteVisual(id, true, new SoilLayer(), new SoilLayer(), "new", new SoilLayer(), null, null, 3));
        assertEquals("new", remote.bootsId);
        assertFalse(remote.soil.boots.sampled);
        assertTrue(remote.soil.boots.isEmpty());
    }

    // 验证外部权限桥接对 Bukkit 混合端的查询
    @Test
    void permissionBridgeResolvesBukkitPermissions() {
        Map<String, Boolean> bukkitPerms = new HashMap<>();
        Object mockPlayer = new Object() {
            // 提供模拟混合端实体
            @SuppressWarnings("unused")
            public Object getBukkitEntity() {
                return new Object() {
                    // 判断节点是否显式设置
                    public boolean isPermissionSet(String n) {
                        return bukkitPerms.containsKey(n);
                    }

                    // 返回模拟权限授权状态
                    public boolean hasPermission(String n) {
                        return Boolean.TRUE.equals(bukkitPerms.get(n));
                    }
                };
            }
        };

        assertNull(PermissionBridge.queryExternal(UUID.randomUUID(), mockPlayer, DirtyPermission.HELP));
        bukkitPerms.put("dirtyshoe.set", true);
        assertEquals(Boolean.TRUE, PermissionBridge.queryExternal(UUID.randomUUID(), mockPlayer, DirtyPermission.SET));
        bukkitPerms.put(DirtyPermission.Const.WILDCARD_NODE, true);
        bukkitPerms.put(DirtyPermission.SET.node, false);
        assertEquals(Boolean.FALSE, PermissionBridge.queryExternal(UUID.randomUUID(), mockPlayer, DirtyPermission.SET));
        bukkitPerms.remove(DirtyPermission.SET.node);
        assertEquals(Boolean.TRUE, PermissionBridge.queryExternal(UUID.randomUUID(), mockPlayer, DirtyPermission.SET));
        bukkitPerms.put(DirtyPermission.Const.WILDCARD_NODE, false);
        assertEquals(Boolean.FALSE, PermissionBridge.queryExternal(UUID.randomUUID(), mockPlayer, DirtyPermission.SET));
    }

    // 验证气候状态快照往返一致性
    @Test
    void climateSnapshotRestoresExactly() {
        Climate a = climate();
        Climate b = new Climate();
        Climate.Snapshot beforeClear;

        b.restore(a.snapshot());
        assertEquals(a.snapshot(), b.snapshot());
        for (int i = 0; i < 40; i++) {
            a.tick(0.05, i < 10, i > 30, false, false, false, 0.75, 0.0, 0.65, i % 2 == 0, 0.3, new RainSettings());
            b.tick(0.05, i < 10, i > 30, false, false, false, 0.75, 0.0, 0.65, i % 2 == 0, 0.3, new RainSettings());
            assertEquals(a.snapshot(), b.snapshot());
        }
        beforeClear = a.snapshot();
        a.clear();
        assertNotEquals(beforeClear.waterAge(), a.snapshot().waterAge());
    }

    // 序列化简单键值映射为 JSON 供多语言测试流使用
    private static String toJson(Map<String, String> entries) {
        boolean first = true;
        StringBuilder sb = new StringBuilder("{");

        for (var entry : entries.entrySet()) {
            if (!first) sb.append(',');
            first = false;
            sb.append('"').append(entry.getKey()).append("\":\"").append(entry.getValue()).append('"');
        }
        return sb.append('}').toString();
    }

    // 加载阶段禁止物理、握手、保存和提前清理护甲
    @Test
    void asyncJoinAndLazyArmor() {
        FakeBridge bridge = new FakeBridge();
        AsyncStorage storage = new AsyncStorage();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        UUID id = bridge.add();
        CompletableFuture<PlayerPersistenceData> stale = storage.player;

        bridge.equipped.get(id)[0] = armorKey("boots");
        bridge.move(id, 0, 64, 0, true, false, null, false, false);
        core.onPlayerJoin(id);
        core.tick();
        core.saveAll();
        assertNull(core.playerData(id));
        assertTrue(bridge.sent.get(id).isEmpty());
        assertEquals(0, storage.reads);
        core.onPlayerLeave(id);
        assertEquals(1, storage.releases);
        storage.player = new CompletableFuture<>();
        core.onPlayerJoin(id);
        core.onMessage(id, new ClientHello(2, null));
        stale.complete(player());
        core.tick();
        assertNull(core.playerData(id));
        assertFalse(core.isAuthenticated(id));
        assertEquals(0, storage.writes);
        storage.player.complete(PlayerPersistenceData.empty());
        assertNull(core.playerData(id));
        core.tick();
        assertTrue(core.isAuthenticated(id));
        assertTrue(core.isArmorUnavailable(armorKey("boots")));
        core.tick();
        assertEquals(1, storage.reads);
        assertTrue(bridge.clearedIds.isEmpty());
        storage.armor.complete(dirty());
        assertNull(core.armorData(armorKey("boots")));
        core.tick();
        assertNotNull(core.armorData(armorKey("boots")));
        assertEquals(armorKey("boots"), bridge.equipped.get(id)[0]);
        assertTrue(bridge.clearedIds.isEmpty());
        bridge.equipped.get(id)[0] = armorKey("missing");
        storage.armor = new CompletableFuture<>();
        core.tick();
        assertTrue(bridge.clearedIds.isEmpty());
        storage.armor.complete(null);
        core.tick();
        assertEquals(List.of(armorKey("missing")), bridge.clearedIds);
    }

    // 查询异常不能被当成空记录
    @Test
    void failedReadsNeverClearOrOverwrite() {
        FakeBridge bridge = new FakeBridge();
        AsyncStorage storage = new AsyncStorage();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        UUID id = bridge.add();

        bridge.equipped.get(id)[0] = armorKey("boots");
        bridge.move(id, 0, 64, 0, true, false, null, false, false);
        core.onPlayerJoin(id);
        storage.player.complete(PlayerPersistenceData.empty());
        core.tick();
        storage.armor.completeExceptionally(new IOException());
        core.tick();
        core.tick();
        assertTrue(bridge.clearedIds.isEmpty());
        assertEquals(1, storage.reads);
        storage.armor = CompletableFuture.completedFuture(dirty());
        for (int i = 0; i < 300; i++) core.tick();
        assertEquals(2, storage.reads);
        assertNotNull(core.armorData(armorKey("boots")));
        assertTrue(bridge.clearedIds.isEmpty());
        core.onPlayerLeave(id);
        storage.player = CompletableFuture.failedFuture(new IOException());
        core.onPlayerJoin(id);
        core.tick();
        assertNull(core.playerData(id));
        assertEquals(0, storage.writes);
    }

    // 校验统一指令、清除语法、语言与水花即时同步
    @Test
    void unifiedCommands() {
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        UUID id = bridge.add();
        List<Message> sent = bridge.sent.get(id);

        core.onPlayerJoin(id);
        core.onMessage(id, new ClientHello(2, null));
        assertTrue(core.command(id));
        assertTrue(core.command(id, "current"));
        assertFalse(core.command(id, "reload"));
        bridge.ops.add(id);
        assertFalse(core.commandReload(id));
        bridge.reload = true;
        bridge.config.serverLocale = "zh_cn";
        assertTrue(core.commandReload(null));
        assertEquals(ServerI18n.tr("zh_cn", "dirtyshoe.command.reloaded"), bridge.console);
        assertTrue(core.command(id, "reload"));
        assertEquals("Wet", core.translator(id).tr("effect.dirtyshoe.wet"));
        bridge.config.messageMode = "server_only";
        assertEquals(ServerI18n.tr("zh_cn", "effect.dirtyshoe.wet"), core.translator(id).tr("effect.dirtyshoe.wet"));
        assertTrue(core.command(id, "set", "armorcheck", "disable"));
        assertTrue(core.command(id, "set", "coverage", "50%"));
        assertTrue(core.command(id, "set", "concentration", "40%"));
        assertFalse(core.command(id, "set", "effect", "wet", "10", "3", "yes"));
        assertFalse(core.command(id, "set", "effect", "wet", "10", "256"));
        assertTrue(core.command(id, "set", "effect", "wet", "infinity", "10"));
        assertTrue(sent.stream().anyMatch(m -> m instanceof RemoteVisual v && v.wetParticleLevel() == 5));
        sent.clear();
        assertTrue(core.command(id, "set", "effect", "wet", "infinity", "10", "true"));
        assertTrue(sent.stream().anyMatch(m -> m instanceof RemoteVisual v && v.wetParticleLevel() == 0));
        for (String clear : List.of("clear", "0", "0 1", "30 0", "infinity 0 false")) {
            assertTrue(core.command(id, "set", "effect", "dry", "30", "1", "true"));
            assertTrue(core.playerData(id).climate().dryManualHideParticles());
            assertTrue(core.command(id, ("set effect dry " + clear).split(" ")));
            assertEquals(0, core.playerData(id).climate().dryManualLevel());
            assertFalse(core.playerData(id).climate().dryManualHideParticles());
        }
    }

    // 新快照标志往返与非法水花字节拦截
    @Test
    void extendedClimateAndParticleWire() throws IOException {
        byte[] frame;
        byte[] body;
        byte[] invalid;
        UUID id = UUID.randomUUID();
        Climate climate = new Climate();
        SelfState state;

        climate.tick(0.25, false, false, false, false, false, 0, 3, 0, true, 0, new RainSettings());
        climate.wetCommand.set(2, 60, true);
        climate.dryCommand.set(1, 60, true);
        climate.refresh();
        state = new SelfState(climate.snapshot(), 1, 1, 1, true, 0.0, 0.0);
        assertEquals(state, DirtyShoeProtocol.decodeServer(DirtyShoeProtocol.encode(state)));
        assertEquals(2, DirtyShoeProtocol.Const.PROTOCOL_VERSION);
        assertEquals(1, DirtyShoeCodec.Const.FORMAT_VERSION);
        for (int level : List.of(-1, 6, 256)) {
            assertThrows(IOException.class, () -> DirtyShoeProtocol.encode(
                new RemoteVisual(id, true, dirty(), dirty(), null, null, null, null, level)));
        }
        frame = DirtyShoeProtocol.encode(new RemoteVisual(id, true, dirty(), dirty(), null, null, null, null, 5));
        assertEquals(5, ((RemoteVisual) DirtyShoeProtocol.decodeServer(frame)).wetParticleLevel());
        body = Arrays.copyOfRange(frame, 2, frame.length);
        if (frame[1] == DirtyShoeProtocol.Const.COMPRESS_ON) body = DirtyShoeCodec.decompress(body);
        invalid = new byte[body.length + 2];
        invalid[0] = frame[0];
        System.arraycopy(body, 0, invalid, 2, body.length);
        invalid[invalid.length - 1] = (byte) 255;
        assertThrows(IOException.class, () -> DirtyShoeProtocol.decodeServer(invalid));
    }

    // 独立按旧版字段顺序生成存档，装备段紧接预算
    private static byte[] legacyFile(boolean client, int flag, boolean trailing) throws IOException {
        ByteArrayOutputStream raw = new ByteArrayOutputStream();

        try (var out = new DataOutputStream(raw)) {
            out.writeInt(DirtyShoeCodec.Const.MAGIC);
            out.writeByte(1);
            out.writeByte(client ? DirtyShoeCodec.FileKind.CLIENT_SERVER : DirtyShoeCodec.FileKind.PLAYER);
            DirtyShoeCodec.writeLayerFull(out, dirty());
            DirtyShoeCodec.writeLayerFull(out, new SoilLayer());
            for (double value : new double[]{100, 0.5, 0, 0, 0.1, 1}) out.writeDouble(value);
            out.writeInt(0);
            for (double value : new double[]{0.5, 0, 0.5, 0}) out.writeDouble(value);
            out.writeInt(2);
            out.writeDouble(12);
            out.writeInt(0);
            out.writeDouble(0);
            out.writeByte(flag);
            out.writeLong(12345678901L);
            out.writeDouble(0.125);
            out.writeDouble(0.25);
            out.writeDouble(0.75);
            if (client) {
                out.writeBoolean(true);
                out.writeUTF("boots");
                DirtyShoeCodec.writeLayerFull(out, dirty());
                out.writeBoolean(false);
            }
            if (trailing) out.writeByte(42);
        }
        return DirtyShoeCodec.compress(raw.toByteArray());
    }

    // 两类旧存档都要完整消费且校验标志
    @Test
    void legacyFilesPreserveBudgetsAndRejectTrailingBytes() throws IOException {
        PlayerPersistenceData data = DirtyShoeCodec.decodePlayerData(legacyFile(false, 1, false));
        ClientServerPersistenceData local = DirtyShoeCodec.decodeClientServerData(legacyFile(true, 1, false));

        assertPlayer(data, local.player());
        assertTrue(data.armorCheck());
        assertEquals(SoilState.ArmorOverride.ENABLE, data.armorOverride());
        assertEquals(SoilState.ArmorOverride.DISABLE, DirtyShoeCodec.decodePlayerData(legacyFile(false, 0, false)).armorOverride());
        assertTrue(data.inner().dirty(0));
        assertEquals(12345678901L, data.contacts());
        assertEquals(0.125, data.dustBudget());
        assertEquals(0.25, data.stain0());
        assertEquals(0.75, data.stain1());
        assertEquals(12, data.climate().wetManualRemaining());
        assertFalse(data.climate().dimensionWet());
        assertFalse(data.climate().wetManualHideParticles());
        assertFalse(data.climate().dryManualHideParticles());
        assertEquals(Climate.Const.RAIN_DECAY, data.climate().rainDecay());
        assertEquals("boots", local.boots().signature());
        assertTrue(local.boots().soil().dirty(0));
        assertNull(local.leggings());
        assertThrows(IOException.class, () -> DirtyShoeCodec.decodePlayerData(legacyFile(false, 1, true)));
        assertThrows(IOException.class, () -> DirtyShoeCodec.decodeClientServerData(legacyFile(true, 1, true)));
        assertThrows(IOException.class, () -> DirtyShoeCodec.decodePlayerData(legacyFile(false, 2, false)));
    }

    // 在解压后的真实存档上增删字节，禁止以另一种布局吞掉损坏数据
    @Test
    void climateMarkerSeparatesLegacyAndExtendedFiles() throws IOException {
        int marker;
        byte[] previous;
        byte[] legacy = DirtyShoeCodec.decompress(legacyFile(false, 0, false));
        byte[] current;
        Climate.Snapshot fire;
        PlayerPersistenceData data = DirtyShoeCodec.decodePlayerData(DirtyShoeCodec.compress(legacy));

        assertFalse(data.armorCheck());
        assertFalse(data.climate().dimensionDry());
        current = DirtyShoeCodec.decompress(DirtyShoeCodec.encodePlayerData(data));
        // 从旧版尾部跳过护甲开关、接触计数和预算字段
        marker = legacy.length - 1 - Long.BYTES - 3 * Double.BYTES;
        // 仅移除雷暴标志，保留火焰段与护甲后的数据
        previous = Arrays.copyOf(current, current.length - 1);
        // 将护甲开关及预算对齐到火焰存档的偏移
        System.arraycopy(current, marker + 38, previous, marker + 37, current.length - marker - 38);
        previous[marker] = (byte) DirtyShoeCodec.Const.FIRE_CLIMATE_MARKER;
        assertPlayer(data, DirtyShoeCodec.decodePlayerData(DirtyShoeCodec.compress(previous)));
        // 旧火焰段的余热和接触标志不能被误读为雷暴
        ByteBuffer.wrap(previous).position(marker + 27).putDouble(0.6).put((byte) 1).put((byte) 1);
        fire = DirtyShoeCodec.decodePlayerData(DirtyShoeCodec.compress(previous)).climate();
        assertEquals(0.6, fire.fireProtection());
        assertTrue(fire.wasFire());
        assertTrue(fire.wasOnFire());
        assertFalse(fire.wasThunder());
        // 移除火焰和雷暴段并还原旧扩展标记
        previous = Arrays.copyOf(current, current.length - 11);
        // 跳过火焰段，将护甲开关、接触计数和预算移至旧版偏移
        System.arraycopy(current, marker + 38, previous, marker + 27, current.length - marker - 38);
        previous[marker] = (byte) DirtyShoeCodec.Const.EXTENDED_CLIMATE_MARKER;
        assertPlayer(data, DirtyShoeCodec.decodePlayerData(DirtyShoeCodec.compress(previous)));
        // 用新旧存档长度差校验完整气候扩展段的大小
        assertEquals(39, current.length - legacy.length);
        assertEquals(DirtyShoeCodec.Const.THUNDER_CLIMATE_MARKER, Byte.toUnsignedInt(current[marker]));
        assertPlayer(data, DirtyShoeCodec.decodePlayerData(DirtyShoeCodec.compress(current)));
        assertThrows(IOException.class, () -> DirtyShoeCodec.decodePlayerData(
            DirtyShoeCodec.compress(Arrays.copyOf(legacy, legacy.length + 11))));
        assertThrows(IOException.class, () -> DirtyShoeCodec.decodePlayerData(
            DirtyShoeCodec.compress(Arrays.copyOf(current, current.length - 11))));
        // 旧版自动干燥强于岩浆防护时恢复永久维度标志
        ByteBuffer.wrap(legacy).putDouble(marker - 2 * Integer.BYTES - 5 * Double.BYTES, 0.5);
        assertTrue(DirtyShoeCodec.decodePlayerData(DirtyShoeCodec.compress(legacy)).climate().dimensionDry());
        // 定位手动粒子隐藏标志并注入非法值
        current[marker + 17] = 2;
        assertThrows(IOException.class, () -> DirtyShoeCodec.decodePlayerData(DirtyShoeCodec.compress(current)));
        current[marker + 17] = 0;
        // 从扩展段起点定位雷暴标志并注入非法值
        current[marker + 37] = 2;
        assertThrows(IOException.class, () -> DirtyShoeCodec.decodePlayerData(DirtyShoeCodec.compress(current)));
        // 恢复扩展段内的雷暴标志
        current[marker + 37] = 0;
        // 在紧随雷暴标志的护甲字段注入非法值
        current[marker + 38] = 2;
        assertThrows(IOException.class, () -> DirtyShoeCodec.decodePlayerData(DirtyShoeCodec.compress(current)));
    }

    // 截断帧必须被拒绝，失败时报告实际帧长
    private static void assertRejectedSelfState(byte[] frame) {
        assertThrows(IOException.class, () -> DirtyShoeProtocol.decodeServer(frame), "帧长 " + frame.length);
    }

    // 伪造上行压缩包必须在解压时被拦截
    @Test
    void compressedClientLimitAndStrictClimateFlags() throws IOException {
        byte[] raw = new byte[DirtyShoeProtocol.Const.MAX_C2S_BYTES * 2];
        byte[] packed = DirtyShoeCodec.compress(raw);
        byte[] frame = ByteBuffer.allocate(packed.length + 2).put((byte) DirtyShoeProtocol.Opcode.CLIENT_HELLO)
            .put((byte) DirtyShoeProtocol.Const.COMPRESS_ON).put(packed).array();
        byte[] state;
        ByteArrayOutputStream body = new ByteArrayOutputStream();

        assertArrayEquals(raw, DirtyShoeCodec.decompress(packed, 0, packed.length, raw.length));
        assertThrows(IOException.class, () -> DirtyShoeCodec.decompress(packed, 0, packed.length, raw.length - 1));
        assertEquals("Inflated data exceeds limit", assertThrows(IOException.class, () -> DirtyShoeProtocol.decodeClient(frame)).getMessage());
        try (var out = new DataOutputStream(body)) {
            out.writeByte(DirtyShoeProtocol.Opcode.SELF_STATE);
            out.writeByte(DirtyShoeProtocol.Const.COMPRESS_OFF);
            DirtyShoeCodec.writeClimate(out, new Climate().snapshot());
            for (int i = 0; i < 3; i++) out.writeDouble(1);
            out.writeBoolean(false);
            out.writeDouble(0.0);
            out.writeDouble(0.0);
        }
        state = body.toByteArray();
        assertTrue(DirtyShoeProtocol.decodeServer(state) instanceof SelfState);
        assertEquals(188, state.length);
        // 遍历所有非空前缀，包含截断后与旧帧等长的情况
        for (int removed = 1; removed < state.length; removed++) {
            // 从完整帧尾部裁去指定字节数
            assertRejectedSelfState(Arrays.copyOf(state, state.length - removed));
        }
        assertThrows(IOException.class, () -> DirtyShoeProtocol.decodeServer(Arrays.copyOf(state, state.length + 1)));
        // 跳过尾部两个临时气候双精度字段，验证显示标志仅接受布尔编码
        state[state.length - 17] = 2;
        assertThrows(IOException.class, () -> DirtyShoeProtocol.decodeServer(state));
        state[state.length - 17] = 0;
        // 指标与临时气候之前的雷暴标志只接受布尔编码
        state[state.length - 42] = 2;
        assertThrows(IOException.class, () -> DirtyShoeProtocol.decodeServer(state));
        // 从帧尾跳过临时气候、显示标志和指标，恢复雷暴标志
        state[state.length - 42] = 0;
        // 跳过帧头和气候段开头的连续浮点字段
        state[2 + 6 * Double.BYTES] = 2;
        assertThrows(IOException.class, () -> DirtyShoeProtocol.decodeServer(state));
    }

    // 自定义降雨衰减在本地恢复及自身状态同步后保持一致
    @Test
    void decaySurvivesSnapshotAndNetwork() throws IOException {
        RainSettings settings = new RainSettings();
        Climate source;
        Climate restored = new Climate();
        SelfState wire;

        for (double decay : new double[]{0.003, 0, Double.MIN_VALUE}) {
            settings.rainWetDecay = decay;
            source = new Climate();
            source.tick(1, false, false, false, false, false, 1, 0, 0, true, 0, settings);
            source.tick(0.1, false, false, false, false, false, 0, 0, 0, true, 0, settings);
            // 极小正衰减的时长超出浮点范围时仍保留有限倒计时
            if (decay == Double.MIN_VALUE) assertEquals(Double.MAX_VALUE, source.remaining(true));
            else if (decay > 0.0) assertTrue(source.remaining(true) > 0);
            else assertEquals(Climate.Const.PERMANENT, source.remaining(true));
            restored.restore(source.snapshot());
            assertEquals(source.remaining(true), restored.remaining(true));
            wire = (SelfState) DirtyShoeProtocol.decodeServer(DirtyShoeProtocol.encode(new SelfState(source.snapshot(), 1, 1, 1, true, 0.0, 0.0)));
            restored.restore(wire.climate());
            assertEquals(decay, restored.snapshot().rainDecay());
            assertEquals(source.remaining(true), restored.remaining(true));
        }
    }

    // 加载期间的死亡清理不能被重生或旧快照撤销
    @Test
    void deathWhileLoadingClearsBothLives() {
        FakeBridge bridge;
        AsyncStorage storage;
        DirtyShoeServerCore core;
        UUID id;

        for (boolean respawn : List.of(false, true)) {
            bridge = new FakeBridge();
            storage = new AsyncStorage();
            core = new DirtyShoeServerCore(bridge, storage);
            id = bridge.add();
            bridge.ops.add(id);
            core.onPlayerJoin(id);
            core.onMessage(id, new ClientHello(2, null));
            core.onPlayerDeath(id);
            if (respawn) core.onPlayerRespawn(id);
            storage.player.complete(player());
            core.tick();
            assertTrue(core.isAuthenticated(id));
            assertTrue(core.playerData(id).inner().isEmpty());
            assertTrue(core.playerData(id).outer().isEmpty());
            assertEquals(new Climate().snapshot(), core.playerData(id).climate());
            core.saveDirty();
            assertEquals(1, storage.writes);
            assertEquals(respawn, core.commandArmorCheck(id, true));
        }
    }

    // 握手下行阻塞及加载期间只应用最后一份遮罩
    @Test
    void latestMaskSurvivesLoadingAndDelayedHandshake() {
        FakeBridge bridge = new FakeBridge();
        AsyncStorage storage = new AsyncStorage();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        UUID id = bridge.add();
        SoilState visible = new SoilState(1);

        Arrays.fill(visible.outer.original, 0xffffffff);
        bridge.ops.add(id);
        bridge.cannotSend.add(id);
        core.onPlayerJoin(id);
        core.onMessage(id, new ClientHello(2, SkinMask.capture(visible)));
        core.onMessage(id, new SkinUpdate(SkinMask.capture(visible)));
        core.onMessage(id, new SkinUpdate(sampleMask(true, true)));
        storage.player.complete(PlayerPersistenceData.empty());
        core.tick();
        assertFalse(core.isAuthenticated(id));
        bridge.cannotSend.remove(id);
        core.tick();
        assertTrue(core.isAuthenticated(id));
        assertTrue(core.commandSetCoverage(id, 1));
        assertTrue(core.playerData(id).outer().dirty(1));
        assertFalse(core.playerData(id).outer().dirty(0));
    }

    // 服务端发出握手后收到的换肤应覆盖加载期遮罩，并保留到首次空握手
    @Test
    void skinUpdateBetweenServerAndClientHelloWins() {
        FakeBridge bridge = new FakeBridge();
        AsyncStorage storage = new AsyncStorage();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        UUID id = bridge.add();
        SoilState visible = new SoilState(1);

        Arrays.fill(visible.outer.original, 0xffffffff);
        bridge.ops.add(id);
        core.onPlayerJoin(id);
        core.onMessage(id, new SkinUpdate(SkinMask.capture(visible)));
        storage.player.complete(PlayerPersistenceData.empty());
        core.tick();
        assertNotNull(bridge.last(id, ServerHello.class));
        core.onMessage(id, new SkinUpdate(sampleMask(true, true)));
        assertFalse(core.isAuthenticated(id));
        core.onMessage(id, new ClientHello(DirtyShoeProtocol.Const.PROTOCOL_VERSION, null));
        assertTrue(core.isAuthenticated(id));
        assertTrue(core.commandSetCoverage(id, 1));
        assertFalse(core.playerData(id).outer().dirty(0));
        assertTrue(core.playerData(id).outer().dirty(1));
    }

    // 连续握手和换肤按到达顺序覆盖，空握手不丢弃已缓存的遮罩
    @Test
    void newestHelloWinsDuringLoad() {
        FakeBridge bridge = new FakeBridge();
        AsyncStorage storage = new AsyncStorage();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        SoilState visible = new SoilState(1);
        UUID id;

        Arrays.fill(visible.outer.original, 0xffffffff);
        storage.player.complete(PlayerPersistenceData.empty());
        for (boolean interleaved : List.of(false, true)) {
            id = bridge.add();
            bridge.ops.add(id);
            core.onPlayerJoin(id);
            core.onMessage(id, new ClientHello(2, SkinMask.capture(visible)));
            if (interleaved) core.onMessage(id, new SkinUpdate(SkinMask.capture(visible)));
            core.onMessage(id, new ClientHello(2, sampleMask(true, true)));
            core.onMessage(id, new ClientHello(2, null));
            core.tick();
            assertTrue(core.isAuthenticated(id));
            assertTrue(core.commandSetCoverage(id, 1));
            assertFalse(core.playerData(id).outer().dirty(0));
            assertTrue(core.playerData(id).outer().dirty(1));
        }
    }

    // 入场前的换肤覆盖早到握手，后续空握手保留最新遮罩
    @Test
    void earlySkinUpdateSurvivesEmptyHello() {
        FakeBridge bridge = new FakeBridge();
        AsyncStorage storage = new AsyncStorage();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        SoilState visible = new SoilState(1);
        UUID id = bridge.add();

        Arrays.fill(visible.outer.original, 0xffffffff);
        bridge.ops.add(id);
        core.onMessage(id, new ClientHello(2, SkinMask.capture(visible)));
        core.onMessage(id, new SkinUpdate(sampleMask(true, true)));
        core.onMessage(id, new ClientHello(2, null));
        core.onPlayerJoin(id);
        storage.player.complete(PlayerPersistenceData.empty());
        core.tick();
        assertTrue(core.isAuthenticated(id));
        assertTrue(core.commandSetCoverage(id, 1));
        assertFalse(core.playerData(id).outer().dirty(0));
        assertTrue(core.playerData(id).outer().dirty(1));
    }

    // 可控离场写入使失败回调分别落在重登前后
    private static void verifyFailedRejoin(boolean inFlight) {
        int leaseTicks = 3;
        int remaining = leaseTicks;
        FakeBridge bridge = new FakeBridge();
        AsyncStorage storage = new AsyncStorage();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        UUID id = bridge.add();

        bridge.ops.add(id);
        storage.player.complete(PlayerPersistenceData.empty());
        storage.playerSave = new CompletableFuture<>();
        core.onPlayerJoin(id);
        core.tick();
        assertTrue(core.commandArmorCheck(id, false));
        core.onPlayerLeave(id);
        if (!inFlight) storage.playerSave.complete(false);
        core.onPlayerJoin(id);
        if (inFlight) {
            // 模拟写入延迟跨过原租期，过期后不能通过续租重新取得锁
            for (int i = 0; i < leaseTicks * 2; i++) {
                core.tick();
                assertNull(core.playerData(id));
                // 按当轮续租名单刷新剩余租期
                remaining = storage.renewed.contains(id) ? leaseTicks : remaining - 1;
                if (remaining == 0) storage.owned = false;
            }
            storage.playerSave.completeExceptionally(new IOException());
        }
        core.tick();
        assertTrue(storage.owned);
        assertEquals(1, storage.playerReads);
        assertFalse(core.playerData(id).armorCheck());
        assertEquals(0, storage.releases);
        storage.playerSave = CompletableFuture.completedFuture(true);
        core.onPlayerLeave(id);
        assertNull(core.playerData(id));
        assertEquals(2, storage.writes);
        assertEquals(1, storage.releases);
    }

    // 已失败的离场存档直接恢复原租约快照
    @Test
    void rejoinAfterFailedLogout() {
        verifyFailedRejoin(false);
    }

    // 在途离场写入失败时重登不得加载陈旧远端数据
    @Test
    void rejoinDuringFailedLogout() {
        verifyFailedRejoin(true);
    }

    // 离场写入成功释放租约后再读取新租约的数据
    @Test
    void rejoinWaitsForSuccessfulLogout() {
        FakeBridge bridge = new FakeBridge();
        AsyncStorage storage = new AsyncStorage();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        UUID id = bridge.add();

        bridge.ops.add(id);
        storage.player.complete(PlayerPersistenceData.empty());
        storage.playerSave = new CompletableFuture<>();
        core.onPlayerJoin(id);
        core.tick();
        assertTrue(core.commandArmorCheck(id, false));
        storage.player = CompletableFuture.completedFuture(core.playerData(id));
        core.onPlayerLeave(id);
        core.onPlayerJoin(id);
        assertEquals(1, storage.playerReads);
        storage.playerSave.complete(true);
        core.tick();
        core.tick();
        assertEquals(2, storage.playerReads);
        assertFalse(core.playerData(id).armorCheck());
    }

    // 离场失败期间保留租约，租约转移后不能覆盖新服数据
    @Test
    void offlineSaveRequiresOriginalLease() {
        FakeBridge bridge = new FakeBridge();
        AsyncStorage storage = new AsyncStorage();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        UUID id = bridge.add();

        bridge.ops.add(id);
        storage.player.complete(PlayerPersistenceData.empty());
        for (boolean transferred : List.of(false, true)) {
            core.onPlayerJoin(id);
            core.tick();
            assertTrue(core.commandArmorCheck(id, false));
            storage.failSave = true;
            core.onPlayerLeave(id);
            assertEquals(transferred ? 1 : 0, storage.releases);
            core.tick();
            storage.failSave = false;
            storage.owned = !transferred;
            core.saveAll();
            assertEquals(1, storage.releases);
            assertNull(core.playerData(id));
        }
        assertEquals(3, storage.writes);
        assertFalse(bridge.warnings.isEmpty());
        storage.owned = true;
        storage.player = CompletableFuture.completedFuture(PlayerPersistenceData.empty());
        core.onPlayerJoin(id);
        core.tick();
        assertTrue(core.playerData(id).armorCheck());
    }

    // 玩家超时撤销会话，迟到结果不得进入新会话或续期集合
    @Test
    void playerTimeoutAndRenewalFilter() {
        FakeBridge bridge = new FakeBridge();
        AsyncStorage storage = new AsyncStorage();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        UUID id = bridge.add();
        CompletableFuture<PlayerPersistenceData> stale = storage.player;

        bridge.add();
        core.onPlayerJoin(id);
        for (int i = 0; i < DirtyShoeServerCore.Const.LOAD_TIMEOUT_TICKS; i++) core.tick();
        assertTrue(storage.renewed.isEmpty());
        assertTrue(bridge.disconnected.containsKey(id));
        assertEquals(1, storage.releases);
        assertEquals(0, core.sessionCount());
        bridge.online.add(id);
        storage.player = new CompletableFuture<>();
        core.onPlayerJoin(id);
        stale.complete(player());
        core.tick();
        assertNull(core.playerData(id));
        assertTrue(storage.renewed.isEmpty());
        storage.player.complete(PlayerPersistenceData.empty());
        core.tick();
        assertEquals(List.of(id), storage.renewed);
        bridge.online.remove(id);
        core.tick();
        assertTrue(storage.renewed.isEmpty());
    }

    // 护甲超时进入退避，迟到的空记录不能覆盖下一代加载
    @Test
    void armorTimeoutIgnoresLateMiss() {
        FakeBridge bridge = new FakeBridge();
        AsyncStorage storage = new AsyncStorage();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        UUID id = bridge.add();
        CompletableFuture<SoilLayer> stale = storage.armor;

        bridge.equipped.get(id)[0] = armorKey("boots");
        bridge.move(id, 0, 64, 0, true, false, null, false, false);
        storage.player.complete(PlayerPersistenceData.empty());
        core.onPlayerJoin(id);
        core.tick();
        storage.armor = new CompletableFuture<>();
        for (int i = 0; i < DirtyShoeServerCore.Const.LOAD_TIMEOUT_TICKS; i++) core.tick();
        assertEquals(1, storage.reads);
        assertFalse(bridge.warnings.isEmpty());
        for (int i = 0; i < DirtyShoeServerCore.Const.ARMOR_RETRY_TICKS; i++) core.tick();
        assertEquals(2, storage.reads);
        stale.complete(null);
        core.tick();
        assertTrue(core.isArmorUnavailable(armorKey("boots")));
        storage.armor.complete(dirty());
        core.tick();
        assertNotNull(core.armorData(armorKey("boots")));
        assertTrue(bridge.clearedIds.isEmpty());
    }

    // 将测试用名称稳定映射为合法护甲标识
    private static String armorKey(String name) {
        return UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)).toString();
    }

    // 使用不同的护甲标识填充缓存
    private static void fillArmorCache(DirtyShoeServerCore core, FakeBridge bridge, UUID id, String prefix) {
        for (int i = 0; i < DirtyShoeServerCore.Const.ARMOR_CACHE_LIMIT; i++) {
            bridge.equipped.get(id)[0] = armorKey(prefix + i);
            core.tick();
            core.tick();
        }
    }

    // 在途保护、失败重试和再次修改都必须经受真实缓存淘汰
    @Test
    void lazyArmorSavePinsUntilLatestRevisionSucceeds() {
        FakeBridge bridge = new FakeBridge();
        AsyncStorage storage = new AsyncStorage();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        UUID id = bridge.add();
        CompletableFuture<Boolean> first = new CompletableFuture<>();
        CompletableFuture<Boolean> second = new CompletableFuture<>();
        CompletableFuture<Boolean> third = new CompletableFuture<>();

        bridge.ops.add(id);
        bridge.move(id, 0, 64, 0, true, false, null, false, false);
        bridge.equipped.get(id)[0] = armorKey("target");
        storage.player.complete(PlayerPersistenceData.empty());
        storage.armor.complete(dirty());
        storage.armorSave = first;
        core.onPlayerJoin(id);
        core.tick();
        core.tick();
        assertTrue(core.commandSetCoverage(id, 1));
        core.saveDirty();
        storage.armorSave = CompletableFuture.completedFuture(true);
        core.saveDirty();
        core.tick();
        assertEquals(1, storage.armorWrites);
        fillArmorCache(core, bridge, id, "a");
        assertNotNull(core.armorData(armorKey("target")));
        storage.armorSave = second;
        first.complete(false);
        core.tick();
        fillArmorCache(core, bridge, id, "b");
        assertNotNull(core.armorData(armorKey("target")));
        core.saveDirty();
        assertEquals(2, storage.armorWrites);
        bridge.equipped.get(id)[0] = armorKey("target");
        core.tick();
        assertTrue(core.commandSetCoverage(id, 0.5));
        storage.armorSave = third;
        second.complete(true);
        core.tick();
        assertEquals(3, storage.armorWrites);
        fillArmorCache(core, bridge, id, "c");
        assertNotNull(core.armorData(armorKey("target")));
        third.complete(true);
        core.tick();
        fillArmorCache(core, bridge, id, "d");
        assertNull(core.armorData(armorKey("target")));
    }

    // 已穿戴和最近访问的缓存都不能先于冷记录被淘汰
    @Test
    void lazyCacheHonorsAccessAndEquippedIds() {
        FakeBridge bridge = new FakeBridge();
        AsyncStorage storage = new AsyncStorage();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        UUID id = bridge.add();

        bridge.move(id, 0, 64, 0, true, true, null, false, false);
        bridge.equipped.get(id)[1] = armorKey("pinned");
        storage.player.complete(PlayerPersistenceData.empty());
        storage.armor.complete(dirty());
        core.onPlayerJoin(id);
        for (int i = 0; i < DirtyShoeServerCore.Const.ARMOR_CACHE_LIMIT; i++) {
            if (i == DirtyShoeServerCore.Const.ARMOR_CACHE_LIMIT - 1) assertNotNull(core.armorData(armorKey("a0")));
            bridge.equipped.get(id)[0] = armorKey("a" + i);
            core.tick();
            core.tick();
        }
        assertNotNull(core.armorData(armorKey("pinned")));
        assertNotNull(core.armorData(armorKey("a0")));
        assertNull(core.armorData(armorKey("a1")));
        storage.evicted = List.of(armorKey("a0"));
        storage.armor = CompletableFuture.completedFuture(null);
        bridge.equipped.get(id)[0] = armorKey("missing");
        core.tick();
        core.tick();
        assertNull(core.armorData(armorKey("a0")));
        assertTrue(bridge.clearedIds.contains(armorKey("missing")));
        storage.armor = CompletableFuture.completedFuture(dirty());
        bridge.equipped.get(id)[0] = armorKey("missing");
        core.tick();
        core.tick();
        assertNotNull(core.armorData(armorKey("missing")));
    }

    // 在查询返回前换装，使空记录进入负缓存而不触发装备删除
    @Test
    void negativeCacheExpiresAndEvicts() {
        FakeBridge bridge = new FakeBridge();
        AsyncStorage storage = new AsyncStorage();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        UUID id = bridge.add();

        bridge.move(id, 0, 64, 0, true, false, null, false, false);
        storage.player.complete(PlayerPersistenceData.empty());
        storage.armor.complete(null);
        core.onPlayerJoin(id);
        core.tick();
        for (int i = 0; i <= DirtyShoeServerCore.Const.EMPTY_ARMOR_LIMIT; i++) {
            bridge.equipped.get(id)[0] = armorKey("m" + i);
            core.tick();
            bridge.equipped.get(id)[0] = null;
            core.tick();
        }
        assertTrue(bridge.clearedIds.isEmpty());
        storage.armor = CompletableFuture.completedFuture(dirty());
        bridge.equipped.get(id)[0] = armorKey("m0");
        core.tick();
        core.tick();
        assertNotNull(core.armorData(armorKey("m0")));
        for (int i = 0; i < DirtyShoeServerCore.Const.EMPTY_ARMOR_TICKS; i++) core.tick();
        bridge.equipped.get(id)[0] = armorKey("m" + DirtyShoeServerCore.Const.EMPTY_ARMOR_LIMIT);
        core.tick();
        core.tick();
        assertNotNull(core.armorData(armorKey("m" + DirtyShoeServerCore.Const.EMPTY_ARMOR_LIMIT)));
    }

    // 默认桥接方法跟随当前生效配置
    @Test
    void bridgeReadsConfiguredMessageSettings() {
        FakeBridge bridge = new FakeBridge();

        bridge.config.messageMode = DirtyShoeConfig.MessageMode.SERVER_ONLY;
        bridge.config.serverLocale = "zh_cn";
        assertEquals("server_only", bridge.getMessageMode());
        assertEquals("zh_cn", bridge.getServerLocale());
        bridge.config.messageMode = null;
        bridge.config.serverLocale = null;
        assertEquals("follow_client", bridge.getMessageMode());
        assertEquals("en_us", bridge.getServerLocale());
    }
    // 失锁后即使玩家仍在线也不再接受指令和物理采样
    @Test
    void lostLeaseFreezesSession() {
        int samples;
        FakeBridge bridge = new FakeBridge();
        AsyncStorage storage = new AsyncStorage();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        UUID id = bridge.add();

        bridge.ops.add(id);
        bridge.move(id, 0, 64, 0, true, false, null, false, false);
        storage.player.complete(PlayerPersistenceData.empty());
        core.onPlayerJoin(id);
        core.tick();
        samples = bridge.samples;
        storage.owned = false;
        assertFalse(core.commandSetCoverage(id, 1));
        core.tick();
        assertTrue(bridge.disconnected.containsKey(id));
        assertEquals(samples, bridge.samples);
        assertEquals(0, storage.armorWrites);
        assertTrue(bridge.assignedIds.isEmpty());
        assertTrue(bridge.clearedIds.isEmpty());
        assertEquals(0, storage.writes);
    }

    // 标签写回失败时保留权威记录，下一次成功才清除
    @Test
    void failedArmorClearKeepsRecord() {
        FakeBridge bridge = new FakeBridge();
        AsyncStorage storage = new AsyncStorage();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        UUID id = bridge.add();

        bridge.ops.add(id);
        bridge.move(id, 0, 64, 0, true, false, null, false, false);
        bridge.equipped.get(id)[0] = armorKey("boots");
        storage.player.complete(PlayerPersistenceData.empty());
        bridge.rejectClear = true;
        storage.armor.complete(new SoilLayer());
        core.onPlayerJoin(id);
        core.tick();
        core.tick();
        assertTrue(core.commandSetCoverage(id, 0));
        assertNotNull(core.armorData(armorKey("boots")));
        assertEquals(armorKey("boots"), bridge.equipped.get(id)[0]);
        bridge.rejectClear = false;
        core.tick();
        assertNull(core.armorData(armorKey("boots")));
        assertNull(bridge.equipped.get(id)[0]);
    }

    // 从背包重新穿戴时重新获取未修改的跨服护甲
    @Test
    void reEquipReloadsLazyArmor() {
        FakeBridge bridge = new FakeBridge();
        AsyncStorage storage = new AsyncStorage();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        UUID id = bridge.add();
        SoilLayer layer = new SoilLayer();

        storage.player.complete(PlayerPersistenceData.empty());
        storage.armor.complete(dirty());
        bridge.equipped.get(id)[0] = armorKey("boots");
        bridge.move(id, 0, 64, 0, true, false, null, false, false);
        core.onPlayerJoin(id);
        core.tick();
        core.tick();
        assertEquals(1, storage.reads);
        bridge.equipped.get(id)[0] = null;
        bridge.move(id, 0, 64, 0, false, false, null, false, false);
        core.tick();
        layer.restorePixel(0, 0.5f, 0, 222, 1);
        storage.armor = CompletableFuture.completedFuture(layer);
        bridge.equipped.get(id)[0] = armorKey("boots");
        bridge.move(id, 0, 64, 0, true, false, null, false, false);
        core.tick();
        core.tick();
        assertEquals(2, storage.reads);
        assertEquals(222, core.armorData(armorKey("boots").toUpperCase()).tint[0]);
    }

    // 失锁事件先于下一次主循环到达时不得清空未提交的污染
    @Test
    void lostLeaseFreezesDeath() throws Exception {
        FakeBridge bridge = new FakeBridge();
        AsyncStorage storage = new AsyncStorage();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        UUID id = bridge.add();
        byte[] snapshot;

        bridge.ops.add(id);
        storage.player.complete(PlayerPersistenceData.empty());
        core.onPlayerJoin(id);
        core.tick();
        assertTrue(core.commandSetCoverage(id, 1));
        snapshot = DirtyShoeCodec.encodePlayerData(core.playerData(id));
        storage.owned = false;
        core.onPlayerDeath(id);
        storage.owned = true;
        core.onPlayerRespawn(id);
        core.onDimensionChanged(id);
        core.onPlayerJump(id);
        assertFalse(core.commandSetCoverage(id, 0));
        assertFalse(core.writable(id));
        assertTrue(Arrays.equals(snapshot, DirtyShoeCodec.encodePlayerData(core.playerData(id))));
    }
    // 状态查询重算护甲配置后立即向自身和观察者发布视觉快照
    @Test
    void currentPublishesArmorChangesImmediately() throws Exception {
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        UUID self = bridge.add();
        UUID viewer = bridge.add();

        handshake(core, self, null);
        handshake(core, viewer, null);
        core.onStartTracking(viewer, self);
        bridge.clear();
        bridge.config.armorCheck = false;
        assertTrue(core.commandCurrent(self));
        assertFalse(bridge.last(self, RemoteVisual.class).armorCheck());
        assertFalse(bridge.last(viewer, RemoteVisual.class).armorCheck());
    }

    // 异步加载完成时按最新权限主动刷新客户端命令树
    @Test
    void asyncPlayerLoadRefreshesCommands() {
        FakeBridge bridge = new FakeBridge();
        AsyncStorage storage = new AsyncStorage();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        UUID self = bridge.add();

        core.onPlayerJoin(self);
        assertTrue(bridge.commandSyncs.isEmpty());
        storage.player.complete(PlayerPersistenceData.empty());
        core.tick();
        assertEquals(List.of(self), bridge.commandSyncs);
    }

    // 跟随模式即时响应服务端配置，显式覆写在重载与重登后保持
    @Test
    void armorOverrideAndHudFollowServerAuthorityImmediately() throws Exception {
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        UUID id = bridge.add();
        UUID viewer = bridge.add();

        bridge.ops.add(id);
        bridge.reload = true;
        handshake(core, id, null);
        handshake(core, viewer, null);
        core.onStartTracking(viewer, id);
        assertEquals(SoilState.ArmorOverride.FOLLOW, core.playerData(id).armorOverride());
        assertTrue(bridge.last(id, SelfState.class).showHudEffects());
        bridge.clear();
        bridge.config.armorCheck = false;
        bridge.config.showHudEffects = false;
        core.tick();
        assertFalse(core.playerData(id).armorCheck());
        assertFalse(bridge.last(id, RemoteVisual.class).armorCheck());
        assertFalse(bridge.last(viewer, RemoteVisual.class).armorCheck());
        assertFalse(bridge.last(id, SelfState.class).showHudEffects());
        assertTrue(core.commandArmorCheck(id, SoilState.ArmorOverride.ENABLE));
        assertTrue(core.playerData(id).armorCheck());
        assertTrue(bridge.last(viewer, RemoteVisual.class).armorCheck());
        bridge.clear();
        assertTrue(core.commandReload(null));
        assertTrue(core.playerData(id).armorCheck());
        assertFalse(bridge.last(id, SelfState.class).showHudEffects());
        assertFalse(bridge.last(viewer, SelfState.class).showHudEffects());
        assertTrue(core.commandArmorCheck(id, SoilState.ArmorOverride.FOLLOW));
        assertFalse(core.playerData(id).armorCheck());
        bridge.clear();
        bridge.config.armorCheck = true;
        bridge.config.showHudEffects = true;
        assertTrue(core.commandReload(null));
        assertTrue(bridge.last(viewer, RemoteVisual.class).armorCheck());
        assertTrue(bridge.last(id, SelfState.class).showHudEffects());
        assertTrue(core.commandArmorCheck(id, SoilState.ArmorOverride.DISABLE));
        core.onPlayerLogout(id);
        core.saveAll();
        core = core(bridge);
        handshake(core, id, null);
        assertEquals(SoilState.ArmorOverride.DISABLE, core.playerData(id).armorOverride());
        assertFalse(core.playerData(id).armorCheck());
        assertTrue(core.commandArmorCheck(id, SoilState.ArmorOverride.FOLLOW));
        bridge.config.armorCheck = false;
        assertTrue(core.commandCurrent(id));
        assertFalse(core.playerData(id).armorCheck());
        assertFalse(core.commandArmorCheck(id, -1));
        assertFalse(core.commandArmorCheck(id, 3));
    }

    // 新存档完整往返三态，非法覆写在捕获校验和字节解码时均被拒绝
    @Test
    void armorOverridesRoundTripAndRejectInvalidValues() throws IOException {
        SoilState soil = new SoilState(0);
        SoilState restored = new SoilState(1);
        PlayerPersistenceData data;
        byte[] bytes;

        assertTrue(SoilState.ArmorOverride.resolve(SoilState.ArmorOverride.FOLLOW, true));
        assertFalse(SoilState.ArmorOverride.resolve(SoilState.ArmorOverride.FOLLOW, false));
        assertTrue(SoilState.ArmorOverride.resolve(SoilState.ArmorOverride.ENABLE, false));
        assertFalse(SoilState.ArmorOverride.resolve(SoilState.ArmorOverride.DISABLE, true));
        for (int override : new int[]{SoilState.ArmorOverride.FOLLOW, SoilState.ArmorOverride.ENABLE, SoilState.ArmorOverride.DISABLE}) {
            soil.armorOverride = override;
            data = PlayerPersistenceData.copyAndValidate(PlayerPersistenceData.capture(soil, new Climate()));
            data = DirtyShoeCodec.decodePlayerData(DirtyShoeCodec.encodePlayerData(data));
            data.applyTo(restored, new Climate());
            assertEquals(override, restored.armorOverride);
        }
        soil.armorOverride = -1;
        assertThrows(IOException.class, () -> PlayerPersistenceData.copyAndValidate(PlayerPersistenceData.capture(soil, new Climate())));
        soil.armorOverride = SoilState.ArmorOverride.FOLLOW;
        bytes = DirtyShoeCodec.decompress(DirtyShoeCodec.encodePlayerData(PlayerPersistenceData.capture(soil, new Climate())));
        // 越过预算与接触统计定位护甲覆写字节
        bytes[bytes.length - Long.BYTES - 3 * Double.BYTES - 1] = 3;
        assertThrows(IOException.class, () -> DirtyShoeCodec.decodePlayerData(DirtyShoeCodec.compress(bytes)));
    }

    // 持续静止浸水的空转时钟不能重复标脏存档
    @Test
    void stationaryImmersionDoesNotRewriteUnchangedClimate() throws Exception {
        FakeBridge bridge = new FakeBridge();
        WorldDirtyStorage storage = new WorldDirtyStorage(temp, bridge::logWarn);
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        UUID id = bridge.add();
        LegKinematics.BlockLookup water = (bx, by, bz, cell) -> {
            cell.fluid = LegKinematics.Medium.WATER;
            cell.fluidBottom = by;
            // 将方块内的满格液面转换为世界高度
            cell.fluidTop = by + 1.0;
        };
        byte[] saved;

        handshake(core, id, null);
        bridge.inputs.put(id, new DirtyShoeServerCore.PlayerTickInput(
            0.5, 64, 0.5, 0, 0, 0, 0,
            true, false, false, false, false, false, true, false,
            true, true, 0, 1, 1, 0, 0, 0, bridge.config.rain, bridge.config.actions,
            true, false, false, false, water, true, false, false));
        core.tick();
        core.saveDirty();
        storage.flushPending();
        saved = Files.readAllBytes(storage.playerPath(id));
        for (int i = 0; i < 51; i++) core.tick();
        core.saveDirty();
        storage.flushPending();
        assertArrayEquals(saved, Files.readAllBytes(storage.playerPath(id)));
        assertEquals(0.75, core.playerData(id).climate().wet());
    }

    // 使用正式版旧帧格式验证双向版本提示所需字段均可完整解析
    @Test
    void release102HandshakeContractIsBidirectional() throws Exception {
        byte[] oldServer = {1, 0, 0, 0, 0, 1, 1, 1};
        byte[] oldClient = {2, 0, 0, 0, 0, 1};
        byte[] server = DirtyShoeProtocol.encode(new ServerHello(2));
        byte[] client = DirtyShoeProtocol.encode(new ClientHello(2, null));

        assertEquals(new ServerHello(1), DirtyShoeProtocol.decodeServer(oldServer));
        assertEquals(new ClientHello(1, null), DirtyShoeProtocol.decodeClient(oldClient));
        try (var input = new DataInputStream(new ByteArrayInputStream(server))) {
            assertEquals(DirtyShoeProtocol.Opcode.SERVER_HELLO, input.readUnsignedByte());
            assertEquals(DirtyShoeProtocol.Const.COMPRESS_OFF, input.readUnsignedByte());
            assertNotEquals(1, input.readInt());
            assertFalse(input.readBoolean());
            assertFalse(input.readBoolean());
            assertEquals(-1, input.read());
        }
        try (var input = new DataInputStream(new ByteArrayInputStream(client))) {
            assertEquals(DirtyShoeProtocol.Opcode.CLIENT_HELLO, input.readUnsignedByte());
            assertEquals(DirtyShoeProtocol.Const.COMPRESS_OFF, input.readUnsignedByte());
            assertNotEquals(1, input.readInt());
            assertEquals(-1, input.read());
        }
    }

    // 验证扩展能力帧校验、SelfState 临时气候越界拒绝与普通客户端零额外策略包
    @Test
    void featureNegotiationAndScopedStateValidation() throws Exception {
        byte[] selfFrame;
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        UUID plain = bridge.add();
        UUID blood = bridge.add();
        UUID early = bridge.add();
        UUID mismatched = bridge.add();
        Map<DirtyPermission, Boolean> perms = new EnumMap<>(DirtyPermission.class);
        List<ClientFeaturePolicy> policies;
        List<String> bloodOnlyHelp;
        DirtyMessages.Translator tr;

        assertThrows(IOException.class, () -> DirtyShoeProtocol.encode(new ClientFeatures(2)));
        assertThrows(IOException.class, () -> DirtyShoeProtocol.encode(new ClientFeaturePolicy(2, 1)));
        assertThrows(IOException.class, () -> DirtyShoeProtocol.encode(new ClientFeaturePolicy(0, -1)));
        assertThrows(IOException.class, () -> DirtyShoeProtocol.decodeClient(new byte[]{
            DirtyShoeProtocol.Opcode.CLIENT_FEATURES, 0, 0, 0, 0, 2
        }));
        assertThrows(IOException.class, () -> DirtyShoeProtocol.decodeServer(new byte[]{
            DirtyShoeProtocol.Opcode.CLIENT_FEATURE_POLICY, 0, 0, 0, 0, 0, -1, -1, -1, -1
        }));
        for (double badWet : List.of(-0.1, Climate.Const.MAX_WET + 0.1, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertThrows(IOException.class, () -> DirtyShoeProtocol.encode(
                new SelfState(new Climate().snapshot(), 1.0, 1.0, 1.0, true, badWet, 0.0)));
        }
        for (double badDry : List.of(-0.1, 1.1, Double.NaN, Double.NEGATIVE_INFINITY)) {
            assertThrows(IOException.class, () -> DirtyShoeProtocol.encode(
                new SelfState(new Climate().snapshot(), 1.0, 1.0, 1.0, true, 0.0, badDry)));
        }
        selfFrame = DirtyShoeProtocol.encode(new SelfState(new Climate().snapshot(), 1.0, 1.0, 1.0, true, 0.5, 0.25));
        assertEquals(0.5, ((SelfState) DirtyShoeProtocol.decodeServer(selfFrame)).scopedWet());
        assertEquals(0.25, ((SelfState) DirtyShoeProtocol.decodeServer(selfFrame)).scopedDry());

        for (DirtyPermission p : DirtyPermission.values()) perms.put(p, p == DirtyPermission.HELP);
        bridge.perms.put(blood, perms);
        handshake(core, plain, null);
        assertTrue(bridge.sent.getOrDefault(plain, List.of()).stream().noneMatch(ClientFeaturePolicy.class::isInstance));
        assertTrue(core.commandHelp(plain));
        assertTrue(bridge.chats.get(plain).stream().noneMatch(line -> line.contains("bloodcoverage")));

        handshake(core, blood, null);
        core.onPayload(blood, DirtyShoeProtocol.encode(new ClientFeatures(DirtyShoeProtocol.Feature.BLOOD_COMMANDS)));
        policies = bridge.sent.get(blood).stream().filter(ClientFeaturePolicy.class::isInstance)
            .map(ClientFeaturePolicy.class::cast).toList();
        assertEquals(1, policies.size());
        assertEquals(DirtyShoeProtocol.Feature.NONE, policies.get(0).allowedFlags());
        assertEquals(1, policies.get(0).revision());
        assertTrue(core.commandHelp(blood));
        assertTrue(bridge.chats.getOrDefault(blood, List.of()).isEmpty());

        perms.put(DirtyPermission.SET, true);
        core.tick();
        policies = bridge.sent.get(blood).stream().filter(ClientFeaturePolicy.class::isInstance)
            .map(ClientFeaturePolicy.class::cast).toList();
        assertEquals(2, policies.size());
        assertEquals(DirtyShoeProtocol.Feature.BLOOD_COMMANDS, policies.get(1).allowedFlags());
        assertEquals(2, policies.get(1).revision());
        bridge.chats.remove(blood);
        assertTrue(core.commandHelp(blood));
        assertEquals(4, bridge.chats.get(blood).size());
        assertTrue(bridge.chats.get(blood).get(2).contains("bloodcoverage"));
        assertTrue(bridge.chats.get(blood).get(3).contains("bloodconcentration"));

        perms.put(DirtyPermission.SET, false);
        core.tick();
        policies = bridge.sent.get(blood).stream().filter(ClientFeaturePolicy.class::isInstance)
            .map(ClientFeaturePolicy.class::cast).toList();
        assertEquals(3, policies.size());
        assertEquals(DirtyShoeProtocol.Feature.NONE, policies.get(2).allowedFlags());
        assertEquals(3, policies.get(2).revision());
        bridge.chats.remove(blood);
        assertTrue(core.commandHelp(blood));
        assertTrue(bridge.chats.getOrDefault(blood, List.of()).isEmpty());

        // 早到能力声明在入场握手后生效，失配玩家不得接收策略包
        bridge.ops.add(early);
        core.onPayload(early, DirtyShoeProtocol.encode(new ClientFeatures(DirtyShoeProtocol.Feature.BLOOD_COMMANDS)));
        handshake(core, early, null);
        policies = bridge.sent.get(early).stream().filter(ClientFeaturePolicy.class::isInstance)
            .map(ClientFeaturePolicy.class::cast).toList();
        assertEquals(1, policies.size());
        assertEquals(DirtyShoeProtocol.Feature.BLOOD_COMMANDS, policies.get(0).allowedFlags());

        core.onPayload(mismatched, DirtyShoeProtocol.encode(new ClientFeatures(DirtyShoeProtocol.Feature.BLOOD_COMMANDS)));
        core.onPayload(mismatched, foreignHello(DirtyShoeProtocol.Opcode.CLIENT_HELLO, Const.LOWER));
        core.onPlayerJoin(mismatched);
        assertTrue(bridge.sent.getOrDefault(mismatched, List.of()).stream().noneMatch(ClientFeaturePolicy.class::isInstance));
        core.onPlayerLeave(mismatched);
        core.tick();

        // 验证无 SET 权限时菜单仍可在显式要求时紧接 current/armorcheck 输出血渍指令与文案助手
        tr = DirtyMessages.translator("en_us");
        bloodOnlyHelp = DirtyMessages.help(tr, true, p -> p == DirtyPermission.CURRENT, true);
        assertEquals(3, bloodOnlyHelp.size());
        assertTrue(bloodOnlyHelp.get(1).contains("bloodcoverage"));
        assertTrue(bloodOnlyHelp.get(2).contains("bloodconcentration"));
        assertTrue(DirtyMessages.setBloodCoverage(tr, 0.5).contains("50%"));
        assertTrue(DirtyMessages.setBloodConcentration(tr, 0.25).contains("25%"));
        assertTrue(DirtyMessages.noBlood(tr).contains("blood"));
    }

    // 非法扩展能力标志必须整体拒绝，不得截断成有效能力位
    @Test
    void invalidClientFeaturesAreRejectedWithoutTruncation() throws Exception {
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        UUID early = bridge.add();
        UUID active = bridge.add();

        bridge.ops.add(early);
        bridge.ops.add(active);
        core.onMessage(early, new ClientFeatures(3));
        handshake(core, early, null);
        assertTrue(bridge.sent.get(early).stream().noneMatch(ClientFeaturePolicy.class::isInstance));
        assertTrue(core.commandHelp(early));
        assertTrue(bridge.chats.get(early).stream().noneMatch(line -> line.contains("bloodcoverage")));

        handshake(core, active, null);
        bridge.clear();
        core.onMessage(active, new ClientFeatures(3));
        assertTrue(bridge.sent.get(active).stream().noneMatch(ClientFeaturePolicy.class::isInstance));
        assertTrue(core.commandHelp(active));
        assertTrue(bridge.chats.get(active).stream().noneMatch(line -> line.contains("bloodcoverage")));
    }

    // 帮助菜单在未认证、异步加载中或策略未成功下发时不得展示血渍扩展指令
    @Test
    void commandHelpHidesBloodCommandsUntilPolicyDelivered() throws Exception {
        FakeBridge bridge = new FakeBridge();
        AsyncStorage storage = new AsyncStorage();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        UUID loading = bridge.add();
        UUID unauth = bridge.add();
        UUID failed = bridge.add();

        bridge.ops.add(loading);
        bridge.ops.add(unauth);
        bridge.ops.add(failed);
        core.onMessage(loading, new ClientFeatures(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
        core.onPlayerJoin(loading);
        assertTrue(core.commandHelp(loading));
        assertTrue(bridge.chats.get(loading).stream().noneMatch(line -> line.contains("bloodcoverage")));

        core = core(bridge);
        core.onMessage(unauth, new ClientFeatures(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
        core.onPlayerJoin(unauth);
        assertTrue(core.commandHelp(unauth));
        assertTrue(bridge.chats.get(unauth).stream().noneMatch(line -> line.contains("bloodcoverage")));

        core.onMessage(failed, new ClientFeatures(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
        bridge.failOpcode = DirtyShoeProtocol.Opcode.CLIENT_FEATURE_POLICY;
        handshake(core, failed, null);
        assertTrue(bridge.sent.get(failed).stream().noneMatch(ClientFeaturePolicy.class::isInstance));
        assertTrue(core.commandHelp(failed));
        assertTrue(bridge.chats.get(failed).stream().noneMatch(line -> line.contains("bloodcoverage")));

        bridge.failOpcode = 0;
        core.tick();
        bridge.chats.remove(failed);
        assertEquals(1, bridge.sent.get(failed).stream().filter(ClientFeaturePolicy.class::isInstance).count());
        assertTrue(core.commandHelp(failed));
        assertTrue(bridge.chats.get(failed).stream().anyMatch(line -> line.contains("bloodcoverage")));
    }

    // 异步加载超时后挂起回调不得继续持有整份原会话引用
    @Test
    void timedOutAsyncLoadDoesNotRetainSession() throws Exception {
        FakeBridge bridge = new FakeBridge();
        AsyncStorage storage = new AsyncStorage();
        DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, storage);
        UUID id = bridge.add();
        Field sessionsField = DirtyShoeServerCore.class.getDeclaredField("sessions");
        Map<?, ?> sessions;
        WeakReference<Object> sessionRef;

        sessionsField.setAccessible(true);
        sessions = (Map<?, ?>) sessionsField.get(core);
        core.onPlayerJoin(id);
        sessionRef = new WeakReference<>(sessions.get(id));
        assertNotNull(sessionRef.get());
        for (int i = 0; i < DirtyShoeServerCore.Const.LOAD_TIMEOUT_TICKS; i++) core.tick();
        assertEquals(0, core.sessionCount());
        for (int i = 0; i < 10 && sessionRef.get() != null; i++) {
            System.gc();
            Thread.sleep(10L);
        }
        assertNull(sessionRef.get());
        storage.player.complete(PlayerPersistenceData.empty());
        core.tick();
        assertEquals(0, core.sessionCount());
    }

    // 供端到端策略回归测试驱动的轻量客户端会话
    private static final class TestClientSession extends ClientSessionState {
        private int features = DirtyShoeProtocol.Feature.BLOOD_COMMANDS;
        private boolean ready = true;
        private final List<Message> outbox = new ArrayList<>();

        // 构造声明血渍指令能力的测试客户端会话
        private TestClientSession(Path dir) {
            super(new ClientLocalStorage(dir, (msg, err) -> { throw new AssertionError(msg, err); }),
                new SoilState(1L), new Climate(), new PluginArmorMemory());
        }

        // 返回通道是否可写
        @Override
        protected boolean canSend() {
            return ready;
        }

        // 暂存待发送到服务端的消息
        @Override
        public boolean send(Message message) {
            return ready && outbox.add(message);
        }

        // 无需清理显示缓存
        @Override
        protected void resetDisplay() {}

        // 不应触发协议失配警告
        @Override
        protected void warnMismatch(int serverProtocol) {
            throw new AssertionError("Unexpected mismatch: " + serverProtocol);
        }

        // 声明当前测试配置的可选扩展能力
        @Override
        protected int declaredClientFeatures() {
            return features;
        }

        // 暴露受保护的策略接收入口供服务端模拟帧调用
        private void receivePolicy(ClientFeaturePolicy policy) {
            handleFeaturePolicy(policy);
        }
    }

    // 将客户端待发消息送入服务端并把服务端新增策略回放给客户端
    private static void flushClientPolicy(DirtyShoeServerCore core, FakeBridge bridge, UUID id,
                                          TestClientSession client, int[] cursor) throws IOException {
        List<Message> inbox;
        Message message;

        while (!client.outbox.isEmpty()) {
            core.onPayload(id, DirtyShoeProtocol.encode(client.outbox.remove(0)));
        }
        inbox = bridge.sent.get(id);
        while (cursor[0] < inbox.size()) {
            message = inbox.get(cursor[0]++);
            if (message instanceof ServerHello hello) client.handleServerHello(hello);
            else if (message instanceof ClientFeaturePolicy policy) client.receivePolicy(policy);
        }
        while (!client.outbox.isEmpty()) {
            core.onPayload(id, DirtyShoeProtocol.encode(client.outbox.remove(0)));
        }
        while (cursor[0] < inbox.size()) {
            message = inbox.get(cursor[0]++);
            if (message instanceof ServerHello hello) client.handleServerHello(hello);
            else if (message instanceof ClientFeaturePolicy policy) client.receivePolicy(policy);
        }
    }

    // 入场后下个游戏刻前撤销设置权限时，迟到握手必须按实时权限拒绝发错授权
    @Test
    void lateClientHelloChecksLiveSetPermission() throws Exception {
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        UUID id = bridge.add();
        Map<DirtyPermission, Boolean> perms = new EnumMap<>(DirtyPermission.class);
        List<ClientFeaturePolicy> policies;

        for (DirtyPermission p : DirtyPermission.values()) {
            perms.put(p, p == DirtyPermission.HELP || p == DirtyPermission.SET);
        }
        bridge.perms.put(id, perms);
        core.onPayload(id, DirtyShoeProtocol.encode(new ClientFeatures(DirtyShoeProtocol.Feature.BLOOD_COMMANDS)));
        core.onPlayerJoin(id);
        assertFalse(core.isAuthenticated(id));
        perms.put(DirtyPermission.SET, false);
        core.onPayload(id, DirtyShoeProtocol.encode(new ClientHello(DirtyShoeProtocol.Const.PROTOCOL_VERSION, null)));
        assertTrue(core.isAuthenticated(id));
        policies = bridge.sent.get(id).stream().filter(ClientFeaturePolicy.class::isInstance)
            .map(ClientFeaturePolicy.class::cast).toList();
        assertEquals(1, policies.size());
        assertEquals(DirtyShoeProtocol.Feature.NONE, policies.get(0).allowedFlags());
        bridge.chats.remove(id);
        assertTrue(core.commandHelp(id));
        assertTrue(bridge.chats.getOrDefault(id, List.of()).stream().noneMatch(line -> line.contains("bloodcoverage")));
    }

    // 上行持续阻塞时仍要通过恢复的下行撤销旧授权
    @Test
    void channelRebuildWithBlockedUplinkRevokesStaleGrant() throws Exception {
        int revision;
        int[] cursor = {0};
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        UUID id = bridge.add();
        Map<DirtyPermission, Boolean> perms = new EnumMap<>(DirtyPermission.class);
        TestClientSession client = new TestClientSession(temp.resolve("blocked-uplink"));
        ClientFeaturePolicy policy;

        perms.put(DirtyPermission.SET, true);
        bridge.perms.put(id, perms);
        core.onPlayerJoin(id);
        flushClientPolicy(core, bridge, id, client, cursor);
        assertTrue(client.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
        revision = client.featurePolicyRevision();

        client.ready = false;
        bridge.cannotSend.add(id);
        core.channelChanged(id, false);
        perms.put(DirtyPermission.SET, false);
        core.tick();
        bridge.cannotSend.remove(id);
        core.channelChanged(id, true);
        for (int i = 0; i < 3; i++) {
            core.tick();
            flushClientPolicy(core, bridge, id, client, cursor);
        }

        policy = bridge.last(id, ClientFeaturePolicy.class);
        assertEquals(DirtyShoeProtocol.Feature.NONE, policy.allowedFlags());
        assertTrue(policy.revision() > revision);
        assertEquals(policy.revision(), client.featurePolicyRevision());
        assertFalse(client.ready);
        assertFalse(client.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
    }

    // 通道重建期间撤权后客户端恢复应答，服务端仍须准确补发撤权策略
    @Test
    void channelRebuildDeliversPendingRevocationAfterClientRecovers() throws Exception {
        int[] cursor = {0};
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        UUID id = bridge.add();
        Map<DirtyPermission, Boolean> perms = new EnumMap<>(DirtyPermission.class);
        TestClientSession client = new TestClientSession(temp.resolve("client-rebuild"));

        for (DirtyPermission p : DirtyPermission.values()) {
            perms.put(p, p == DirtyPermission.HELP || p == DirtyPermission.SET);
        }
        bridge.perms.put(id, perms);
        core.onPlayerJoin(id);
        flushClientPolicy(core, bridge, id, client, cursor);
        assertTrue(core.isAuthenticated(id));
        assertTrue(client.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));

        // 通道重建期间客户端暂无法回复握手，此时服务端撤销设置权限
        client.ready = false;
        core.channelChanged(id, false);
        perms.put(DirtyPermission.SET, false);
        core.tick();
        assertTrue(client.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));

        // 通道恢复后重新完成握手与能力声明，客户端必须收到撤权策略
        client.ready = true;
        core.channelChanged(id, true);
        flushClientPolicy(core, bridge, id, client, cursor);
        assertTrue(core.isAuthenticated(id));
        assertFalse(client.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
    }

    // 同游戏刻重复或交替上报能力声明被合并防放大，且下个游戏刻收敛到最新授权
    @Test
    void repeatedClientFeaturesCoalesceWithinSameTickAndConvergeNextTick() throws Exception {
        int sentPolicies;
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        UUID id = bridge.add();
        Map<DirtyPermission, Boolean> perms = new EnumMap<>(DirtyPermission.class);
        ClientFeaturePolicy latest;

        for (DirtyPermission p : DirtyPermission.values()) {
            perms.put(p, p == DirtyPermission.HELP || p == DirtyPermission.SET);
        }
        bridge.perms.put(id, perms);
        handshake(core, id, null);
        bridge.clear();
        bridge.setPermissionReads = 0;

        for (int i = 0; i < 40; i++) {
            // 根据最低位交替声明和撤回能力，验证同刻策略合并
            core.onPayload(id, DirtyShoeProtocol.encode(new ClientFeatures(
                (i & 1) == 1 ? DirtyShoeProtocol.Feature.BLOOD_COMMANDS : DirtyShoeProtocol.Feature.NONE)));
        }
        assertEquals(1, bridge.setPermissionReads);
        assertEquals(1, bridge.count(id, ClientFeaturePolicy.class));
        assertEquals(DirtyShoeProtocol.Feature.BLOOD_COMMANDS, bridge.last(id, ClientFeaturePolicy.class).allowedFlags());

        core.tick();
        bridge.clear();
        bridge.setPermissionReads = 0;
        for (int i = 0; i < 40; i++) {
            core.onPayload(id, DirtyShoeProtocol.encode(new ClientFeatures(DirtyShoeProtocol.Feature.BLOOD_COMMANDS)));
        }
        assertEquals(0, bridge.setPermissionReads);
        assertEquals(0, bridge.count(id, ClientFeaturePolicy.class));

        perms.put(DirtyPermission.SET, false);
        core.tick();
        sentPolicies = bridge.count(id, ClientFeaturePolicy.class);
        latest = bridge.last(id, ClientFeaturePolicy.class);
        assertEquals(1, sentPolicies);
        assertEquals(DirtyShoeProtocol.Feature.NONE, latest.allowedFlags());
    }

    // 同游戏刻内能力声明从启用撤回再恢复后，下一游戏刻服务端须递增修订号重新下发授权
    @Test
    void sameTickFeatureBounceReconvergesPolicyNextTick() throws Exception {
        int[] cursor = {0};
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        UUID id = bridge.add();
        Map<DirtyPermission, Boolean> perms = new EnumMap<>(DirtyPermission.class);
        TestClientSession client = new TestClientSession(temp.resolve("client-bounce"));
        ClientFeaturePolicy latest;

        for (DirtyPermission p : DirtyPermission.values()) {
            perms.put(p, p == DirtyPermission.HELP || p == DirtyPermission.SET);
        }
        bridge.perms.put(id, perms);
        core.onPlayerJoin(id);
        flushClientPolicy(core, bridge, id, client, cursor);
        assertTrue(core.isAuthenticated(id));
        assertTrue(client.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
        assertEquals(1, client.featurePolicyRevision());

        // 同一服务端游戏刻内撤回后再立即恢复能力，客户端先收敛为未授权
        bridge.clear();
        cursor[0] = 0;
        client.features = DirtyShoeProtocol.Feature.NONE;
        client.sendClientFeaturesIfNeeded();
        assertFalse(client.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
        client.features = DirtyShoeProtocol.Feature.BLOOD_COMMANDS;
        client.sendClientFeaturesIfNeeded();
        flushClientPolicy(core, bridge, id, client, cursor);
        assertEquals(0, bridge.count(id, ClientFeaturePolicy.class));
        assertFalse(client.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));

        // 下一游戏刻服务端应递增修订号重新授予能力并让客户端恢复授权
        core.tick();
        flushClientPolicy(core, bridge, id, client, cursor);
        latest = bridge.last(id, ClientFeaturePolicy.class);
        assertEquals(new ClientFeaturePolicy(DirtyShoeProtocol.Feature.BLOOD_COMMANDS, 2), latest);
        assertTrue(client.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
        assertEquals(2, client.featurePolicyRevision());
    }

    // 帮助菜单展示血渍指令时只查询一次设置权限
    @Test
    void commandHelpQueriesSetPermissionOnce() throws Exception {
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        UUID id = bridge.add();
        Map<DirtyPermission, Boolean> perms = new EnumMap<>(DirtyPermission.class);

        for (DirtyPermission p : DirtyPermission.values()) {
            perms.put(p, p == DirtyPermission.HELP || p == DirtyPermission.SET);
        }
        bridge.perms.put(id, perms);
        handshake(core, id, null);
        core.onPayload(id, DirtyShoeProtocol.encode(new ClientFeatures(DirtyShoeProtocol.Feature.BLOOD_COMMANDS)));
        bridge.clear();
        bridge.setPermissionReads = 0;
        assertTrue(core.commandHelp(id));
        assertEquals(1, bridge.setPermissionReads);
        assertTrue(bridge.chats.get(id).stream().anyMatch(line -> line.contains("bloodcoverage")));
    }
}
