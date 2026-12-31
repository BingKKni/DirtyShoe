package io.github.bingkkni.dirtyshoe.core.server;

import io.github.bingkkni.dirtyshoe.api.DirtyShoeApi;
import io.github.bingkkni.dirtyshoe.api.Registration;
import io.github.bingkkni.dirtyshoe.api.action.ActionResult;
import io.github.bingkkni.dirtyshoe.api.action.SoilActions;
import io.github.bingkkni.dirtyshoe.api.action.StainSpec;
import io.github.bingkkni.dirtyshoe.api.environment.EnvironmentRegistry;
import io.github.bingkkni.dirtyshoe.api.environment.GroundRule;
import io.github.bingkkni.dirtyshoe.api.environment.WaterContext;
import io.github.bingkkni.dirtyshoe.api.environment.WaterDecision;
import io.github.bingkkni.dirtyshoe.api.environment.WaterRule;
import io.github.bingkkni.dirtyshoe.api.event.DirtyShoeEvents;
import io.github.bingkkni.dirtyshoe.api.event.StateChange;
import io.github.bingkkni.dirtyshoe.api.event.WashContext;
import io.github.bingkkni.dirtyshoe.api.event.WashDecision;
import io.github.bingkkni.dirtyshoe.api.event.WashHook;
import io.github.bingkkni.dirtyshoe.api.modifier.ModifierContext;
import io.github.bingkkni.dirtyshoe.api.modifier.ModifierProvider;
import io.github.bingkkni.dirtyshoe.api.modifier.ModifierRegistry;
import io.github.bingkkni.dirtyshoe.api.modifier.ModifierSet;
import io.github.bingkkni.dirtyshoe.api.state.ClimateSnapshot;
import io.github.bingkkni.dirtyshoe.api.state.LayerSnapshot;
import io.github.bingkkni.dirtyshoe.api.state.PlayerSnapshot;
import io.github.bingkkni.dirtyshoe.api.state.StateResult;
import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.LegPixel;
import io.github.bingkkni.dirtyshoe.core.physics.PlayerSimulation;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import io.github.bingkkni.dirtyshoe.core.session.CommandInput;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.function.Consumer;

// 绑定单一服务端核心实例的公开 API 实现，强制主线程访问并隔离回调异常与重入
final class ServerApiImpl implements DirtyShoeApi, SoilActions, ModifierRegistry, DirtyShoeEvents, EnvironmentRegistry {
    // 递归事件上限与空注册句柄常量
    private static final class Const {
        private static final int MAX_EVENT_DEPTH = 4; // 后置事件允许的最大嵌套递归深度
        private static final Registration INACTIVE = new Registration() { // 已失效或关闭态复用的空句柄
            // 空句柄无需执行注销逻辑
            @Override
            public void close() {}

            // 空句柄始终处于非活跃状态
            @Override
            public boolean isActive() {
                return false;
            }
        };

        private Const() {}
    }

    // 统一归属与按键覆写语义的内部注册项
    private abstract static class Entry implements Registration {
        volatile boolean active = true;
        final Object owner;

        // 绑定注册项归属对象
        Entry(Object owner) {
            this.owner = owner;
        }

        // 关闭并撤销当前注册项，幂等且不影响后续同名新注册
        @Override
        public final void close() {
            if (!active) return;
            unregister();
        }

        // 查询当前句柄是否仍处于有效注册状态
        @Override
        public final boolean isActive() {
            return active;
        }

        // 执行子类具体的集合移除与缓存失效逻辑
        abstract void unregister();
    }

    // 按归属对象与标识区分的修饰器提供者条目
    private final class ProviderEntry extends Entry {
        final String id;
        final ModifierProvider provider;

        // 创建无状态修饰器提供者条目
        ProviderEntry(Object owner, String id, ModifierProvider provider) {
            super(owner);
            this.id = id;
            this.provider = provider;
        }

        // 校验主线程并仅移除当前实例
        @Override
        void unregister() {
            requirePrimaryThread();
            if (!active) return;
            active = false;
            providerEntries.remove(this);
        }
    }

    // 绑定特定会话实例的显式作用域修饰器条目
    private final class ScopedEntry extends Entry {
        final long sessionId;
        final UUID playerId;
        final String id;
        final ModifierSet modifiers;

        // 创建会话级作用域修饰器条目
        ScopedEntry(Object owner, long sessionId, UUID playerId, String id, ModifierSet modifiers) {
            super(owner);
            this.sessionId = sessionId;
            this.playerId = playerId;
            this.id = id;
            this.modifiers = modifiers;
        }

        // 校验主线程并仅从目标会话集合中移除当前实例
        @Override
        void unregister() {
            List<ScopedEntry> list;

            requirePrimaryThread();
            if (!active) return;
            active = false;
            list = scopedBySession.get(sessionId);
            if (list != null) {
                list.remove(this);
                if (list.isEmpty()) scopedBySession.remove(sessionId);
            }
        }
    }

    // 通用单链表监听器与钩子条目
    private final class ListEntry<T> extends Entry {
        final String id;
        final T value;
        final List<ListEntry<T>> container;

        // 创建保存目标容器引用的注册条目
        ListEntry(Object owner, String id, T value, List<ListEntry<T>> container) {
            super(owner);
            this.id = id;
            this.value = value;
            this.container = container;
        }

        // 校验主线程并仅按实例引用移除
        @Override
        void unregister() {
            requirePrimaryThread();
            if (!active) return;
            active = false;
            container.remove(this);
            if ((Object) container == stateListeners && !hasStateListeners()) {
                trackingStateBaseline = false;
                clearObservedSnapshots();
            }
        }
    }

    // 静态方块倍率覆写条目，维护覆写栈并在变动时失效缓存
    private final class GroundFactorEntry extends Entry {
        final double factor;
        final String blockId;

        // 创建静态方块倍率条目
        GroundFactorEntry(Object owner, String blockId, double factor) {
            super(owner);
            this.blockId = blockId;
            this.factor = factor;
        }

        // 校验主线程、弹出当前条目并按需失效服务端方块缓存
        @Override
        void unregister() {
            List<GroundFactorEntry> stack;

            requirePrimaryThread();
            if (!active) return;
            active = false;
            stack = groundFactors.get(blockId);
            if (stack != null && stack.remove(this)) {
                if (stack.isEmpty()) groundFactors.remove(blockId);
                core.bridge.invalidateGroundCache();
            }
        }
    }

    // 彩色污渍采样候选像素与目标图层配对
    private record StainCandidate(int pixel, SoilLayer layer, double weight) {}

    // 按产生顺序排队派发的状态变化事件及其归属会话与嵌套深度
    private record PendingStateEvent(StateChange change, DirtyShoeServerCore.Session session, int depth) {}

    private int eventDepth;
    private volatile boolean closed;
    private boolean inPreHook;
    private boolean trackingStateBaseline;
    private boolean dispatchingState;
    private final DirtyShoeServerCore core;
    private final List<ProviderEntry> providerEntries = new ArrayList<>();
    private final List<ListEntry<WashHook>> washHooks = new ArrayList<>();
    private final List<ListEntry<Consumer<StateChange>>> stateListeners = new ArrayList<>();
    private final List<ListEntry<Consumer<UUID>>> readyListeners = new ArrayList<>();
    private final List<ListEntry<Consumer<UUID>>> unloadListeners = new ArrayList<>();
    private final List<ListEntry<GroundRule>> groundRules = new ArrayList<>();
    private final List<ListEntry<WaterRule>> waterRules = new ArrayList<>();
    private final Map<Long, List<ScopedEntry>> scopedBySession = new HashMap<>();
    private final Map<String, List<GroundFactorEntry>> groundFactors = new LinkedHashMap<>();
    private final ArrayDeque<PendingStateEvent> pendingStateEvents = new ArrayDeque<>();

    // 绑定所属服务端核心实例
    ServerApiImpl(DirtyShoeServerCore core) {
        this.core = core;
    }

    // 返回公开 API 主版本号
    @Override
    public int apiVersion() {
        requirePrimaryThread();
        return DirtyShoeApi.Const.API_VERSION;
    }

    // 判断当前 API 实例是否尚未关闭
    @Override
    public boolean isOpen() {
        requirePrimaryThread();
        return !closed;
    }

    // 查询指定在线玩家的权威状态快照，不要求已完成模组握手
    @Override
    public StateResult state(UUID playerId) {
        DirtyShoeServerCore.Session session;

        requirePrimaryThread();
        if (closed) return new StateResult(StateResult.Status.CLOSED, null);
        if (playerId == null) return new StateResult(StateResult.Status.OFFLINE, null);
        session = core.sessions.get(playerId);
        if (session == null || !core.bridge.isRealPlayer(playerId)) {
            return new StateResult(StateResult.Status.OFFLINE, null);
        }
        if (session.loading) return new StateResult(StateResult.Status.LOADING, null);
        if (!core.writable(playerId)) return new StateResult(StateResult.Status.FROZEN, null);
        if (session.dead) return new StateResult(StateResult.Status.DEAD, null);
        return new StateResult(StateResult.Status.READY, buildSnapshot(playerId, session));
    }

    // 返回主动修改操作入口
    @Override
    public SoilActions actions() {
        requirePrimaryThread();
        return this;
    }

    // 返回物理修饰器注册表入口
    @Override
    public ModifierRegistry modifiers() {
        requirePrimaryThread();
        return this;
    }

    // 返回事件与清洗钩子注册表入口
    @Override
    public DirtyShoeEvents events() {
        requirePrimaryThread();
        return this;
    }

    // 返回环境规则注册表入口
    @Override
    public EnvironmentRegistry environment() {
        requirePrimaryThread();
        return this;
    }

    // 按归属对象一次性清除其注册的全部修饰器、监听器与环境规则
    @Override
    public int unregisterOwner(Object owner) {
        int removed = 0;
        int count;
        boolean invalidateGround = false;
        Iterator<List<ScopedEntry>> sessionIter;
        Iterator<List<GroundFactorEntry>> groundIter;
        List<ScopedEntry> scopedList;
        List<GroundFactorEntry> factorList;

        requirePrimaryThread();
        if (owner == null || closed) return 0;
        removed += removeByOwner(providerEntries, owner);
        sessionIter = scopedBySession.values().iterator();
        while (sessionIter.hasNext()) {
            scopedList = sessionIter.next();
            removed += removeByOwner(scopedList, owner);
            if (scopedList.isEmpty()) sessionIter.remove();
        }
        removed += removeByOwner(washHooks, owner);
        removed += removeByOwner(stateListeners, owner);
        removed += removeByOwner(readyListeners, owner);
        removed += removeByOwner(unloadListeners, owner);
        if (!hasStateListeners()) {
            trackingStateBaseline = false;
            clearObservedSnapshots();
        }
        groundIter = groundFactors.values().iterator();
        while (groundIter.hasNext()) {
            factorList = groundIter.next();
            count = removeByOwner(factorList, owner);
            if (count > 0) {
                removed += count;
                invalidateGround = true;
            }
            if (factorList.isEmpty()) groundIter.remove();
        }
        removed += removeByOwner(groundRules, owner);
        removed += removeByOwner(waterRules, owner);
        if (invalidateGround) core.bridge.invalidateGroundCache();
        return removed;
    }

    // 停服时关闭 API 并清空全部外部对象引用，避免重载泄漏
    void close() {
        boolean hadGroundFactors = !groundFactors.isEmpty();

        closed = true;
        trackingStateBaseline = false;
        deactivateAll(providerEntries);
        for (List<ScopedEntry> list : scopedBySession.values()) deactivateAll(list);
        scopedBySession.clear();
        deactivateAll(washHooks);
        deactivateAll(stateListeners);
        deactivateAll(readyListeners);
        deactivateAll(unloadListeners);
        for (List<GroundFactorEntry> list : groundFactors.values()) deactivateAll(list);
        groundFactors.clear();
        deactivateAll(groundRules);
        deactivateAll(waterRules);
        clearObservedSnapshots();
        pendingStateEvents.clear();
        if (hadGroundFactors) core.bridge.invalidateGroundCache();
    }

    // 供核心内部快速判断公开 API 是否已关闭
    boolean isClosed() {
        return closed;
    }

    // 注册按玩家每 tick 求值的无状态物理修饰器
    @Override
    public Registration register(Object owner, String id, ModifierProvider provider) {
        ProviderEntry entry;

        requirePrimaryThread();
        requireOwnerAndId(owner, id);
        if (provider == null) throw new IllegalArgumentException("ModifierProvider cannot be null");
        if (closed) return Const.INACTIVE;
        removeMatchingProvider(owner, id);
        entry = new ProviderEntry(owner, id, provider);
        providerEntries.add(entry);
        return entry;
    }

    // 为当前在线就绪玩家挂载显式作用域修饰器，重复挂载同键会取代旧句柄
    @Override
    public Registration attach(Object owner, UUID playerId, String id, ModifierSet modifiers) {
        DirtyShoeServerCore.Session session;
        ScopedEntry entry;
        List<ScopedEntry> list;

        requirePrimaryThread();
        requireOwnerAndId(owner, id);
        if (modifiers == null) throw new IllegalArgumentException("ModifierSet cannot be null");
        if (closed || playerId == null) return Const.INACTIVE;
        session = core.sessions.get(playerId);
        if (session == null || session.loading || session.dead || !core.bridge.isRealPlayer(playerId) || !core.writable(playerId)) {
            return Const.INACTIVE;
        }
        list = scopedBySession.computeIfAbsent(session.sessionId, ignored -> new ArrayList<>());
        removeMatchingScoped(list, owner, playerId, id);
        entry = new ScopedEntry(owner, session.sessionId, playerId, id, modifiers);
        list.add(entry);
        return entry;
    }

    // 注册清洗结算前的拦截钩子
    @Override
    public Registration beforeWash(Object owner, WashHook hook) {
        ListEntry<WashHook> entry;

        requirePrimaryThread();
        requireOwner(owner);
        if (hook == null) throw new IllegalArgumentException("WashHook cannot be null");
        if (closed) return Const.INACTIVE;
        entry = new ListEntry<>(owner, null, hook, washHooks);
        washHooks.add(entry);
        return entry;
    }

    // 注册玩家权威状态变化监听器，并在首次激活时为在线就绪玩家建立基线快照
    @Override
    public Registration onStateChanged(Object owner, Consumer<StateChange> listener) {
        boolean wasEmpty;
        ListEntry<Consumer<StateChange>> entry;

        requirePrimaryThread();
        requireOwner(owner);
        if (listener == null) throw new IllegalArgumentException("StateChange listener cannot be null");
        if (closed) return Const.INACTIVE;
        wasEmpty = !hasStateListeners();
        entry = new ListEntry<>(owner, null, listener, stateListeners);
        stateListeners.add(entry);
        if (wasEmpty) {
            trackingStateBaseline = true;
            seedObservedSnapshots();
        }
        return entry;
    }

    // 注册玩家会话加载就绪监听器
    @Override
    public Registration onPlayerReady(Object owner, Consumer<UUID> listener) {
        ListEntry<Consumer<UUID>> entry;

        requirePrimaryThread();
        requireOwner(owner);
        if (listener == null) throw new IllegalArgumentException("PlayerReady listener cannot be null");
        if (closed) return Const.INACTIVE;
        entry = new ListEntry<>(owner, null, listener, readyListeners);
        readyListeners.add(entry);
        return entry;
    }

    // 注册已就绪玩家会话离场卸载监听器
    @Override
    public Registration onPlayerUnload(Object owner, Consumer<UUID> listener) {
        ListEntry<Consumer<UUID>> entry;

        requirePrimaryThread();
        requireOwner(owner);
        if (listener == null) throw new IllegalArgumentException("PlayerUnload listener cannot be null");
        if (closed) return Const.INACTIVE;
        entry = new ListEntry<>(owner, null, listener, unloadListeners);
        unloadListeners.add(entry);
        return entry;
    }

    // 注册静态方块倍率覆写并立即失效服务端方块倍率缓存
    @Override
    public Registration registerGroundFactor(Object owner, String blockId, double factor) {
        double clamped;
        List<GroundFactorEntry> stack;
        GroundFactorEntry entry;

        requirePrimaryThread();
        requireOwnerAndId(owner, blockId);
        if (!Double.isFinite(factor)) throw new IllegalArgumentException("Ground factor must be finite");
        if (closed) return Const.INACTIVE;
        clamped = Math.max(0.0, Math.min(ModifierSet.Const.MAX_WALK_DIRT, factor));
        stack = groundFactors.computeIfAbsent(blockId, ignored -> new ArrayList<>());
        removeMatchingGroundFactor(stack, owner);
        entry = new GroundFactorEntry(owner, blockId, clamped);
        stack.add(entry);
        core.bridge.invalidateGroundCache();
        return entry;
    }

    // 注册动态地表倍率规则，不写入静态方块缓存
    @Override
    public Registration registerGroundRule(Object owner, String id, GroundRule rule) {
        ListEntry<GroundRule> entry;

        requirePrimaryThread();
        requireOwnerAndId(owner, id);
        if (rule == null) throw new IllegalArgumentException("GroundRule cannot be null");
        if (closed) return Const.INACTIVE;
        removeMatchingNamed(groundRules, owner, id);
        entry = new ListEntry<>(owner, id, rule, groundRules);
        groundRules.add(entry);
        return entry;
    }

    // 注册动态水体分类规则
    @Override
    public Registration registerWaterRule(Object owner, String id, WaterRule rule) {
        ListEntry<WaterRule> entry;

        requirePrimaryThread();
        requireOwnerAndId(owner, id);
        if (rule == null) throw new IllegalArgumentException("WaterRule cannot be null");
        if (closed) return Const.INACTIVE;
        removeMatchingNamed(waterRules, owner, id);
        entry = new ListEntry<>(owner, id, rule, waterRules);
        waterRules.add(entry);
        return entry;
    }

    // 设置目标玩家当前有效图层覆盖率
    @Override
    public ActionResult setCoverage(UUID playerId, double ratio) {
        long beforeRevision;
        DirtyShoeServerCore.Session session;

        requirePrimaryThread();
        if (closed) return new ActionResult(ActionResult.Status.CLOSED, false, 0L);
        if (inPreHook) return new ActionResult(ActionResult.Status.REENTRANT, false, 0L);
        if (!CommandInput.validRatio(ratio)) return new ActionResult(ActionResult.Status.INVALID_ARGUMENT, false, 0L);
        session = resolveWritable(playerId);
        if (session == null) return unavailableResult(playerId);
        if (!core.prepareSoilChange(playerId, session)) return interrupted(playerId, session);
        beforeRevision = session.stateRevision;
        if (!core.applySetCoverage(playerId, session, ratio, StateChange.Cause.API)) {
            return new ActionResult(ActionResult.Status.UNCHANGED, false, session.stateRevision);
        }
        return new ActionResult(ActionResult.Status.APPLIED, true, commitApiRevision(beforeRevision, session));
    }

    // 调整目标玩家既有污渍平均浓度
    @Override
    public ActionResult setConcentration(UUID playerId, double ratio) {
        int outcome;
        long beforeRevision;
        DirtyShoeServerCore.Session session;

        requirePrimaryThread();
        if (closed) return new ActionResult(ActionResult.Status.CLOSED, false, 0L);
        if (inPreHook) return new ActionResult(ActionResult.Status.REENTRANT, false, 0L);
        if (!CommandInput.validRatio(ratio)) return new ActionResult(ActionResult.Status.INVALID_ARGUMENT, false, 0L);
        session = resolveWritable(playerId);
        if (session == null) return unavailableResult(playerId);
        if (!core.prepareSoilChange(playerId, session)) return interrupted(playerId, session);
        beforeRevision = session.stateRevision;
        outcome = core.applySetConcentration(playerId, session, ratio, StateChange.Cause.API);
        if (outcome < 0) return new ActionResult(ActionResult.Status.NO_STAIN, false, session.stateRevision);
        if (outcome == 0) return new ActionResult(ActionResult.Status.UNCHANGED, false, session.stateRevision);
        return new ActionResult(ActionResult.Status.APPLIED, true, commitApiRevision(beforeRevision, session));
    }

    // 清空目标玩家皮肤内外层污渍及积累预算
    @Override
    public ActionResult clearSkin(UUID playerId) {
        boolean hasData;
        DirtyShoeServerCore.Session session;

        requirePrimaryThread();
        if (closed) return new ActionResult(ActionResult.Status.CLOSED, false, 0L);
        if (inPreHook) return new ActionResult(ActionResult.Status.REENTRANT, false, 0L);
        session = resolveWritable(playerId);
        if (session == null) return unavailableResult(playerId);
        hasData = hasSkinData(session.soil);
        if (!hasData) return new ActionResult(ActionResult.Status.UNCHANGED, false, session.stateRevision);
        syncStateBaseline();
        session.soil.clearSkinOnly();
        core.dirtyPlayers.add(playerId);
        core.finishSoilCommand(playerId, session);
        return new ActionResult(ActionResult.Status.APPLIED, true, commitApiChange(playerId, session));
    }

    // 清空目标玩家全部可用已穿戴护甲污渍
    @Override
    public ActionResult clearArmor(UUID playerId) {
        boolean changed = false;
        boolean unavailable = false;
        DirtyShoeServerCore.Session session;

        requirePrimaryThread();
        if (closed) return new ActionResult(ActionResult.Status.CLOSED, false, 0L);
        if (inPreHook) return new ActionResult(ActionResult.Status.REENTRANT, false, 0L);
        session = resolveWritable(playerId);
        if (session == null) return unavailableResult(playerId);
        if (!core.prepareSoilChange(playerId, session)) return interrupted(playerId, session);
        if (isSlotUnavailable(session, true)) {
            unavailable = true;
        } else if (session.soil.boots != null && !session.soil.boots.isEmpty()) {
            session.soil.boots.clear();
            changed = true;
        }
        if (isSlotUnavailable(session, false)) {
            unavailable = true;
        } else if (session.soil.leggings != null && !session.soil.leggings.isEmpty()) {
            session.soil.leggings.clear();
            changed = true;
        }
        if (!changed) {
            return new ActionResult(
                unavailable ? ActionResult.Status.ARMOR_UNAVAILABLE : ActionResult.Status.UNCHANGED,
                false,
                session.stateRevision
            );
        }
        core.finishSoilCommand(playerId, session);
        return new ActionResult(ActionResult.Status.APPLIED, true, commitApiChange(playerId, session));
    }

    // 清空目标玩家指定护甲槽位污渍
    @Override
    public ActionResult clearSlot(UUID playerId, int slotKind) {
        boolean isBoots;
        SoilLayer layer;
        DirtyShoeServerCore.Session session;

        requirePrimaryThread();
        if (closed) return new ActionResult(ActionResult.Status.CLOSED, false, 0L);
        if (inPreHook) return new ActionResult(ActionResult.Status.REENTRANT, false, 0L);
        if (slotKind != SlotKind.BOOTS && slotKind != SlotKind.LEGGINGS) {
            return new ActionResult(ActionResult.Status.INVALID_ARGUMENT, false, 0L);
        }
        session = resolveWritable(playerId);
        if (session == null) return unavailableResult(playerId);
        if (!core.prepareSoilChange(playerId, session)) return interrupted(playerId, session);
        isBoots = slotKind == SlotKind.BOOTS;
        if (isSlotUnavailable(session, isBoots)) {
            return new ActionResult(ActionResult.Status.ARMOR_UNAVAILABLE, false, session.stateRevision);
        }
        layer = isBoots ? session.soil.boots : session.soil.leggings;
        if (layer == null || layer.isEmpty()) {
            return new ActionResult(ActionResult.Status.UNCHANGED, false, session.stateRevision);
        }
        layer.clear();
        core.finishSoilCommand(playerId, session);
        return new ActionResult(ActionResult.Status.APPLIED, true, commitApiChange(playerId, session));
    }

    // 同时清空目标玩家皮肤与可用护甲污渍
    @Override
    public ActionResult clearAll(UUID playerId) {
        boolean changed = false;
        boolean unavailable = false;
        DirtyShoeServerCore.Session session;

        requirePrimaryThread();
        if (closed) return new ActionResult(ActionResult.Status.CLOSED, false, 0L);
        if (inPreHook) return new ActionResult(ActionResult.Status.REENTRANT, false, 0L);
        session = resolveWritable(playerId);
        if (session == null) return unavailableResult(playerId);
        if (!core.prepareSoilChange(playerId, session)) return interrupted(playerId, session);
        if (hasSkinData(session.soil)) {
            session.soil.clearSkinOnly();
            core.dirtyPlayers.add(playerId);
            changed = true;
        }
        if (isSlotUnavailable(session, true)) {
            unavailable = true;
        } else if (session.soil.boots != null && !session.soil.boots.isEmpty()) {
            session.soil.boots.clear();
            changed = true;
        }
        if (isSlotUnavailable(session, false)) {
            unavailable = true;
        } else if (session.soil.leggings != null && !session.soil.leggings.isEmpty()) {
            session.soil.leggings.clear();
            changed = true;
        }
        if (!changed) {
            return new ActionResult(
                unavailable ? ActionResult.Status.ARMOR_UNAVAILABLE : ActionResult.Status.UNCHANGED,
                false,
                session.stateRevision
            );
        }
        core.finishSoilCommand(playerId, session);
        return new ActionResult(ActionResult.Status.APPLIED, true, commitApiChange(playerId, session));
    }

    // 在目标图层按着地权重采样并施加权威彩色污渍，与客户端本地血渍完全隔离
    @Override
    public ActionResult applyStain(UUID playerId, StainSpec spec) {
        int mask;
        int chosen;
        int last;
        long innerVer;
        long outerVer;
        long bootsVer;
        long leggingsVer;
        double totalWeight = 0.0;
        double draw;
        boolean changed;
        boolean armorUnavailable = false;
        DirtyShoeServerCore.Session session;
        SoilLayer target;
        List<StainCandidate> candidates;
        SplittableRandom random;
        StainCandidate item;

        requirePrimaryThread();
        if (closed) return new ActionResult(ActionResult.Status.CLOSED, false, 0L);
        if (inPreHook) return new ActionResult(ActionResult.Status.REENTRANT, false, 0L);
        if (spec == null) return new ActionResult(ActionResult.Status.INVALID_ARGUMENT, false, 0L);
        session = resolveWritable(playerId);
        if (session == null) return unavailableResult(playerId);
        if (spec.hits() <= 0) return new ActionResult(ActionResult.Status.UNCHANGED, false, session.stateRevision);
        if (!core.prepareSoilChange(playerId, session)) return interrupted(playerId, session);
        mask = spec.targetMask();
        candidates = new ArrayList<>(LegPixel.Const.COUNT);
        if (mask == StainSpec.TargetMask.EXPOSED) {
            // 启用护甲检测且任一穿戴槽正在异步加载或不可用时拒绝穿透染皮
            if (session.soil.armorCheck && (isSlotUnavailable(session, true) || isSlotUnavailable(session, false))) {
                return new ActionResult(ActionResult.Status.ARMOR_UNAVAILABLE, false, session.stateRevision);
            }
            for (int i = 0; i < LegPixel.Const.COUNT; i++) {
                if (LegPixel.HEIGHTS[i] > spec.maxHeight()) continue;
                target = session.soil.exposed(i);
                if (target.exists(i) && target.depth[i] < SoilLayer.Const.MAX_DEPTH) {
                    candidates.add(new StainCandidate(i, target, LegPixel.GROUND_WEIGHTS[i]));
                    // 累加可命中像素的落地采样权重
                    totalWeight += LegPixel.GROUND_WEIGHTS[i];
                }
            }
        } else {
            // 按目标掩码筛选皮肤图层
            if ((mask & StainSpec.TargetMask.SKIN) != 0) {
                for (int i = 0; i < LegPixel.Const.COUNT; i++) {
                    if (LegPixel.HEIGHTS[i] > spec.maxHeight()) continue;
                    target = session.soil.outerVisible(i) ? session.soil.outer : session.soil.inner;
                    if (target.exists(i) && target.depth[i] < SoilLayer.Const.MAX_DEPTH) {
                        candidates.add(new StainCandidate(i, target, LegPixel.GROUND_WEIGHTS[i]));
                        // 累加可命中像素的落地采样权重
                        totalWeight += LegPixel.GROUND_WEIGHTS[i];
                    }
                }
            }
            // 按目标掩码筛选靴子图层
            if ((mask & StainSpec.TargetMask.BOOTS) != 0) {
                if (isSlotUnavailable(session, true)) {
                    armorUnavailable = true;
                } else if (session.soil.boots != null) {
                    // 合并靴子图层的有效采样权重
                    totalWeight += collectLayerCandidates(candidates, session.soil.boots, spec.maxHeight());
                }
            }
            // 按目标掩码筛选护腿图层
            if ((mask & StainSpec.TargetMask.LEGGINGS) != 0) {
                if (isSlotUnavailable(session, false)) {
                    armorUnavailable = true;
                } else if (session.soil.leggings != null) {
                    // 合并护腿图层的有效采样权重
                    totalWeight += collectLayerCandidates(candidates, session.soil.leggings, spec.maxHeight());
                }
            }
        }
        if (candidates.isEmpty()) {
            return new ActionResult(
                armorUnavailable ? ActionResult.Status.ARMOR_UNAVAILABLE : ActionResult.Status.UNCHANGED,
                false,
                session.stateRevision
            );
        }
        innerVer = session.soil.inner.version;
        outerVer = session.soil.outer.version;
        bootsVer = session.soil.boots == null ? -1L : session.soil.boots.version;
        leggingsVer = session.soil.leggings == null ? -1L : session.soil.leggings.version;
        // 独立随机序列避免扰动正常行走物理随机分布
        random = new SplittableRandom(playerId.getLeastSignificantBits() ^ System.nanoTime());
        for (int n = 0; n < spec.hits() && !candidates.isEmpty() && totalWeight > 0.0; n++) {
            // 将随机值映射至候选像素着地权重区间
            draw = random.nextDouble() * totalWeight;
            chosen = candidates.size() - 1;
            for (int i = 0; i < candidates.size(); i++) {
                // 依次扣除候选权重，定位随机值所属区间
                draw -= candidates.get(i).weight();
                if (draw <= 0.0) {
                    chosen = i;
                    break;
                }
            }
            item = candidates.get(chosen);
            item.layer().hit(item.pixel(), spec.rgb(), spec.floating());
            // 像素达到自然浓度上限后移出候选集避免浪费命中次数
            if (item.layer().depth[item.pixel()] >= SoilLayer.Const.MAX_DEPTH) {
                totalWeight = Math.max(0.0, totalWeight - item.weight());
                last = candidates.size() - 1;
                candidates.set(chosen, candidates.get(last));
                candidates.remove(last);
            }
        }
        changed = innerVer != session.soil.inner.version
            || outerVer != session.soil.outer.version
            || bootsVer != (session.soil.boots == null ? -1L : session.soil.boots.version)
            || leggingsVer != (session.soil.leggings == null ? -1L : session.soil.leggings.version);
        if (!changed) return new ActionResult(ActionResult.Status.UNCHANGED, false, session.stateRevision);
        core.finishSoilCommand(playerId, session);
        return new ActionResult(ActionResult.Status.APPLIED, true, commitApiChange(playerId, session));
    }

    // 设置目标玩家手动潮湿效果
    @Override
    public ActionResult setWetEffect(UUID playerId, int level, double seconds, boolean hideParticles) {
        return setManualEffect(playerId, true, level, seconds, hideParticles);
    }

    // 清除目标玩家手动潮湿效果
    @Override
    public ActionResult clearWetEffect(UUID playerId) {
        return setManualEffect(playerId, true, 0, 0.0, false);
    }

    // 设置目标玩家手动干燥效果
    @Override
    public ActionResult setDryEffect(UUID playerId, int level, double seconds, boolean hideParticles) {
        return setManualEffect(playerId, false, level, seconds, hideParticles);
    }

    // 清除目标玩家手动干燥效果
    @Override
    public ActionResult clearDryEffect(UUID playerId) {
        return setManualEffect(playerId, false, 0, 0.0, false);
    }

    // 设置目标玩家护甲检测覆写模式
    @Override
    public ActionResult setArmorOverride(UUID playerId, int override) {
        long beforeRevision;
        DirtyShoeServerCore.Session session;

        requirePrimaryThread();
        if (closed) return new ActionResult(ActionResult.Status.CLOSED, false, 0L);
        if (inPreHook) return new ActionResult(ActionResult.Status.REENTRANT, false, 0L);
        if (!SoilState.ArmorOverride.valid(override)) {
            return new ActionResult(ActionResult.Status.INVALID_ARGUMENT, false, 0L);
        }
        session = resolveWritable(playerId);
        if (session == null) return unavailableResult(playerId);
        beforeRevision = session.stateRevision;
        if (!core.applyArmorOverride(playerId, session, override, StateChange.Cause.API)) {
            return new ActionResult(ActionResult.Status.UNCHANGED, false, session.stateRevision);
        }
        return new ActionResult(ActionResult.Status.APPLIED, true, commitApiRevision(beforeRevision, session));
    }

    // 统一校验并应用手动潮湿或干燥效果
    private ActionResult setManualEffect(UUID playerId, boolean wet, int level, double seconds, boolean hideParticles) {
        int appliedLevel;
        long beforeRevision;
        double appliedSeconds;
        boolean appliedHide;
        DirtyShoeServerCore.Session session;

        requirePrimaryThread();
        if (closed) return new ActionResult(ActionResult.Status.CLOSED, false, 0L);
        if (inPreHook) return new ActionResult(ActionResult.Status.REENTRANT, false, 0L);
        if (level < CommandInput.Const.MIN_LEVEL || level > CommandInput.Const.MAX_LEVEL) {
            return new ActionResult(ActionResult.Status.INVALID_ARGUMENT, false, 0L);
        }
        if (seconds != 0.0 && !Climate.Manual.validDuration(seconds)) {
            return new ActionResult(ActionResult.Status.INVALID_ARGUMENT, false, 0L);
        }
        session = resolveWritable(playerId);
        if (session == null) return unavailableResult(playerId);
        appliedLevel = seconds == 0.0 ? 0 : level;
        appliedSeconds = appliedLevel == 0 ? 0.0 : seconds;
        appliedHide = appliedLevel > 0 && hideParticles;
        beforeRevision = session.stateRevision;
        if (!core.applyEffect(playerId, session, wet, appliedLevel, appliedSeconds, appliedHide, StateChange.Cause.API)) {
            return new ActionResult(ActionResult.Status.UNCHANGED, false, session.stateRevision);
        }
        return new ActionResult(ActionResult.Status.APPLIED, true, commitApiRevision(beforeRevision, session));
    }

    // 查询指定方块是否存在 API 静态倍率覆写
    Double customGroundFactor(String blockId) {
        List<GroundFactorEntry> stack;

        if (closed || blockId == null || groundFactors.isEmpty()) return null;
        stack = groundFactors.get(blockId);
        return stack == null || stack.isEmpty() ? null : stack.get(stack.size() - 1).factor;
    }

    // 判断当前是否存在动态地表规则
    boolean hasGroundRules() {
        return !closed && !groundRules.isEmpty();
    }

    // 判断当前是否存在动态水体分类规则
    boolean hasWaterRules() {
        return !closed && !waterRules.isEmpty();
    }

    // 判断指定会话是否存在任何动态修饰器或作用域修饰器
    boolean hasModifiersFor(long sessionId) {
        return !closed && (!providerEntries.isEmpty() || scopedBySession.containsKey(sessionId));
    }

    // 判断当前是否存在任何清洗前拦截钩子或平台事件监听
    boolean hasWashHooks() {
        return !closed && (!washHooks.isEmpty() || core.bridge.hasPlatformWashListeners());
    }

    // 判断当前是否存在任何状态变化监听器或平台事件监听
    boolean hasStateListeners() {
        return !closed && (!stateListeners.isEmpty() || core.bridge.hasPlatformStateListeners());
    }

    // 在静态缓存查表后求值动态地表规则，异常或非有限值保留上一有效倍率
    double evaluateGroundFactor(UUID playerId, DirtyShoeServerCore.Session session, ModifierContext context, double baseFactor) {
        double current = baseFactor;
        double candidate;
        boolean previousPreHook;
        ModifierContext ruleContext;

        if (closed || groundRules.isEmpty() || context == null) return baseFactor;
        previousPreHook = inPreHook;
        inPreHook = true;
        try {
            for (ListEntry<GroundRule> entry : List.copyOf(groundRules)) {
                if (!core.isStepActive(playerId, session)) break;
                if (!entry.active) continue;
                ruleContext = Double.compare(current, context.baseGroundFactor()) == 0
                    ? context
                    : new ModifierContext(
                        context.playerId(), context.dimensionKey(), context.worldKey(),
                        context.x(), context.y(), context.z(),
                        context.onGround(), context.sprinting(), context.swimming(), context.crouching(), context.inWater(),
                        context.hasBoots(), context.hasLeggings(), current
                    );
                try {
                    candidate = entry.value.evaluate(ruleContext, current);
                    if (!core.isStepActive(playerId, session)) break;
                    if (Double.isFinite(candidate)) {
                        current = Math.max(0.0, Math.min(ModifierSet.Const.MAX_WALK_DIRT, candidate));
                    }
                } catch (RuntimeException ex) {
                    core.bridge.logWarn("GroundRule failed (" + ownerLabel(entry.owner) + ":" + entry.id + ")", ex);
                    if (!core.isStepActive(playerId, session)) break;
                }
            }
        } finally {
            inPreHook = previousPreHook;
        }
        return current;
    }

    // 按方块格求值动态水体分类规则，最后一个非默认决策生效
    WaterDecision evaluateWater(String dimensionKey, String worldKey, int bx, int by, int bz,
                                boolean defaultDirty, int defaultWaterColor) {
        boolean previousPreHook;
        WaterContext context;
        WaterDecision result = WaterDecision.Const.DEFAULT;
        WaterDecision next;

        if (closed || waterRules.isEmpty() || !core.samplingActive()) return WaterDecision.Const.DEFAULT;
        context = new WaterContext(dimensionKey, worldKey, bx, by, bz, defaultDirty, defaultWaterColor);
        previousPreHook = inPreHook;
        inPreHook = true;
        try {
            for (ListEntry<WaterRule> entry : List.copyOf(waterRules)) {
                if (closed || !core.samplingActive()) return WaterDecision.Const.DEFAULT;
                if (!entry.active) continue;
                try {
                    next = entry.value.evaluate(context);
                    if (closed || !core.samplingActive()) return WaterDecision.Const.DEFAULT;
                    if (next != null && next.mode() != WaterDecision.Mode.DEFAULT) result = next;
                } catch (RuntimeException ex) {
                    core.bridge.logWarn("WaterRule failed (" + ownerLabel(entry.owner) + ":" + entry.id + ")", ex);
                    if (closed || !core.samplingActive()) return WaterDecision.Const.DEFAULT;
                }
            }
        } finally {
            inPreHook = previousPreHook;
        }
        return result;
    }

    // 组合全部动态修饰器、作用域修饰器与延迟清洗钩子，无活跃项时直接返回默认常量
    PlayerSimulation.RuntimeModifiers buildRuntimeModifiers(
        UUID playerId,
        DirtyShoeServerCore.Session session,
        DirtyShoeServerCore.PlayerTickInput input,
        ModifierContext context
    ) {
        double walkDirt = 1.0;
        double dirtyWaterStain = 1.0;
        double scopedWet = 0.0;
        double scopedDry = 0.0;
        boolean hasModifiers = hasModifiersFor(session.sessionId);
        boolean hasWash = input != null && hasWashHooks();
        boolean previousPreHook;
        ModifierSet evaluated;
        List<ScopedEntry> scopedList;
        PlayerSimulation.WashPolicy washPolicy;

        if (!hasModifiers && !hasWash) return PlayerSimulation.RuntimeModifiers.Const.NONE;
        if (hasModifiers) {
            previousPreHook = inPreHook;
            inPreHook = true;
            try {
                if (context != null && !providerEntries.isEmpty()) {
                    for (ProviderEntry entry : List.copyOf(providerEntries)) {
                        if (!core.isStepActive(playerId, session)) return PlayerSimulation.RuntimeModifiers.Const.NONE;
                        if (!entry.active) continue;
                        try {
                            evaluated = entry.provider.evaluate(context);
                            if (!core.isStepActive(playerId, session)) return PlayerSimulation.RuntimeModifiers.Const.NONE;
                            if (evaluated == null) continue;
                            // 倍率相乘后钳制防溢出，临时气候取最大值与 Climate 语义保持一致
                            walkDirt = clampProduct(walkDirt, evaluated.walkDirt(),
                                PlayerSimulation.RuntimeModifiers.Const.MAX_DIRT_MULTIPLIER);
                            dirtyWaterStain = clampProduct(dirtyWaterStain, evaluated.dirtyWaterStain(),
                                DirtyShoeConfig.Const.MAX_WASH_STAIN);
                            scopedWet = Math.max(scopedWet, evaluated.scopedWet());
                            scopedDry = Math.max(scopedDry, evaluated.scopedDry());
                        } catch (RuntimeException ex) {
                            core.bridge.logWarn("ModifierProvider failed (" + ownerLabel(entry.owner) + ":" + entry.id + ")", ex);
                            if (!core.isStepActive(playerId, session)) return PlayerSimulation.RuntimeModifiers.Const.NONE;
                        }
                    }
                }
                scopedList = scopedBySession.get(session.sessionId);
                if (scopedList != null) {
                    for (ScopedEntry entry : List.copyOf(scopedList)) {
                        if (!entry.active) continue;
                        evaluated = entry.modifiers;
                        // 累乘作用域倍率并选取最强临时气候
                        walkDirt = clampProduct(walkDirt, evaluated.walkDirt(),
                            PlayerSimulation.RuntimeModifiers.Const.MAX_DIRT_MULTIPLIER);
                        dirtyWaterStain = clampProduct(dirtyWaterStain, evaluated.dirtyWaterStain(),
                            DirtyShoeConfig.Const.MAX_WASH_STAIN);
                        scopedWet = Math.max(scopedWet, evaluated.scopedWet());
                        scopedDry = Math.max(scopedDry, evaluated.scopedDry());
                    }
                }
            } finally {
                inPreHook = previousPreHook;
            }
        }
        washPolicy = !hasWash ? PlayerSimulation.WashPolicy.Const.DEFAULT
            : (medium, baseFraction) -> evaluateWashHooks(playerId, session, input, medium, baseFraction);
        return new PlayerSimulation.RuntimeModifiers(walkDirt, dirtyWaterStain, scopedWet, scopedDry, washPolicy);
    }

    // 仅在物理引擎实际接触有效清洗介质时构造上下文并执行钩子链
    private double evaluateWashHooks(
        UUID playerId,
        DirtyShoeServerCore.Session session,
        DirtyShoeServerCore.PlayerTickInput input,
        int medium,
        double baseFraction
    ) {
        double multiplier = 1.0;
        boolean previousPreHook;
        WashContext context;
        WashDecision decision;

        if (!core.isStepActive(playerId, session)) return PlayerSimulation.WashPolicy.Const.ABORT;
        if (!hasWashHooks()) return 1.0;
        context = new WashContext(
            playerId,
            core.bridge.getSemanticDimensionKey(playerId),
            core.bridge.getDimensionKey(playerId),
            medium,
            input.hasBoots(),
            input.hasLeggings(),
            session.soil.armorCheck,
            input.swimming(),
            baseFraction
        );
        previousPreHook = inPreHook;
        inPreHook = true;
        try {
            if (!washHooks.isEmpty()) {
                for (ListEntry<WashHook> entry : List.copyOf(washHooks)) {
                    if (!core.isStepActive(playerId, session)) return PlayerSimulation.WashPolicy.Const.ABORT;
                    if (!entry.active) continue;
                    try {
                        decision = entry.value.decide(context);
                        // 会话失效检查须先于取消判断，避免返回零后继续执行剩余介质与浑水浸染
                        if (!core.isStepActive(playerId, session)) return PlayerSimulation.WashPolicy.Const.ABORT;
                        if (decision == null) continue;
                        if (decision.cancelled()) return 0.0;
                        // 串联缩放倍率并钳制上限，避免多钩子叠乘溢出
                        multiplier = clampProduct(multiplier, decision.multiplier(), DirtyShoeConfig.Const.MAX_WASH_STAIN);
                    } catch (RuntimeException ex) {
                        core.bridge.logWarn("WashHook failed (" + ownerLabel(entry.owner) + ")", ex);
                        if (!core.isStepActive(playerId, session)) return PlayerSimulation.WashPolicy.Const.ABORT;
                    }
                }
            }
            if (core.bridge.hasPlatformWashListeners()) {
                if (!core.isStepActive(playerId, session)) return PlayerSimulation.WashPolicy.Const.ABORT;
                try {
                    decision = core.bridge.firePlatformWash(context);
                    // 会话失效检查须先于取消判断，确保立即中止剩余接触模拟
                    if (!core.isStepActive(playerId, session)) return PlayerSimulation.WashPolicy.Const.ABORT;
                    if (decision != null) {
                        if (decision.cancelled()) return 0.0;
                        multiplier = clampProduct(multiplier, decision.multiplier(), DirtyShoeConfig.Const.MAX_WASH_STAIN);
                    }
                } catch (RuntimeException ex) {
                    core.bridge.logWarn("Platform wash event listener failed", ex);
                    if (!core.isStepActive(playerId, session)) return PlayerSimulation.WashPolicy.Const.ABORT;
                }
            }
        } finally {
            inPreHook = previousPreHook;
        }
        return core.isStepActive(playerId, session) ? multiplier : PlayerSimulation.WashPolicy.Const.ABORT;
    }

    // 在会话销毁、死亡或失锁时立刻清除其绑定的全部作用域修饰器
    void onSessionDestroyed(long sessionId) {
        List<ScopedEntry> list = scopedBySession.remove(sessionId);

        if (list != null) deactivateAll(list);
    }

    // 在会话加载就绪后建立初始快照基线并触发就绪事件
    void onPlayerReady(UUID playerId, DirtyShoeServerCore.Session session) {
        boolean invokedReadyListeners = false;
        PlayerSnapshot snapshot = null;

        if (closed) return;
        syncStateBaseline();
        if (hasStateListeners()) {
            snapshot = buildSnapshot(playerId, session);
            session.lastObservedSnapshot = snapshot;
        }
        if (eventDepth >= Const.MAX_EVENT_DEPTH) return;
        eventDepth++;
        try {
            if (!readyListeners.isEmpty()) {
                for (ListEntry<Consumer<UUID>> entry : List.copyOf(readyListeners)) {
                    if (closed || core.sessions.get(playerId) != session) return;
                    if (!entry.active) continue;
                    try {
                        invokedReadyListeners = true;
                        entry.value.accept(playerId);
                        if (closed || core.sessions.get(playerId) != session) return;
                    } catch (RuntimeException ex) {
                        core.bridge.logWarn("PlayerReady listener failed (" + ownerLabel(entry.owner) + ")", ex);
                        if (closed || core.sessions.get(playerId) != session) return;
                    }
                }
            }
            if (!closed && core.bridge.hasPlatformReadyListeners()) {
                if (core.sessions.get(playerId) != session) return;
                try {
                    core.bridge.firePlatformPlayerReady(
                        playerId,
                        (snapshot == null || invokedReadyListeners) ? buildSnapshot(playerId, session) : snapshot
                    );
                } catch (RuntimeException ex) {
                    core.bridge.logWarn("Platform PlayerReady event listener failed", ex);
                }
            }
        } finally {
            eventDepth--;
        }
    }

    // 在已就绪会话从在线表移除后触发卸载事件
    void onPlayerUnload(UUID playerId) {
        if (closed || eventDepth >= Const.MAX_EVENT_DEPTH) return;
        eventDepth++;
        try {
            if (!unloadListeners.isEmpty()) {
                for (ListEntry<Consumer<UUID>> entry : List.copyOf(unloadListeners)) {
                    if (!entry.active) continue;
                    try {
                        entry.value.accept(playerId);
                    } catch (RuntimeException ex) {
                        core.bridge.logWarn("PlayerUnload listener failed (" + ownerLabel(entry.owner) + ")", ex);
                    }
                }
            }
            if (!closed && core.bridge.hasPlatformUnloadListeners()) {
                try {
                    core.bridge.firePlatformPlayerUnload(playerId);
                } catch (RuntimeException ex) {
                    core.bridge.logWarn("Platform PlayerUnload event listener failed", ex);
                }
            }
        } finally {
            eventDepth--;
        }
    }

    // 仅在存在状态变化监听器时构建对比快照，并在实质字段或手动效果变更后发布事件
    void notifyStateChangeIfChanged(
        UUID playerId,
        DirtyShoeServerCore.Session session,
        int cause,
        boolean manualEffectChanged
    ) {
        PlayerSnapshot previous;
        PlayerSnapshot current;

        if (!hasStateListeners() || session == null || session.loading) return;
        previous = session.lastObservedSnapshot;
        current = buildSnapshot(playerId, session);
        if (previous == null) {
            session.lastObservedSnapshot = current;
            return;
        }
        if (!manualEffectChanged && !meaningfullyChanged(previous, current)) return;
        // 每次已确认的状态变化独立推进会话修订号
        session.stateRevision++;
        current = withRevision(current, session.stateRevision);
        session.lastObservedSnapshot = current;
        dispatchStateChange(new StateChange(previous, current, cause), session);
    }

    // 监听器从无到有激活时强制刷新所有在线就绪会话的基线快照
    void seedObservedSnapshots() {
        DirtyShoeServerCore.Session session;

        for (var entry : core.sessions.entrySet()) {
            session = entry.getValue();
            if (!session.loading) {
                session.lastObservedSnapshot = buildSnapshot(entry.getKey(), session);
            }
        }
    }

    // 同步平台原生事件总线的状态监听器有无切换，防止首帧漏发或卸载后滞留快照
    void syncStateBaseline() {
        boolean active = hasStateListeners();

        if (active == trackingStateBaseline) return;
        trackingStateBaseline = active;
        if (active) seedObservedSnapshots();
        else clearObservedSnapshots();
    }

    // 构造修饰器与动态地表规则共用的上下文对象
    ModifierContext buildModifierContext(UUID playerId, DirtyShoeServerCore.PlayerTickInput input) {
        return new ModifierContext(
            playerId,
            core.bridge.getSemanticDimensionKey(playerId),
            core.bridge.getDimensionKey(playerId),
            input.x(), input.y(), input.z(),
            input.onGround(), input.sprinting(), input.swimming(), input.crouching(), input.inWater(),
            input.hasBoots(), input.hasLeggings(), input.groundFactor()
        );
    }

    // 为当前玩家会话构造完整的不可变状态快照
    PlayerSnapshot buildSnapshot(UUID playerId, DirtyShoeServerCore.Session session) {
        boolean bootsAvailable = session.hasBoots && session.soil.boots != null
            && (session.bootsId == null || !core.isArmorUnavailable(session.bootsId));
        boolean leggingsAvailable = session.hasLeggings && session.soil.leggings != null
            && (session.leggingsId == null || !core.isArmorUnavailable(session.leggingsId));
        Climate climate = session.climate;

        return new PlayerSnapshot(
            playerId,
            session.stateRevision,
            core.ticks,
            core.bridge.getSemanticDimensionKey(playerId),
            core.bridge.getDimensionKey(playerId),
            session.authenticated && !session.protocolMismatch,
            session.soil.armorCheck,
            session.hasBoots,
            session.hasLeggings,
            bootsAvailable,
            leggingsAvailable,
            buildLayerSnapshot(session.soil.inner, false, session.soil),
            buildLayerSnapshot(session.soil.outer, true, session.soil),
            bootsAvailable ? buildLayerSnapshot(session.soil.boots, false, session.soil) : null,
            leggingsAvailable ? buildLayerSnapshot(session.soil.leggings, false, session.soil) : null,
            session.soil.exposedCoverage(),
            session.soil.exposedConcentration(),
            session.soil.bodyCoverage(),
            session.simulation.ground,
            session.simulation.currentMultiplier,
            new ClimateSnapshot(
                climate.automaticWet,
                climate.automaticDry,
                climate.wetCommand.level,
                climate.wetCommand.remaining,
                climate.dryCommand.level,
                climate.dryCommand.remaining,
                climate.scopedWet(),
                climate.scopedDry(),
                climate.effectiveWet(),
                climate.effectiveDry(),
                climate.effectiveWetLevel(),
                climate.effectiveDryLevel(),
                climate.moist(session.simulation.inWater, session.simulation.rain)
            )
        );
    }

    // 单遍扫描生成单个图层的不可变统计快照
    private static LayerSnapshot buildLayerSnapshot(SoilLayer layer, boolean isOuter, SoilState soil) {
        int valid = 0;
        int dirty = 0;
        int rgb;
        int averageTint;
        long rSum = 0L;
        long gSum = 0L;
        long bSum = 0L;
        double totalDepth = 0.0;
        double looseDepth = 0.0;

        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            if (!(isOuter ? soil.outerVisible(i) : layer.exists(i))) continue;
            valid++;
            if (!layer.dirty(i)) continue;
            dirty++;
            // 累计有效脏污像素的总浓度与浮尘浓度
            totalDepth += layer.depth[i];
            looseDepth += layer.loose[i];
            rgb = layer.tint[i];
            // 分通道累加以便输出可见脏像素平均色调
            rSum += (rgb >> 16) & 255;
            gSum += (rgb >> 8) & 255;
            bSum += rgb & 255;
        }
        // 分别计算各颜色通道均值并合并为 RGB 色调
        averageTint = dirty == 0 ? -1 : ((int) (rSum / dirty) << 16) | ((int) (gSum / dirty) << 8) | (int) (bSum / dirty);
        // 以有效像素与脏像素计数分别归一化覆盖率和平均浓度
        return new LayerSnapshot(
            valid,
            dirty,
            valid == 0 ? 0.0 : (double) dirty / valid,
            dirty == 0 ? 0.0 : totalDepth / dirty,
            totalDepth,
            looseDepth,
            averageTint
        );
    }

    // 忽略逐游戏刻倒计时微小变化，仅在实质权威字段变动时触发状态变化事件
    private static boolean meaningfullyChanged(PlayerSnapshot a, PlayerSnapshot b) {
        ClimateSnapshot ca = a.climate();
        ClimateSnapshot cb = b.climate();

        return !Objects.equals(a.dimensionKey(), b.dimensionKey())
            || !Objects.equals(a.worldKey(), b.worldKey())
            || a.armorCheck() != b.armorCheck()
            || a.hasBoots() != b.hasBoots()
            || a.hasLeggings() != b.hasLeggings()
            || a.bootsAvailable() != b.bootsAvailable()
            || a.leggingsAvailable() != b.leggingsAvailable()
            || !Objects.equals(a.inner(), b.inner())
            || !Objects.equals(a.outer(), b.outer())
            || !Objects.equals(a.boots(), b.boots())
            || !Objects.equals(a.leggings(), b.leggings())
            || Double.compare(a.exposedCoverage(), b.exposedCoverage()) != 0
            || Double.compare(a.exposedConcentration(), b.exposedConcentration()) != 0
            || Double.compare(a.bodyCoverage(), b.bodyCoverage()) != 0
            || Double.compare(a.groundFactor(), b.groundFactor()) != 0
            || Double.compare(a.currentMultiplier(), b.currentMultiplier()) != 0
            || ca.manualWetLevel() != cb.manualWetLevel()
            || ca.manualDryLevel() != cb.manualDryLevel()
            || ca.effectiveWetLevel() != cb.effectiveWetLevel()
            || ca.effectiveDryLevel() != cb.effectiveDryLevel()
            || ca.moist() != cb.moist()
            || Double.compare(ca.automaticWet(), cb.automaticWet()) != 0
            || Double.compare(ca.automaticDry(), cb.automaticDry()) != 0
            || Double.compare(ca.scopedWet(), cb.scopedWet()) != 0
            || Double.compare(ca.scopedDry(), cb.scopedDry()) != 0
            || Double.compare(ca.effectiveWet(), cb.effectiveWet()) != 0
            || Double.compare(ca.effectiveDry(), cb.effectiveDry()) != 0;
    }

    // 复制快照并替换修订号以保持与 ActionResult 修订号一致
    private static PlayerSnapshot withRevision(PlayerSnapshot source, long revision) {
        return new PlayerSnapshot(
            source.playerId(), revision, source.gameTick(),
            source.dimensionKey(), source.worldKey(), source.authenticated(), source.armorCheck(),
            source.hasBoots(), source.hasLeggings(), source.bootsAvailable(), source.leggingsAvailable(),
            source.inner(), source.outer(), source.boots(), source.leggings(),
            source.exposedCoverage(), source.exposedConcentration(), source.bodyCoverage(),
            source.groundFactor(), source.currentMultiplier(), source.climate()
        );
    }

    // 在递归深度保护下按产生顺序排空嵌套状态变化事件，防止后续监听器收到倒序修订号
    private void dispatchStateChange(StateChange change, DirtyShoeServerCore.Session session) {
        int baseDepth = eventDepth;
        PendingStateEvent next;

        if (closed || baseDepth >= Const.MAX_EVENT_DEPTH) return;
        pendingStateEvents.addLast(new PendingStateEvent(change, session, baseDepth + 1));
        if (dispatchingState) return;
        dispatchingState = true;
        try {
            while (!closed && (next = pendingStateEvents.pollFirst()) != null) {
                eventDepth = next.depth();
                deliverStateChange(next.change(), next.session());
            }
        } finally {
            eventDepth = baseDepth;
            pendingStateEvents.clear();
            dispatchingState = false;
        }
    }

    // 在异常隔离与会话一致性检查下向全部活跃监听器派发单条状态变化事件
    private void deliverStateChange(StateChange change, DirtyShoeServerCore.Session session) {
        UUID id = change.current().playerId();

        if (!stateListeners.isEmpty()) {
            for (ListEntry<Consumer<StateChange>> entry : List.copyOf(stateListeners)) {
                if (closed || core.sessions.get(id) != session) return;
                if (!entry.active) continue;
                try {
                    entry.value.accept(change);
                } catch (RuntimeException ex) {
                    core.bridge.logWarn("StateChange listener failed (" + ownerLabel(entry.owner) + ")", ex);
                }
            }
        }
        if (!closed && core.sessions.get(id) == session && core.bridge.hasPlatformStateListeners()) {
            try {
                core.bridge.firePlatformStateChange(change);
            } catch (RuntimeException ex) {
                core.bridge.logWarn("Platform StateChange event listener failed", ex);
            }
        }
    }

    // 返回本次操作对应的修订号，避免嵌套修改覆盖外层操作回执
    private static long commitApiRevision(long beforeRevision, DirtyShoeServerCore.Session session) {
        if (session.stateRevision == beforeRevision) session.stateRevision++;
        // 当前操作占用进入操作后的首个修订号
        return beforeRevision + 1L;
    }

    // 在直接完成土壤修改后统一提交修订号
    private long commitApiChange(UUID playerId, DirtyShoeServerCore.Session session) {
        long beforeRevision = session.stateRevision;

        if (hasStateListeners()) notifyStateChangeIfChanged(playerId, session, StateChange.Cause.API, false);
        return commitApiRevision(beforeRevision, session);
    }

    // 清空所有会话的基线快照引用以保持无监听器时零内存占用
    private void clearObservedSnapshots() {
        for (DirtyShoeServerCore.Session session : core.sessions.values()) {
            session.lastObservedSnapshot = null;
        }
    }

    // 解析在线且可写存活的玩家会话
    private DirtyShoeServerCore.Session resolveWritable(UUID playerId) {
        DirtyShoeServerCore.Session session;

        if (playerId == null) return null;
        session = core.sessions.get(playerId);
        if (session == null || !core.bridge.isRealPlayer(playerId) || session.loading || !core.writable(playerId) || session.dead) {
            return null;
        }
        return session;
    }

    // 采样回调期间失效的旧会话不能转写到同标识的新会话
    private ActionResult interrupted(UUID id, DirtyShoeServerCore.Session expected) {
        if (closed) return new ActionResult(ActionResult.Status.CLOSED, false, 0L);
        if (core.sessions.get(id) != expected) return new ActionResult(ActionResult.Status.OFFLINE, false, 0L);
        return unavailableResult(id);
    }

    // 将不可操作会话映射为对应 ActionResult 状态码
    private ActionResult unavailableResult(UUID playerId) {
        DirtyShoeServerCore.Session session = playerId == null ? null : core.sessions.get(playerId);

        if (session == null || !core.bridge.isRealPlayer(playerId)) {
            return new ActionResult(ActionResult.Status.OFFLINE, false, 0L);
        }
        if (session.loading) return new ActionResult(ActionResult.Status.LOADING, false, session.stateRevision);
        if (!core.writable(playerId)) return new ActionResult(ActionResult.Status.FROZEN, false, session.stateRevision);
        return new ActionResult(ActionResult.Status.DEAD, false, session.stateRevision);
    }

    // 判断指定护甲槽位是否处于有标签但不可用或异步加载中的状态
    private boolean isSlotUnavailable(DirtyShoeServerCore.Session session, boolean boots) {
        String id = boots ? session.bootsId : session.leggingsId;
        SoilLayer layer = boots ? session.soil.boots : session.soil.leggings;

        return id != null && (layer == null || core.isArmorUnavailable(id));
    }

    // 判断玩家皮肤内外层是否存在脏污像素或待结算预算
    private static boolean hasSkinData(SoilState soil) {
        return !soil.inner.isEmpty() || !soil.outer.isEmpty()
            || soil.contacts() > 0L || soil.dustBudget() > 0.0
            || soil.stainBudget(SoilState.Const.CHANNEL_LOW) > 0.0
            || soil.stainBudget(SoilState.Const.CHANNEL_HIGH) > 0.0;
    }

    // 收集单个护甲图层中未饱和且处于高度上限内的候选像素
    private static double collectLayerCandidates(List<StainCandidate> candidates, SoilLayer layer, double maxHeight) {
        double weight = 0.0;

        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            if (LegPixel.HEIGHTS[i] > maxHeight) continue;
            if (layer.exists(i) && layer.depth[i] < SoilLayer.Const.MAX_DEPTH) {
                candidates.add(new StainCandidate(i, layer, LegPixel.GROUND_WEIGHTS[i]));
                // 累计当前图层可接受沉积的像素权重
                weight += LegPixel.GROUND_WEIGHTS[i];
            }
        }
        return weight;
    }

    // 执行有界倍率乘法并防止溢出或非有限值污染
    private static double clampProduct(double base, double factor, double max) {
        double product;

        if (!Double.isFinite(factor) || factor < 0.0) return base;
        if (base == 0.0 || factor == 0.0) return 0.0;
        // 超过上限时提前截断以防 double 溢出至无穷大
        product = base >= max / Math.max(factor, Double.MIN_NORMAL) ? max : base * factor;
        return Math.min(max, product);
    }

    // 检查当前调用是否处于平台主线程，非主线程立即失败
    private void requirePrimaryThread() {
        if (!core.bridge.isPrimaryThread()) {
            throw new IllegalStateException("DirtyShoe API must be called on the server primary thread");
        }
    }

    // 获取不触发第三方字符串转换逻辑的安全所有者标识
    private static String ownerLabel(Object owner) {
        return owner.getClass().getName() + "@" + Integer.toHexString(System.identityHashCode(owner));
    }

    // 校验注册归属对象非空
    private static void requireOwner(Object owner) {
        if (owner == null) throw new IllegalArgumentException("Registration owner cannot be null");
    }

    // 校验注册归属对象与标识非空
    private static void requireOwnerAndId(Object owner, String id) {
        requireOwner(owner);
        if (id == null || id.isBlank()) throw new IllegalArgumentException("Registration id cannot be blank");
    }

    // 移除同归属同标识的旧修饰器提供者并置为失效
    private void removeMatchingProvider(Object owner, String id) {
        Iterator<ProviderEntry> iterator = providerEntries.iterator();
        ProviderEntry existing;

        while (iterator.hasNext()) {
            existing = iterator.next();
            if (existing.owner == owner && id.equals(existing.id)) {
                existing.active = false;
                iterator.remove();
            }
        }
    }

    // 移除同归属同玩家同标识的旧作用域修饰器并置为失效
    private static void removeMatchingScoped(List<ScopedEntry> list, Object owner, UUID playerId, String id) {
        Iterator<ScopedEntry> iterator = list.iterator();
        ScopedEntry existing;

        while (iterator.hasNext()) {
            existing = iterator.next();
            if (existing.owner == owner && playerId.equals(existing.playerId) && id.equals(existing.id)) {
                existing.active = false;
                iterator.remove();
            }
        }
    }

    // 移除同归属同方块标识的旧静态倍率条目
    private static void removeMatchingGroundFactor(List<GroundFactorEntry> list, Object owner) {
        Iterator<GroundFactorEntry> iterator = list.iterator();
        GroundFactorEntry existing;

        while (iterator.hasNext()) {
            existing = iterator.next();
            if (existing.owner == owner) {
                existing.active = false;
                iterator.remove();
            }
        }
    }

    // 移除同归属同标识的旧命名规则条目
    private static <T> void removeMatchingNamed(List<ListEntry<T>> list, Object owner, String id) {
        Iterator<ListEntry<T>> iterator = list.iterator();
        ListEntry<T> existing;

        while (iterator.hasNext()) {
            existing = iterator.next();
            if (existing.owner == owner && id.equals(existing.id)) {
                existing.active = false;
                iterator.remove();
            }
        }
    }

    // 按归属对象身份移除并失效目标列表中的全部条目
    private static <T extends Entry> int removeByOwner(List<T> list, Object owner) {
        int removed = 0;
        Iterator<T> iterator = list.iterator();
        T entry;

        while (iterator.hasNext()) {
            entry = iterator.next();
            if (entry.owner == owner) {
                entry.active = false;
                iterator.remove();
                removed++;
            }
        }
        return removed;
    }

    // 停服时批量失效并清空列表引用
    private static <T extends Entry> void deactivateAll(List<T> list) {
        for (T entry : list) entry.active = false;
        list.clear();
    }
}
