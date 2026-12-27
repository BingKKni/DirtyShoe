package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.DirtyShoeClient;
import io.github.bingkkni.dirtyshoe.core.physics.RemotePlayerState;
import io.github.bingkkni.dirtyshoe.core.physics.SkinMask;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.session.DirtyMessages;
import io.github.bingkkni.dirtyshoe.core.storage.AtomicFiles;
import io.github.bingkkni.dirtyshoe.core.storage.ClientLocalStorage;
import io.github.bingkkni.dirtyshoe.network.DirtyShoePayload;
import java.io.IOException;
import java.util.UUID;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;

// Fabric 26.x 客户端双模会话层：双端模式下仅作为权威表现层，单边模式下管理本地缓存与指令
public final class DirtyShoeSession {
    // 本地载入延迟与自动保存周期常量
    public static final class Const {
        public static final int LOCAL_LOAD_DELAY_TICKS = 20; // 等待服务端握手超时后切换本地模式的延迟 tick 数
        public static final int LOCAL_AUTOSAVE_TICKS = 600; // 单边模式下异步落盘本地缓存的间隔 tick 数

        private Const() {}
    }

    private final DirtyShoeEngine engine;
    private final ClientLocalStorage storage = new ClientLocalStorage(
        FabricLoader.getInstance().getGameDir(),
        DirtyShoeClient.LOG::warn
    );
    public boolean serverSynced;
    public boolean protocolMismatch;
    private boolean localLoaded;
    private boolean dead;
    private boolean helloSent;
    private int ticks;
    private String address;
    private UUID uuid;
    private SkinMask lastSentMask;
    private DirtyShoeCodec.ClientServerPersistenceData lastLocal;

    // 绑定客户端物理引擎实例
    public DirtyShoeSession(DirtyShoeEngine engine) {
        this.engine = engine;
    }

    // 同连接重入 PLAY（如代理切换子服）时重置全部会话标志与视觉/装备缓存
    public void resetForPlayReentry() {
        serverSynced = false;
        protocolMismatch = false;
        localLoaded = false;
        dead = false;
        helloSent = false;
        ticks = 0;
        address = null;
        uuid = null;
        lastSentMask = null;
        lastLocal = null;
        engine.soil.clearSkinOnly();
        engine.climate.clear();
        engine.soil.boots = null;
        engine.soil.leggings = null;
        engine.remoteVisuals.clear();
        engine.equipment.clear();
        engine.textures.close();
        engine.teleport();
    }

    // 检查底层网络连接是否仍保持连通
    private boolean connected() {
        Minecraft mc = Minecraft.getInstance();

        return mc.getConnection() != null && mc.getConnection().getConnection().isConnected();
    }

    // 编码并发送客户端上行协议消息，通道未就绪时返回 false 以便后续重试
    public boolean send(DirtyShoeProtocol.Message message) {
        byte[] bytes;

        if (!connected() || !ClientPlayNetworking.canSend(DirtyShoePayload.TYPE)) return false;
        try {
            bytes = DirtyShoeProtocol.encode(message);
            ClientPlayNetworking.send(new DirtyShoePayload(bytes));
            return true;
        } catch (IOException | RuntimeException ex) {
            DirtyShoeClient.LOG.warn("Cannot send DirtyShoe message", ex);
            return false;
        }
    }

    // 采集已就绪皮肤的轻量遮罩，皮肤尚未采样完成时返回 null
    private SkinMask currentSkinMask() {
        if (!engine.soil.inner.sampled || !engine.soil.outer.sampled) return null;
        return SkinMask.capture(engine.soil);
    }

    // 主动向服务端发送 ClientHello 敲门包并附带可选初始皮肤遮罩
    public void sendHello() {
        SkinMask mask;

        if (protocolMismatch || !connected()) return;
        mask = currentSkinMask();
        if (send(new DirtyShoeProtocol.ClientHello(DirtyShoeProtocol.Const.PROTOCOL_VERSION, mask))) {
            helloSent = true;
            if (mask != null) lastSentMask = mask;
        }
    }

    // 在权威模式下检测皮肤采样、换肤或裤腿开关变化并轻量上报 SkinUpdate
    public void sendSkinIfChanged() {
        SkinMask mask;

        if (!serverSynced || protocolMismatch || dead || !connected()) return;
        mask = currentSkinMask();
        if (mask == null || mask.equals(lastSentMask)) return;
        if (send(new DirtyShoeProtocol.SkinUpdate(mask))) lastSentMask = mask;
    }

    // 解码并穷举分发服务端下发的全部 v2 协议消息
    public void receive(byte[] data) {
        try {
            switch (DirtyShoeProtocol.decode(data)) {
                case DirtyShoeProtocol.ServerHello hello -> handleServerHello(hello);
                case DirtyShoeProtocol.SelfState self -> handleSelfState(self);
                case DirtyShoeProtocol.RemoteVisual visual -> handleRemoteVisual(visual);
                case DirtyShoeProtocol.RemoteClear clear -> handleRemoteClear(clear);
                case DirtyShoeProtocol.ClientHello ignored -> {}
                case DirtyShoeProtocol.SkinUpdate ignored -> {}
            }
        } catch (IOException | RuntimeException ex) {
            DirtyShoeClient.LOG.warn("Invalid DirtyShoe server message", ex);
        }
    }

    // 处理服务端握手通告：版本不匹配时软降级不踢下线，版本一致时进入权威表现层模式
    private void handleServerHello(DirtyShoeProtocol.ServerHello hello) {
        if (hello.protocolVersion() != DirtyShoeProtocol.Const.PROTOCOL_VERSION) {
            if (!protocolMismatch) {
                protocolMismatch = true;
                serverSynced = false;
                localLoaded = false;
                lastLocal = null;
                lastSentMask = null;
                engine.remoteVisuals.clear();
                engine.equipment.clear();
                DirtyCommands.tellRaw(DirtyMessages.protocolMismatch(DirtyCommands.translator()));
            }
            return;
        }
        if (!serverSynced) {
            serverSynced = true;
            protocolMismatch = false;
            localLoaded = false;
            lastLocal = null;
            lastSentMask = null;
            engine.soil.clearSkinOnly();
            engine.climate.clear();
            engine.soil.boots = null;
            engine.soil.leggings = null;
            engine.equipment.serverMode();
            engine.remoteVisuals.clear();
            engine.teleport();
        }
        sendHello();
    }

    // 应用服务端下发的自身气候快照与当前地面及综合倍率指标
    private void handleSelfState(DirtyShoeProtocol.SelfState state) {
        if (!serverSynced || protocolMismatch) return;
        engine.climate.restore(state.climate());
        engine.ground = state.ground();
        engine.currentMultiplier = state.currentMultiplier();
    }

    // 应用服务端下发的自身或视野内其他玩家的可视脏污层与护甲视觉
    private void handleRemoteVisual(DirtyShoeProtocol.RemoteVisual visual) {
        Minecraft mc = Minecraft.getInstance();
        RemotePlayerState existing;

        if (!serverSynced || protocolMismatch) return;
        if (mc.player != null && mc.player.getUUID().equals(visual.playerUuid())) {
            engine.soil.armorCheck = visual.armorCheck();
            engine.soil.inner.copyVisualIfChanged(visual.innerVisual());
            engine.soil.outer.copyVisualIfChanged(visual.outerVisual());
            if (visual.bootsId() != null) engine.equipment.applyRemoteArmor(visual.bootsId(), visual.bootsVisual());
            if (visual.leggingsId() != null) engine.equipment.applyRemoteArmor(visual.leggingsId(), visual.leggingsVisual());
            engine.equipment.tick(mc);
            engine.textures.prepare(engine.soil, engine.equipment, false);
            engine.textures.rebuildLocalSkin(engine.soil);
            return;
        }
        existing = engine.remoteVisuals.get(visual.playerUuid());
        if (existing != null) existing.update(visual);
        else engine.remoteVisuals.put(visual.playerUuid(), new RemotePlayerState(visual));
    }

    // 移除指定远端玩家的视觉数据与动态贴图缓存
    private void handleRemoteClear(DirtyShoeProtocol.RemoteClear clear) {
        if (!serverSynced || protocolMismatch) return;
        engine.remoteVisuals.remove(clear.playerUuid());
        engine.textures.removePlayer(clear.playerUuid());
    }

    // 模拟步进前调用：补发敲门包、超时后载入本地缓存并处理死亡清污，返回本 tick 是否允许本地模拟
    public boolean beforeTick(Minecraft mc) {
        boolean dying;
        DirtyShoeCodec.ClientServerPersistenceData saved;

        ticks++;
        if (uuid == null && mc.player != null) {
            uuid = mc.player.getUUID();
            address = mc.getCurrentServer() != null
                ? mc.getCurrentServer().ip
                : mc.getConnection() != null
                    ? AtomicFiles.formatSocketAddress(mc.getConnection().getConnection().getRemoteAddress())
                    : "unknown";
        }
        if (!helloSent && !serverSynced && !protocolMismatch && mc.getSingleplayerServer() == null) {
            sendHello();
        }
        // 连接远端服务器等待超时未收到握手时，判定为无本模组服务端并载入客户端本地缓存
        if (!serverSynced && !protocolMismatch && !localLoaded
                && ticks >= Const.LOCAL_LOAD_DELAY_TICKS && mc.getSingleplayerServer() == null) {
            saved = storage.load(address, uuid);
            if (saved != null) {
                saved.player().applyTo(engine.soil, engine.climate);
                engine.equipment.pluginMemory.restoreEquipped(saved.boots(), saved.leggings());
            }
            localLoaded = true;
            engine.teleport();
        }
        dying = mc.player != null && mc.player.isDeadOrDying();
        if (dying && !dead) {
            engine.soil.clearSkinOnly();
            engine.climate.clear();
            engine.teleport();
        }
        dead = dying;
        return !dying && !serverSynced && !protocolMismatch && localLoaded;
    }

    // 模拟步进后调用：仅在单边模式下定期异步保存本地缓存
    public void afterTick(Minecraft mc) {
        if (!serverSynced && !protocolMismatch && localLoaded && ticks % Const.LOCAL_AUTOSAVE_TICKS == 0) {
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

    // 异步保存本地缓存，避免周期性写盘阻塞渲染线程
    private void saveLocalAsync() {
        if (!serverSynced && !protocolMismatch && localLoaded && uuid != null && address != null && lastLocal != null) {
            storage.saveAsync(address, uuid, lastLocal);
        }
    }

    // 同步保存本地缓存，确保单边模式断线前落盘完成
    private void saveLocalSync() {
        if (!serverSynced && !protocolMismatch && localLoaded && uuid != null && address != null && lastLocal != null) {
            storage.save(address, uuid, lastLocal);
        }
    }

    // 断线或关闭引擎前仅在单边模式下同步落盘本地缓存
    public void beforeDisconnect() {
        if (!serverSynced && !protocolMismatch && localLoaded) {
            captureLocal();
            saveLocalSync();
        }
    }

    // 执行单边本地指令并通过无前缀 DirtyMessages 输出反馈
    public void command(int type, double value, int level, boolean enabled) {
        DirtyMessages.Translator tr = DirtyCommands.translator();
        boolean wet;

        if (serverSynced || protocolMismatch) return;
        switch (type) {
            case DirtyCommands.LocalAction.HELP -> DirtyCommands.printMenu();
            case DirtyCommands.LocalAction.CURRENT -> DirtyCommands.printCurrent(engine);
            case DirtyCommands.LocalAction.SET_COVERAGE -> {
                engine.soil.setCoverage(value);
                DirtyCommands.tellRaw(DirtyMessages.setCoverage(tr, value));
            }
            case DirtyCommands.LocalAction.SET_CONCENTRATION -> {
                if (!engine.soil.setConcentration(value)) {
                    DirtyCommands.tellRaw(DirtyMessages.noStain(tr));
                    return;
                }
                DirtyCommands.tellRaw(DirtyMessages.setConcentration(tr, value));
            }
            case DirtyCommands.LocalAction.EFFECT_WET, DirtyCommands.LocalAction.EFFECT_DRY -> {
                wet = type == DirtyCommands.LocalAction.EFFECT_WET;
                (wet ? engine.climate.wetCommand : engine.climate.dryCommand).set(level, value);
                engine.climate.refresh();
                DirtyCommands.tellRaw(DirtyMessages.effectResult(tr, wet, level, value));
            }
            case DirtyCommands.LocalAction.ARMOR_CHECK -> {
                engine.setArmorCheck(enabled);
                // 异步保存配置文件，写盘失败时切回客户端主线程提示用户
                engine.rules.saveArmorCheckAsync(enabled).thenAccept(saved -> {
                    if (!saved) {
                        Minecraft.getInstance().execute(() -> DirtyCommands.tellRaw(DirtyMessages.saveFailed(tr)));
                    }
                });
                DirtyCommands.tellRaw(DirtyMessages.armorChanged(tr, enabled));
            }
            default -> {}
        }
    }
}
