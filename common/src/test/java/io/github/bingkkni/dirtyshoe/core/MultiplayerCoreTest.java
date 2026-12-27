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
import io.github.bingkkni.dirtyshoe.core.session.DirtyMessages;
import io.github.bingkkni.dirtyshoe.core.session.PluginArmorMemory;
import io.github.bingkkni.dirtyshoe.core.storage.AtomicFiles;
import io.github.bingkkni.dirtyshoe.core.storage.ClientLocalStorage;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig;
import io.github.bingkkni.dirtyshoe.core.storage.WorldDirtyStorage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.zip.DeflaterOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import static io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec.ClientServerPersistenceData;
import static io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec.EquippedArmorSnapshot;
import static io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec.PlayerPersistenceData;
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
    // 模拟已加载区块集合常量
    private static final class Const {
        private static final Set<Long> LOADED = Set.of(PluginArmorMemory.chunkKey(0, 0)); // 附近可见区块

        private Const() {}
    }

    @TempDir
    Path temp;

    // 模拟在线玩家、物理输入、护甲标签操作、权限、语言与消息投递
    private static final class FakeBridge implements DirtyShoeServerCore.ServerBridge {
        final Set<UUID> online = new LinkedHashSet<>();
        final Set<UUID> fake = new HashSet<>();
        final Set<UUID> ops = new HashSet<>();
        final Set<UUID> cannotSend = new HashSet<>();
        final Set<UUID> failSends = new HashSet<>();
        final Map<UUID, Map<DirtyPermission, Boolean>> perms = new HashMap<>();
        final Map<UUID, String> dimensions = new HashMap<>();
        final Map<UUID, double[]> positions = new HashMap<>();
        final Map<UUID, String[]> equipped = new HashMap<>();
        final Map<UUID, String> locales = new HashMap<>();
        final Map<UUID, DirtyShoeServerCore.PlayerTickInput> inputs = new HashMap<>();
        final Map<UUID, List<Message>> sent = new HashMap<>();
        final Map<UUID, List<String>> chats = new HashMap<>();
        final Map<UUID, String> disconnected = new HashMap<>();
        final List<String> warnings = new ArrayList<>();
        final List<String> assignedIds = new ArrayList<>();
        final List<String> clearedIds = new ArrayList<>();
        final DirtyShoeConfig config = new DirtyShoeConfig();
        boolean multiplayer = true;
        int nextArmorSerial = 1;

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
                true, true, 0.0f, 1.0f, 1.5, 0.0, 1.0,
                checkFluid, checkSnow, hasBoots, hasLeggings, lookup
            ));
        }

        // 按真实协议解码下行包并记录投递结果
        @Override
        public void sendToPlayer(UUID id, byte[] bytes) {
            if (failSends.contains(id) || cannotSend.contains(id)) {
                throw new IllegalStateException("simulated network failure");
            }
            try {
                sent.get(id).add(DirtyShoeProtocol.decode(bytes));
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

        // 按管理员、显式节点和默认策略裁决权限
        @Override
        public boolean hasPermission(UUID id, DirtyPermission p) {
            Map<DirtyPermission, Boolean> map;

            if (ops.contains(id)) return true;
            map = perms.get(id);
            if (map != null && map.containsKey(p)) return map.get(p);
            return p.defaultAllowInMultiplayer;
        }

        // 检查目标是否在线且非假玩家
        @Override
        public boolean isRealPlayer(UUID id) {
            return online.contains(id) && !fake.contains(id);
        }

        // 检查目标当前是否允许发送自定义通道包
        @Override
        public boolean canSend(UUID id) {
            return online.contains(id) && !cannotSend.contains(id);
        }

        // 获取在线玩家集合副本
        @Override
        public Collection<UUID> getOnlinePlayers() {
            return new ArrayList<>(online);
        }

        // 获取玩家当前维度名
        @Override
        public String getDimensionKey(UUID id) {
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
            String fresh = "armor-" + nextArmorSerial++;

            equipped.get(id)[slot] = fresh;
            assignedIds.add(fresh);
            return fresh;
        }

        // 模拟移除护甲物品上的 UUID 标签
        @Override
        public void clearArmorId(UUID id, int slot) {
            String old = equipped.get(id)[slot];

            if (old != null) clearedIds.add(old);
            equipped.get(id)[slot] = null;
        }

        // 返回该玩家本 tick 的模拟物理输入快照
        @Override
        public DirtyShoeServerCore.PlayerTickInput samplePlayer(UUID id) {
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

        // 忽略测试中无需断言的普通日志
        @Override
        public void logInfo(String message) {}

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

        c.wetCommand.set(5, -1);
        c.dryCommand.set(2, 17.3);
        c.tick(0.37, true, true, true, 1.0, 0.35, false, 0.5);
        c.tick(0.11, false, false, true, 0.75, 0.6, true, 0.3);
        return c;
    }

    // 构造带非零标量的玩家档案
    private static PlayerPersistenceData player() {
        return new PlayerPersistenceData(full(1), full(2), climate().snapshot(), false, 9876543210L, 0.1234, 0.5678, 0.9012);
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

    // 验证全部六种 v2 协议消息往返编码、可选遮罩与方向白名单
    @Test
    void protocolV2RoundTripsAllSixMessagesAndRejectsDisallowedOpcodes() throws Exception {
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
            new SelfState(snap, 1.5, 2.25, 1.2),
            new RemoteVisual(id, true, inner, outer, "boots", boots, "legs", legs),
            new RemoteClear(id)
        );
        byte[] encoded;
        Message decoded;
        ClientHello noMask;
        byte[] oversized = new byte[DirtyShoeProtocol.Const.MAX_C2S_BYTES];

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
            }
        }
        noMask = (ClientHello) DirtyShoeProtocol.decodeClient(DirtyShoeProtocol.encode(new ClientHello(2, null)));
        assertNull(noMask.skinMask());
        assertThrows(IOException.class, () -> DirtyShoeProtocol.decodeClient(DirtyShoeProtocol.encode(new ServerHello(2))));
        assertThrows(IOException.class, () -> DirtyShoeProtocol.decodeClient(DirtyShoeProtocol.encode(new RemoteClear(id))));
        assertThrows(IOException.class, () -> DirtyShoeProtocol.decodeClient(DirtyShoeProtocol.encode(new SelfState(snap, 1, 1, 1))));
        oversized[0] = DirtyShoeProtocol.Opcode.SKIN_UPDATE;
        assertThrows(IOException.class, () -> DirtyShoeProtocol.decodeClient(oversized));
        assertThrows(IOException.class, () -> DirtyShoeProtocol.decode(new byte[]{7, 0}));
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
        handshake(core, viewer, sampleMask(true, true));
        assertEquals(2, core.sessionCount());
        assertEquals(1, core.authenticatedCount());
        assertFalse(core.isAuthenticated(vanilla));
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
    void delayedCanSendRetriesServerHelloAndProtocolMismatchSoftDowngrades() throws Exception {
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        UUID delayed = bridge.add();
        UUID mismatch = bridge.add();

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

        core.onPlayerJoin(mismatch);
        bridge.clear();
        core.onPayload(mismatch, DirtyShoeProtocol.encode(new ClientHello(1, null)));
        assertFalse(core.isAuthenticated(mismatch));
        assertTrue(core.isProtocolMismatch(mismatch));
        assertTrue(bridge.disconnected.isEmpty());
        assertEquals(1, bridge.chats.get(mismatch).size());
        assertTrue(bridge.sent.get(mismatch).isEmpty());
        // 降级后再次收到错版本包不再重复刷屏提示
        core.onPayload(mismatch, DirtyShoeProtocol.encode(new ClientHello(1, null)));
        assertEquals(1, bridge.chats.get(mismatch).size());
    }

    // 护甲在干净穿戴时不写标签，首次沾污懒分配 ID，炼药锅洗净后立即清除标签并删库
    @Test
    void armorLazyIdAssignmentAndCleanRemovalInWaterCauldron() throws Exception {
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
            true, true, 0.0f, 1.0f, 1.0, 0.0, 1.0,
            true, false, true, false, cauldron
        ));
        core.tick();
        for (int i = 0; i < 160 && bridge.clearedIds.isEmpty(); i++) {
            double x = (i % 2 == 0) ? 0.4 : 0.6;
            bridge.positions.put(player, new double[]{x, 64.3, 0.5});
            bridge.inputs.put(player, new DirtyShoeServerCore.PlayerTickInput(
                x, 64.3, 0.5, 0.0f, 0.0f, i * 0.2f, 0.05f,
                true, false, false, false, false, false, true, false,
                true, true, 0.0f, 1.0f, 1.0, 0.0, 1.0,
                true, false, true, false, cauldron
            ));
            core.tick();
        }
        assertTrue(bridge.clearedIds.contains(assignedId));
        assertNull(bridge.equipped.get(player)[DirtyShoeServerCore.Slot.BOOTS]);
        assertNull(core.armorData(assignedId));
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
        assertEquals(5, bridge.chats.get(normal).size());
        for (String line : bridge.chats.get(normal)) {
            assertFalse(line.contains("[DirtyShoe]"));
            assertTrue(line.startsWith("§a/dirtyshoe "));
        }
        assertFalse(core.commandArmorCheck(normal, false));
        assertFalse(core.commandSetCoverage(normal, 0.5));
        assertFalse(core.commandEffect(normal, true, 2, 30.0));
        assertTrue(core.commandCurrent(normal));

        nodes.put(DirtyPermission.SET, true);
        bridge.perms.put(normal, nodes);
        assertTrue(core.commandSetCoverage(normal, 0.5));
        assertTrue(core.commandSetConcentration(normal, 0.8));
        assertTrue(core.playerData(normal).inner().concentration() > 0.79);
        assertTrue(core.commandEffect(op, true, 3, -1.0));
        assertEquals(3, core.playerData(op).climate().wetManualLevel());
        assertTrue(core.commandEffect(op, true, 0, 0.0));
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
        List<String> help = DirtyMessages.help((key, args) -> i18n.format("en_us", key, args));
        assertEquals("en_us", ServerI18n.normalizeLocale("../etc/passwd"));
        assertEquals("zh_cn", ServerI18n.normalizeLocale("ZH-cn"));
        assertEquals("§f已将覆盖率设为 §a50%", i18n.format("zh_cn", "dirtyshoe.command.set_coverage", "50%"));
        assertEquals("View status", i18n.format("zh_cn", "dirtyshoe.menu.current"));
        assertEquals("View status", i18n.format("ja_jp", "dirtyshoe.menu.current"));
        assertEquals("missing.key", i18n.format("en_us", "missing.key"));
        assertEquals(5, help.size());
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
        loaded = new ClientLocalStorage(temp, WorldDirtyStorage::warn).load("example.org:25565", id);
        assertNotNull(loaded);
        assertPlayer(player(), loaded.player());
        assertArmorSnapshot(exported[0], loaded.boots());
        assertNull(storage.load("other.org", id));
        dropTick(m, true, false, 0, Const.LOADED, List.of());
        dropTick(m, false, true, 0, Const.LOADED, List.of());
        assertSame(original, m.equippedBoots());
    }

    // 验证远端视觉缓存按变更刷新且换件重置遮罩
    @Test
    void remotePlayerStateUpdatesOnlyOnVisualChanges() {
        UUID id = UUID.randomUUID();
        SoilLayer source = dirty();
        RemoteVisual visual = new RemoteVisual(id, true, source, new SoilLayer(), "old", source, null, null);
        RemotePlayerState remote = new RemotePlayerState(visual);
        long skinVersion;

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
        remote.update(new RemoteVisual(id, true, new SoilLayer(), new SoilLayer(), "new", new SoilLayer(), null, null));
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
            a.tick(0.05, i < 10, i > 30, false, 0.75, 0.35, i % 2 == 0, 0.3);
            b.tick(0.05, i < 10, i > 30, false, 0.75, 0.35, i % 2 == 0, 0.3);
            assertEquals(a.snapshot(), b.snapshot());
        }
        beforeClear = a.snapshot();
        a.clear();
        assertNotEquals(beforeClear.waterAge(), a.snapshot().waterAge());
    }

    // 序列化简单键值映射为 JSON 供多语言测试流使用
    private static String toJson(Map<String, String> entries) {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;

        for (var entry : entries.entrySet()) {
            if (!first) sb.append(',');
            first = false;
            sb.append('"').append(entry.getKey()).append("\":\"").append(entry.getValue()).append('"');
        }
        return sb.append('}').toString();
    }
}
