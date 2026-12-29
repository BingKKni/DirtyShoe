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
        private final PluginArmorMemory armor;
        private int resets;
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
