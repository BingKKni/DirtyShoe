package io.github.bingkkni.dirtyshoe.core.storage;

import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec.PlayerPersistenceData;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

// 服务端存储契约，数据库可独立启用玩家异步读取与护甲按需读取
public interface DirtyStorage {
    // 加载结果与读取时持有的租约代际
    record PlayerLoad(PlayerPersistenceData data, Object generation) {}

    // 无租约存储使用实例自身作为稳定标识
    default Object lockGeneration(UUID uuid) {
        return this;
    }

    // 将读取结果与代际一起传递到主线程
    default CompletableFuture<PlayerLoad> loadWithLease(UUID uuid, boolean armor) {
        return loadPlayerAsync(uuid, armor).thenApply(data -> new PlayerLoad(data, lockGeneration(uuid)));
    }

    // 是否在后台拉取玩家并获取租约
    default boolean supportsAsyncPlayerLoad() {
        return false;
    }

    // 仅异步后端需要覆盖此方法
    default CompletableFuture<PlayerPersistenceData> loadPlayerAsync(UUID uuid, boolean defaultArmorCheck) {
        return CompletableFuture.completedFuture(loadPlayer(uuid, defaultArmorCheck));
    }

    // 是否跳过护甲全量加载
    default boolean supportsLazyArmorLoad() {
        return false;
    }

    // 仅成功查询且记录不存在时返回空值
    default CompletableFuture<SoilLayer> loadArmorAsync(String armorId) {
        return CompletableFuture.failedFuture(new UnsupportedOperationException("Lazy armor loading disabled"));
    }

    // 按同一玩家的读写顺序排队释放租约
    default void releasePlayerLockAsync(UUID uuid) {}

    // 后端自行控制在线租约续期频率
    default void renewLocks(Collection<UUID> onlinePlayers) {}

    // 默认开启护甲检查时同步加载玩家
    default PlayerPersistenceData loadPlayer(UUID uuid) {
        return loadPlayer(uuid, true);
    }

    // 同步加载玩家
    PlayerPersistenceData loadPlayer(UUID uuid, boolean defaultArmorCheck);

    // 同步写入玩家
    boolean savePlayer(UUID uuid, PlayerPersistenceData data);

    // 排队写入玩家快照
    default CompletableFuture<Boolean> savePlayerAsync(UUID uuid, PlayerPersistenceData data) {
        return savePlayerAsync(uuid, data, false);
    }

    // 租约后端按玩家串行执行，提交时原子校验本次租约代际，仅写入成功才按需释放
    CompletableFuture<Boolean> savePlayerAsync(UUID uuid, PlayerPersistenceData data, boolean releaseLock);

    // 查询本地租约是否仍有效，异步后端必须提供有效期和归属判断
    default boolean ownsPlayerLock(UUID uuid) {
        return !supportsAsyncPlayerLoad();
    }

    // 本地存储加载护甲索引
    Map<String, SoilLayer> loadArmor();

    // 查询护甲是否禁止访问
    boolean isArmorUnavailable(String id);

    // 更新护甲访问时间
    void touchArmor(String id);

    // 标记变更并返回淘汰的标识
    List<String> markArmorDirty(String id, SoilLayer layer);

    // 租约后端记录产生变更的会话
    default List<String> markArmorDirty(UUID player, String id, SoilLayer layer) {
        return markArmorDirty(id, layer);
    }

    // 清除失锁会话未提交的护甲，返回需要同步失效的缓存键
    default List<String> discardPlayerArmor(UUID player) {
        return List.of();
    }

    // 释放已淘汰快照的版本元数据
    default void forgetArmor(String id) {}

    // 判断本地修订是否仍在等待提交
    default boolean pendingArmorWrite(String id) {
        return true;
    }

    // 返回需要丢弃旧缓存的冲突主键
    default Collection<String> drainArmorConflicts() {
        return List.of();
    }

    // 同步写入变更护甲
    boolean saveDirtyArmor();

    // 异步写入变更护甲
    CompletableFuture<Boolean> saveDirtyArmorAsync();

    // 等待排队任务结束
    void flushPending();
}
