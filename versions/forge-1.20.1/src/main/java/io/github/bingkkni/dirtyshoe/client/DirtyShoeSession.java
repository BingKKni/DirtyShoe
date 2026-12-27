package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.core.physics.MediumContact;
import io.github.bingkkni.dirtyshoe.core.physics.RemotePlayerState;
import io.github.bingkkni.dirtyshoe.core.physics.SkinMask;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.session.DirtyMessages;
import io.github.bingkkni.dirtyshoe.core.storage.AtomicFiles;
import io.github.bingkkni.dirtyshoe.core.storage.ClientLocalStorage;
import io.github.bingkkni.dirtyshoe.network.DirtyShoeNetwork;
import java.io.IOException;
import java.util.UUID;
import net.minecraft.client.Minecraft;

// Forge 1.20.1 客户端 v2 会话层：自适应服务端权威纯渲染模式、版本不匹配降级与单边本地模式
public final class DirtyShoeSession {
    // 本地载入延迟与自动保存周期常量
    public static final class Const {
        public static final int LOCAL_LOAD_DELAY_TICKS = 20; // 等待服务端握手超时后进入单边模式的延迟 tick 数
        public static final int LOCAL_AUTOSAVE_TICKS = 600; // 单边模式下异步落盘本地缓存的间隔 tick 数

        private Const() {}
    }

    private final DirtyShoeEngine engine;
    private final ClientLocalStorage storage = new ClientLocalStorage(
        Minecraft.getInstance().gameDirectory.toPath(),
        DirtyShoeClient.LOG::warn
    );
    public boolean serverSynced;
    public boolean protocolMismatch;
    private boolean localLoaded;
    private boolean dead;
    private boolean helloPending;
    private int ticks;
    private long lastSkinGeneration = -1L;
    private Boolean lastLeftOuter;
    private Boolean lastRightOuter;
    private String address;
    private UUID uuid;
    private SkinMask lastSentSkinMask;
    private DirtyShoeCodec.ClientServerPersistenceData lastLocal;

    // 绑定客户端引擎实例
    public DirtyShoeSession(DirtyShoeEngine engine) {
        this.engine = engine;
    }

    // 判断当前会话是否已由服务端接管（权威同步或版本不匹配暂停同步）
    public boolean isServerHandled() {
        return serverSynced || protocolMismatch;
    }

    // 新连接建立就绪时标记并立即尝试发送一次 ClientHello 敲门包
    public void onConnectionReady() {
        helloPending = true;
        trySendHello();
    }

    // 同连接跨子服重入 PLAY 时先保存旧单边进度，再彻底清空会话状态并重新握手敲门
    public void onPlayReentry() {
        beforeDisconnect();
        serverSynced = false;
        protocolMismatch = false;
        localLoaded = false;
        dead = false;
        helloPending = true;
        ticks = 0;
        lastSkinGeneration = -1L;
        lastLeftOuter = null;
        lastRightOuter = null;
        address = null;
        uuid = null;
        lastSentSkinMask = null;
        lastLocal = null;
        clearEngineState();
        trySendHello();
    }

    // 清空引擎内全部脏污、气候、皮肤采样与远端缓存
    private void clearEngineState() {
        engine.soil.inner.sampled = false;
        engine.soil.outer.sampled = false;
        engine.soil.clearSkinOnly();
        engine.soil.boots = null;
        engine.soil.leggings = null;
        engine.climate.clear();
        engine.ground = 1.0;
        engine.dimension = 1.0;
        engine.rain = 0.0;
        engine.currentMultiplier = 1.0;
        engine.dirtRateMultiplier = engine.rules.dirtRateMultiplier();
        engine.inWater = false;
        engine.inLava = false;
        engine.contact = MediumContact.Const.EMPTY;
        engine.equipment.clear();
        engine.remoteVisuals.clear();
        engine.textures.close();
        engine.teleport();
    }

    // 检查底层网络连接是否仍保持连通
    private boolean connected() {
        Minecraft mc = Minecraft.getInstance();

        return mc.getConnection() != null && mc.getConnection().getConnection().isConnected();
    }

    // 通过裸字节通道向服务端发送已编码负载
    private boolean sendBytes(byte[] bytes) {
        Minecraft mc = Minecraft.getInstance();

        if (mc.getConnection() == null) return false;
        return DirtyShoeNetwork.sendToServer(mc.getConnection().getConnection(), bytes);
    }

    // 编码并发送一条上行 v2 协议消息
    public boolean send(DirtyShoeProtocol.Message message) {
        if (!connected()) return false;
        try {
            return sendBytes(DirtyShoeProtocol.encode(message));
        } catch (IOException | RuntimeException ex) {
            DirtyShoeClient.LOG.warn("Cannot send DirtyShoe v2 message", ex);
            return false;
        }
    }

    // 尝试发送一次携带可选初始皮肤遮罩的 ClientHello 敲门包
    private boolean trySendHello() {
        SkinMask mask;

        if (!connected()) return false;
        mask = engine.soil.inner.sampled ? SkinMask.capture(engine.soil) : null;
        if (!send(new DirtyShoeProtocol.ClientHello(DirtyShoeProtocol.Const.PROTOCOL_VERSION, mask))) {
            return false;
        }
        helloPending = false;
        if (mask != null) {
            lastSentSkinMask = mask;
            lastSkinGeneration = engine.textures.skinGeneration();
            lastLeftOuter = engine.soil.leftOuter;
            lastRightOuter = engine.soil.rightOuter;
        }
        return true;
    }

    // 在权威模式下检测本地皮肤重新采样或裤腿外层显示开关变动并按需上报 SkinUpdate
    public void maybeSendSkinMask() {
        long generation;
        boolean left;
        boolean right;
        SkinMask mask;

        if (!serverSynced || protocolMismatch || !engine.soil.inner.sampled) return;
        generation = engine.textures.skinGeneration();
        left = engine.soil.leftOuter;
        right = engine.soil.rightOuter;
        if (lastSentSkinMask != null && generation == lastSkinGeneration
                && lastLeftOuter != null && lastLeftOuter == left
                && lastRightOuter != null && lastRightOuter == right) {
            return;
        }
        mask = SkinMask.capture(engine.soil);
        if (!mask.equals(lastSentSkinMask)) {
            if (!send(new DirtyShoeProtocol.SkinUpdate(mask))) return;
            lastSentSkinMask = mask;
        }
        lastSkinGeneration = generation;
        lastLeftOuter = left;
        lastRightOuter = right;
    }

    // 解码并分发服务端下发的 v2 协议消息
    public void receive(byte[] data) {
        DirtyShoeProtocol.Message message;

        try {
            message = DirtyShoeProtocol.decode(data);
            if (message instanceof DirtyShoeProtocol.ServerHello hello) {
                handleServerHello(hello);
            } else if (serverSynced && !protocolMismatch) {
                if (message instanceof DirtyShoeProtocol.SelfState state) {
                    engine.applyServerSelfState(state);
                } else if (message instanceof DirtyShoeProtocol.RemoteVisual visual) {
                    handleRemoteVisual(visual);
                } else if (message instanceof DirtyShoeProtocol.RemoteClear clear) {
                    engine.remoteVisuals.remove(clear.playerUuid());
                    engine.textures.removePlayer(clear.playerUuid());
                }
            }
        } catch (IOException | RuntimeException ex) {
            DirtyShoeClient.LOG.warn("Invalid DirtyShoe v2 server message", ex);
        }
    }

    // 处理服务端握手：版本不一致时软降级提示并绝不断线，一致时切入权威纯渲染模式
    private void handleServerHello(DirtyShoeProtocol.ServerHello hello) {
        if (hello.protocolVersion() != DirtyShoeProtocol.Const.PROTOCOL_VERSION) {
            if (!protocolMismatch) {
                protocolMismatch = true;
                serverSynced = false;
                localLoaded = false;
                helloPending = false;
                lastLocal = null;
                clearEngineState();
                DirtyCommands.line(DirtyMessages.protocolMismatch(DirtyCommands::tr));
            }
            return;
        }
        if (!serverSynced) {
            serverSynced = true;
            protocolMismatch = false;
            localLoaded = false;
            lastLocal = null;
            lastSentSkinMask = null;
            lastSkinGeneration = -1L;
            lastLeftOuter = null;
            lastRightOuter = null;
            engine.soil.clearSkinOnly();
            engine.climate.clear();
            engine.soil.boots = null;
            engine.soil.leggings = null;
            engine.equipment.serverMode();
            engine.remoteVisuals.clear();
            engine.teleport();
        }
        trySendHello();
    }

    // 应用服务端下发的自身或远端玩家权威可视脏污
    private void handleRemoteVisual(DirtyShoeProtocol.RemoteVisual visual) {
        Minecraft mc = Minecraft.getInstance();
        UUID selfId = mc.player != null ? mc.player.getUUID() : uuid;
        RemotePlayerState existing;

        if (selfId != null && selfId.equals(visual.playerUuid())) {
            engine.soil.armorCheck = visual.armorCheck();
            engine.soil.inner.copyVisualIfChanged(visual.innerVisual());
            engine.soil.outer.copyVisualIfChanged(visual.outerVisual());
            if (visual.bootsId() != null && !visual.bootsId().isBlank()) {
                engine.equipment.applyRemoteArmor(visual.bootsId(), visual.bootsVisual());
                engine.soil.boots = engine.equipment.piece(visual.bootsId()).soil();
            } else {
                engine.soil.boots = null;
            }
            if (visual.leggingsId() != null && !visual.leggingsId().isBlank()) {
                engine.equipment.applyRemoteArmor(visual.leggingsId(), visual.leggingsVisual());
                engine.soil.leggings = engine.equipment.piece(visual.leggingsId()).soil();
            } else {
                engine.soil.leggings = null;
            }
            return;
        }
        existing = engine.remoteVisuals.get(visual.playerUuid());
        if (existing == null) engine.remoteVisuals.put(visual.playerUuid(), new RemotePlayerState(visual));
        else existing.update(visual);
    }

    // 物理步进前调用：补发握手敲门、超时进入单边本地模式，返回本 tick 是否运行本地物理
    public boolean beforeTick(Minecraft mc) {
        boolean dying;
        DirtyShoeCodec.ClientServerPersistenceData saved;

        ticks++;
        if (helloPending) trySendHello();
        if (uuid == null && mc.player != null) {
            uuid = mc.player.getUUID();
            address = mc.getCurrentServer() != null
                ? mc.getCurrentServer().ip
                : AtomicFiles.formatSocketAddress(mc.getConnection().getConnection().getRemoteAddress());
        }
        // 连接远端服务器等待超时仍未收到服务端握手时，判定为无服务端模组并加载客户端本地缓存
        if (!isServerHandled() && !localLoaded && ticks >= Const.LOCAL_LOAD_DELAY_TICKS && mc.getSingleplayerServer() == null) {
            saved = storage.load(address, uuid);
            if (saved != null) {
                saved.player().applyTo(engine.soil, engine.climate);
                engine.equipment.pluginMemory.restoreEquipped(saved.boots(), saved.leggings());
            }
            localLoaded = true;
            engine.teleport();
        }
        dying = mc.player.isDeadOrDying();
        if (dying && !dead && !isServerHandled()) {
            engine.soil.clearSkinOnly();
            engine.climate.clear();
            engine.teleport();
        }
        dead = dying;
        return !dying && !isServerHandled() && localLoaded;
    }

    // 物理步进后调用：仅单边模式下周期异步保存客户端本地进度
    public void afterTick(Minecraft mc) {
        if (!isServerHandled() && localLoaded && ticks % Const.LOCAL_AUTOSAVE_TICKS == 0) {
            captureLocal();
            saveLocalAsync();
        }
    }

    // 捕获单边模式下的玩家与已穿戴护甲快照
    private void captureLocal() {
        DirtyShoeCodec.EquippedArmorSnapshot[] equipped = engine.equipment.pluginMemory.exportEquipped();

        lastLocal = new DirtyShoeCodec.ClientServerPersistenceData(
            DirtyShoeCodec.PlayerPersistenceData.capture(engine.soil, engine.climate),
            equipped[0],
            equipped[1]
        );
    }

    // 异步写盘保存单边模式本地缓存
    private void saveLocalAsync() {
        if (!isServerHandled() && localLoaded && uuid != null && address != null && lastLocal != null) {
            storage.saveAsync(address, uuid, lastLocal);
        }
    }

    // 同步写盘保存单边模式本地缓存，防止退服丢失最新状态
    private void saveLocalSync() {
        if (!isServerHandled() && localLoaded && uuid != null && address != null && lastLocal != null) {
            storage.save(address, uuid, lastLocal);
        }
    }

    // 退服或切换子服前仅在单边模式下同步落盘本地缓存
    public void beforeDisconnect() {
        if (!isServerHandled() && localLoaded) {
            captureLocal();
            saveLocalSync();
        }
    }

    // 在单边模式下输出无前缀指令帮助菜单
    public void localHelp() {
        for (String line : DirtyMessages.help(DirtyCommands::tr)) DirtyCommands.line(line);
    }

    // 在单边模式下输出当前状态与各层统计
    public void localCurrent() {
        for (String line : DirtyMessages.current(DirtyCommands::tr, engine.soil, engine.climate, engine.ground, engine.currentMultiplier)) {
            DirtyCommands.line(line);
        }
    }

    // 在单边模式下切换护甲沾灰开关并异步写盘配置
    public void localArmorCheck(boolean enabled) {
        engine.setArmorCheck(enabled);
        engine.rules.saveArmorCheckAsync(enabled).thenAccept(saved -> {
            if (!saved) {
                Minecraft.getInstance().execute(() -> DirtyCommands.line(DirtyMessages.saveFailed(DirtyCommands::tr)));
            }
        });
        DirtyCommands.line(DirtyMessages.armorChanged(DirtyCommands::tr, enabled));
    }

    // 在单边模式下设置污渍覆盖率
    public void localSetCoverage(double ratio) {
        engine.soil.setCoverage(ratio);
        DirtyCommands.line(DirtyMessages.setCoverage(DirtyCommands::tr, ratio));
    }

    // 在单边模式下设置污渍浓度
    public void localSetConcentration(double ratio) {
        if (!engine.soil.setConcentration(ratio)) {
            DirtyCommands.line(DirtyMessages.noStain(DirtyCommands::tr));
            return;
        }
        DirtyCommands.line(DirtyMessages.setConcentration(DirtyCommands::tr, ratio));
    }

    // 在单边模式下设置或清除手动潮湿/干燥效果
    public void localEffect(boolean wet, int level, double seconds) {
        (wet ? engine.climate.wetCommand : engine.climate.dryCommand).set(level, seconds);
        engine.climate.refresh();
        DirtyCommands.line(DirtyMessages.effectResult(DirtyCommands::tr, wet, level, seconds));
    }
}
