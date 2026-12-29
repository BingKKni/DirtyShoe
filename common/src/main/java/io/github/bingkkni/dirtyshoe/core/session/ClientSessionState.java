package io.github.bingkkni.dirtyshoe.core.session;

import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.SkinMask;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.storage.ClientLocalStorage;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

// 单次 PLAY 的握手、单边存档与权威接管边界，不依赖游戏客户端
public abstract class ClientSessionState {
    // 单边回退与存档周期
    public static final class Const {
        public static final int LOCAL_LOAD_DELAY_TICKS = 20; // 等待服务端握手后再载入本地记录的延迟
        public static final int LOCAL_AUTOSAVE_TICKS = 600; // 单边模式异步落盘间隔

        private Const() {}
    }

    // 按 PLAY 监听器归属早到握手，若未进入世界就断开则不持有失效监听器
    public static final class Handshakes<T> {
        private final Map<T, DirtyShoeProtocol.ServerHello> early = new WeakHashMap<>();

        // 首次失配后锁定该监听器的通告，乱序的兼容握手不能重启同步
        public void remember(T listener, DirtyShoeProtocol.Message message) {
            if (message instanceof DirtyShoeProtocol.ServerHello hello && hello.protocolVersion() > 0) {
                early.merge(listener, hello, (old, next) -> old.protocolVersion() == DirtyShoeProtocol.Const.PROTOCOL_VERSION ? next : old);
            }
        }

        // 只在对应监听器加入世界后消费一次，协议不匹配时不得先发敲门包
        public void join(T listener, ClientSessionState session) {
            DirtyShoeProtocol.ServerHello hello = early.remove(listener);

            if (hello == null) session.sendHello();
            else session.handleServerHello(hello);
        }
    }

    private final ClientLocalStorage storage;
    private final SoilState soil;
    private final Climate climate;
    private final PluginArmorMemory armor;
    private int ticks;
    public boolean serverSynced;
    public boolean protocolMismatch;
    private boolean helloPending = true;
    private boolean dead;
    private boolean resetArmorOverrideOnLoad;
    private String address;
    private UUID uuid;
    private SkinMask lastSentMask;

    // 绑定本次连接使用的玩家状态和本地记录存储
    protected ClientSessionState(ClientLocalStorage storage, SoilState soil, Climate climate, PluginArmorMemory armor) {
        this.storage = storage;
        this.soil = soil;
        this.climate = climate;
        this.armor = armor;
    }

    // 通道未声明时跳过遮罩构造和编码，避免在无模组服反复分配
    protected abstract boolean canSend();

    // 发送失败时返回假，允许下次重试
    public abstract boolean send(DirtyShoeProtocol.Message message);

    // 切换模式后清理游戏侧的缓存、运动基点和显示指标
    protected abstract void resetDisplay();

    // 将对端协议号交给客户端区分高低版本提示
    protected abstract void warnMismatch(int serverProtocol);

    // 服务端已接管或协议不兼容时都禁用本地模拟
    public final boolean isServerHandled() {
        return serverSynced || protocolMismatch;
    }

    // 仅在当前玩家本地进度载入完成后允许查询和修改
    public final boolean isLocalLoaded() {
        return uuid != null;
    }

    // 本地配置提前接管时，延迟加载不得恢复旧存档中的护甲覆写
    public final void markLocalArmorOverrideCleared() {
        if (!isServerHandled() && !isLocalLoaded()) resetArmorOverrideOnLoad = true;
    }

    // 在执行时检查模式，防止握手等待期间的修改被存档覆盖
    protected final boolean runLocalCommand(Runnable command) {
        if (isServerHandled() || !isLocalLoaded()) return false;
        command.run();
        return true;
    }

    // 皮肤未完成采样时允许先握手，待采样成功再补发遮罩
    private SkinMask currentMask() {
        return soil.inner.sampled && soil.outer.sampled ? SkinMask.capture(soil) : null;
    }

    // 主动敲门和服务端握手应答共用重试标志，只有成功发送后才能清除
    public final void sendHello() {
        SkinMask mask;

        if (!helloPending || !canSend()) return;
        mask = currentMask();
        if (send(new DirtyShoeProtocol.ClientHello(DirtyShoeProtocol.Const.PROTOCOL_VERSION, mask))) {
            helloPending = false;
            lastSentMask = mask;
        }
    }

    // 握手应答尚未发出时不抢先发送皮肤更新，返回当前采样是否已同步
    public final boolean sendSkinMaskIfChanged() {
        SkinMask mask;

        if (!serverSynced || helloPending) return false;
        mask = currentMask();
        if (mask == null) return false;
        if (mask.equals(lastSentMask)) return true;
        if (!canSend() || !send(new DirtyShoeProtocol.SkinUpdate(mask))) return false;
        lastSentMask = mask;
        return true;
    }

    // 每个兼容通告都需要独立应答，重复通告不清除已收到的权威快照
    public final void handleServerHello(DirtyShoeProtocol.ServerHello hello) {
        if (protocolMismatch) return;
        if (hello.protocolVersion() != DirtyShoeProtocol.Const.PROTOCOL_VERSION) {
            protocolMismatch(hello.protocolVersion());
            return;
        }
        // 重新收到通告时不能沿用先前敲门成功的标记
        helloPending = true;
        if (!serverSynced) {
            serverSynced = true;
            resetForServer();
        }
        sendHello();
    }

    // 失配只暂停本次 PLAY，重复或错序通告不能重启握手或重复提示
    protected final void protocolMismatch(int serverProtocol) {
        if (protocolMismatch || serverProtocol <= 0 || serverProtocol == DirtyShoeProtocol.Const.PROTOCOL_VERSION) return;
        protocolMismatch = true;
        serverSynced = false;
        helloPending = false;
        resetForServer();
        warnMismatch(serverProtocol);
    }

    // 接管或暂停前先保存迟到握手期间积累的单边进度，再清理旧显示
    private void resetForServer() {
        saveLocalIfActive();
        resetArmorOverrideOnLoad = false;
        address = null;
        uuid = null;
        lastSentMask = null;
        soil.clearSkinOnly();
        soil.armorOverride = SoilState.ArmorOverride.FOLLOW;
        soil.boots = null;
        soil.leggings = null;
        soil.inner.sampled = soil.outer.sampled = false;
        soil.leftOuter = soil.rightOuter = true;
        // 清污不会重置原图采样，恢复新会话默认的内层底色和透明外层
        Arrays.fill(soil.inner.original, SoilLayer.Const.DEFAULT_ORIGINAL_ARGB);
        Arrays.fill(soil.outer.original, 0);
        climate.clear();
        resetDisplay();
    }

    // 先补发握手，只有远端服等待超时且尚未载入时才需要本地记录
    protected final boolean needsLocalLoad(boolean singleplayer) {
        sendHello();
        if (isServerHandled() || singleplayer) return false;
        ticks++;
        return uuid == null && ticks >= Const.LOCAL_LOAD_DELAY_TICKS;
    }

    // 装备追踪完成后按服务器与玩家身份载入本地记录
    protected final void loadLocal(String serverAddress, UUID playerId, boolean localArmorCheck) {
        DirtyShoeCodec.ClientServerPersistenceData saved = storage.load(serverAddress, playerId, localArmorCheck);

        address = serverAddress;
        uuid = playerId;
        if (saved != null) {
            saved.player().applyTo(soil, climate);
            armor.restoreEquipped(saved.boots(), saved.leggings());
        }
        if (saved == null || resetArmorOverrideOnLoad) {
            soil.armorOverride = SoilState.ArmorOverride.FOLLOW;
            soil.armorCheck = localArmorCheck;
        }
        resetArmorOverrideOnLoad = false;
    }

    // 仅已载入本地进度且存活的玩家执行本地物理，死亡只清空皮肤和气候
    protected final boolean simulateLocal(boolean dying, Runnable teleport) {
        if (uuid == null) return false;
        if (dying && !dead) {
            soil.clearSkinOnly();
            climate.clear();
            teleport.run();
        }
        dead = dying;
        return !dying;
    }

    // 导出玩家与已穿戴护甲相互独立的本地快照
    private DirtyShoeCodec.ClientServerPersistenceData captureLocal() {
        DirtyShoeCodec.EquippedArmorSnapshot[] equipped = armor.exportEquipped();

        return new DirtyShoeCodec.ClientServerPersistenceData(
            DirtyShoeCodec.PlayerPersistenceData.capture(soil, climate), equipped[0], equipped[1]
        );
    }

    // 单边模式按周期异步落盘
    public final void afterTick() {
        if (uuid != null && ticks % Const.LOCAL_AUTOSAVE_TICKS == 0) storage.saveAsync(address, uuid, captureLocal());
    }

    // 切服或接管前同步保存最新进度，由存储层等待挂起的异步写入
    public final void saveLocalIfActive() {
        if (uuid != null) storage.save(address, uuid, captureLocal());
    }
}
