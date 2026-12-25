package io.github.bingkkni.dirtyshoe.core;

import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.LegPixel;
import io.github.bingkkni.dirtyshoe.core.physics.RemotePlayerState;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyPermission;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.server.DirtyShoeServerCore;
import io.github.bingkkni.dirtyshoe.core.server.PermissionBridge;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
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
import static io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol.Action;
import static io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol.ArmorData;
import static io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol.ClientHello;
import static io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol.CommandAction;
import static io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol.CommandResult;
import static io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol.Message;
import static io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol.RemoteClear;
import static io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol.RemoteVisual;
import static io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol.RestoreSelf;
import static io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol.ServerHello;
import static io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol.SyncSelf;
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

// 验证多人会话、物品追踪与二进制持久化边界
class MultiplayerCoreTest {
    // 模拟区块与旧版协议样本
    private static final class Const {
        private static final Set<Long> LOADED = Set.of(PluginArmorMemory.chunkKey(0, 0)); // 附近可见区块

        private static final String LEGACY_HELLO = "020000000001"; // 1.0 与 1.0.1 共用的握手帧
        private static final String LEGACY_SYNC = "0401780163606460f739cbc0106224c0c8c0e0d0efc0400cb0ff408c2afc6a80d6e1078c0c2c49f9f9250c8c0cbc3e67c5b9921d95181900839e07c0"; // 旧版带靴子与皮肤污渍的压缩上行帧

        private Const() {}
    }

    @TempDir
    Path temp;

    // 模拟玩家状态、权限与消息投递失败
    private static final class FakeBridge implements DirtyShoeServerCore.ServerBridge {
        final Set<UUID> online = new LinkedHashSet<>();
        final Set<UUID> fake = new HashSet<>();
        final Set<UUID> ops = new HashSet<>();
        final Map<UUID, Map<DirtyPermission, Boolean>> perms = new HashMap<>();
        final Map<UUID, String> dimensions = new HashMap<>();
        final Map<UUID, double[]> positions = new HashMap<>();
        final Map<UUID, String[]> equipped = new HashMap<>();
        final Map<UUID, List<Message>> sent = new HashMap<>();
        final Map<UUID, String> disconnected = new HashMap<>();
        final Set<UUID> failSends = new HashSet<>();
        final List<String> warnings = new ArrayList<>();
        boolean multiplayer = true;

        // 加入在线玩家并初始化位置与槽位
        UUID add() {
            UUID id = UUID.randomUUID();

            online.add(id);
            dimensions.put(id, "overworld");
            positions.put(id, new double[]{0, 64, 0});
            equipped.put(id, new String[2]);
            sent.put(id, new ArrayList<>());
            return id;
        }

        // 按真实协议解码下行包并记录投递结果
        @Override
        public void sendToPlayer(UUID id, byte[] bytes) {
            if (failSends.contains(id)) throw new IllegalStateException("simulated network failure");
            try {
                sent.get(id).add(DirtyShoeProtocol.decode(bytes));
            } catch (IOException ex) {
                throw new AssertionError(ex);
            }
        }

        // 保存踢出原因并从在线集合移除玩家
        @Override
        public void disconnectPlayer(UUID id, String reason) {
            disconnected.put(id, reason);
            online.remove(id);
        }

        // 区分集成服与多人服
        @Override
        public boolean isMultiplayer() {
            return multiplayer;
        }

        // 查询模拟管理员名单
        @Override
        public boolean hasOpPermission(UUID id) {
            return ops.contains(id);
        }

        // 按管理员、显式权限和默认授权顺序判定
        @Override
        public boolean hasPermission(UUID id, DirtyPermission p) {
            Map<DirtyPermission, Boolean> map;

            if (ops.contains(id)) return true;
            map = perms.get(id);
            if (map != null && map.containsKey(p)) return map.get(p);
            return p.defaultAllowInMultiplayer;
        }

        // 排除离线玩家和假玩家
        @Override
        public boolean isRealPlayer(UUID id) {
            return online.contains(id) && !fake.contains(id);
        }

        // 提供在线集合的独立副本
        @Override
        public Collection<UUID> getOnlinePlayers() {
            return new ArrayList<>(online);
        }

        // 读取玩家维度
        @Override
        public String getDimensionKey(UUID id) {
            return dimensions.get(id);
        }

        // 读取玩家坐标
        @Override
        public double[] getPlayerPos(UUID id) {
            return positions.get(id);
        }

        // 读取当前穿戴的护甲标识
        @Override
        public String[] getEquippedArmorIds(UUID id) {
            return equipped.get(id);
        }

        // 忽略不参与断言的普通日志
        @Override
        public void logInfo(String message) {}

        // 收集存储和网络警告
        @Override
        public void logWarn(String message, Throwable ex) {
            warnings.add(message);
        }

        // 仅清空已投递消息，保留会话状态
        void clear() {
            for (List<Message> list : sent.values()) list.clear();
        }

        // 逆序查找指定类型的最后一条消息
        <T extends Message> T last(UUID id, Class<T> type) {
            List<Message> list = sent.get(id);

            for (int i = list.size() - 1; i >= 0; i--) {
                if (type.isInstance(list.get(i))) return type.cast(list.get(i));
            }
            return null;
        }

        // 统计指定类型的下行次数
        int count(UUID id, Class<? extends Message> type) {
            int count = 0;

            for (Message m : sent.get(id)) {
                if (type.isInstance(m)) count++;
            }
            return count;
        }
    }

    // 构造局部沾灰图层
    private static SoilLayer dirty() {
        SoilLayer s = new SoilLayer();

        s.hit(0, 0x123456, true);
        return s;
    }

    // 按固定种子生成全像素随机污渍
    private static SoilLayer full(long seed) {
        float d;
        SoilLayer s = new SoilLayer();
        Random r = new Random(seed);

        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            // 避免随机浓度落入空像素范围
            d = 0.01f + r.nextFloat() * 0.99f;
            s.restorePixel(i, d, d * r.nextFloat(), r.nextInt(), r.nextInt(256));
        }
        return s;
    }

    // 构造同时包含手动与自然效果的气候
    private static Climate climate() {
        Climate c = new Climate();

        c.wetCommand.set(5, -1);
        c.dryCommand.set(2, 17.3);
        c.tick(0.37, true, true, true, 1.0, 0.35, false, 0.5);
        c.tick(0.11, false, false, true, 0.75, 0.6, true, 0.3);
        return c;
    }

    // 普通上传只能改变模拟数据，期望值保留服务端初始授权状态
    private static PlayerPersistenceData acceptedPlayer() {
        PlayerPersistenceData data = player();
        Climate climate = climate();

        climate.wetCommand.set(0, 0);
        climate.dryCommand.set(0, 0);
        climate.refresh();
        return new PlayerPersistenceData(data.inner(), data.outer(), climate.snapshot(), true,
            data.contacts(), data.dustBudget(), data.stain0(), data.stain1());
    }

    // 构造非默认预算与接触计数的玩家档案
    private static PlayerPersistenceData player() {
        return new PlayerPersistenceData(full(1), full(2), climate().snapshot(), false, 9876543210L, 0.1234, 0.5678, 0.9012);
    }

    // 按完整或视觉精度逐像素比对图层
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

    // 比对气候、累计预算及皮肤层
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

    // 比对可选装备的标识与污渍
    private static void assertArmorSnapshot(EquippedArmorSnapshot a, EquippedArmorSnapshot b) {
        if (a == null) {
            assertNull(b);
        } else {
            assertNotNull(b);
            assertEquals(a.signature(), b.signature());
            assertLayer(a.soil(), b.soil(), false);
        }
    }

    // 构造指定位置的物品快照
    private static PluginArmorMemory.SlotEntry slot(String key, int slotKind, String signature) {
        return new PluginArmorMemory.SlotEntry(key, slotKind, signature);
    }

    // 在无掉落物干扰时推进容器追踪
    private static void memoryTick(PluginArmorMemory memory, boolean open, PluginArmorMemory.SlotEntry... slots) {
        memory.tick(
            Arrays.asList(slots), open, 1, Collections.emptyList(), Collections.emptyList(),
            0, 0, 0, (cx, cz) -> Const.LOADED.contains(PluginArmorMemory.chunkKey(cx, cz))
        );
    }

    // 创建穿戴脏靴的单边会话
    private static PluginArmorMemory memoryWithDirtyBoots() {
        PluginArmorMemory m = new PluginArmorMemory();

        memoryTick(m, false, slot("feet", SlotKind.EQUIPPED_FEET, "boots"));
        m.equippedBoots().soil.hit(0, 0, true);
        return m;
    }

    // 构造与靴子签名一致的掉落物
    private static PluginArmorMemory.WorldDropSnapshot drop() {
        return new PluginArmorMemory.WorldDropSnapshot(42, "boots", 1, 0, 0, 0, 0);
    }

    // 模拟掉落、拾取及区块可见性变化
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
            false,
            0,
            visible ? List.of(drop()) : List.of(),
            others,
            selfX,
            0,
            0,
            (cx, cz) -> chunks.contains(PluginArmorMemory.chunkKey(cx, cz))
        );
    }

    // 使用独立临时存档创建服务端核心
    private DirtyShoeServerCore core(FakeBridge b) {
        return new DirtyShoeServerCore(b, new WorldDirtyStorage(temp, b::logWarn));
    }

    // 控制台统计覆盖待握手和已认证会话，查询不改变认证状态或发送额外数据
    @Test
    void sessionCountTracksConnectionsWithoutSideEffects() throws Exception {
        int sent;
        FakeBridge bridge = new FakeBridge();
        DirtyShoeServerCore core = core(bridge);
        UUID player = bridge.add();

        assertEquals(0, core.sessionCount());
        core.onPlayerJoin(player);
        sent = bridge.sent.get(player).size();
        assertEquals(1, core.sessionCount());
        assertFalse(core.isAuthenticated(player));
        assertEquals(sent, bridge.sent.get(player).size());
        core.onPayload(player, DirtyShoeProtocol.encode(new ClientHello(DirtyShoeProtocol.Const.PROTOCOL_VERSION)));
        assertEquals(1, core.sessionCount());
        assertTrue(core.isAuthenticated(player));
        core.onPlayerLeave(player);
        assertEquals(0, core.sessionCount());
    }

    // 按真实上行编码验证玩家握手
    private static void handshake(DirtyShoeServerCore core, UUID id) throws Exception {
        core.onPlayerJoin(id);
        core.onPayload(id, DirtyShoeProtocol.encode(new ClientHello(1)));
        assertTrue(core.isAuthenticated(id));
    }

    // 编码上传玩家及可选装备数据
    private static void upload(
        DirtyShoeServerCore core,
        UUID id,
        PlayerPersistenceData p,
        String bootsId,
        SoilLayer boots,
        String legsId,
        SoilLayer legs
    ) throws Exception {
        core.onPayload(id, DirtyShoeProtocol.encode(new SyncSelf(p, bootsId, boots, legsId, legs)));
    }

    // 恢复像素时钳制越界字段并保留原色和修订号语义
    @Test
    void soilRestorationClampsAndPreservesOriginalAndVersion() {
        long v;
        SoilLayer s = new SoilLayer();
        SoilLayer dest = new SoilLayer();

        v = s.version;
        s.restorePixel(-1, 1, 1, 0, 1);
        s.restorePixel(448, 1, 1, 0, 1);
        assertEquals(v, s.version);
        s.restorePixel(447, 2, 3, 0xff123456, 999);
        assertEquals(v + 1, s.version);
        assertEquals(1, s.depth[447]);
        assertEquals(1, s.loose[447]);
        assertEquals(0x123456, s.tint[447]);
        assertEquals(255, s.hits(447));
        assertFalse(s.isEmpty());
        s.restorePixel(1, -1, -1, 0, -1);
        s.restorePixel(2, Float.NaN, Float.NaN, 0, 0);
        assertEquals(0, s.depth[1]);
        assertEquals(0, s.loose[1]);
        assertEquals(0, s.hits(1));
        assertEquals(0, s.depth[2]);
        Arrays.fill(dest.original, 0);
        v = dest.version;
        dest.copyFrom(s);
        assertEquals(v + 1, dest.version);
        assertLayer(s, dest, false);
        assertEquals(0, dest.original[447]);
        dest.applyVisualPixel(447, 0.7f, 0xabcdef);
        assertTrue(dest.exists(447));
        assertEquals(0.7f, dest.depth[447]);
        dest.clear();
        assertTrue(dest.isEmpty());
        assertEquals(0, dest.hits(447));
        assertEquals(0, dest.hits(-1));
        for (SoilLayer remote : List.of(new SoilState(0).outer, new SoilLayer())) {
            Arrays.fill(remote.original, 0);
            remote.applyVisualPixel(0, 0.5f, 0x123456);
            assertTrue(remote.dirty(0));
            assertTrue(remote.exists(0));
        }
    }

    // 恢复全部物理标量，死亡时只清除皮肤污渍
    @Test
    void soilStateRestoresAllScalarsAndDeathClearsSkinOnly() {
        SoilState s = new SoilState(0);
        SoilLayer boots;
        SoilLayer legs;

        s.boots = dirty();
        s.leggings = dirty();
        s.inner.hit(0, 1, true);
        s.outer.hit(1, 2, false);
        boots = s.boots;
        legs = s.leggings;
        s.restoreScalars(false, 123, 0.1, 0.2, 0.3);
        assertEquals(123, s.contacts());
        assertEquals(0.1, s.dustBudget());
        assertEquals(0.2, s.stainBudget(0));
        assertEquals(0.3, s.stainBudget(1));
        s.clearSkinOnly();
        assertFalse(s.armorCheck);
        assertSame(boots, s.boots);
        assertSame(legs, s.leggings);
        assertFalse(boots.isEmpty());
        assertFalse(legs.isEmpty());
        assertTrue(s.inner.isEmpty());
        assertTrue(s.outer.isEmpty());
        assertEquals(0, s.contacts());
        assertEquals(0, s.dustBudget());
        assertEquals(0, s.stainBudget(0));
        assertEquals(0, s.stainBudget(1));
    }

    // 气候快照恢复后继续推进应与原状态一致
    @Test
    void climateSnapshotRestoresEveryFieldAndContinuesExactly() {
        Climate a = climate();
        Climate b = new Climate();
        Climate.Snapshot beforeClear;

        b.restore(a.snapshot());
        assertEquals(a.snapshot(), b.snapshot());
        for (int i = 0; i < 100; i++) {
            // 在相同时间点切换环境并比较恢复前后的演进
            a.tick(0.05, i < 20, i > 70, false, i % 3 == 0 ? 1 : 0, 0.35, i % 2 == 0, i < 40 ? 0.3 : 0);
            b.tick(0.05, i < 20, i > 70, false, i % 3 == 0 ? 1 : 0, 0.35, i % 2 == 0, i < 40 ? 0.3 : 0);
            assertEquals(a.snapshot(), b.snapshot());
            assertEquals(a.remaining(true), b.remaining(true));
            assertEquals(a.remaining(false), b.remaining(false));
        }
        beforeClear = a.snapshot();
        a.clear();
        assertEquals(new Climate().snapshot(), a.snapshot());
        assertNotEquals(beforeClear.waterAge(), a.snapshot().waterAge());
        a.restore(beforeClear);
        assertEquals(beforeClear, a.snapshot());
    }

    // 核验完整与精简图层的字节布局及全像素往返
    @Test
    void fullAndVisualLayerBinaryLayoutAndAll448PixelRoundTrips() throws Exception {
        SoilLayer single = new SoilLayer();
        SoilLayer all = full(77);
        SoilLayer tiny = new SoilLayer();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        DataInputStream in;

        single.restorePixel(447, 1, 0, 0x123456, 255);
        DirtyShoeCodec.writeLayerFull(out, single);
        assertArrayEquals(new byte[]{0, 1, 1, (byte) 191, (byte) 255, (byte) 255, 0, 0, 0x12, 0x34, 0x56, (byte) 255}, bytes.toByteArray());
        bytes.reset();
        DirtyShoeCodec.writeLayerVisual(out, single);
        assertArrayEquals(new byte[]{0, 1, 1, (byte) 191, (byte) 255, 0x12, 0x34, 0x56}, bytes.toByteArray());
        for (boolean visual : new boolean[]{false, true}) {
            bytes.reset();
            if (visual) DirtyShoeCodec.writeLayerVisual(out, all);
            else DirtyShoeCodec.writeLayerFull(out, all);
            assertEquals(2 + 448 * (visual ? 6 : 10), bytes.size());
            in = new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()));
            assertLayer(all, visual ? DirtyShoeCodec.readLayerVisual(in) : DirtyShoeCodec.readLayerFull(in), visual);
            assertEquals(-1, in.read());
        }
        tiny.restorePixel(0, 0.000011f, 0, 0, 1);
        bytes.reset();
        DirtyShoeCodec.writeLayerVisual(out, tiny);
        assertTrue(DirtyShoeCodec.readLayerVisual(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()))).dirty(0));
        bytes.reset();
        DirtyShoeCodec.writeLayerFull(out, new SoilLayer());
        assertEquals(2, bytes.size());
    }

    // 玩家与本地档案恢复不能覆盖当前贴图原色
    @Test
    void playerAndLocalPersistenceRoundTripsAndApplyNeverOverwritesTextureOriginals() throws Exception {
        PlayerPersistenceData p = player();
        PlayerPersistenceData captured;
        SoilState state = new SoilState(1);
        Climate c = new Climate();
        ClientServerPersistenceData data;
        ClientServerPersistenceData copy;

        assertPlayer(p, DirtyShoeCodec.decodePlayerData(DirtyShoeCodec.encodePlayerData(p)));
        for (boolean withArmor : new boolean[]{false, true}) {
            data = new ClientServerPersistenceData(
                p,
                withArmor ? new EquippedArmorSnapshot("boots签名", full(3)) : null,
                withArmor ? new EquippedArmorSnapshot("legs", full(4)) : null
            );
            copy = DirtyShoeCodec.decodeClientServerData(DirtyShoeCodec.encodeClientServerData(data));
            assertPlayer(p, copy.player());
            assertArmorSnapshot(data.boots(), copy.boots());
            assertArmorSnapshot(data.leggings(), copy.leggings());
        }
        Arrays.fill(state.inner.original, 0xffabcdef);
        p.applyTo(state, c);
        assertEquals(0xffabcdef, state.inner.original[0]);
        assertEquals(0, state.outer.original[0]);
        assertPlayer(p, PlayerPersistenceData.capture(state, c));
        captured = PlayerPersistenceData.capture(state, c);
        state.inner.clear();
        assertFalse(captured.inner().isEmpty());
    }

    // 逐项核验协议操作码、可选护甲与消息字段
    @Test
    void everyProtocolMessageRoundTripsWithFieldsAndOptionalArmor() throws Exception {
        UUID id = UUID.randomUUID();
        PlayerPersistenceData p = player();
        SoilLayer boots = full(3);
        SoilLayer legs = full(4);
        Map<String, SoilLayer> armor = new LinkedHashMap<>();
        List<Message> messages;
        byte[] encoded;
        Message actual;
        SyncSelf noArmor;
        RemoteVisual noVisualArmor;

        armor.put("boots", boots);
        armor.put("legs", legs);
        messages = List.of(
            new ServerHello(123, true, false),
            new ClientHello(456),
            new RestoreSelf(p, armor, false, true),
            new SyncSelf(p, "boots", boots, "legs", legs),
            new ArmorData("盔甲", boots),
            new RemoteVisual(id, false, p.inner(), p.outer(), "boots", boots, "legs", legs),
            new RemoteClear(id),
            new CommandAction(Action.EFFECT_WET, 0.123, 255, true),
            new CommandResult(false, Action.SET_CONCENTRATION, 0.987, 42, true, "§c权限不足")
        );
        for (int i = 0; i < messages.size(); i++) {
            encoded = DirtyShoeProtocol.encode(messages.get(i));
            assertEquals(i + 1, encoded[0]);
            actual = DirtyShoeProtocol.decode(encoded);
            assertEquals(messages.get(i).getClass(), actual.getClass());
            assertArrayEquals(encoded, DirtyShoeProtocol.encode(actual));
            if (actual instanceof ServerHello h) {
                assertEquals(123, h.protocolVersion());
                assertTrue(h.multiplayer());
                assertFalse(h.canUseAdminCommands());
            } else if (actual instanceof ClientHello h) {
                assertEquals(456, h.protocolVersion());
            } else if (actual instanceof RestoreSelf r) {
                assertPlayer(p, r.playerData());
                assertEquals(2, r.armorById().size());
                assertLayer(boots, r.armorById().get("boots"), false);
                assertFalse(r.multiplayer());
                assertTrue(r.canUseAdminCommands());
                assertThrows(UnsupportedOperationException.class, () -> r.armorById().clear());
            } else if (actual instanceof SyncSelf s) {
                assertPlayer(p, s.playerData());
                assertEquals("boots", s.bootsId());
                assertEquals("legs", s.leggingsId());
                assertLayer(boots, s.boots(), false);
                assertLayer(legs, s.leggings(), false);
                assertTrue(encoded.length < 32768);
            } else if (actual instanceof ArmorData a) {
                assertEquals("盔甲", a.armorId());
                assertLayer(boots, a.soil(), false);
            } else if (actual instanceof RemoteVisual v) {
                assertEquals(id, v.playerUuid());
                assertFalse(v.armorCheck());
                assertLayer(p.inner(), v.innerVisual(), true);
                assertLayer(p.outer(), v.outerVisual(), true);
                assertEquals("boots", v.bootsId());
                assertEquals("legs", v.leggingsId());
                assertLayer(boots, v.bootsVisual(), true);
                assertLayer(legs, v.leggingsVisual(), true);
            } else if (actual instanceof RemoteClear c) {
                assertEquals(id, c.playerUuid());
            } else if (actual instanceof CommandAction a) {
                assertEquals(Action.EFFECT_WET, a.actionType());
                assertEquals(0.123, a.doubleValue());
                assertEquals(255, a.intValue());
                assertTrue(a.boolValue());
            } else if (actual instanceof CommandResult r) {
                assertFalse(r.success());
                assertEquals(Action.SET_CONCENTRATION, r.actionType());
                assertEquals(0.987, r.doubleValue());
                assertEquals(42, r.intValue());
                assertTrue(r.boolValue());
                assertEquals("§c权限不足", r.message());
            }
        }
        noArmor = (SyncSelf) DirtyShoeProtocol.decode(DirtyShoeProtocol.encode(new SyncSelf(p, null, null, null, null)));
        assertNull(noArmor.bootsId());
        assertNull(noArmor.boots());
        assertNull(noArmor.leggingsId());
        assertNull(noArmor.leggings());
        noVisualArmor = (RemoteVisual) DirtyShoeProtocol.decode(
            DirtyShoeProtocol.encode(new RemoteVisual(id, true, p.inner(), p.outer(), null, null, null, null))
        );
        assertTrue(noVisualArmor.armorCheck());
        assertNull(noVisualArmor.bootsVisual());
        assertNull(noVisualArmor.leggingsVisual());
        assertEquals("dirtyshoe:sync", DirtyShoeProtocol.Const.CHANNEL_ID);
        assertTrue(DirtyShoeProtocol.Const.CHANNEL_ID.length() <= 20);
    }

    // 压缩与不可压缩的完整上行包均须满足长度限制
    @Test
    void protocolCompressionAndIncompressibleFullC2SStayBelow32KB() throws Exception {
        SoilLayer all = new SoilLayer();
        PlayerPersistenceData p;
        byte[] compressed;
        byte[] random;
        byte[] hello;
        byte[] data = new byte[10000];

        for (int i = 0; i < 448; i++) all.restorePixel(i, 0.95f, 0.25f, 0x123456, 127);
        p = new PlayerPersistenceData(all, all, new Climate().snapshot(), true, 1, 0, 0, 0);
        compressed = DirtyShoeProtocol.encode(new SyncSelf(p, "b", all, "l", all));
        assertEquals(1, compressed[1]);
        assertTrue(compressed.length < 4096);
        assertTrue(DirtyShoeProtocol.decode(compressed) instanceof SyncSelf);
        random = DirtyShoeProtocol.encode(new SyncSelf(player(), "boots", full(7), "legs", full(8)));
        assertTrue(random.length < 20000, "actual C2S length=" + random.length);
        hello = DirtyShoeProtocol.encode(new ClientHello(1));
        assertEquals(0, hello[1]);
        Arrays.fill(data, (byte) 7);
        assertArrayEquals(data, DirtyShoeCodec.decompress(DirtyShoeCodec.compress(data)));
    }

    // 拒绝截断、膨胀、越界及文件类型错配的输入
    @Test
    void malformedAndOversizePacketsAndWrongFileTypesAreRejected() throws Exception {
        byte[] oversizedC2S = new byte[32768];
        byte[] invalidIndex = new byte[]{0, 1, 1, (byte) 192};
        byte[] framedBomb;
        ByteArrayOutputStream duplicate = new ByteArrayOutputStream();
        ByteArrayOutputStream bomb = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(duplicate);

        assertThrows(IOException.class, () -> DirtyShoeProtocol.decode(new byte[0]));
        assertThrows(IOException.class, () -> DirtyShoeProtocol.decode(new byte[]{99, 0}));
        assertThrows(IOException.class, () -> DirtyShoeProtocol.decode(new byte[]{2, 2}));
        assertThrows(IOException.class, () -> DirtyShoeProtocol.decode(new byte[]{2, 0, 0}));
        assertThrows(IOException.class, () -> DirtyShoeProtocol.decode(new byte[]{2, 0, 0, 0, 0, 1, 99}));
        oversizedC2S[0] = 4;
        assertThrows(IOException.class, () -> DirtyShoeProtocol.decode(oversizedC2S));
        assertThrows(IOException.class, () -> DirtyShoeCodec.readLayerFull(new DataInputStream(new ByteArrayInputStream(new byte[]{1, (byte) 193}))));
        assertThrows(IOException.class, () -> DirtyShoeCodec.readLayerFull(new DataInputStream(new ByteArrayInputStream(invalidIndex))));
        out.writeShort(2);
        for (int i = 0; i < 2; i++) {
            out.writeShort(0);
            out.writeShort(65535);
            out.writeShort(0);
            out.write(new byte[4]);
        }
        assertThrows(IOException.class, () -> DirtyShoeCodec.readLayerFull(new DataInputStream(new ByteArrayInputStream(duplicate.toByteArray()))));
        assertThrows(IOException.class, () -> DirtyShoeCodec.decodeArmorStore(DirtyShoeCodec.encodePlayerData(player())));
        assertThrows(IOException.class, () -> DirtyShoeCodec.decodePlayerData(DirtyShoeCodec.compress(new byte[16])));
        assertThrows(IOException.class, () -> DirtyShoeCodec.decompress(new byte[]{1, 2, 3}));
        assertThrows(IOException.class, () -> DirtyShoeCodec.compress(new byte[DirtyShoeCodec.Const.MAX_DECOMPRESSED_BYTES + 1]));
        try (var zip = new DeflaterOutputStream(bomb)) {
            zip.write(new byte[DirtyShoeCodec.Const.MAX_DECOMPRESSED_BYTES + 1]);
        }
        assertThrows(IOException.class, () -> DirtyShoeCodec.decompress(bomb.toByteArray()));
        framedBomb = new byte[bomb.size() + 2];
        framedBomb[0] = 4;
        framedBomb[1] = 1;
        System.arraycopy(bomb.toByteArray(), 0, framedBomb, 2, bomb.size());
        assertThrows(IOException.class, () -> DirtyShoeProtocol.decode(framedBomb));
    }

    // 地址规范化须稳定，原子替换不能残留临时文件
    @Test
    void atomicFilesNormalizeIpv6HashAndReplaceWithoutTempLeaks() throws Exception {
        Path file = temp.resolve("nested/data.dat");
        Path directory = temp.resolve("cannot-replace");

        assertEquals("example.org:25565", AtomicFiles.normalizeServerKey(" EXAMPLE.ORG/// "));
        assertEquals("example.org:25565", AtomicFiles.normalizeServerKey("example.org:25565"));
        assertEquals("example.org:1234", AtomicFiles.normalizeServerKey("Example.Org:1234/"));
        assertEquals("[2001:db8::1]:25565", AtomicFiles.normalizeServerKey(" [2001:DB8::1]/ "));
        assertEquals("[2001:db8::1]:1234", AtomicFiles.normalizeServerKey("[2001:db8::1]:1234/"));
        assertEquals("[2001:db8::1]:25565", AtomicFiles.normalizeServerKey("2001:db8::1"));
        assertEquals("example.org:25565", AtomicFiles.normalizeServerKey("Example.Org./93.184.216.34:25565"));
        assertEquals("example.org:1234", AtomicFiles.normalizeServerKey("example.org/[2001:db8::1]:1234"));
        assertEquals("example.org:25565", AtomicFiles.normalizeServerKey("example.org/<unresolved>:25565"));
        assertEquals("127.0.0.1:25565", AtomicFiles.normalizeServerKey("/127.0.0.1:25565"));
        assertEquals("[2001:db8::1]:25565", AtomicFiles.normalizeServerKey("/[2001:DB8::1]:25565"));
        assertEquals("[2001:db8::1]:1234", AtomicFiles.normalizeServerKey(
            AtomicFiles.formatSocketAddress(InetSocketAddress.createUnresolved("2001:DB8::1", 1234))));
        assertEquals("example.org:25565", AtomicFiles.normalizeServerKey(
            AtomicFiles.formatSocketAddress(InetSocketAddress.createUnresolved("EXAMPLE.ORG", 25565))));
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", AtomicFiles.sha256Hex("abc"));
        assertNull(AtomicFiles.readIfExists(file));
        AtomicFiles.writeAtomic(file, new byte[]{1, 2});
        AtomicFiles.writeAtomicAsync(file, new byte[]{3}).join();
        assertArrayEquals(new byte[]{3}, AtomicFiles.readIfExistsAsync(file).join());
        try (var paths = Files.list(file.getParent())) {
            assertEquals(1, paths.count());
        }
        Files.createDirectories(directory);
        Files.write(directory.resolve("keep"), new byte[]{1});
        assertThrows(IOException.class, () -> AtomicFiles.writeAtomic(directory, new byte[]{9}));
        try (var paths = Files.list(temp)) {
            assertFalse(paths.anyMatch(p -> p.getFileName().toString().endsWith(".tmp")));
        }
    }

    // 验证跨世界隔离、异步落盘与配置重载
    @Test
    void worldIsolationArmorRestartAsyncAndConfigSaveWork() {
        UUID id = UUID.randomUUID();
        WorldDirtyStorage a = new WorldDirtyStorage(temp.resolve("A"), WorldDirtyStorage::warn);
        WorldDirtyStorage b = new WorldDirtyStorage(temp.resolve("B"), WorldDirtyStorage::warn);
        WorldDirtyStorage restarted;
        Map<String, SoilLayer> armor = new LinkedHashMap<>();
        DirtyShoeConfig config;
        DirtyShoeConfig reloadedConfig;

        assertTrue(a.savePlayerAsync(id, player()).join());
        assertPlayer(player(), a.loadPlayer(id));
        assertTrue(b.loadPlayer(id).inner().isEmpty());
        armor.put("dirty", full(4));
        armor.put("clean", new SoilLayer());
        assertTrue(a.saveArmorAsync(armor).join());
        assertTrue(b.loadArmor().isEmpty());
        restarted = new WorldDirtyStorage(temp.resolve("A"), WorldDirtyStorage::warn);
        assertEquals(Set.of("dirty"), restarted.loadArmor().keySet());
        assertLayer(armor.get("dirty"), restarted.loadArmor().get("dirty"), false);
        armor.get("dirty").clear();
        assertTrue(restarted.saveArmor(armor));
        assertTrue(a.loadArmor().isEmpty());
        assertEquals(temp.resolve("A/dirtyshoe/players/" + id + ".dat"), a.playerPath(id));

        config = DirtyShoeConfig.load(temp.resolve("cfg"), WorldDirtyStorage::warn);
        assertTrue(config.armorCheck);
        assertTrue(config.saveArmorCheckAsync(temp.resolve("cfg"), false, WorldDirtyStorage::warn).join());
        reloadedConfig = DirtyShoeConfig.load(temp.resolve("cfg"), WorldDirtyStorage::warn);
        assertFalse(reloadedConfig.armorCheck);
    }

    // 损坏或不可写的存档应记录警告并安全降级
    @Test
    void corruptedAndUnwritableStorageIsSafeAndLogged() throws Exception {
        List<String> warnings = new ArrayList<>();
        WorldDirtyStorage storage = new WorldDirtyStorage(temp, (m, e) -> warnings.add(m));
        WorldDirtyStorage bad;
        UUID id = UUID.randomUUID();
        Path badRoot = temp.resolve("not-directory");
        ClientLocalStorage client;
        ClientLocalStorage valid;

        AtomicFiles.writeAtomic(storage.playerPath(id), new byte[]{1});
        AtomicFiles.writeAtomic(storage.armorPath(), new byte[]{2});
        assertTrue(storage.loadPlayer(id).inner().isEmpty());
        assertTrue(storage.loadArmor().isEmpty());
        assertEquals(2, warnings.size());
        Files.write(badRoot, new byte[]{1});
        bad = new WorldDirtyStorage(badRoot, (m, e) -> warnings.add(m));
        assertFalse(bad.savePlayer(id, player()));
        assertFalse(bad.saveArmor(Map.of("b", dirty())));
        client = new ClientLocalStorage(badRoot, (m, e) -> warnings.add(m));
        assertFalse(client.save("server", id, new ClientServerPersistenceData(player(), null, null)));
        valid = new ClientLocalStorage(temp, (m, e) -> warnings.add(m));
        AtomicFiles.writeAtomic(valid.path("server", id), new byte[]{3});
        assertNull(valid.load("server", id));
        assertTrue(warnings.size() >= 6);
    }

    // 单边存档按服务器隔离，仅恢复签名匹配的穿戴物
    @Test
    void clientLocalServersAreIsolatedAndOnlyMatchingEquippedSignaturesRestore() {
        UUID id = UUID.randomUUID();
        ClientLocalStorage storage = new ClientLocalStorage(temp, WorldDirtyStorage::warn);
        PluginArmorMemory m = memoryWithDirtyBoots();
        EquippedArmorSnapshot[] snapshots;
        ClientServerPersistenceData saved;

        memoryTick(m, false,
            slot("feet", SlotKind.EQUIPPED_FEET, "boots"),
            slot("legs", SlotKind.EQUIPPED_LEGS, "legs"),
            slot("inv", SlotKind.PLAYER_INVENTORY, "spare"));
        m.equippedLeggings().soil.hit(1, 0xabcdef, false);
        m.pieceForSlot("inv").soil.hit(2, 0, true);
        snapshots = m.exportEquipped();
        assertTrue(storage.saveAsync(" EXAMPLE.ORG/ ", id, new ClientServerPersistenceData(player(), snapshots[0], snapshots[1])).join());
        saved = new ClientLocalStorage(temp, WorldDirtyStorage::warn).load("example.org:25565", id);
        assertNotNull(saved);
        assertPlayer(player(), saved.player());
        assertNull(storage.load("other.org", id));
        assertNull(storage.load("example.org:25566", id));
        assertNull(storage.load("example.org", UUID.randomUUID()));
        m.clearAll();
        memoryTick(m, false,
            slot("feet", SlotKind.EQUIPPED_FEET, "boots"),
            slot("legs", SlotKind.EQUIPPED_LEGS, "different"),
            slot("inv", SlotKind.PLAYER_INVENTORY, "spare"));
        m.restoreEquipped(saved.boots(), saved.leggings());
        assertFalse(m.equippedBoots().soil.isEmpty());
        assertTrue(m.equippedLeggings().soil.isEmpty());
        assertTrue(m.pieceForSlot("inv").soil.isEmpty());
        m.equippedBoots().soil.clear();
        assertFalse(saved.boots().soil().isEmpty());
        m.restoreEquipped(null, null);
        assertTrue(m.equippedBoots().soil.isEmpty());
    }

    // 背包、光标与打开的容器之间移动不能复制脏污
    @Test
    void pluginInventoryCursorAndOpenContainerMovesPreserveOnePiece() {
        PluginArmorMemory m = memoryWithDirtyBoots();
        PluginArmorMemory.Piece piece = m.equippedBoots();

        memoryTick(m, false, slot("inv", SlotKind.PLAYER_INVENTORY, "boots"));
        assertSame(piece, m.pieceForSlot("inv"));
        assertNull(m.equippedBoots());
        memoryTick(m, false, slot("cursor", SlotKind.CURSOR, "boots"));
        assertSame(piece, m.pieceForSlot("cursor"));
        memoryTick(m, true, slot("box", SlotKind.EXTERNAL_CONTAINER, "boots"));
        assertSame(piece, m.pieceForSlot("box"));
        memoryTick(m, true, slot("feet", SlotKind.EQUIPPED_FEET, "boots"));
        assertSame(piece, m.equippedBoots());
        assertFalse(piece.soil.isEmpty());
        memoryTick(m, false, slot("feet", SlotKind.EQUIPPED_FEET, "boots"));
        assertSame(piece, m.equippedBoots());
    }

    // 关闭或切换容器只使留在其中的装备失效
    @Test
    @Timeout(10)
    void pluginClosingOrReplacingContainerInvalidatesOnlyArmorLeftInside() {
        PluginArmorMemory m;

        for (boolean explicit : new boolean[]{false, true}) {
            m = memoryWithDirtyBoots();
            memoryTick(m, true, slot("box", SlotKind.EXTERNAL_CONTAINER, "boots"));
            if (explicit) m.onContainerClosed();
            else memoryTick(m, false);
            memoryTick(m, true, slot("box", SlotKind.EXTERNAL_CONTAINER, "boots"));
            assertTrue(m.pieceForSlot("box").soil.isEmpty());
            memoryTick(m, true, slot("cursor", SlotKind.CURSOR, "boots"));
            memoryTick(m, true, slot("feet", SlotKind.EQUIPPED_FEET, "boots"));
            memoryTick(m, false, slot("feet", SlotKind.EQUIPPED_FEET, "boots"));
            assertNotNull(m.equippedBoots());
            assertTrue(m.equippedBoots().soil.isEmpty());
            assertNull(m.pieceForSlot("box"));
        }
        m = memoryWithDirtyBoots();
        memoryTick(m, true, slot("box", SlotKind.EXTERNAL_CONTAINER, "boots"));
        m.tick(
            List.of(slot("box", SlotKind.EXTERNAL_CONTAINER, "boots")), true, 2,
            List.of(), List.of(), 0, 0, 0, (cx, cz) -> Const.LOADED.contains(PluginArmorMemory.chunkKey(cx, cz))
        );
        assertTrue(m.pieceForSlot("box").soil.isEmpty());
    }

    // 自行丢弃后拾回应保留污渍并容忍实体延迟出现
    @Test
    void pluginOwnDropPickupAndDelayedEntitySpawnPreserve() {
        PluginArmorMemory m;
        PluginArmorMemory.Piece p;

        for (boolean delayed : new boolean[]{false, true}) {
            m = memoryWithDirtyBoots();
            p = m.equippedBoots();
            if (delayed) memoryTick(m, false);
            dropTick(m, true, false, 0, Const.LOADED, List.of());
            dropTick(m, false, true, 0, Const.LOADED, List.of());
            assertSame(p, m.equippedBoots());
            assertFalse(p.soil.isEmpty());
        }
    }

    // 他人拾取、区块卸载、离开范围或超时均应终止追踪
    @Test
    void pluginOtherPlayerPickupUnloadedChunkRangeAndExpiryInvalidateImmediately() {
        PluginArmorMemory m;

        for (int path = 0; path < 5; path++) {
            m = memoryWithDirtyBoots();
            dropTick(m, true, false, 0, Const.LOADED, List.of());
            if (path == 0) dropTick(m, false, true, 0, Const.LOADED, List.of(new PluginArmorMemory.OtherPlayerPos(1, 0, 0)));
            if (path == 1) dropTick(m, false, true, 0, Set.of(), List.of());
            if (path == 2) dropTick(m, false, true, 100, Const.LOADED, List.of());
            if (path == 3) dropTick(m, false, true, 10, Const.LOADED, List.of());
            if (path == 4) {
                for (int i = 0; i < 6000; i++) dropTick(m, true, false, 0, Const.LOADED, List.of());
                dropTick(m, false, true, 0, Const.LOADED, List.of());
            }
            assertNotNull(m.equippedBoots());
            assertTrue(m.equippedBoots().soil.isEmpty(), "invalidation path " + path);
        }
    }

    // 跨维度仅保留穿戴物，清空背包及掉落追踪历史
    @Test
    void pluginDimensionChangeKeepsEquippedButClearsAllInventoryContainerDropAndHistory() {
        PluginArmorMemory m = memoryWithDirtyBoots();
        PluginArmorMemory.Piece boots;
        PluginArmorMemory.Piece legs;

        memoryTick(m, true,
            slot("feet", SlotKind.EQUIPPED_FEET, "boots"),
            slot("legs", SlotKind.EQUIPPED_LEGS, "legs"),
            slot("inv", SlotKind.PLAYER_INVENTORY, "spare"),
            slot("box", SlotKind.EXTERNAL_CONTAINER, "boxarmor"));
        m.equippedLeggings().soil.hit(0, 0, false);
        m.pieceForSlot("inv").soil.hit(0, 0, false);
        m.pieceForSlot("box").soil.hit(0, 0, false);
        boots = m.equippedBoots();
        legs = m.equippedLeggings();
        m.onDimensionChanged();
        assertSame(boots, m.equippedBoots());
        assertSame(legs, m.equippedLeggings());
        assertNull(m.pieceForSlot("inv"));
        assertNull(m.pieceForSlot("box"));
        memoryTick(m, false,
            slot("feet", SlotKind.EQUIPPED_FEET, "boots"),
            slot("legs", SlotKind.EQUIPPED_LEGS, "legs"),
            slot("inv", SlotKind.PLAYER_INVENTORY, "spare"));
        assertTrue(m.pieceForSlot("inv").soil.isEmpty());
        assertFalse(m.equippedBoots().soil.isEmpty());
        assertFalse(m.equippedLeggings().soil.isEmpty());
        m = memoryWithDirtyBoots();
        dropTick(m, true, false, 0, Const.LOADED, List.of());
        m.onDimensionChanged();
        dropTick(m, false, true, 0, Const.LOADED, List.of());
        assertTrue(m.equippedBoots().soil.isEmpty());
        m = memoryWithDirtyBoots();
        memoryTick(m, false);
        m.onDimensionChanged();
        dropTick(m, true, false, 0, Const.LOADED, List.of());
        dropTick(m, false, true, 0, Const.LOADED, List.of());
        assertTrue(m.equippedBoots().soil.isEmpty());
    }

    // 相同签名不能复制污渍，导出快照不得共享可变图层
    @Test
    void pluginIdenticalSignaturesNeverDuplicateSoilAndExportIsDetached() {
        PluginArmorMemory m = memoryWithDirtyBoots();
        EquippedArmorSnapshot[] exported;

        memoryTick(m, false,
            slot("feet", SlotKind.EQUIPPED_FEET, "boots"),
            slot("inv", SlotKind.PLAYER_INVENTORY, "boots"));
        assertNotSame(m.equippedBoots(), m.pieceForSlot("inv"));
        assertTrue(m.pieceForSlot("inv").soil.isEmpty());
        exported = m.exportEquipped();
        m.clearAll();
        assertNull(m.equippedBoots());
        assertFalse(exported[0].soil().isEmpty());
        assertNull(exported[1]);
    }

    // 附近相同掉落物不得抢占背包中移动的护甲
    @Test
    void pluginNearbyIdenticalWorldDropCannotStealSoilDuringInventoryMove() {
        PluginArmorMemory m = memoryWithDirtyBoots();
        PluginArmorMemory.Piece original = m.equippedBoots();

        m.tick(List.of(slot("feet", SlotKind.EQUIPPED_FEET, "boots")), false, 0, List.of(drop()),
            List.of(), 0, 0, 0, (cx, cz) -> Const.LOADED.contains(PluginArmorMemory.chunkKey(cx, cz)));
        m.tick(List.of(slot("inv", SlotKind.PLAYER_INVENTORY, "boots")), false, 0, List.of(drop()),
            List.of(), 0, 0, 0, (cx, cz) -> Const.LOADED.contains(PluginArmorMemory.chunkKey(cx, cz)));
        assertSame(original, m.pieceForSlot("inv"));
        assertFalse(m.pieceForSlot("inv").soil.isEmpty());
    }

    // 拾取包晚于实体移除时仍须保守匹配
    @Test
    void pluginPickupInventoryPacketMayArriveAfterEntityRemovalButRemainsConservative() {
        PluginArmorMemory m;
        PluginArmorMemory.Piece original;

        for (boolean otherAppears : new boolean[]{false, true}) {
            m = memoryWithDirtyBoots();
            original = m.equippedBoots();
            dropTick(m, true, false, 0, Const.LOADED, List.of());
            dropTick(m, false, false, 0, Const.LOADED, List.of());
            dropTick(m, false, true, 0, Const.LOADED,
                otherAppears ? List.of(new PluginArmorMemory.OtherPlayerPos(1, 0, 0)) : List.of());
            if (otherAppears) assertTrue(m.equippedBoots().soil.isEmpty());
            else assertSame(original, m.equippedBoots());
        }
    }

    // 限制压缩边界、稀疏映射大小与编码预算
    @Test
    void compressionBoundaryAndSparseMapHeapAndEncoderLimitsAreBounded() throws Exception {
        byte[] raw = new byte[DirtyShoeCodec.Const.MAX_DECOMPRESSED_BYTES];
        byte[] unsupportedVersion;
        byte[] truncated;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        Map<String, SoilLayer> armor = new HashMap<>();
        SoilLayer soil = full(1);

        new Random(42).nextBytes(raw);
        assertArrayEquals(raw, DirtyShoeCodec.decompress(DirtyShoeCodec.compress(raw)));
        out.writeInt(DirtyShoeCodec.Const.MAX_ARMOR_ENTRIES + 1);
        assertThrows(IOException.class, () -> DirtyShoeCodec.readArmorStore(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()))));
        bytes.reset();
        out.writeInt(2);
        DirtyShoeCodec.writeString(out, "duplicate");
        DirtyShoeCodec.writeLayerFull(out, new SoilLayer());
        DirtyShoeCodec.writeString(out, "duplicate");
        DirtyShoeCodec.writeLayerFull(out, dirty());
        assertThrows(IOException.class, () -> DirtyShoeCodec.readArmorStore(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()))));
        for (int i = 0; i < 500; i++) armor.put("armor-" + i, soil);
        assertThrows(IOException.class, () -> DirtyShoeCodec.encodeArmorStore(armor));
        assertThrows(IOException.class, () -> DirtyShoeProtocol.encode(new RestoreSelf(player(), armor, true, false)));
        unsupportedVersion = DirtyShoeCodec.decompress(DirtyShoeCodec.encodePlayerData(player()));
        unsupportedVersion[4] = 2;
        assertThrows(IOException.class, () -> DirtyShoeCodec.decodePlayerData(DirtyShoeCodec.compress(unsupportedVersion)));
        truncated = DirtyShoeCodec.compress(raw);
        assertThrows(IOException.class, () -> DirtyShoeCodec.decompress(Arrays.copyOf(truncated, truncated.length - 8)));
    }

    // 握手超时只断开未安装模组的真实玩家
    @Test
    void serverMissingModTimesOutAtExactly100TicksAndFakePlayersAreNeverKicked() {
        FakeBridge b = new FakeBridge();
        DirtyShoeServerCore c = core(b);
        UUID real = b.add();
        UUID fake = b.add();
        UUID becomesFake;

        b.fake.add(fake);
        c.onPlayerJoin(real);
        c.onPlayerJoin(fake);
        assertNotNull(b.last(real, ServerHello.class));
        assertNull(b.last(fake, ServerHello.class));
        for (int i = 0; i < 99; i++) c.tick();
        assertFalse(b.disconnected.containsKey(real));
        c.tick();
        assertEquals(DirtyShoeServerCore.Const.REQUIRED_MOD_REASON, b.disconnected.get(real));
        assertFalse(b.disconnected.containsKey(fake));
        for (int i = 0; i < 150; i++) c.tick();
        assertEquals(1, b.disconnected.size());
        becomesFake = b.add();
        c.onPlayerJoin(becomesFake);
        b.fake.add(becomesFake);
        for (int i = 0; i < 100; i++) c.tick();
        assertFalse(b.disconnected.containsKey(becomesFake));
    }

    // 拒绝协议不匹配、未认证及方向错误的消息
    @Test
    void serverRejectsProtocolMismatchAndUnauthenticatedOrWrongDirectionMessages() throws Exception {
        FakeBridge b = new FakeBridge();
        DirtyShoeServerCore c = core(b);
        UUID id = b.add();
        UUID good;

        c.onPlayerJoin(id);
        c.onMessage(id, new CommandAction(Action.ARMOR_CHECK, 0, 0, false));
        assertNull(b.last(id, CommandResult.class));
        upload(c, id, player(), "spoof", dirty(), null, null);
        assertNull(c.playerData(id));
        assertNull(c.armorData("spoof"));
        c.onPayload(id, new byte[]{99, 0});
        assertFalse(b.warnings.isEmpty());
        c.onPayload(id, DirtyShoeProtocol.encode(new ClientHello(2)));
        assertTrue(b.disconnected.containsKey(id));
        assertFalse(c.isAuthenticated(id));
        good = b.add();
        handshake(c, good);
        c.onMessage(good, new RemoteClear(good));
        assertTrue(c.isAuthenticated(good));
    }

    // 使用 1.0 和 1.0.1 实际编码的相同帧，验证旧端与 1.0.2 同服同步
    @Test
    void legacyFramesAndCurrentClientShareOneServer() throws Exception {
        byte[] hello = HexFormat.of().parseHex(Const.LEGACY_HELLO);
        FakeBridge bridge = new FakeBridge();
        UUID legacy = bridge.add();
        UUID current = bridge.add();
        DirtyShoeServerCore core = core(bridge);
        RemoteVisual visual;

        assertArrayEquals(hello, DirtyShoeProtocol.encode(new ClientHello(DirtyShoeProtocol.Const.PROTOCOL_VERSION)));
        handshake(core, current);
        core.onPlayerJoin(legacy);
        core.onPayload(legacy, hello);
        assertTrue(core.isAuthenticated(legacy));
        assertNotNull(bridge.last(legacy, RestoreSelf.class));
        bridge.equipped.put(legacy, new String[]{"boot", null});
        core.onPayload(legacy, HexFormat.of().parseHex(Const.LEGACY_SYNC));
        core.tick();
        visual = bridge.last(current, RemoteVisual.class);
        assertEquals(legacy, visual.playerUuid());
        assertEquals("boot", visual.bootsId());
        assertTrue(visual.innerVisual().dirty(7));
        assertTrue(visual.bootsVisual().dirty(13));
        upload(core, current, player(), null, null, null, null);
        core.tick();
        assertEquals(current, bridge.last(legacy, RemoteVisual.class).playerUuid());
        assertFalse(bridge.last(legacy, RemoteVisual.class).innerVisual().isEmpty());
        assertTrue(bridge.disconnected.isEmpty());
    }

    // 已采样的远端皮肤与装备仍须刷新污渍版本，重复包不能触发额外重绘
    @Test
    void sampledRemoteLayersAdvanceOnlyOnVisualChanges() {
        long skinVersion;
        long armorVersion;
        SoilLayer source = dirty();
        RemoteVisual visual = new RemoteVisual(UUID.randomUUID(), true, source, new SoilLayer(), "boot", source, null, null);
        RemotePlayerState remote = new RemotePlayerState(visual);

        remote.soil.inner.sampled = remote.soil.boots.sampled = true;
        remote.soil.inner.original[1] = 0;
        skinVersion = remote.soil.inner.version;
        armorVersion = remote.soil.boots.version;
        source.hit(0, 0xabcdef, false);
        source.hit(1, 0xabcdef, false);
        remote.update(visual);
        remote.update(visual);
        assertEquals(skinVersion + 1, remote.soil.inner.version);
        assertEquals(armorVersion + 1, remote.soil.boots.version);
        assertFalse(remote.soil.inner.exists(1));
        assertTrue(remote.soil.boots.dirty(1));
        source.clear();
        remote.update(visual);
        assertEquals(skinVersion + 2, remote.soil.inner.version);
        assertEquals(armorVersion + 2, remote.soil.boots.version);
        assertTrue(remote.soil.inner.isEmpty());
        assertTrue(remote.soil.boots.isEmpty());
    }

    // 远端换件时旧装备透明遮罩和污渍不能传给新标识，脱下后清除引用
    @Test
    void remoteEquipmentIdentityResetsSampledMask() {
        UUID id = UUID.randomUUID();
        SoilLayer clean = new SoilLayer();
        RemotePlayerState remote = new RemotePlayerState(new RemoteVisual(id, true, clean, clean, "old", dirty(), null, null));

        remote.soil.boots.sampled = true;
        remote.soil.boots.original[0] = 0;
        remote.update(new RemoteVisual(id, true, clean, clean, "new", clean, null, null));
        assertEquals("new", remote.bootsId);
        assertFalse(remote.soil.boots.sampled);
        assertEquals(SoilLayer.Const.DEFAULT_ORIGINAL_ARGB, remote.soil.boots.original[0]);
        assertTrue(remote.soil.boots.isEmpty());
        remote.update(new RemoteVisual(id, true, clean, clean, null, null, null, null));
        assertNull(remote.bootsId);
        assertNull(remote.soil.boots);
    }

    // 握手恢复穿戴数据并双向同步附近玩家的外观
    @Test
    void serverHandshakeRestoresPlayerEquippedArmorAndBothDirectionsOfNearbyVisuals() throws Exception {
        FakeBridge b = new FakeBridge();
        UUID a = b.add();
        UUID n = b.add();
        WorldDirtyStorage storage = new WorldDirtyStorage(temp, WorldDirtyStorage::warn);
        Map<String, SoilLayer> armor = new HashMap<>();
        DirtyShoeServerCore c;
        RestoreSelf restored;

        b.equipped.put(n, new String[]{"boots", "legs"});
        storage.savePlayer(n, player());
        armor.put("boots", full(3));
        armor.put("legs", full(4));
        armor.put("notEquipped", dirty());
        storage.saveArmor(armor);
        c = core(b);
        handshake(c, a);
        b.clear();
        handshake(c, n);
        restored = b.last(n, RestoreSelf.class);
        assertNotNull(restored);
        assertPlayer(player(), restored.playerData());
        assertEquals(2, restored.armorById().size());
        assertLayer(full(3), restored.armorById().get("boots"), false);
        assertTrue(restored.multiplayer());
        assertFalse(restored.canUseAdminCommands());
        assertEquals(n, b.last(a, RemoteVisual.class).playerUuid());
        assertEquals(a, b.last(n, RemoteVisual.class).playerUuid());
        b.clear();
        c.tick();
        assertNull(b.last(n, ArmorData.class));
        assertNull(b.last(a, RemoteVisual.class));
        upload(c, n, PlayerPersistenceData.empty(), "boots", dirty(), "legs", dirty());
        c.onMessage(n, new ClientHello(1));
        assertTrue(c.playerData(n).inner().isEmpty());
    }

    // 首包不能抢先清空继承的护甲，视觉在帧末发送
    @Test
    void serverArmorInheritanceProtectsAgainstEmptyUploadBeforeHydrationTickAndAfterRestart() throws Exception {
        FakeBridge b = new FakeBridge();
        DirtyShoeServerCore c = core(b);
        DirtyShoeServerCore restarted;
        UUID a = b.add();
        UUID n = b.add();
        RemoteVisual inherited;

        handshake(c, a);
        handshake(c, n);
        b.equipped.put(a, new String[]{"shared", null});
        upload(c, a, PlayerPersistenceData.empty(), "shared", full(8), null, null);
        assertLayer(full(8), c.armorData("shared"), false);
        b.equipped.put(a, new String[2]);
        c.tick();
        b.clear();
        b.equipped.put(n, new String[]{"shared", null});
        upload(c, n, PlayerPersistenceData.empty(), "shared", new SoilLayer(), null, null);
        assertLayer(full(8), c.armorData("shared"), false);
        assertNotNull(b.last(n, ArmorData.class));
        assertLayer(full(8), b.last(n, ArmorData.class).soil(), false);
        assertNull(b.last(a, RemoteVisual.class));
        c.tick();
        inherited = b.last(a, RemoteVisual.class);
        assertEquals(n, inherited.playerUuid());
        assertLayer(full(8), inherited.bootsVisual(), true);
        c.saveAll();
        restarted = core(b);
        assertLayer(full(8), restarted.armorData("shared"), false);
        handshake(restarted, n);
        assertLayer(full(8), b.last(n, RestoreSelf.class).armorById().get("shared"), false);
        upload(restarted, n, PlayerPersistenceData.empty(), "shared", new SoilLayer(), null, null);
        restarted.saveAll();
        assertNull(restarted.armorData("shared"));
        assertTrue(new WorldDirtyStorage(temp, WorldDirtyStorage::warn).loadArmor().isEmpty());
    }

    // 切换穿戴物无需等待客户端上传即可恢复并广播
    @Test
    void serverTickHydratesBothNewlyEquippedArmorIdsAndBroadcastsWithoutClientUpload() throws Exception {
        FakeBridge b = new FakeBridge();
        UUID a = b.add();
        UUID n = b.add();
        WorldDirtyStorage storage = new WorldDirtyStorage(temp, WorldDirtyStorage::warn);
        Map<String, SoilLayer> armor = new HashMap<>();
        DirtyShoeServerCore c;
        RemoteVisual v;

        armor.put("b", dirty());
        armor.put("l", full(4));
        storage.saveArmor(armor);
        c = core(b);
        handshake(c, a);
        handshake(c, n);
        b.clear();
        b.equipped.put(n, new String[]{"b", "l"});
        c.tick();
        assertEquals(2, b.count(n, ArmorData.class));
        v = b.last(a, RemoteVisual.class);
        assertEquals("b", v.bootsId());
        assertEquals("l", v.leggingsId());
        assertLayer(full(4), v.leggingsVisual(), true);
        b.clear();
        c.tick();
        assertEquals(0, b.count(n, ArmorData.class));
        assertNull(b.last(a, RemoteVisual.class));
        upload(c, a, PlayerPersistenceData.empty(), "l", new SoilLayer(), null, null);
        assertLayer(full(4), c.armorData("l"), false);
    }

    // 死亡期间拒绝迟到同步，仅由真实重生事件恢复可见性
    @Test
    void serverVisualTrackingDistanceDimensionDeathAndLogoutClearCaches() throws Exception {
        FakeBridge b = new FakeBridge();
        DirtyShoeServerCore c = core(b);
        UUID a = b.add();
        UUID n = b.add();

        handshake(c, a);
        handshake(c, n);
        b.clear();
        b.positions.put(n, new double[]{96, 64, 0});
        c.tick();
        assertNull(b.last(a, RemoteClear.class));
        b.positions.put(n, new double[]{96.01, 64, 0});
        c.tick();
        assertEquals(n, b.last(a, RemoteClear.class).playerUuid());
        b.clear();
        b.positions.put(n, new double[]{96, 64, 0});
        c.tick();
        assertEquals(n, b.last(a, RemoteVisual.class).playerUuid());
        b.clear();
        b.dimensions.put(n, "nether");
        c.onDimensionChanged(n);
        assertEquals(n, b.last(a, RemoteClear.class).playerUuid());
        assertEquals(a, b.last(n, RemoteClear.class).playerUuid());
        b.dimensions.put(n, "overworld");
        c.tick();
        b.equipped.put(n, new String[]{"persist", null});
        upload(c, n, player(), "persist", dirty(), null, null);
        b.clear();
        c.onPlayerDeath(n);
        assertEquals(n, b.last(a, RemoteClear.class).playerUuid());
        assertTrue(c.playerData(n).inner().isEmpty());
        assertTrue(c.playerData(n).outer().isEmpty());
        assertEquals(new Climate().snapshot(), c.playerData(n).climate());
        assertTrue(c.playerData(n).armorCheck());
        assertEquals(0, c.playerData(n).contacts());
        assertEquals(0, c.playerData(n).dustBudget());
        assertEquals(0, c.playerData(n).stain0());
        assertEquals(0, c.playerData(n).stain1());
        assertFalse(c.armorData("persist").isEmpty());
        b.clear();
        c.tick();
        assertNull(b.last(a, RemoteVisual.class));
        upload(c, n, player(), "persist", new SoilLayer(), null, null);
        c.onFinalPlayerSync(n, DirtyShoeProtocol.encode(new SyncSelf(player(), "persist", new SoilLayer(), null, null)));
        c.tick();
        assertTrue(c.playerData(n).inner().isEmpty());
        assertFalse(c.armorData("persist").isEmpty());
        assertNull(b.last(a, RemoteVisual.class));
        c.onPlayerRespawn(n);
        assertNotNull(b.last(a, RemoteVisual.class));
        b.clear();
        b.online.remove(n);
        c.onPlayerLeave(n);
        assertEquals(n, b.last(a, RemoteClear.class).playerUuid());
        assertFalse(c.isAuthenticated(n));
        assertFalse(new WorldDirtyStorage(temp, WorldDirtyStorage::warn).loadArmor().get("persist").isEmpty());
    }

    // 多人管理操作须授权，单人模式保留管理能力
    @Test
    void serverMultiplayerDeniesAdminAndArmorCheckWithoutPermissionButHonorsNodesAndSingleplayer() throws Exception {
        FakeBridge b = new FakeBridge();
        DirtyShoeServerCore c = core(b);
        UUID normal = b.add();
        UUID op = b.add();
        UUID single;
        CommandAction command;
        CommandResult result;
        Map<DirtyPermission, Boolean> nodeMap;

        b.ops.add(op);
        handshake(c, normal);
        handshake(c, op);
        assertTrue(b.last(op, RestoreSelf.class).canUseAdminCommands());
        for (byte action = Action.SET_COVERAGE; action <= Action.ARMOR_CHECK; action++) {
            command = new CommandAction(action, 0.75, 3, false);
            c.onPayload(normal, DirtyShoeProtocol.encode(command));
            result = b.last(normal, CommandResult.class);
            assertFalse(result.success());
            assertEquals(DirtyShoeServerCore.Const.DENIED, result.message());
            assertTrue(c.playerData(normal).armorCheck());
            c.onMessage(op, command);
            assertTrue(b.last(op, CommandResult.class).success());
        }
        assertFalse(c.playerData(op).armorCheck());
        c.saveAll();
        assertFalse(new WorldDirtyStorage(temp, WorldDirtyStorage::warn).loadPlayer(op).armorCheck());

        // 管理员也必须通过指令参数校验
        c.onMessage(op, new CommandAction(Action.SET_COVERAGE, 2.5, 0, false));
        assertFalse(b.last(op, CommandResult.class).success());
        assertEquals(DirtyShoeServerCore.Const.INVALID_ARGUMENTS, b.last(op, CommandResult.class).message());

        c.onMessage(normal, new CommandAction(Action.HELP, 0, 0, false));
        assertTrue(b.last(normal, CommandResult.class).success());
        c.onMessage(normal, new CommandAction(Action.CURRENT, 0, 0, false));
        assertTrue(b.last(normal, CommandResult.class).success());
        nodeMap = new EnumMap<>(DirtyPermission.class);
        nodeMap.put(DirtyPermission.HELP, false);
        nodeMap.put(DirtyPermission.ARMOR_CHECK, true);
        nodeMap.put(DirtyPermission.SET, true);
        b.perms.put(normal, nodeMap);
        c.onMessage(normal, new CommandAction(Action.HELP, 0, 0, false));
        assertFalse(b.last(normal, CommandResult.class).success());
        c.onMessage(op, new CommandAction(Action.HELP, 0, 0, false));
        assertTrue(b.last(op, CommandResult.class).success());
        c.onMessage(normal, new CommandAction(Action.ARMOR_CHECK, 0, 0, false));
        assertTrue(b.last(normal, CommandResult.class).success());
        assertFalse(c.playerData(normal).armorCheck());
        c.onMessage(normal, new CommandAction(Action.SET_COVERAGE, 0.5, 0, false));
        assertTrue(b.last(normal, CommandResult.class).success());
        c.onMessage(normal, new CommandAction(Action.EFFECT_WET, 30, 1, false));
        assertFalse(b.last(normal, CommandResult.class).success());
        b.multiplayer = false;
        for (byte action = Action.SET_COVERAGE; action <= Action.CURRENT; action++) {
            c.onMessage(normal, new CommandAction(action, 0.75, 3, true));
            assertTrue(b.last(normal, CommandResult.class).success());
        }
        single = b.add();
        handshake(c, single);
        assertFalse(b.last(single, ServerHello.class).multiplayer());
        assertTrue(b.last(single, ServerHello.class).canUseAdminCommands());
        c.onMessage(normal, new CommandAction((byte) 99, 0, 0, false));
        assertFalse(b.last(normal, CommandResult.class).success());
    }

    // 验证外部权限桥及左腿护甲纹理镜像
    @Test
    void permissionBridgeResolvesBukkitAndArmorUMirrorsLeftLeg() {
        Map<String, Boolean> bukkitPerms = new HashMap<>();
        Object mockPlayer = new Object() {
            // 提供反射查询的模拟外部玩家
            @SuppressWarnings("unused")
            public Object getBukkitEntity() {
                return new Object() {
                    // 辨别权限节点是否显式设置
                    public boolean isPermissionSet(String n) {
                        return bukkitPerms.containsKey(n);
                    }

                    // 读取模拟外部权限的授权值
                    public boolean hasPermission(String n) {
                        return Boolean.TRUE.equals(bukkitPerms.get(n));
                    }
                };
            }
        };

        assertNull(PermissionBridge.queryExternal(UUID.randomUUID(), mockPlayer, DirtyPermission.HELP));
        bukkitPerms.put("dirtyshoe.set", true);
        assertEquals(Boolean.TRUE, PermissionBridge.queryExternal(UUID.randomUUID(), mockPlayer, DirtyPermission.SET));
        bukkitPerms.put("dirtyshoe.help", false);
        assertEquals(Boolean.FALSE, PermissionBridge.queryExternal(UUID.randomUUID(), mockPlayer, DirtyPermission.HELP));
        for (LegPixel p : LegPixel.ALL) {
            if (p.leg() == 0) {
                assertEquals(p.u(), p.armorU());
            } else {
                assertTrue(p.armorU() >= 0 && p.armorU() < 16);
                if (p.v() >= 4 && p.u() < 4) assertTrue(p.armorU() >= 8 && p.armorU() < 12);
                if (p.v() >= 4 && p.u() >= 8 && p.u() < 12) assertTrue(p.armorU() >= 0 && p.armorU() < 4);
            }
        }
    }

    // 按服务端授权后的状态验证自动保存、退出保存与强制保存
    @Test
    void serverAutosavesAt600TicksAndLogoutAndForceSavePersist() throws Exception {
        FakeBridge b = new FakeBridge();
        DirtyShoeServerCore c = core(b);
        DirtyShoeServerCore restarted;
        UUID id = b.add();
        WorldDirtyStorage storage = new WorldDirtyStorage(temp, WorldDirtyStorage::warn);

        handshake(c, id);
        b.equipped.put(id, new String[]{"b", "l"});
        upload(c, id, player(), "b", dirty(), "l", full(6));
        assertFalse(Files.exists(storage.playerPath(id)));
        for (int i = 0; i < 599; i++) c.tick();
        assertFalse(Files.exists(storage.playerPath(id)));
        c.tick();
        assertPlayer(acceptedPlayer(), storage.loadPlayer(id));
        assertEquals(2, storage.loadArmor().size());
        upload(c, id, PlayerPersistenceData.empty(), "b", dirty(), "l", full(6));
        c.onPlayerLogout(id);
        assertTrue(storage.loadPlayer(id).inner().isEmpty());
        restarted = core(b);
        handshake(restarted, id);
        assertTrue(b.last(id, RestoreSelf.class).playerData().inner().isEmpty());
        upload(restarted, id, player(), "b", dirty(), "l", full(6));
        restarted.saveAll();
        assertPlayer(acceptedPlayer(), storage.loadPlayer(id));
    }

    // 恢复包投递失败时禁止空层覆盖并重试视觉发送
    @Test
    void serverFailedHydrationSendCannotEnableEmptyOverwriteAndVisualSendsAreRetried() throws Exception {
        FakeBridge b = new FakeBridge();
        UUID a = b.add();
        UUID n = b.add();
        WorldDirtyStorage storage = new WorldDirtyStorage(temp, WorldDirtyStorage::warn);
        DirtyShoeServerCore c;

        storage.saveArmor(Map.of("b", full(3)));
        c = core(b);
        handshake(c, a);
        handshake(c, n);
        b.clear();
        b.failSends.add(n);
        b.equipped.put(n, new String[]{"b", null});
        c.tick();
        upload(c, n, PlayerPersistenceData.empty(), "b", new SoilLayer(), null, null);
        assertLayer(full(3), c.armorData("b"), false);
        assertNull(b.last(n, ArmorData.class));
        b.failSends.remove(n);
        c.tick();
        assertNotNull(b.last(n, ArmorData.class));
        assertLayer(full(3), c.armorData("b"), false);
        b.clear();
        b.failSends.add(a);
        upload(c, n, player(), "b", full(3), null, null);
        assertNull(b.last(a, RemoteVisual.class));
        b.failSends.remove(a);
        c.tick();
        assertNotNull(b.last(a, RemoteVisual.class));
        b.clear();
        b.failSends.add(a);
        b.positions.put(n, new double[]{200, 64, 0});
        c.tick();
        assertNull(b.last(a, RemoteClear.class));
        b.failSends.remove(a);
        c.tick();
        assertNotNull(b.last(a, RemoteClear.class));
    }

    // 验证写入失败后的重试以及缺失位置时的视觉清理
    @Test
    void serverFailedSaveIsRetriedAndAbsentPlayersOrPositionsAreSafe() throws Exception {
        FakeBridge b = new FakeBridge();
        Path blocked = temp.resolve("blocked");
        DirtyShoeServerCore c;
        UUID id = b.add();
        UUID other;

        Files.write(blocked, new byte[]{1});
        c = new DirtyShoeServerCore(b, new WorldDirtyStorage(blocked, b::logWarn));
        handshake(c, id);
        upload(c, id, player(), null, null, null, null);
        c.onPlayerLeave(id);
        assertFalse(b.warnings.isEmpty());
        Files.delete(blocked);
        Files.createDirectory(blocked);
        c.saveDirty();
        assertPlayer(acceptedPlayer(), new WorldDirtyStorage(blocked, WorldDirtyStorage::warn).loadPlayer(id));
        other = b.add();
        handshake(c, id);
        handshake(c, other);
        b.positions.remove(id);
        c.tick();
        assertNotNull(b.last(other, RemoteClear.class));
        b.online.remove(other);
        c.tick();
        assertFalse(c.isAuthenticated(other));
        c.onPlayerJoin(null);
        c.onPlayerDeath(UUID.randomUUID());
        c.onDimensionChanged(UUID.randomUUID());
    }

    // 验证装备跨玩家洗净、旧包重试和权威空层确认后的重新沾染
    @Test
    @Timeout(10)
    void transferredArmorRequiresCurrentEchoBeforeWriteback() throws Exception {
        FakeBridge bridge = new FakeBridge();
        UUID first = bridge.add();
        UUID second = bridge.add();
        DirtyShoeServerCore core = core(bridge);
        PlayerPersistenceData data = PlayerPersistenceData.empty();
        SoilLayer clean = new SoilLayer();

        handshake(core, first);
        handshake(core, second);
        bridge.equipped.put(first, new String[]{"shared", null});
        upload(core, first, data, "shared", dirty(), null, null);
        bridge.equipped.put(first, new String[2]);
        bridge.equipped.put(second, new String[]{"shared", null});
        core.tick();
        upload(core, second, data, "shared", bridge.last(second, ArmorData.class).soil(), null, null);
        upload(core, second, data, "shared", clean, null, null);
        assertNull(core.armorData("shared"));
        bridge.equipped.put(second, new String[2]);
        bridge.equipped.put(first, new String[]{"shared", null});
        core.tick();
        assertTrue(bridge.last(first, ArmorData.class).soil().isEmpty());
        upload(core, first, data, "shared", dirty(), null, null);
        assertNull(core.armorData("shared"));
        upload(core, first, data, "shared", clean, null, null);
        upload(core, first, data, "shared", dirty(), null, null);
        assertNotNull(core.armorData("shared"));
    }

    // 手动时长和护甲开关只接受已鉴权指令，气候变动不重复广播视觉
    @Test
    void serverOwnsEffectsAndCoalescesVisuals() throws Exception {
        FakeBridge bridge = new FakeBridge();
        UUID owner = bridge.add();
        UUID viewer = bridge.add();
        DirtyShoeServerCore core = core(bridge);

        handshake(core, owner);
        handshake(core, viewer);
        bridge.clear();
        upload(core, owner, player(), null, null, null, null);
        upload(core, owner, player(), null, null, null, null);
        assertPlayer(acceptedPlayer(), core.playerData(owner));
        assertNull(bridge.last(viewer, RemoteVisual.class));
        core.tick();
        assertEquals(1, bridge.count(viewer, RemoteVisual.class));
        bridge.ops.add(owner);
        core.onMessage(owner, new CommandAction(Action.EFFECT_WET, 1, 2, false));
        bridge.ops.remove(owner);
        core.tick();
        upload(core, owner, player(), null, null, null, null);
        assertEquals(0.95, core.playerData(owner).climate().wetManualRemaining(), 1e-9);
        for (int i = 0; i < 19; i++) core.tick();
        assertEquals(0, core.playerData(owner).climate().wetManualLevel());
        assertEquals(1, bridge.count(viewer, RemoteVisual.class));
    }

    // 旧字典迁移后空分片必须屏蔽旧记录，损坏文件不能被自动保存覆盖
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

    // 非法相位、负计数、上行方向错误以及压缩流尾部垃圾均须拒绝
    @Test
    @Timeout(10)
    void invalidScalarsAndCompressedTailsAreRejected() throws Exception {
        byte[] valid = DirtyShoeCodec.encodePlayerData(player());
        Climate.Snapshot invalid = new Climate.Snapshot(0, 0, 0, 0, Double.MAX_VALUE, 1,
            false, false, false, false, 0, 0, 0, 0, 0, 0, 0, 0);
        Climate climate = new Climate();
        PlayerPersistenceData bad = new PlayerPersistenceData(new SoilLayer(), new SoilLayer(), invalid, true, 0, 0, 0, 0);
        PlayerPersistenceData negative = new PlayerPersistenceData(new SoilLayer(), new SoilLayer(), climate.snapshot(), true, -1, 0, 0, 0);

        climate.restore(invalid);
        assertTrue(climate.snapshot().valid());
        assertThrows(IOException.class, () -> PlayerPersistenceData.copyAndValidate(bad));
        assertThrows(IOException.class, () -> DirtyShoeCodec.encodePlayerData(negative));
        assertThrows(IOException.class, () -> DirtyShoeCodec.decodePlayerData(Arrays.copyOf(valid, valid.length + 1)));
        assertThrows(IOException.class, () -> DirtyShoeCodec.decodePlayerData(Arrays.copyOf(valid, valid.length + 4096)));
        assertThrows(IOException.class, () -> DirtyShoeProtocol.decodeClient(DirtyShoeProtocol.encode(new RemoteClear(UUID.randomUUID()))));
    }

    // 旧客户端回传前已改变污渍时，以有序握手确认下发而不采纳冲突包
    @Test
    void legacyClientAcknowledgesHydrationWithHandshake() throws Exception {
        FakeBridge bridge = new FakeBridge();
        UUID owner = bridge.add();
        WorldDirtyStorage storage = new WorldDirtyStorage(temp, WorldDirtyStorage::warn);
        DirtyShoeServerCore core;
        PlayerPersistenceData data = PlayerPersistenceData.empty();

        assertTrue(storage.saveArmor(Map.of("legacy", dirty())));
        core = core(bridge);
        handshake(core, owner);
        bridge.clear();
        bridge.equipped.put(owner, new String[]{"legacy", null});
        core.tick();
        upload(core, owner, data, "legacy", new SoilLayer(), null, null);
        assertNotNull(bridge.last(owner, ServerHello.class));
        assertNotNull(core.armorData("legacy"));
        core.onMessage(owner, new ClientHello(DirtyShoeProtocol.Const.PROTOCOL_VERSION));
        upload(core, owner, data, "legacy", new SoilLayer(), null, null);
        assertNull(core.armorData("legacy"));
    }

    // 总量超过旧文件上限仍应完整保存，并且只改写发生变化的分片
    @Test
    void shardedStorageExceedsSingleFileLimit() throws Exception {
        long unchanged;
        WorldDirtyStorage storage = new WorldDirtyStorage(temp, WorldDirtyStorage::warn);
        SoilLayer layer = full(8);
        Map<String, SoilLayer> armor = new LinkedHashMap<>();
        List<Path> files;
        Path stable;

        for (int i = 0; i < 500; i++) armor.put("armor-" + i, layer);
        assertThrows(IOException.class, () -> DirtyShoeCodec.encodeArmorStore(armor));
        assertTrue(storage.saveArmor(armor));
        assertEquals(armor.keySet(), storage.loadArmor().keySet());
        try (var stream = Files.list(temp.resolve("dirtyshoe/armor"))) {
            files = stream.toList();
        }
        assertTrue(files.size() > 1);
        stable = files.get(0);
        if (DirtyShoeCodec.decodeArmorStore(Files.readAllBytes(stable)).containsKey("armor-0")) stable = files.get(1);
        unchanged = Files.getLastModifiedTime(stable).toMillis();
        storage.markArmorDirty("armor-0", null);
        assertTrue(storage.saveDirtyArmor());
        assertEquals(unchanged, Files.getLastModifiedTime(stable).toMillis());
        assertFalse(storage.loadArmor().containsKey("armor-0"));
    }
}
