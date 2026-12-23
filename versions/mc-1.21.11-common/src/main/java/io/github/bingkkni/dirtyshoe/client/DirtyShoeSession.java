package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.RemotePlayerState;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.physics.SurfaceRules;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.protocol.SyncFingerprint;
import io.github.bingkkni.dirtyshoe.core.server.DirtyShoeServerCore;
import io.github.bingkkni.dirtyshoe.core.session.DisconnectBarrier;
import io.github.bingkkni.dirtyshoe.core.storage.AtomicFiles;
import io.github.bingkkni.dirtyshoe.core.storage.ClientLocalStorage;
import io.github.bingkkni.dirtyshoe.server.DirtyShoeServer;
import java.io.IOException;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EquipmentSlot;

// 1.21.11 客户端会话层：生命周期绑定网络连接，协调双端协议同步、无服务端本地缓存、指令执行与断线屏障
public final class DirtyShoeSession {
    // 本地延迟载入、定期上报与本地自动保存周期常量
    public static final class Const {
        public static final int LOCAL_LOAD_DELAY_TICKS = 20; // 等待服务端握手超时后切换本地模式的延迟 tick 数
        public static final int SYNC_INTERVAL_TICKS = 10; // 双端模式下定期检查状态变动并上报的间隔 tick 数
        public static final int LOCAL_AUTOSAVE_TICKS = 600; // 单边模式下异步保存本地缓存的间隔 tick 数

        private Const() {}
    }

    private final DirtyShoeEngine engine;
    private final ClientPlatform platform;
    private final ClientLocalStorage storage;
    private final DisconnectBarrier disconnectBarrier = new DisconnectBarrier();
    public boolean serverSynced;
    private boolean restored;
    private boolean localLoaded;
    private boolean dead;
    private int ticks;
    private String address;
    private UUID uuid;
    private DirtyShoeCodec.ClientServerPersistenceData lastLocal;
    private byte[] lastUpload;
    private SyncFingerprint lastFingerprint;
    private String lastBoots;
    private String lastLegs;

    // 绑定物理引擎与平台适配器并初始化本地缓存存储
    public DirtyShoeSession(DirtyShoeEngine engine, ClientPlatform platform) {
        this.engine = engine;
        this.platform = platform;
        this.storage = new ClientLocalStorage(platform.gameDir(), ClientRuntime.LOG::warn);
    }

    // 远端多人断线时将关闭操作暂挂到断线屏障（单人集成服改由 beforeDisconnect 直接投递）
    public boolean deferDisconnect(Runnable close) {
        if (Minecraft.getInstance().getSingleplayerServer() != null) return false;
        if (!serverSynced || !restored || dead || !connected()) return false;
        return disconnectBarrier.defer(
            close,
            () -> flush(true),
            () -> send(new DirtyShoeProtocol.ClientHello(DirtyShoeProtocol.Const.PROTOCOL_VERSION))
        );
    }

    // 判断当前是否正处于等待服务端确认断线的屏障期
    public boolean disconnectPending() {
        return disconnectBarrier.pending();
    }

    // 每客户端 tick 驱动断线屏障状态检查
    public void tickDisconnect() {
        disconnectBarrier.tick(connected(), Minecraft.getInstance()::execute);
    }

    // 检查底层网络连接是否仍处于活跃连通状态
    private boolean connected() {
        Minecraft mc = Minecraft.getInstance();

        return mc.getConnection() != null && mc.getConnection().getConnection().isConnected();
    }

    // 编码协议消息并通过当前平台通道发送给服务端
    public void send(DirtyShoeProtocol.Message message) {
        if (!connected() || !platform.canSendToServer()) return;
        try {
            platform.sendToServer(DirtyShoeProtocol.encode(message));
        } catch (IOException | RuntimeException ex) {
            ClientRuntime.LOG.warn("Cannot send DirtyShoe state", ex);
        }
    }

    // 解码并穷举分发服务端下发的所有 DirtyShoe 协议消息
    public void receive(byte[] data) {
        try {
            switch (DirtyShoeProtocol.decode(data)) {
                case DirtyShoeProtocol.ServerHello hello -> handleServerHello(hello);
                case DirtyShoeProtocol.RestoreSelf restore -> handleRestoreSelf(restore);
                case DirtyShoeProtocol.ArmorData armor -> handleArmorData(armor);
                case DirtyShoeProtocol.RemoteVisual visual -> handleRemoteVisual(visual);
                case DirtyShoeProtocol.RemoteClear clear -> handleRemoteClear(clear);
                case DirtyShoeProtocol.CommandResult result -> handleCommandResult(result);
                case DirtyShoeProtocol.ClientHello ignored -> {}
                case DirtyShoeProtocol.SyncSelf ignored -> {}
                case DirtyShoeProtocol.CommandAction ignored -> {}
            }
        } catch (IOException | RuntimeException ex) {
            ClientRuntime.LOG.warn("Invalid DirtyShoe server message", ex);
        }
    }

    // 处理服务端握手通告：校验协议版本、切入双端同步模式并回复客户端握手包
    private void handleServerHello(DirtyShoeProtocol.ServerHello hello) {
        if (hello.protocolVersion() != DirtyShoeProtocol.Const.PROTOCOL_VERSION) {
            Minecraft.getInstance().getConnection().getConnection().disconnect(
                Component.literal(DirtyShoeServerCore.Const.REQUIRED_MOD_REASON)
            );
            return;
        }
        if (!serverSynced) {
            // 首次进入服务端同步模式时清空单边状态，等待服务端下发权威快照
            serverSynced = true;
            restored = false;
            localLoaded = false;
            lastLocal = null;
            lastUpload = null;
            lastFingerprint = null;
            engine.soil.clearSkinOnly();
            engine.climate.clear();
            engine.soil.boots = null;
            engine.soil.leggings = null;
            engine.equipment.serverMode();
            engine.remoteVisuals.clear();
            engine.teleport();
        }
        send(new DirtyShoeProtocol.ClientHello(DirtyShoeProtocol.Const.PROTOCOL_VERSION));
    }

    // 应用服务端下发的自身权威状态与已穿戴护甲水合数据，同时解除断线确认屏障
    private void handleRestoreSelf(DirtyShoeProtocol.RestoreSelf restore) {
        if (!serverSynced) return;
        restore.playerData().applyTo(engine.soil, engine.climate);
        for (var entry : restore.armorById().entrySet()) {
            engine.equipment.hydrate(entry.getKey(), entry.getValue());
        }
        restored = true;
        lastFingerprint = null;
        engine.teleport();
        disconnectBarrier.acknowledge();
    }

    // 增量水合服务端下发的单件护甲脏污数据
    private void handleArmorData(DirtyShoeProtocol.ArmorData armor) {
        if (serverSynced) engine.equipment.hydrate(armor.armorId(), armor.soil());
    }

    // 创建或就地更新指定远端玩家的视觉脏污状态
    private void handleRemoteVisual(DirtyShoeProtocol.RemoteVisual visual) {
        RemotePlayerState existing;

        if (!serverSynced) return;
        existing = engine.remoteVisuals.get(visual.playerUuid());
        if (existing != null) existing.update(visual);
        else engine.remoteVisuals.put(visual.playerUuid(), new RemotePlayerState(visual));
    }

    // 清除指定远端玩家的视觉数据与动态贴图缓存
    private void handleRemoteClear(DirtyShoeProtocol.RemoteClear clear) {
        if (!serverSynced) return;
        engine.remoteVisuals.remove(clear.playerUuid());
        engine.textures.removePlayer(clear.playerUuid());
    }

    // 处理服务端返回的指令鉴权结果：放行则在本地生效并立即回传，拒绝则输出本地化提示
    private void handleCommandResult(DirtyShoeProtocol.CommandResult result) {
        if (!serverSynced) return;
        if (result.success()) {
            if (apply(result.actionType(), result.doubleValue(), result.intValue(), result.boolValue())) {
                flush(false);
            }
        } else {
            DirtyCommands.tell(
                DirtyShoeServerCore.Const.DENIED.equals(result.message())
                    ? DirtyCommands.tr("dirtyshoe.command.denied")
                    : result.message()
            );
        }
    }

    // 模拟步进前调用：检测握手超时并加载无服务端本地缓存、处理死亡清污，返回本 tick 是否允许继续模拟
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
        // 加入非集成服一段时间仍未收到 ServerHello，则判定服务端未安装本模组，回退加载客户端本地缓存
        if (!serverSynced && !localLoaded && ticks >= Const.LOCAL_LOAD_DELAY_TICKS && mc.getSingleplayerServer() == null) {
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
        return !disconnectBarrier.pending() && !dying && (serverSynced ? restored : localLoaded);
    }

    // 模拟步进后调用：双端模式检测穿戴变动或定周期上报，单边模式定期异步落盘本地缓存
    public void afterTick(Minecraft mc) {
        boolean changed;
        String bid;
        String lid;
        EquipmentTracker.Piece boots;
        EquipmentTracker.Piece legs;

        if (serverSynced && restored) {
            boots = engine.equipment.equipped(mc.player.getItemBySlot(EquipmentSlot.FEET));
            legs = engine.equipment.equipped(mc.player.getItemBySlot(EquipmentSlot.LEGS));
            bid = boots == null ? null : boots.id();
            lid = legs == null ? null : legs.id();
            changed = !Objects.equals(bid, lastBoots) || !Objects.equals(lid, lastLegs);
            if (changed || ticks % Const.SYNC_INTERVAL_TICKS == 0) flush(changed);
            lastBoots = bid;
            lastLegs = lid;
        } else if (localLoaded && ticks % Const.LOCAL_AUTOSAVE_TICKS == 0) {
            captureLocal();
            saveLocalAsync();
        }
    }

    // 通过去重指纹判断变化并将最新皮肤、气候与穿戴护甲状态上传到服务端
    public void flush(boolean force) {
        byte[] bytes;
        String bid;
        String lid;
        Minecraft mc = Minecraft.getInstance();
        EquipmentTracker.Piece boots;
        EquipmentTracker.Piece legs;
        SoilLayer bootsSoil;
        SoilLayer legsSoil;
        Climate.Snapshot climateSnapshot;
        SyncFingerprint fingerprint;

        if (!serverSynced || !restored || dead || mc.player == null || !connected()) return;
        boots = engine.equipment.equipped(mc.player.getItemBySlot(EquipmentSlot.FEET));
        legs = engine.equipment.equipped(mc.player.getItemBySlot(EquipmentSlot.LEGS));
        bid = boots == null ? null : boots.id();
        lid = legs == null ? null : legs.id();
        bootsSoil = engine.equipment.upload(boots);
        legsSoil = engine.equipment.upload(legs);
        climateSnapshot = engine.climate.snapshot();
        fingerprint = SyncFingerprint.capture(engine.soil, climateSnapshot, bid, bootsSoil, lid, legsSoil);
        if (!force && lastUpload != null && fingerprint.equals(lastFingerprint)) return;
        try {
            bytes = DirtyShoeProtocol.encode(new DirtyShoeProtocol.SyncSelf(
                new DirtyShoeCodec.PlayerPersistenceData(
                    DirtyShoeCodec.copyLayer(engine.soil.inner),
                    DirtyShoeCodec.copyLayer(engine.soil.outer),
                    climateSnapshot,
                    engine.soil.armorCheck,
                    engine.soil.contacts(),
                    engine.soil.dustBudget(),
                    engine.soil.stainBudget(0),
                    engine.soil.stainBudget(1)
                ),
                bid, bootsSoil, lid, legsSoil
            ));
            if (force || !Arrays.equals(bytes, lastUpload)) {
                if (platform.canSendToServer()) {
                    platform.sendToServer(bytes);
                    lastUpload = bytes;
                    lastFingerprint = fingerprint;
                }
            } else {
                lastFingerprint = fingerprint;
            }
        } catch (IOException | RuntimeException ex) {
            ClientRuntime.LOG.warn("Cannot upload DirtyShoe state", ex);
        }
    }

    // 捕获单边模式下的玩家与已穿戴护甲快照供本地持久化使用
    private void captureLocal() {
        DirtyShoeCodec.EquippedArmorSnapshot[] equipped = engine.equipment.pluginMemory.exportEquipped();

        lastLocal = new DirtyShoeCodec.ClientServerPersistenceData(
            DirtyShoeCodec.PlayerPersistenceData.capture(engine.soil, engine.climate),
            equipped[0],
            equipped[1]
        );
    }

    // 异步保存本地缓存，避免周期性写盘引起画面掉帧
    private void saveLocalAsync() {
        if (!serverSynced && localLoaded && uuid != null && address != null && lastLocal != null) {
            storage.saveAsync(address, uuid, lastLocal);
        }
    }

    // 同步保存本地缓存，确保断开服务器前数据完整写盘
    private void saveLocalSync() {
        if (!serverSynced && localLoaded && uuid != null && address != null && lastLocal != null) {
            storage.save(address, uuid, lastLocal);
        }
    }

    // 断线或退世界前的最终状态刷写：单人集成服直接投递至服务端主线程，多人则强制网络发包，单边则同步落盘
    public void beforeDisconnect() {
        byte[] bytes;
        UUID playerId;
        Minecraft mc;
        EquipmentTracker.Piece boots;
        EquipmentTracker.Piece legs;

        if (serverSynced) {
            mc = Minecraft.getInstance();
            if (mc.getSingleplayerServer() != null && restored && !dead && mc.player != null) {
                boots = engine.equipment.equipped(mc.player.getItemBySlot(EquipmentSlot.FEET));
                legs = engine.equipment.equipped(mc.player.getItemBySlot(EquipmentSlot.LEGS));
                try {
                    bytes = DirtyShoeProtocol.encode(new DirtyShoeProtocol.SyncSelf(
                        DirtyShoeCodec.PlayerPersistenceData.capture(engine.soil, engine.climate),
                        boots == null ? null : boots.id(),
                        engine.equipment.upload(boots),
                        legs == null ? null : legs.id(),
                        engine.equipment.upload(legs)
                    ));
                    if (!Arrays.equals(bytes, lastUpload)) {
                        lastUpload = bytes;
                        playerId = mc.player.getUUID();
                        // 单人退出时内存通道可能先关，直接派发给集成服务端线程执行最终落盘
                        mc.getSingleplayerServer().execute(() -> {
                            DirtyShoeServer adapter = DirtyShoeServer.get(mc.getSingleplayerServer());
                            if (adapter != null) adapter.core.onFinalPlayerSync(playerId, bytes);
                        });
                    }
                } catch (IOException | RuntimeException ex) {
                    ClientRuntime.LOG.warn("Cannot flush singleplayer DirtyShoe state", ex);
                }
            } else {
                flush(true);
            }
        } else if (localLoaded) {
            captureLocal();
            saveLocalSync();
        }
    }

    // 处理玩家发出的指令动作：双端模式下提交服务端鉴权，单边模式下直接在本地生效
    public void command(byte type, double value, int level, boolean enabled) {
        if (serverSynced) {
            if (!restored) {
                DirtyCommands.tell(DirtyCommands.tr("dirtyshoe.command.wait_sync"));
                return;
            }
            send(new DirtyShoeProtocol.CommandAction(type, value, level, enabled));
        } else {
            apply(type, value, level, enabled);
        }
    }

    // 在本地引擎实际应用已通过鉴权的指令动作，返回是否修改了需同步的状态
    private boolean apply(byte type, double value, int level, boolean enabled) {
        String name;

        return switch (type) {
            case DirtyShoeProtocol.Action.HELP -> {
                DirtyCommands.printHelp();
                yield false;
            }
            case DirtyShoeProtocol.Action.CURRENT -> {
                DirtyCommands.printCurrent(engine);
                yield false;
            }
            case DirtyShoeProtocol.Action.SET_COVERAGE -> {
                engine.soil.setCoverage(value);
                engine.equipment.markEquippedModified();
                DirtyCommands.tell(DirtyCommands.tr("dirtyshoe.command.set_coverage", SurfaceRules.pct(value)));
                yield true;
            }
            case DirtyShoeProtocol.Action.SET_CONCENTRATION -> {
                if (!engine.soil.setConcentration(value)) {
                    DirtyCommands.tell(DirtyCommands.tr("dirtyshoe.command.no_stain"));
                    yield false;
                }
                engine.equipment.markEquippedModified();
                DirtyCommands.tell(DirtyCommands.tr("dirtyshoe.command.set_concentration", SurfaceRules.pct(value)));
                yield true;
            }
            case DirtyShoeProtocol.Action.EFFECT_WET, DirtyShoeProtocol.Action.EFFECT_DRY -> {
                (type == DirtyShoeProtocol.Action.EFFECT_WET ? engine.climate.wetCommand : engine.climate.dryCommand).set(level, value);
                engine.climate.refresh();
                name = DirtyCommands.tr(type == DirtyShoeProtocol.Action.EFFECT_WET ? "effect.dirtyshoe.wet" : "effect.dirtyshoe.dry");
                if (level == 0) {
                    DirtyCommands.tell(DirtyCommands.tr("dirtyshoe.command.effect_cleared", name));
                } else {
                    DirtyCommands.tell(DirtyCommands.tr(
                        "dirtyshoe.command.effect_set",
                        name,
                        level,
                        value < 0.0
                            ? DirtyCommands.tr("dirtyshoe.duration.permanent")
                            : DirtyCommands.tr("dirtyshoe.duration.seconds", (long) Math.ceil(value))
                    ));
                }
                yield true;
            }
            case DirtyShoeProtocol.Action.ARMOR_CHECK -> {
                engine.setArmorCheck(enabled);
                // 异步保存配置文件，仅失败时切回主线程向聊天栏发出提醒
                engine.rules.saveArmorCheckAsync(enabled).thenAccept(saved -> {
                    if (!saved) {
                        Minecraft.getInstance().execute(() -> DirtyCommands.tell(DirtyCommands.tr("dirtyshoe.command.save_failed")));
                    }
                });
                DirtyCommands.tell(DirtyCommands.tr(enabled ? "dirtyshoe.command.armor_enabled" : "dirtyshoe.command.armor_disabled"));
                yield true;
            }
            default -> false;
        };
    }
}
