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
        private static final long REVISION_MODULUS = (long) Integer.MAX_VALUE + 1L; // 非负修订号完整取值总数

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

    private int ticks;
    private int declaredFeatures;
    private int allowedFeatures;
    private int featurePolicyRevision;
    public boolean serverSynced;
    public boolean protocolMismatch;
    private boolean helloPending = true;
    private boolean featuresSent;
    private boolean withdrawalPending;
    private boolean receivedFeaturePolicy;
    private boolean dead;
    private boolean resetArmorOverrideOnLoad;
    private String address;
    private UUID uuid;
    private SkinMask lastSentMask;
    private final ClientLocalStorage storage;
    private final SoilState soil;
    private final Climate climate;
    private final PluginArmorMemory armor;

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

    // 子类覆写以声明当前客户端支持的可选扩展能力位
    protected int declaredClientFeatures() {
        return DirtyShoeProtocol.Feature.NONE;
    }

    // 服务端授权能力位变更或会话重置时通知子类刷新状态
    protected void onFeaturePolicyChanged(int allowedFlags, int revision) {}

    // 判断当前会话是否已获得服务端授予的指定可选能力位
    public final boolean hasAllowedFeature(int flag) {
        // 检查所需能力位是否全部获得授权
        return flag != DirtyShoeProtocol.Feature.NONE && (allowedFeatures & flag) == flag;
    }

    // 返回最近一次生效的服务端能力策略修订号
    public final int featurePolicyRevision() {
        return featurePolicyRevision;
    }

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
        // 主动敲门只发送公共版本头，确认服务端兼容后再附带皮肤遮罩
        mask = serverSynced ? currentMask() : null;
        if (send(new DirtyShoeProtocol.ClientHello(DirtyShoeProtocol.Const.PROTOCOL_VERSION, mask))) {
            helloPending = false;
            lastSentMask = mask;
        }
    }

    // 握手应答尚未发出时不抢先发送皮肤更新，返回当前采样是否已同步
    public final boolean sendSkinMaskIfChanged() {
        SkinMask mask;

        if (!serverSynced || helloPending || !soil.inner.sampled || !soil.outer.sampled) return false;
        if (lastSentMask != null && lastSentMask.matches(soil)) return true;
        if (!canSend()) return false;
        mask = SkinMask.capture(soil);
        if (!send(new DirtyShoeProtocol.SkinUpdate(mask))) return false;
        lastSentMask = mask;
        return true;
    }

    // 优先收缩本地已失效授权，再按通道与握手状态同步能力声明
    public final void sendClientFeaturesIfNeeded() {
        int flags;
        int retained;

        if (!serverSynced) return;
        flags = declaredClientFeatures();
        // 非法声明整体失效，不能截断为部分合法能力
        if ((flags & ~DirtyShoeProtocol.Feature.KNOWN_MASK) != 0) {
            flags = DirtyShoeProtocol.Feature.NONE;
        }
        // 只要已声明能力被撤回即标记待冲刷，防止在途授权绕过或恢复后被服务端去重忽略
        retained = allowedFeatures & flags;
        if ((declaredFeatures & ~flags) != 0 || retained != allowedFeatures) {
            withdrawalPending = true;
        }
        // 撤回能力时无视发送门控立刻收敛本地已获授权
        if (retained != allowedFeatures) {
            allowedFeatures = retained;
            onFeaturePolicyChanged(retained, featurePolicyRevision);
        }
        if (withdrawalPending) flags = DirtyShoeProtocol.Feature.NONE;
        if (flags != declaredFeatures) featuresSent = false;
        if (helloPending || featuresSent) return;
        if (flags == DirtyShoeProtocol.Feature.NONE && declaredFeatures == DirtyShoeProtocol.Feature.NONE) {
            featuresSent = true;
            return;
        }
        if (!canSend()) return;
        if (send(new DirtyShoeProtocol.ClientFeatures(flags))) {
            withdrawalPending = false;
            declaredFeatures = flags;
            featuresSent = true;
        }
    }

    // 仅接受当前会话已声明能力的有效新策略，拦截过期修订号与未声明能力
    protected final void handleFeaturePolicy(DirtyShoeProtocol.ClientFeaturePolicy policy) {
        int revision;
        long delta;

        if (policy == null || !serverSynced || protocolMismatch
                || withdrawalPending || declaredFeatures == DirtyShoeProtocol.Feature.NONE) return;
        revision = policy.revision();
        if (revision < 0) return;
        // 拒绝服务端授予客户端未声明的能力位
        if ((policy.allowedFlags() & ~declaredFeatures) != 0) return;
        if (receivedFeaturePolicy) {
            // 在完整非负修订号环上识别重复与过期策略（兼容上限回绕）
            delta = Math.floorMod((long) revision - featurePolicyRevision, Const.REVISION_MODULUS);
            if (delta == 0L || delta >= Const.REVISION_MODULUS / 2L) return;
        }
        allowedFeatures = policy.allowedFlags();
        featurePolicyRevision = revision;
        receivedFeaturePolicy = true;
        onFeaturePolicyChanged(allowedFeatures, revision);
    }

    // 每个兼容通告都需要独立应答，重复通告不清除已收到的权威快照
    public final void handleServerHello(DirtyShoeProtocol.ServerHello hello) {
        if (protocolMismatch) return;
        if (hello.protocolVersion() != DirtyShoeProtocol.Const.PROTOCOL_VERSION) {
            protocolMismatch(hello.protocolVersion());
            return;
        }
        // 重复兼容通告需要应答，但同一已同步会话保留既得授权
        helloPending = true;
        featuresSent = false;
        if (!serverSynced) {
            serverSynced = true;
            resetForServer();
        }
        sendHello();
        sendClientFeaturesIfNeeded();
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
        declaredFeatures = DirtyShoeProtocol.Feature.NONE;
        allowedFeatures = DirtyShoeProtocol.Feature.NONE;
        featurePolicyRevision = 0;
        receivedFeaturePolicy = false;
        featuresSent = false;
        withdrawalPending = false;
        resetDisplay();
        onFeaturePolicyChanged(DirtyShoeProtocol.Feature.NONE, 0);
    }

    // 先补发握手与能力声明，只有远端服等待超时且尚未载入时才需要本地记录
    protected final boolean needsLocalLoad(boolean singleplayer) {
        sendHello();
        sendClientFeaturesIfNeeded();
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
