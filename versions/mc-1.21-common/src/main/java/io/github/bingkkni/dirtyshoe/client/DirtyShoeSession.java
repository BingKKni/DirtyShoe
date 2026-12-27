package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.core.physics.RemotePlayerState;
import io.github.bingkkni.dirtyshoe.core.physics.SkinMask;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.session.DirtyMessages;
import io.github.bingkkni.dirtyshoe.core.storage.AtomicFiles;
import io.github.bingkkni.dirtyshoe.core.storage.ClientLocalStorage;
import java.io.IOException;
import java.util.UUID;
import net.minecraft.client.Minecraft;

// 1.21 客户端双模会话层：双端协议一致时切为权威表现层，版本不匹配软降级，无模组服回退本地模拟与缓存
public final class DirtyShoeSession {
    // 本地延迟载入与自动保存周期常量
    public static final class Const {
        public static final int LOCAL_LOAD_DELAY_TICKS = 20; // 等待服务端握手超时后切换单边模式的延迟 tick 数
        public static final int LOCAL_AUTOSAVE_TICKS = 600; // 单边模式下异步保存本地缓存的间隔 tick 数

        private Const() {}
    }

    private static final SoilLayer EMPTY_LAYER = new SoilLayer(); // 清理旧护甲缓存时复用的只读空层

    private final DirtyShoeEngine engine;
    private final ClientPlatform platform;
    private final ClientLocalStorage storage;
    public boolean serverSynced;
    public boolean protocolMismatch;
    private boolean localLoaded;
    private boolean helloSent;
    private boolean dead;
    private int ticks;
    private String address;
    private String selfBootsId;
    private String selfLeggingsId;
    private UUID uuid;
    private SkinMask lastSentMask;
    private DirtyShoeCodec.ClientServerPersistenceData lastLocal;

    // 绑定物理引擎与平台适配器并初始化单边模式本地缓存存储
    public DirtyShoeSession(DirtyShoeEngine engine, ClientPlatform platform) {
        this.engine = engine;
        this.platform = platform;
        this.storage = new ClientLocalStorage(platform.gameDir(), ClientRuntime.LOG::warn);
    }

    // 进入或代理重入 PLAY 阶段时清空会话标志并主动发握手敲门
    public void onPlayEnter() {
        serverSynced = false;
        protocolMismatch = false;
        localLoaded = false;
        helloSent = false;
        dead = false;
        ticks = 0;
        address = null;
        selfBootsId = null;
        selfLeggingsId = null;
        uuid = null;
        lastSentMask = null;
        lastLocal = null;
        sendHelloIfReady();
    }

    // 判断当前底层网络连接是否活跃
    private boolean connected() {
        Minecraft mc = Minecraft.getInstance();

        return mc.getConnection() != null && mc.getConnection().getConnection().isConnected();
    }

    // 编码并发送上行 v2 协议消息
    private boolean send(DirtyShoeProtocol.Message message) {
        if (!connected() || !platform.canSendToServer()) return false;
        try {
            platform.sendToServer(DirtyShoeProtocol.encode(message));
            return true;
        } catch (IOException | RuntimeException ex) {
            ClientRuntime.LOG.warn("Cannot send DirtyShoe message", ex);
            return false;
        }
    }

    // 在客户端皮肤内外层均采样完成时提取轻量皮肤遮罩
    private SkinMask currentSkinMask() {
        if (!engine.soil.inner.sampled || !engine.soil.outer.sampled) return null;
        return SkinMask.capture(engine.soil);
    }

    // 在通道就绪时主动发送 ClientHello 敲门包
    private void sendHelloIfReady() {
        SkinMask mask;

        if (!connected() || !platform.canSendToServer()) return;
        mask = currentSkinMask();
        if (send(new DirtyShoeProtocol.ClientHello(DirtyShoeProtocol.Const.PROTOCOL_VERSION, mask))) {
            helloSent = true;
            lastSentMask = mask;
        }
    }

    // 在权威模式下按需上报皮肤遮罩或裤腿外层显示开关变更
    public void sendSkinMaskIfChanged() {
        SkinMask mask;

        if (!serverSynced || protocolMismatch) return;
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
            ClientRuntime.LOG.warn("Invalid DirtyShoe server message", ex);
        }
    }

    // 处理服务端握手通告：版本不匹配时软降级绝不踢下线，版本一致时切入权威表现层模式
    private void handleServerHello(DirtyShoeProtocol.ServerHello hello) {
        SkinMask mask;

        if (hello.protocolVersion() != DirtyShoeProtocol.Const.PROTOCOL_VERSION) {
            protocolMismatch = true;
            serverSynced = false;
            localLoaded = false;
            lastLocal = null;
            DirtyCommands.rawLine(DirtyMessages.protocolMismatch(DirtyCommands.CLIENT_TR));
            return;
        }
        if (!serverSynced) {
            serverSynced = true;
            protocolMismatch = false;
            localLoaded = false;
            lastLocal = null;
            lastSentMask = null;
            selfBootsId = null;
            selfLeggingsId = null;
            engine.soil.clearSkinOnly();
            engine.climate.clear();
            engine.soil.boots = null;
            engine.soil.leggings = null;
            engine.equipment.serverMode();
            engine.remoteVisuals.clear();
            engine.teleport();
        }
        mask = currentSkinMask();
        if (send(new DirtyShoeProtocol.ClientHello(DirtyShoeProtocol.Const.PROTOCOL_VERSION, mask))) {
            helloSent = true;
            lastSentMask = mask;
        }
    }

    // 应用服务端下发的自身气候快照、地面倍率与综合倍率
    private void handleSelfState(DirtyShoeProtocol.SelfState self) {
        if (!serverSynced || protocolMismatch) return;
        engine.climate.restore(self.climate());
        engine.ground = self.ground();
        engine.currentMultiplier = self.currentMultiplier();
    }

    // 应用服务端下发的自身或远端玩家视觉脏污包并即时刷新本地动态皮肤
    private void handleRemoteVisual(DirtyShoeProtocol.RemoteVisual visual) {
        Minecraft mc = Minecraft.getInstance();
        RemotePlayerState existing;

        if (!serverSynced || protocolMismatch) return;
        if (mc.player != null && visual.playerUuid().equals(mc.player.getUUID())) {
            engine.soil.armorCheck = visual.armorCheck();
            engine.soil.inner.copyVisualIfChanged(visual.innerVisual());
            engine.soil.outer.copyVisualIfChanged(visual.outerVisual());
            if (visual.bootsId() != null && visual.bootsVisual() != null) {
                engine.equipment.applyRemoteArmor(visual.bootsId(), visual.bootsVisual());
                selfBootsId = visual.bootsId();
            } else if (selfBootsId != null) {
                engine.equipment.applyRemoteArmor(selfBootsId, EMPTY_LAYER);
                selfBootsId = null;
            }
            if (visual.leggingsId() != null && visual.leggingsVisual() != null) {
                engine.equipment.applyRemoteArmor(visual.leggingsId(), visual.leggingsVisual());
                selfLeggingsId = visual.leggingsId();
            } else if (selfLeggingsId != null) {
                engine.equipment.applyRemoteArmor(selfLeggingsId, EMPTY_LAYER);
                selfLeggingsId = null;
            }
            engine.textures.rebuildLocalSkin(engine.soil);
            return;
        }
        existing = engine.remoteVisuals.get(visual.playerUuid());
        if (existing != null) existing.update(visual);
        else engine.remoteVisuals.put(visual.playerUuid(), new RemotePlayerState(visual));
    }

    // 清除指定远端玩家的视觉脏污状态与动态贴图缓存
    private void handleRemoteClear(DirtyShoeProtocol.RemoteClear clear) {
        if (!serverSynced || protocolMismatch) return;
        engine.remoteVisuals.remove(clear.playerUuid());
        engine.textures.removePlayer(clear.playerUuid());
    }

    // 每客户端 tick 检查握手补发、单边本地缓存延迟载入与死亡清污，返回是否允许执行本地物理模拟
    public boolean beforeTick(Minecraft mc) {
        boolean dying;
        DirtyShoeCodec.ClientServerPersistenceData saved;

        ticks++;
        if (uuid == null) {
            uuid = mc.player.getUUID();
            address = mc.getCurrentServer() != null
                ? mc.getCurrentServer().ip
                : AtomicFiles.formatSocketAddress(mc.getConnection().getConnection().getRemoteAddress());
        }
        if (serverSynced || protocolMismatch) return false;
        if (!helloSent && platform.canSendToServer()) sendHelloIfReady();
        // 非单人服等待握手超时仍未响应时切换为单边模式并读取本地缓存
        if (!localLoaded && ticks >= Const.LOCAL_LOAD_DELAY_TICKS && mc.getSingleplayerServer() == null) {
            saved = storage.load(address, uuid);
            if (saved != null) {
                saved.player().applyTo(engine.soil, engine.climate);
                engine.equipment.pluginMemory.restoreEquipped(saved.boots(), saved.leggings());
            }
            localLoaded = true;
            engine.teleport();
        }
        dying = mc.player.isDeadOrDying();
        if (dying && !dead) {
            engine.soil.clearSkinOnly();
            engine.climate.clear();
            engine.teleport();
        }
        dead = dying;
        return !dying && localLoaded;
    }

    // 单边模拟步进后按周期异步保存本地缓存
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

    // 异步保存单边模式本地缓存
    private void saveLocalAsync() {
        if (!serverSynced && !protocolMismatch && localLoaded && uuid != null && address != null && lastLocal != null) {
            storage.saveAsync(address, uuid, lastLocal);
        }
    }

    // 断开连接或代理切子服前同步保存处于活跃状态的单边本地缓存
    public void saveLocalIfActive() {
        if (!serverSynced && !protocolMismatch && localLoaded && uuid != null && address != null) {
            captureLocal();
            if (lastLocal != null) storage.save(address, uuid, lastLocal);
        }
    }

    // 在单边模式下本地执行 /dirtyshoe 指令并输出共享无前缀文本
    public void commandLocal(int action, double value, int level, boolean enabled) {
        boolean wet;

        if (serverSynced || protocolMismatch) {
            DirtyCommands.rawLine(DirtyMessages.waitSync(DirtyCommands.CLIENT_TR));
            return;
        }
        switch (action) {
            case DirtyCommands.Action.HELP -> DirtyCommands.printHelp();
            case DirtyCommands.Action.CURRENT -> DirtyCommands.printCurrent(engine);
            case DirtyCommands.Action.SET_COVERAGE -> {
                engine.soil.setCoverage(value);
                DirtyCommands.rawLine(DirtyMessages.setCoverage(DirtyCommands.CLIENT_TR, value));
            }
            case DirtyCommands.Action.SET_CONCENTRATION -> {
                if (!engine.soil.setConcentration(value)) {
                    DirtyCommands.rawLine(DirtyMessages.noStain(DirtyCommands.CLIENT_TR));
                    return;
                }
                DirtyCommands.rawLine(DirtyMessages.setConcentration(DirtyCommands.CLIENT_TR, value));
            }
            case DirtyCommands.Action.EFFECT_WET, DirtyCommands.Action.EFFECT_DRY -> {
                wet = action == DirtyCommands.Action.EFFECT_WET;

                (wet ? engine.climate.wetCommand : engine.climate.dryCommand).set(level, value);
                engine.climate.refresh();
                DirtyCommands.rawLine(DirtyMessages.effectResult(DirtyCommands.CLIENT_TR, wet, level, value));
            }
            case DirtyCommands.Action.ARMOR_CHECK -> {
                engine.setArmorCheck(enabled);
                engine.rules.saveArmorCheckAsync(enabled).thenAccept(saved -> {
                    if (!saved) {
                        Minecraft.getInstance().execute(() ->
                            DirtyCommands.rawLine(DirtyMessages.saveFailed(DirtyCommands.CLIENT_TR)));
                    }
                });
                DirtyCommands.rawLine(DirtyMessages.armorChanged(DirtyCommands.CLIENT_TR, enabled));
            }
            default -> {}
        }
    }
}
