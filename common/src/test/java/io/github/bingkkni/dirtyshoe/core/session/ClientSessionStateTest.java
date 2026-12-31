package io.github.bingkkni.dirtyshoe.core.session;

import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import io.github.bingkkni.dirtyshoe.core.storage.AtomicFiles;
import io.github.bingkkni.dirtyshoe.core.storage.ClientLocalStorage;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

// 在无游戏客户端环境下验证握手时序、单边进度和模式切换边界
final class ClientSessionStateTest {
    // 测试通告与本地记录地址
    private static final class Const {
        private static final DirtyShoeProtocol.ServerHello HELLO = new DirtyShoeProtocol.ServerHello(DirtyShoeProtocol.Const.PROTOCOL_VERSION); // 兼容协议
        private static final DirtyShoeProtocol.ServerHello LOWER = new DirtyShoeProtocol.ServerHello(DirtyShoeProtocol.Const.PROTOCOL_VERSION - 1); // 低版本服务端
        private static final DirtyShoeProtocol.ServerHello HIGHER = new DirtyShoeProtocol.ServerHello(DirtyShoeProtocol.Const.PROTOCOL_VERSION + 1); // 高版本服务端
        private static final String ADDRESS = "example.invalid"; // 本地缓存测试键

        private Const() {}
    }

    // 模拟通道注册延迟与主线程的缓存清理回调
    private static final class Session extends ClientSessionState {
        private final List<DirtyShoeProtocol.Message> sent = new ArrayList<>();
        private final List<Integer> warnings = new ArrayList<>();
        private final List<String> policyChanges = new ArrayList<>();
        private final PluginArmorMemory armor;
        private int resets;
        private int features;
        private boolean ready;
        private boolean failed;

        // 使用真实的单边存储和物理状态
        private Session(Path dir, SoilState soil, Climate climate, PluginArmorMemory armor) {
            super(new ClientLocalStorage(dir, (message, error) -> { throw new AssertionError(message, error); }), soil, climate, armor);
            this.armor = armor;
        }

        // 模拟通道是否已协商
        @Override
        protected boolean canSend() {
            return ready;
        }

        // 未协商不能尝试投递，已协商时也可能暂时投递失败
        @Override
        public boolean send(DirtyShoeProtocol.Message message) {
            assertTrue(ready);
            return !failed && sent.add(message);
        }

        // 记录接管次数并清空单边装备
        @Override
        protected void resetDisplay() {
            resets++;
            armor.clearAll();
        }

        // 记录每次提示所用的服务端协议号
        @Override
        protected void warnMismatch(int serverProtocol) {
            warnings.add(serverProtocol);
        }

        // 返回测试配置的可选客户端能力位
        @Override
        protected int declaredClientFeatures() {
            return features;
        }

        // 记录能力策略变更序列
        @Override
        protected void onFeaturePolicyChanged(int allowedFlags, int revision) {
            policyChanges.add(allowedFlags + ":" + revision);
        }
    }

    @TempDir
    Path temp;
    private final UUID playerId = UUID.randomUUID();
    private final SoilState soil = new SoilState(0L);
    private final Climate climate = new Climate();
    private final PluginArmorMemory armor = new PluginArmorMemory();

    // 独立生成旧版关闭护甲的本地存档，提前本地接管后不恢复禁用覆写
    @Test
    void localArmorResetBeforeLegacyLoadUsesCurrentConfiguration() throws IOException {
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        ClientLocalStorage storage = new ClientLocalStorage(temp, (message, failure) -> { throw new AssertionError(failure); });
        Session session = new Session(temp, soil, climate, armor);

        try (var out = new DataOutputStream(raw)) {
            out.writeInt(DirtyShoeCodec.Const.MAGIC);
            out.writeByte(DirtyShoeCodec.Const.FORMAT_VERSION);
            out.writeByte(DirtyShoeCodec.FileKind.CLIENT_SERVER);
            DirtyShoeCodec.writeLayerFull(out, new SoilLayer());
            DirtyShoeCodec.writeLayerFull(out, new SoilLayer());
            for (double value : new double[]{Climate.Const.INITIAL_WATER_AGE, 0, 0, 0, 0, 1}) out.writeDouble(value);
            out.writeInt(0);
            for (int index = 0; index < 4; index++) out.writeDouble(0);
            out.writeInt(0);
            out.writeDouble(0);
            out.writeInt(0);
            out.writeDouble(0);
            out.writeBoolean(false);
            out.writeLong(0);
            for (int index = 0; index < 3; index++) out.writeDouble(0);
            out.writeBoolean(false);
            out.writeBoolean(false);
        }
        AtomicFiles.writeAtomic(storage.path(Const.ADDRESS, playerId), DirtyShoeCodec.compress(raw.toByteArray()));
        assertEquals(SoilState.ArmorOverride.DISABLE, storage.load(Const.ADDRESS, playerId, true).player().armorOverride());
        session.markLocalArmorOverrideCleared();
        for (int tick = 1; tick < ClientSessionState.Const.LOCAL_LOAD_DELAY_TICKS; tick++) assertFalse(session.needsLocalLoad(false));
        assertTrue(session.needsLocalLoad(false));
        session.loadLocal(Const.ADDRESS, playerId, true);
        assertEquals(SoilState.ArmorOverride.FOLLOW, soil.armorOverride);
        assertTrue(soil.armorCheck);
        session = new Session(temp, soil, climate, armor);
        session.loadLocal(Const.ADDRESS, playerId, true);
        assertEquals(SoilState.ArmorOverride.DISABLE, soil.armorOverride);
        assertFalse(soil.armorCheck);
    }

    // 推进到单边模式并载入当前已穿戴装备
    private Session local() {
        Session session = new Session(temp, soil, climate, armor);

        for (int i = 1; i < ClientSessionState.Const.LOCAL_LOAD_DELAY_TICKS; i++) assertFalse(session.needsLocalLoad(false));
        assertTrue(session.needsLocalLoad(false));
        moveBoots("feet", PluginArmorMemory.SlotKind.EQUIPPED_FEET, false);
        session.loadLocal(Const.ADDRESS, playerId, true);
        assertTrue(session.simulateLocal(false, () -> {}));
        return session;
    }

    // 跟随本地配置的存档忽略旧生效值，显式覆写仍然保留
    @Test
    void localArmorFollowUsesCurrentConfiguration() {
        Session session = local();

        soil.armorCheck = false;
        soil.armorOverride = SoilState.ArmorOverride.FOLLOW;
        session.saveLocalIfActive();
        new Session(temp, soil, climate, armor).loadLocal(Const.ADDRESS, playerId, true);
        assertTrue(soil.armorCheck);
        soil.armorOverride = SoilState.ArmorOverride.DISABLE;
        session.saveLocalIfActive();
        soil.armorCheck = true;
        new Session(temp, soil, climate, armor).loadLocal(Const.ADDRESS, playerId, true);
        assertFalse(soil.armorCheck);
        soil.armorOverride = SoilState.ArmorOverride.FOLLOW;
        soil.armorCheck = true;
        session.saveLocalIfActive();
        soil.armorCheck = true;
        new Session(temp, soil, climate, armor).loadLocal(Const.ADDRESS, playerId, true);
        assertTrue(soil.armorCheck);
    }

    // 模拟同件靴子在穿戴槽与打开的容器间移动
    private void moveBoots(String key, int kind, boolean open) {
        armor.tick(List.of(new PluginArmorMemory.SlotEntry(key, kind, "boots")), open, 1,
            List.of(), List.of(), 0, 0, 0, (x, z) -> true);
    }

    // 等待期间不能提前读写，载入已有记录后允许修改，迟到握手再次关闭入口
    @Test
    void commandsWaitForLocalSave() {
        Session session = local();
        Runnable change = () -> climate.wetCommand.set(3, 60.0, false);

        climate.wetCommand.set(2, 60.0, false);
        session.saveLocalIfActive();
        climate.clear();
        session = new Session(temp, soil, climate, armor);
        for (int i = 1; i < ClientSessionState.Const.LOCAL_LOAD_DELAY_TICKS; i++) {
            assertFalse(session.needsLocalLoad(false));
            assertFalse(session.runLocalCommand(change));
        }
        assertTrue(session.needsLocalLoad(false));
        assertFalse(session.runLocalCommand(() -> { throw new AssertionError(); }));
        assertEquals(0, climate.wetCommand.level);
        session.loadLocal(Const.ADDRESS, playerId, true);
        assertEquals(2, climate.wetCommand.level);
        assertTrue(session.runLocalCommand(change));
        assertEquals(3, climate.wetCommand.level);
        session.handleServerHello(Const.HELLO);
        assertFalse(session.runLocalCommand(change));
    }

    // 首包早于 JOIN 时按监听器隔离，过期连接和未协商的快照不能污染本次会话
    @Test
    void earlyHelloBelongsOnlyToItsOwnPlayListener() {
        Object old = new Object();
        Object current = new Object();
        Session session = new Session(temp, soil, climate, armor);
        ClientSessionState.Handshakes<Object> handshakes = new ClientSessionState.Handshakes<>();

        handshakes.remember(current, Const.HELLO);
        handshakes.remember(old, Const.HELLO);
        handshakes.remember(old, Const.LOWER);
        handshakes.remember(old, Const.HELLO);
        handshakes.remember(old, Const.HIGHER);
        handshakes.remember(current, new DirtyShoeProtocol.RemoteClear(playerId));
        handshakes.join(current, session);
        assertTrue(session.serverSynced);
        assertFalse(session.protocolMismatch);
        assertTrue(session.sent.isEmpty());
        session.ready = true;
        assertFalse(session.needsLocalLoad(true));
        assertEquals(1, session.sent.size());
        assertInstanceOf(DirtyShoeProtocol.ClientHello.class, session.sent.get(0));
        session = new Session(temp, soil, climate, armor);
        session.ready = true;
        handshakes.join(current, session);
        assertFalse(session.serverSynced);
        assertEquals(1, session.sent.size());
        session = new Session(temp, soil, climate, armor);
        session.ready = true;
        handshakes.join(old, session);
        assertTrue(session.protocolMismatch);
        assertEquals(List.of(Const.LOWER.protocolVersion()), session.warnings);
        assertTrue(session.sent.isEmpty());
        session = new Session(temp, soil, climate, armor);
        session.ready = true;
        handshakes.remember(old, Const.HELLO);
        handshakes.join(old, session);
        assertTrue(session.serverSynced);
        assertEquals(1, session.sent.size());
    }

    // 非法版本不代表已安装模组，无有效通告时仍可正常回退到单边模式
    @Test
    void invalidVersionsCannotBlockLocalFallback() {
        Object listener = new Object();
        Session session = new Session(temp, soil, climate, armor);
        ClientSessionState.Handshakes<Object> handshakes = new ClientSessionState.Handshakes<>();

        session.ready = true;
        handshakes.remember(listener, new DirtyShoeProtocol.ServerHello(0));
        handshakes.join(listener, session);
        session.handleServerHello(new DirtyShoeProtocol.ServerHello(-1));
        session.protocolMismatch(0);
        session.protocolMismatch(Const.HELLO.protocolVersion());
        assertFalse(session.isServerHandled());
        assertTrue(session.warnings.isEmpty());
        assertEquals(1, session.sent.size());
        for (int i = 1; i < ClientSessionState.Const.LOCAL_LOAD_DELAY_TICKS; i++) assertFalse(session.needsLocalLoad(false));
        assertTrue(session.needsLocalLoad(false));
    }

    // 敲门成功不代表握手应答成功，重试期间不能运行本地物理或抢发遮罩
    @Test
    void replyRetriesEvenAfterSuccessfulProbeAndNeverStartsPhysics() {
        Session session = new Session(temp, soil, climate, armor);
        DirtyShoeProtocol.ClientHello reply;

        session.ready = true;
        session.sendHello();
        session.ready = false;
        session.handleServerHello(Const.HELLO);
        soil.inner.sampled = soil.outer.sampled = true;
        for (int i = 0; i <= ClientSessionState.Const.LOCAL_LOAD_DELAY_TICKS; i++) {
            assertFalse(session.needsLocalLoad(false));
            assertFalse(session.simulateLocal(false, () -> {}));
        }
        session.ready = true;
        session.failed = true;
        assertFalse(session.needsLocalLoad(false));
        session.failed = false;
        assertFalse(session.sendSkinMaskIfChanged());
        assertFalse(session.needsLocalLoad(false));
        assertTrue(session.sendSkinMaskIfChanged());
        assertEquals(2, session.sent.size());
        reply = assertInstanceOf(DirtyShoeProtocol.ClientHello.class, session.sent.get(1));
        assertNotNull(reply.skinMask());
        soil.inner.hit(0, 0x123456, false);
        session.handleServerHello(Const.HELLO);
        assertTrue(soil.inner.dirty(0));
        assertEquals(1, session.resets);
        assertEquals(3, session.sent.size());
        soil.leftOuter = false;
        assertTrue(session.sendSkinMaskIfChanged());
        assertInstanceOf(DirtyShoeProtocol.SkinUpdate.class, session.sent.get(3));
    }

    // 晚到握手先保存单边皮肤、气候、穿戴装备，权威状态不能覆盖原记录
    @Test
    void lateHelloSavesLocalProgressBeforeClearingAndSwitching() {
        Session session = local();

        soil.inner.hit(0, 0x112233, false);
        armor.equippedBoots().soil.hit(1, 0x123456, false);
        climate.wetCommand.set(2, 60.0, false);
        climate.refresh();
        session.handleServerHello(Const.HELLO);
        assertTrue(soil.inner.isEmpty());
        assertNull(armor.equippedBoots());
        assertEquals(0, climate.wetCommand.level);
        soil.inner.hit(2, 0xabcdef, false);
        session.saveLocalIfActive();
        local();
        assertTrue(soil.inner.dirty(0));
        assertFalse(soil.inner.dirty(2));
        assertTrue(armor.equippedBoots().soil.dirty(1));
        assertEquals(2, climate.wetCommand.level);
    }

    // 协议失配要停止重试并清除底图、开关、护甲及气候，重复通告不得刷屏
    @Test
    void mismatchAbortsRetryAndDropsAllLocalSamples() {
        Session session = local();

        soil.inner.sampled = soil.outer.sampled = true;
        soil.leftOuter = soil.rightOuter = false;
        soil.inner.original[0] = 0;
        soil.outer.original[0] = 0xffffffff;
        soil.outer.hit(0, 0x123456, false);
        soil.boots = armor.equippedBoots().soil;
        soil.leggings = new SoilLayer();
        climate.dryCommand.set(3, 60.0, false);
        climate.refresh();
        session.handleServerHello(Const.HIGHER);
        session.ready = true;
        session.handleServerHello(Const.HIGHER);
        session.handleServerHello(Const.HELLO);
        session.handleServerHello(Const.LOWER);
        assertTrue(session.protocolMismatch);
        assertTrue(session.isServerHandled());
        assertFalse(session.serverSynced);
        assertFalse(session.needsLocalLoad(false));
        assertFalse(session.simulateLocal(false, () -> {}));
        assertTrue(session.sent.isEmpty());
        assertEquals(List.of(Const.HIGHER.protocolVersion()), session.warnings);
        assertEquals(1, session.resets);
        assertTrue(soil.outer.isEmpty());
        assertFalse(soil.inner.sampled || soil.outer.sampled);
        assertTrue(soil.leftOuter && soil.rightOuter);
        assertEquals(SoilLayer.Const.DEFAULT_ORIGINAL_ARGB, soil.inner.original[0]);
        assertEquals(0, soil.outer.original[0]);
        assertNull(soil.boots);
        assertNull(soil.leggings);
        assertEquals(0, climate.dryCommand.level);
        session.saveLocalIfActive();
        local();
        assertTrue(soil.outer.dirty(0));
        assertEquals(3, climate.dryCommand.level);
    }

    // 已接管后再失配同样必须丢弃权威显示，不允许延迟通告恢复上行或本地模拟
    @Test
    void mismatchAfterCompatibleHelloCancelsPendingReplyAndClearsDisplay() {
        Session session = new Session(temp, soil, climate, armor);

        session.handleServerHello(Const.HELLO);
        assertTrue(session.serverSynced);
        soil.inner.hit(0, 0x123456, false);
        session.handleServerHello(Const.LOWER);
        session.ready = true;
        session.handleServerHello(Const.HELLO);
        session.protocolMismatch(Const.HIGHER.protocolVersion());
        assertTrue(session.protocolMismatch);
        assertFalse(session.serverSynced);
        assertTrue(soil.inner.isEmpty());
        assertEquals(2, session.resets);
        assertEquals(List.of(Const.LOWER.protocolVersion()), session.warnings);
        soil.inner.sampled = soil.outer.sampled = true;
        for (int i = 0; i <= ClientSessionState.Const.LOCAL_LOAD_DELAY_TICKS; i++) {
            assertFalse(session.needsLocalLoad(false));
            assertFalse(session.simulateLocal(false, () -> {}));
        }
        assertFalse(session.sendSkinMaskIfChanged());
        assertTrue(session.sent.isEmpty());
    }

    // 切服时同步保存的最新状态必须覆盖最后一次异步自动保存
    @Test
    void playSwitchSavesChangesAfterLastAutosave() {
        Session session = local();
        Session next;

        soil.inner.hit(0, 0x123456, false);
        for (int i = ClientSessionState.Const.LOCAL_LOAD_DELAY_TICKS; i < ClientSessionState.Const.LOCAL_AUTOSAVE_TICKS; i++) {
            assertFalse(session.needsLocalLoad(false));
        }
        session.afterTick();
        soil.inner.hit(1, 0x654321, false);
        session.saveLocalIfActive();
        soil.clearSkinOnly();
        next = local();
        assertTrue(soil.inner.dirty(0));
        assertTrue(soil.inner.dirty(1));
        assertFalse(next.isServerHandled());
    }

    // 声明可选能力的会话会在握手应答成功后上报并在重试与重置期间维护授权修订号
    @Test
    void clientFeaturesDeclareRetryAndReset() {
        Session featureSession = new Session(temp, soil, climate, armor);
        Session plainSession = new Session(temp, soil, climate, armor);

        featureSession.features = DirtyShoeProtocol.Feature.BLOOD_COMMANDS;
        plainSession.ready = true;
        plainSession.handleServerHello(Const.HELLO);
        assertEquals(1, plainSession.sent.size());
        assertInstanceOf(DirtyShoeProtocol.ClientHello.class, plainSession.sent.get(0));

        featureSession.ready = true;
        featureSession.failed = true;
        featureSession.handleServerHello(Const.HELLO);
        assertTrue(featureSession.sent.isEmpty());
        assertEquals(List.of("0:0"), featureSession.policyChanges);
        featureSession.failed = false;
        assertFalse(featureSession.needsLocalLoad(true));
        assertEquals(2, featureSession.sent.size());
        assertInstanceOf(DirtyShoeProtocol.ClientHello.class, featureSession.sent.get(0));
        assertEquals(new DirtyShoeProtocol.ClientFeatures(DirtyShoeProtocol.Feature.BLOOD_COMMANDS), featureSession.sent.get(1));

        featureSession.handleFeaturePolicy(new DirtyShoeProtocol.ClientFeaturePolicy(DirtyShoeProtocol.Feature.BLOOD_COMMANDS, 2));
        assertTrue(featureSession.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
        assertEquals(2, featureSession.featurePolicyRevision());
        assertEquals(List.of("0:0", "1:2"), featureSession.policyChanges);

        featureSession.handleServerHello(Const.LOWER);
        assertFalse(featureSession.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
        assertEquals(0, featureSession.featurePolicyRevision());
        assertEquals(List.of("0:0", "1:2", "0:0"), featureSession.policyChanges);
    }

    // 主动敲门不携带遮罩，重复兼容握手保留授权，未声明能力或过期策略均被拦截
    @Test
    void probeOmitsMaskDuplicateHelloKeepsGrantAndInvalidPoliciesAreRejected() {
        Session session = new Session(temp, soil, climate, armor);
        DirtyShoeProtocol.ClientHello probe;

        soil.inner.sampled = soil.outer.sampled = true;
        session.features = DirtyShoeProtocol.Feature.BLOOD_COMMANDS;
        session.ready = true;
        session.sendHello();
        probe = assertInstanceOf(DirtyShoeProtocol.ClientHello.class, session.sent.get(0));
        assertNull(probe.skinMask());

        // 未完成同步与能力声明前拒绝任何授权策略
        session.handleFeaturePolicy(new DirtyShoeProtocol.ClientFeaturePolicy(DirtyShoeProtocol.Feature.BLOOD_COMMANDS, 1));
        assertFalse(session.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
        assertEquals(0, session.featurePolicyRevision());

        session.failed = true;
        session.handleServerHello(Const.HELLO);
        session.handleFeaturePolicy(new DirtyShoeProtocol.ClientFeaturePolicy(DirtyShoeProtocol.Feature.BLOOD_COMMANDS, 1));
        assertFalse(session.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));

        session.failed = false;
        assertFalse(session.needsLocalLoad(true));
        session.handleFeaturePolicy(new DirtyShoeProtocol.ClientFeaturePolicy(3, 1));
        session.handleFeaturePolicy(new DirtyShoeProtocol.ClientFeaturePolicy(DirtyShoeProtocol.Feature.BLOOD_COMMANDS, -1));
        assertFalse(session.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));

        session.handleFeaturePolicy(new DirtyShoeProtocol.ClientFeaturePolicy(DirtyShoeProtocol.Feature.BLOOD_COMMANDS, 5));
        assertTrue(session.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
        assertEquals(5, session.featurePolicyRevision());

        // 过期、重复及倒退修订号不得覆盖既有策略
        session.handleFeaturePolicy(new DirtyShoeProtocol.ClientFeaturePolicy(DirtyShoeProtocol.Feature.NONE, 5));
        session.handleFeaturePolicy(new DirtyShoeProtocol.ClientFeaturePolicy(DirtyShoeProtocol.Feature.NONE, 4));
        assertTrue(session.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
        assertEquals(5, session.featurePolicyRevision());

        // 重复兼容握手应保留当前会话已获授权
        session.handleServerHello(Const.HELLO);
        assertTrue(session.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
        assertEquals(5, session.featurePolicyRevision());

        // 后续合法修订号仍可正常更新与回收授权，并支持跨越上限回绕
        session.handleFeaturePolicy(new DirtyShoeProtocol.ClientFeaturePolicy(DirtyShoeProtocol.Feature.NONE, 6));
        assertFalse(session.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
        assertEquals(6, session.featurePolicyRevision());
        // 分两步推进至修订号上限，避免单次跨度超过半环被判为过期
        session.handleFeaturePolicy(new DirtyShoeProtocol.ClientFeaturePolicy(DirtyShoeProtocol.Feature.NONE, Integer.MAX_VALUE / 2 + 1));
        session.handleFeaturePolicy(new DirtyShoeProtocol.ClientFeaturePolicy(DirtyShoeProtocol.Feature.BLOOD_COMMANDS, Integer.MAX_VALUE));
        assertTrue(session.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
        assertEquals(Integer.MAX_VALUE, session.featurePolicyRevision());
        session.handleFeaturePolicy(new DirtyShoeProtocol.ClientFeaturePolicy(DirtyShoeProtocol.Feature.NONE, 0));
        assertFalse(session.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
        assertEquals(0, session.featurePolicyRevision());
        // 回绕至零后拒绝重复零与回退上限修订号，并继续接受后续递增修订号
        session.handleFeaturePolicy(new DirtyShoeProtocol.ClientFeaturePolicy(DirtyShoeProtocol.Feature.BLOOD_COMMANDS, 0));
        session.handleFeaturePolicy(new DirtyShoeProtocol.ClientFeaturePolicy(DirtyShoeProtocol.Feature.BLOOD_COMMANDS, Integer.MAX_VALUE));
        assertFalse(session.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
        assertEquals(0, session.featurePolicyRevision());
        session.handleFeaturePolicy(new DirtyShoeProtocol.ClientFeaturePolicy(DirtyShoeProtocol.Feature.BLOOD_COMMANDS, 1));
        assertTrue(session.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
        assertEquals(1, session.featurePolicyRevision());
    }

    // 重复握手时撤回能力会立即撤销授权并上报空声明，未知能力位整体失效不截断
    @Test
    void withdrawnOrInvalidDeclaredFeaturesRevokeGrantWithoutTruncation() {
        Session session = new Session(temp, soil, climate, armor);
        Session invalid = new Session(temp, soil, climate, armor);

        session.features = DirtyShoeProtocol.Feature.BLOOD_COMMANDS;
        session.ready = true;
        session.handleServerHello(Const.HELLO);
        session.handleFeaturePolicy(new DirtyShoeProtocol.ClientFeaturePolicy(DirtyShoeProtocol.Feature.BLOOD_COMMANDS, 3));
        assertTrue(session.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
        session.sent.clear();
        session.policyChanges.clear();

        // 撤回本地声明后收到重复握手，立即清除授权触发回调并发送空能力包
        session.features = DirtyShoeProtocol.Feature.NONE;
        session.handleServerHello(Const.HELLO);
        assertFalse(session.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
        assertEquals(3, session.featurePolicyRevision());
        assertEquals(List.of("0:3"), session.policyChanges);
        assertEquals(2, session.sent.size());
        assertInstanceOf(DirtyShoeProtocol.ClientHello.class, session.sent.get(0));
        assertEquals(new DirtyShoeProtocol.ClientFeatures(DirtyShoeProtocol.Feature.NONE), session.sent.get(1));

        // 已清空声明后再次重复握手不再重发空能力包
        session.sent.clear();
        session.handleServerHello(Const.HELLO);
        assertEquals(1, session.sent.size());
        assertInstanceOf(DirtyShoeProtocol.ClientHello.class, session.sent.get(0));

        // 初始声明包含未知能力位时整体按空能力处理，不截断发出合法子集
        invalid.features = 3;
        invalid.ready = true;
        invalid.handleServerHello(Const.HELLO);
        assertEquals(1, invalid.sent.size());
        assertInstanceOf(DirtyShoeProtocol.ClientHello.class, invalid.sent.get(0));
        assertFalse(invalid.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));

        // 已授权会话若改为包含未知能力位，同样立即撤销授权并上报空声明
        session.features = DirtyShoeProtocol.Feature.BLOOD_COMMANDS;
        session.handleServerHello(Const.HELLO);
        session.handleFeaturePolicy(new DirtyShoeProtocol.ClientFeaturePolicy(DirtyShoeProtocol.Feature.BLOOD_COMMANDS, 4));
        session.sent.clear();
        session.policyChanges.clear();
        session.features = 3;
        session.handleServerHello(Const.HELLO);
        assertFalse(session.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
        assertEquals(List.of("0:4"), session.policyChanges);
        assertEquals(2, session.sent.size());
        assertInstanceOf(DirtyShoeProtocol.ClientHello.class, session.sent.get(0));
        assertEquals(new DirtyShoeProtocol.ClientFeatures(DirtyShoeProtocol.Feature.NONE), session.sent.get(1));
    }

    // 运行时撤回能力应立即收敛本地授权，阻塞期撤回须在恢复后先冲刷空声明再允许重新启用
    @Test
    void runtimeFeatureWithdrawalRevokesImmediatelyAndFlushesBeforeRestore() {
        Session session = new Session(temp, soil, climate, armor);

        session.features = DirtyShoeProtocol.Feature.BLOOD_COMMANDS;
        session.ready = true;
        session.handleServerHello(Const.HELLO);
        session.handleFeaturePolicy(new DirtyShoeProtocol.ClientFeaturePolicy(DirtyShoeProtocol.Feature.BLOOD_COMMANDS, 7));
        assertTrue(session.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
        session.sent.clear();
        session.policyChanges.clear();

        // 正常通道下撤回能力会立刻撤销授权并发送空声明
        session.features = DirtyShoeProtocol.Feature.NONE;
        session.sendClientFeaturesIfNeeded();
        assertFalse(session.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
        assertEquals(List.of("0:7"), session.policyChanges);
        assertEquals(List.of(new DirtyShoeProtocol.ClientFeatures(DirtyShoeProtocol.Feature.NONE)), session.sent);

        // 重新启用并获批后，在通道受阻且等待握手应答期间撤回能力仍应立即撤销本地授权
        session.features = DirtyShoeProtocol.Feature.BLOOD_COMMANDS;
        session.sendClientFeaturesIfNeeded();
        session.handleFeaturePolicy(new DirtyShoeProtocol.ClientFeaturePolicy(DirtyShoeProtocol.Feature.BLOOD_COMMANDS, 8));
        assertTrue(session.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
        session.ready = false;
        session.handleServerHello(Const.HELLO);
        session.sent.clear();
        session.policyChanges.clear();
        session.features = DirtyShoeProtocol.Feature.NONE;
        session.sendClientFeaturesIfNeeded();
        assertFalse(session.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
        assertEquals(List.of("0:8"), session.policyChanges);
        assertTrue(session.sent.isEmpty());

        // 通道恢复前重新开启能力，恢复后仍须先补发撤回声明再发送新启用声明
        session.features = DirtyShoeProtocol.Feature.BLOOD_COMMANDS;
        session.ready = true;
        session.sendHello();
        session.sendClientFeaturesIfNeeded();
        assertEquals(2, session.sent.size());
        assertInstanceOf(DirtyShoeProtocol.ClientHello.class, session.sent.get(0));
        assertEquals(new DirtyShoeProtocol.ClientFeatures(DirtyShoeProtocol.Feature.NONE), session.sent.get(1));
        session.sendClientFeaturesIfNeeded();
        assertEquals(3, session.sent.size());
        assertEquals(new DirtyShoeProtocol.ClientFeatures(DirtyShoeProtocol.Feature.BLOOD_COMMANDS), session.sent.get(2));
    }

    // 重复兼容握手处于阻塞态时仍须接收当前会话已声明能力的在途授权策略
    @Test
    void duplicateHelloWhileBlockedStillAcceptsInFlightFeaturePolicy() {
        Session session = new Session(temp, soil, climate, armor);

        session.features = DirtyShoeProtocol.Feature.BLOOD_COMMANDS;
        session.ready = true;
        session.handleServerHello(Const.HELLO);
        assertEquals(2, session.sent.size());
        assertEquals(new DirtyShoeProtocol.ClientFeatures(DirtyShoeProtocol.Feature.BLOOD_COMMANDS), session.sent.get(1));
        assertFalse(session.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));

        // 阻塞通道并收到重复兼容通告后，此前发送声明触发的在途策略仍应生效
        session.ready = false;
        session.handleServerHello(Const.HELLO);
        session.handleFeaturePolicy(new DirtyShoeProtocol.ClientFeaturePolicy(DirtyShoeProtocol.Feature.BLOOD_COMMANDS, 1));
        assertTrue(session.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
        assertEquals(1, session.featurePolicyRevision());
    }

    // 尚未获批时撤回已声明能力同样必须拦截在途授权，并在恢复声明前先冲刷空声明
    @Test
    void ungrantedWithdrawalBounceFlushesNoneBeforeRedeclaring() {
        Session session = new Session(temp, soil, climate, armor);

        session.features = DirtyShoeProtocol.Feature.BLOOD_COMMANDS;
        session.ready = true;
        session.handleServerHello(Const.HELLO);
        assertEquals(2, session.sent.size());
        assertEquals(new DirtyShoeProtocol.ClientFeatures(DirtyShoeProtocol.Feature.BLOOD_COMMANDS), session.sent.get(1));
        assertFalse(session.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));

        // 未收到任何授权即在阻塞期撤回声明，随后到达的在途策略必须被拒绝
        session.ready = false;
        session.sent.clear();
        session.features = DirtyShoeProtocol.Feature.NONE;
        session.sendClientFeaturesIfNeeded();
        session.handleFeaturePolicy(new DirtyShoeProtocol.ClientFeaturePolicy(DirtyShoeProtocol.Feature.BLOOD_COMMANDS, 1));
        assertFalse(session.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
        assertEquals(0, session.featurePolicyRevision());
        assertTrue(session.sent.isEmpty());

        // 恢复声明与通道后仍须先发送空声明冲刷撤回，再重新发送启用声明
        session.features = DirtyShoeProtocol.Feature.BLOOD_COMMANDS;
        session.ready = true;
        session.sendClientFeaturesIfNeeded();
        assertEquals(List.of(new DirtyShoeProtocol.ClientFeatures(DirtyShoeProtocol.Feature.NONE)), session.sent);
        session.sendClientFeaturesIfNeeded();
        assertEquals(List.of(
            new DirtyShoeProtocol.ClientFeatures(DirtyShoeProtocol.Feature.NONE),
            new DirtyShoeProtocol.ClientFeatures(DirtyShoeProtocol.Feature.BLOOD_COMMANDS)
        ), session.sent);
    }

    // 打开的箱子内维持一对一转移，关闭后的临时窗口编号不能当作容器或物品唯一身份
    @Test
    void reopeningUnidentifiedContainerCannotDuplicateOrStealSoil() {
        PluginArmorMemory.Piece original;

        local();
        original = armor.equippedBoots();
        original.soil.hit(0, 0x123456, false);
        moveBoots("external/1/0", PluginArmorMemory.SlotKind.EXTERNAL_CONTAINER, true);
        assertSame(original, armor.pieceForSlot("external/1/0"));
        moveBoots("feet", PluginArmorMemory.SlotKind.EQUIPPED_FEET, true);
        assertSame(original, armor.equippedBoots());
        moveBoots("external/1/0", PluginArmorMemory.SlotKind.EXTERNAL_CONTAINER, true);
        armor.onContainerClosed();
        moveBoots("external/1/0", PluginArmorMemory.SlotKind.EXTERNAL_CONTAINER, true);
        assertNotSame(original, armor.pieceForSlot("external/1/0"));
        assertTrue(armor.pieceForSlot("external/1/0").soil.isEmpty());
    }
}
