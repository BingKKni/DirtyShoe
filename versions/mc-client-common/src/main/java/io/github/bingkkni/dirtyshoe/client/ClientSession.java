package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.core.physics.MediumContact;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.session.ClientSessionState;
import io.github.bingkkni.dirtyshoe.core.session.DirtyMessages;
import io.github.bingkkni.dirtyshoe.core.storage.AtomicFiles;
import io.github.bingkkni.dirtyshoe.core.storage.ClientLocalStorage;
import java.io.IOException;
import java.nio.file.Path;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;

// 各版本共用的客户端会话适配器，负责模式切换、消息分发和单边进度载入
public abstract class ClientSession extends ClientSessionState {
    protected final DirtyShoeEngine engine;
    private final Logger log;

    // 引擎与存储共用同一份皮肤、气候和装备追踪状态
    protected ClientSession(DirtyShoeEngine engine, Path gameDir, Logger log) {
        super(new ClientLocalStorage(gameDir, log::warn), engine.soil, engine.climate, engine.equipment.pluginMemory);
        this.engine = engine;
        this.log = log;
    }

    // 由加载器检查通道可用性并提交上行消息
    protected abstract boolean sendBytes(Connection connection, byte[] bytes);

    // 只有当前 PLAY 连接可上行，通道协商期间允许调用方重试
    @Override
    public final boolean send(DirtyShoeProtocol.Message message) {
        var handler = Minecraft.getInstance().getConnection();

        if (handler == null || !handler.getConnection().isConnected() || handler.getConnection().getPacketListener() != handler) {
            return false;
        }
        try {
            return sendBytes(handler.getConnection(), DirtyShoeProtocol.encode(message));
        } catch (IOException | RuntimeException ex) {
            log.warn("Cannot send DirtyShoe message", ex);
            return false;
        }
    }

    // 有独立通道协商的加载器可在处理早到握手前报告传输失配
    void checkTransport(Connection connection) {}

    // 仅在本次 PLAY 首次进入失配状态时提示，保留可随语言切换的组件
    @Override
    protected final void warnMismatch(int serverProtocol) {
        LocalPlayer player = Minecraft.getInstance().player;
        Component message = ProtocolWarning.message(serverProtocol);

        if (player != null && message != null) DirtyShoeSession.showChat(player, message);
    }

    // 清除旧模式的动态贴图、护甲绑定、远端玩家与环境指标
    @Override
    protected void resetDisplay() {
        if (!serverSynced) engine.applyLocalArmorCheck(engine.rules.armorCheck());
        engine.showHudEffects = engine.rules.showHudEffects();
        engine.particles.clear();
        if (serverSynced) engine.equipment.serverMode();
        else engine.equipment.clear();
        engine.ground = 1.0;
        engine.rain = 0.0;
        engine.currentMultiplier = 1.0;
        engine.dirtRateMultiplier = engine.rules.dirtRateMultiplier();
        engine.inWater = false;
        engine.inLava = false;
        engine.contact = MediumContact.Const.EMPTY;
        engine.teleport();
        engine.textures.close();
    }

    // 只有有效握手后才接受权威快照，有限效果时长只读取服务端下发值
    final void receive(DirtyShoeProtocol.Message message) {
        if (message instanceof DirtyShoeProtocol.ServerHello hello) {
            handleServerHello(hello);
        } else if (serverSynced) {
            if (message instanceof DirtyShoeProtocol.SelfState state) {
                engine.climate.restore(state.climate());
                engine.climate.setScoped(state.scopedWet(), state.scopedDry());
                engine.ground = state.ground();
                engine.currentMultiplier = state.currentMultiplier();
                engine.dirtRateMultiplier = state.dirtRateMultiplier();
                engine.showHudEffects = state.showHudEffects();
            } else if (message instanceof DirtyShoeProtocol.ClientFeaturePolicy policy) {
                handleFeaturePolicy(policy);
            } else if (message instanceof DirtyShoeProtocol.RemoteVisual visual) {
                handleRemoteVisual(visual);
            } else if (message instanceof DirtyShoeProtocol.RemoteClear clear) {
                engine.particles.remove(clear.playerUuid());
                engine.textures.removePlayer(clear.playerUuid());
            }
        }
    }

    // 自身快照按服务端护甲标识绑定，其余玩家按 UUID 独立更新
    private void handleRemoteVisual(DirtyShoeProtocol.RemoteVisual visual) {
        var player = Minecraft.getInstance().player;

        if (player != null && player.getUUID().equals(visual.playerUuid())) {
            engine.setArmorCheck(visual.armorCheck());
            engine.soil.inner.copyVisualIfChanged(visual.innerVisual());
            engine.soil.outer.copyVisualIfChanged(visual.outerVisual());
            engine.equipment.applySelfArmor(engine.soil, visual);
            return;
        }
        engine.particles.update(visual);
    }

    // 仅在等待超时后绑定当前服务器与玩家，切服时不能用新地址保存旧进度
    public final boolean beforeTick(Minecraft mc) {
        if (needsLocalLoad(mc.getSingleplayerServer() != null)) {
            loadLocal(mc.getCurrentServer() != null ? mc.getCurrentServer().ip
                : AtomicFiles.formatSocketAddress(mc.getConnection().getConnection().getRemoteAddress()), mc.player.getUUID(), engine.rules.armorCheck());
            engine.teleport();
        }
        return simulateLocal(mc.player.isDeadOrDying(), engine::teleport);
    }

    // 在单边模式下本地执行 /dirtyshoe 指令并输出共享无前缀文本
    final void commandLocal(int action, double value, int level, boolean enabled) {
        if (!runLocalCommand(() -> executeLocal(action, value, level, enabled))) {
            DirtyCommands.rawLine(DirtyMessages.waitSync(DirtyCommands.CLIENT_TR));
        }
    }

    // 只访问已完成载入的本地模拟状态
    private void executeLocal(int action, double value, int level, boolean enabled) {
        boolean wet;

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

                (wet ? engine.climate.wetCommand : engine.climate.dryCommand).set(level, value, enabled);
                engine.climate.refresh();
                DirtyCommands.rawLine(DirtyMessages.effectResult(DirtyCommands.CLIENT_TR, wet, level, value));
            }
            case DirtyCommands.Action.ARMOR_CHECK -> {
                engine.applyLocalArmorCheck(enabled);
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
