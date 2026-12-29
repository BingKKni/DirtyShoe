package io.github.bingkkni.dirtyshoe.bukkit;

import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec.PlayerPersistenceData;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyStorage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

// 按玩家排队，等待跨服交接时释放工作线程和数据库连接
abstract class LeaseStorage implements DirtyStorage, AutoCloseable {
    // 队列和退避边界
    static final class Const {
        static final int CAPACITY = 8192; // 在途请求上限
        static final int FIRST = 25; // 初始退避毫秒数
        static final int MAX = 100; // 最长轮询间隔
        static final int SAFETY_DIVISOR = 10; // 租期安全余量分母
        static final long MAX_MARGIN = 100; // 安全余量毫秒上限
        static final int BATCH = 500; // 单批主键上限
        static final int FLUSH_SECONDS = 30; // 收尾总等待上限
        static final int RETRY_MS = 1000; // 初始化失败冷却期
        static final long GRACE = TimeUnit.HOURS.toMillis(2); // 过期清理宽限期
        static final long UNKNOWN = -1L; // 首次插入标记
        static final String MAINTENANCE = "maintenance"; // 批量续期队列

        private Const() {}
    }

    // 带有数据库版本号的二进制快照
    record Row(long version, byte[] data) {}

    // 护甲快照与读取时的完整比较条件
    record ArmorRow(ArmorVersion stamp, byte[] data) {
        // 拒绝损坏的代际和版本，避免把存量记录当作首次插入
        ArmorRow {
            if (stamp.version() < 0 || stamp.generation() == null || !UUID.fromString(stamp.generation()).toString().equals(stamp.generation())) {
                throw new IllegalArgumentException("Invalid armor generation or version");
            }
        }
    }

    // 每次物理新建独立分配代际，墓碑沿用原代际
    record ArmorVersion(String generation, long version) {
        // 首次写入只允许插入
        static ArmorVersion create() {
            return new ArmorVersion(UUID.randomUUID().toString(), Const.UNKNOWN);
        }

        // 按数据库写入规则推进版本，禁止溢出回绕
        ArmorVersion next() {
            // 首次插入标记递增后即为初始版本
            return new ArmorVersion(generation, Math.incrementExact(version));
        }
    }

    // 每次加载独立建立代际，旧写入不得使用后续租约
    static final class Lease {
        final Set<String> rejected = ConcurrentHashMap.newKeySet();
        final Set<String> pieces = ConcurrentHashMap.newKeySet();
        final UUID player;
        final String token = UUID.randomUUID().toString();
        volatile boolean leaving;
        volatile long until;
        long version;

        // 绑定当前持有者
        Lease(UUID player) {
            this.player = player;
        }
    }

    // 以对象身份确认写入完成期间未被修改
    private static final class Change {
        final Lease lease;
        final SoilLayer layer;
        CompletableFuture<Boolean> write;

        // 修改标识每次独立创建
        Change(Lease lease, SoilLayer layer) {
            this.lease = lease;
            this.layer = layer;
        }
    }

    final Settings.Database db;
    final String owner;
    final BiConsumer<String, Throwable> warning;
    private final ThreadPoolExecutor workers;
    private final ThreadPoolExecutor commits;
    private final ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1);
    private final Map<Object, CompletableFuture<?>> tails = new HashMap<>();
    private final Map<UUID, Lease> leases = new ConcurrentHashMap<>();
    private final Map<UUID, CompletableFuture<Void>> waiting = new ConcurrentHashMap<>();
    private final Map<String, Change> changes = new ConcurrentHashMap<>();
    private final Map<String, Long> touches = new ConcurrentHashMap<>();
    private final Map<String, ArmorVersion> versions = new ConcurrentHashMap<>();
    private final Set<String> conflicts = ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor maintenance = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
        new LinkedBlockingQueue<>(), task -> new Thread(task, "DirtyShoe-Maintenance"));
    private CompletableFuture<Void> ready;
    private volatile long retryAt;
    private volatile long shutdownDeadline;
    private boolean maintaining;
    private UnlockBus bus;
    private int pending;
    private long nextRenew;
    private long nextCleanup;
    private long nextTouch;

    // 普通请求在入队时限流，关键提交独立执行
    LeaseStorage(Settings.Database db, BiConsumer<String, Throwable> warning) {
        this.db = db;
        this.warning = warning;
        owner = db.owner() != null && !db.owner().isBlank() ? db.owner() : UUID.randomUUID().toString();
        // 错开各服首次清理时间
        nextCleanup = System.currentTimeMillis() + ThreadLocalRandom.current().nextLong(TimeUnit.MINUTES.toMillis(10));
        workers = new ThreadPoolExecutor(db.maximum(), db.maximum(), 0, TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<>(), task -> new Thread(task, "DirtyShoe-DB"));
        // 提交和续租无需等待普通查询队列排空，数据库连接数仍由驱动限制
        commits = new ThreadPoolExecutor(db.maximum(), db.maximum(), 0, TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<>(), task -> new Thread(task, "DirtyShoe-Commit"));
        timer.setRemoveOnCancelPolicy(true);
    }

    // 所有请求共享一次异步初始化
    final void start(Settings.Redis redis) {
        initialize();
        if (redis.enabled()) bus = new UnlockBus(redis, this::wake, warning);
    }

    // 初始化失败时先回收半开的连接，后续请求共享冷却后的重连
    private synchronized CompletableFuture<Void> initialize() {
        if (ready != null && (!ready.isCompletedExceptionally() || System.currentTimeMillis() < retryAt)) return ready;
        ready = async(commits, () -> {
            try {
                open();
            } catch (Exception ex) {
                retryAt = System.currentTimeMillis() + Const.RETRY_MS;
                disconnect();
                throw ex;
            }
            return null;
        });
        ready.whenComplete((ok, error) -> {
            if (error != null) warning.accept("Storage initialization failed", error);
        });
        return ready;
    }

    // 建立连接并准备索引
    abstract void open() throws Exception;

    // 竞争失败返回空值，数据库错误直接抛出
    abstract Row acquire(UUID id, long now, long until, Lease lease) throws Exception;

    // 空数据只释放，非空数据检查版本后提交
    abstract boolean write(UUID id, long version, byte[] data, boolean release, long now) throws Exception;

    // 批量延长仍有效的本服租约
    abstract Set<UUID> renew(Map<UUID, Lease> batch, long now, long until) throws Exception;

    // 直接调用时也捕获原始租约代际
    final int renew(Collection<UUID> ids, long now, long until) throws Exception {
        Map<UUID, Lease> batch = new HashMap<>();

        for (UUID id : ids) batch.put(id, leases.get(id));
        return renew(batch, now, until).size();
    }

    // 精确读取单件护甲
    abstract ArmorRow readArmor(String id) throws Exception;

    // 空值删除单件护甲
    abstract boolean writeArmor(String id, ArmorVersion version, byte[] data, long now, Lease lease) throws Exception;

    // 刷新已有护甲访问时间
    abstract void touch(Collection<String> ids, long now) throws Exception;

    // 按访问时间索引清理
    abstract boolean cleanup(long cutoff) throws Exception;

    // 关闭后端连接
    abstract void disconnect();

    // 将检查异常保留到调用方的完成事件
    private <T> CompletableFuture<T> async(ThreadPoolExecutor executor, Callable<T> operation) {
        CompletableFuture<T> result = new CompletableFuture<>();
        FutureTask<T> task = new FutureTask<>(operation) {
            // 队列任务被强制取消时也要唤醒串行队列和上层调用者
            protected void done() {
                if (isCancelled()) result.cancel(false);
                else try {
                    result.complete(get());
                } catch (Exception ex) {
                    result.completeExceptionally(ex.getCause() == null ? ex : ex.getCause());
                }
            }
        };

        executor.execute(task);
        return result;
    }

    // 前一任务失败也要继续处理同键的释放和重登
    private synchronized <T> CompletableFuture<T> queue(Object key, boolean critical, Supplier<CompletableFuture<T>> task) {
        CompletableFuture<?> previous = tails.get(key);
        CompletableFuture<T> result;

        if (!critical && pending >= Const.CAPACITY) return CompletableFuture.failedFuture(new RejectedExecutionException());
        pending++;
        result = (previous == null ? initialize() : previous.handle((value, error) -> null).thenCompose(ignored -> initialize()))
            .thenCompose(ignored -> task.get());
        tails.put(key, result);
        result.whenComplete((value, error) -> {
            synchronized (this) {
                tails.remove(key, result);
                pending--;
                notifyAll();
            }
            if (error != null) warning.accept("Storage request failed: " + key, error);
        });
        return result;
    }

    // 仅唤醒正在等待该玩家的请求，通知本身不授予租约
    void wake(UUID id) {
        CompletableFuture<Void> signal = waiting.get(id);

        if (signal != null) signal.complete(null);
    }

    // 先登记通知再竞争，避免查询和等待之间漏掉解锁事件
    private CompletableFuture<PlayerLoad> attempt(UUID id, boolean armor, long deadline, int delay) {
        CompletableFuture<Void> signal = new CompletableFuture<>();

        waiting.put(id, signal);
        return async(workers, () -> {
            long now = System.currentTimeMillis();
            // 租约从发起查询时开始计算，避免本地过度估计有效期
            long until = now + db.lease();
            Lease lease = new Lease(id);
            Row row = acquire(id, now, until, lease);
            SoilState state;

            if (row == null) return null;
            if (!safe(until)) throw new IOException("Expired acquisition " + id);
            lease.version = row.version();
            lease.until = until;
            leases.put(id, lease);
            if (row.data() != null) return new PlayerLoad(DirtyShoeCodec.decodePlayerData(row.data()).resolveArmorCheck(armor), lease);
            state = new SoilState(0L);
            state.armorCheck = armor;
            return new PlayerLoad(PlayerPersistenceData.capture(state, new Climate()), lease);
        }).thenCompose(data -> {
            // 只在确实存在其他持有者时消耗等待预算
            long remaining = deadline - System.nanoTime();

            if (data != null) return CompletableFuture.completedFuture(data);
            if (shutdownDeadline != 0 || remaining <= 0) return CompletableFuture.failedFuture(new IOException("Lease busy: " + id));
            timer.schedule(() -> signal.complete(null), Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(delay)), TimeUnit.NANOSECONDS);
            // 退避逐步增加至上限
            return signal.thenCompose(ignored -> attempt(id, armor, deadline, Math.min(Const.MAX, delay * 2)));
        }).whenComplete((value, error) -> waiting.remove(id, signal));
    }

    // 启用核心异步加入流程
    public boolean supportsAsyncPlayerLoad() {
        return true;
    }

    // 每次加入独立计算竞争时限
    public CompletableFuture<PlayerPersistenceData> loadPlayerAsync(UUID id, boolean armor) {
        return loadWithLease(id, armor).thenApply(PlayerLoad::data);
    }

    // 使用租约实例区分同一玩家的不同登录
    public Object lockGeneration(UUID id) {
        return leases.get(id);
    }

    // 同一玩家的读取与代际捕获在串行队列中完成
    public CompletableFuture<PlayerLoad> loadWithLease(UUID id, boolean armor) {
        // 排队等待本服保存的时间不计入跨服等待
        return queue(id, false, () -> attempt(id, armor, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(db.waitMs()), Const.FIRST));
    }

    // 同步入口仅供离线调用
    public PlayerPersistenceData loadPlayer(UUID id, boolean armor) {
        return loadPlayerAsync(id, armor).join();
    }

    // 保留足够时间完成最后一次事务提交
    final boolean safe(long until) {
        // 按租期比例保留网络余量
        return budget(until) > 0;
    }

    // 限制驱动等待时间，禁止将已到期的请求送入连接池
    final long budget(long until) {
        // 从剩余租期扣除提交安全余量
        return until - System.currentTimeMillis() - Math.min(Const.MAX_MARGIN, db.lease() / Const.SAFETY_DIVISOR);
    }

    // 获取同一实例持有的本地截止时间
    final long localDeadline(UUID player) {
        Lease lease = leases.get(player);

        return lease == null ? 0 : lease.until;
    }

    // 后台任务必须仍属于原代际
    final boolean valid(Lease lease) {
        return lease != null && leases.get(lease.player) == lease && safe(lease.until);
    }

    // 数据库明确拒绝当前持有者时立即冻结原代际
    final boolean lost(Lease lease) {
        leases.remove(lease.player, lease);
        return false;
    }

    // 主线程只检查本地截止时间
    public boolean ownsPlayerLock(UUID id) {
        Lease lease = leases.get(id);

        return lease != null && safe(lease.until);
    }

    // 成功提交才更新本地版本并触发通知
    private boolean commit(UUID id, Lease lease, byte[] bytes, boolean release) throws Exception {
        long now = System.currentTimeMillis();

        if (lease == null || leases.get(id) != lease) return false;
        if (!safe(lease.until)) {
            leases.remove(id, lease);
            return false;
        }
        if (!write(id, lease.version, bytes, release, now) || !safe(lease.until)) {
            warning.accept("Lease rejected player write " + id, null);
            leases.remove(id, lease);
            return false;
        }
        if (bytes != null) lease.version++;
        if (release) {
            leases.remove(id, lease);
            if (bus != null) bus.publish(id);
        }
        return true;
    }

    // 捕获提交时的租约，避免重登后旧任务覆盖新数据
    public CompletableFuture<Boolean> savePlayerAsync(UUID id, PlayerPersistenceData data, boolean release) {
        Lease lease = leases.get(id);
        CompletableFuture<Boolean> armor = release ? saveEquipped(lease) : CompletableFuture.completedFuture(true);

        return queue(id, true, () -> armor.thenCompose(saved -> !saved ? CompletableFuture.completedFuture(false) :
            async(commits, () -> commit(id, lease, DirtyShoeCodec.encodePlayerData(data), release)))).whenComplete((ok, error) -> {
                if (error == null && Boolean.TRUE.equals(ok)) return;
                if (lease != null && release) lease.leaving = false;
                warning.accept("Unsaved player snapshot " + id, error);
            });
    }

    // 同步保存仅供离线调用
    public boolean savePlayer(UUID id, PlayerPersistenceData data) {
        return savePlayerAsync(id, data).join();
    }

    // 加载期间离线时也必须等读取结束后释放
    public void releasePlayerLockAsync(UUID id) {
        Lease lease = leases.get(id);
        CompletableFuture<Boolean> armor = saveEquipped(lease);

        queue(id, true, () -> armor.handle((ok, failure) -> failure).thenCompose(failure -> {
            Lease current = lease == null ? leases.get(id) : lease;

            if (current == null) return CompletableFuture.completedFuture(true);
            // 同键队列内重试，不能越过下一次登录
            return (failure == null && lease != null ? armor : saveEquipped(current)).thenCompose(saved ->
                    !saved ? CompletableFuture.completedFuture(false) : async(commits, () -> {
                try {
                    return commit(id, current, null, true);
                } catch (Exception ex) {
                    warning.accept("Retrying lease release " + id, ex);
                    return commit(id, current, null, true);
                }
            }));
        }));
    }

    // 每批独立续租，少量未命中时按相同主键集合核实
    public void renewLocks(Collection<UUID> online) {
        long now = System.currentTimeMillis();
        Map<UUID, Lease> batch = new HashMap<>();
        Lease lease;

        if (now < nextRenew) return;
        leases.entrySet().removeIf(entry -> !safe(entry.getValue().until));
        // 在租约到期前预留重试时间
        nextRenew = now + db.lease() / 3;
        for (UUID id : online) {
            lease = leases.get(id);
            if (lease != null && !lease.leaving && valid(lease)) batch.put(id, lease);
        }
        if (!batch.isEmpty()) queue(Const.MAINTENANCE, true, () -> async(commits, () -> {
            List<UUID> keys = new ArrayList<>(batch.keySet());

            for (int i = 0; i < keys.size(); i += Const.BATCH) {
                // 尾批只截取剩余主键
                renewBatch(keys.subList(i, Math.min(keys.size(), i + Const.BATCH)), batch);
            }
            return true;
        }));
        maintain(now);
    }

    // 仅发布后端确认且原租约未中断的续期结果
    private void renewBatch(List<UUID> keys, Map<UUID, Lease> batch) {
        long start = System.currentTimeMillis();
        // 截止时间按本批发起时间计算
        long until = start + db.lease();
        Set<UUID> ok;
        Map<UUID, Lease> active = new HashMap<>();
        Lease lease;

        keys = keys.stream().filter(id -> valid(batch.get(id)) && !batch.get(id).leaving).toList();
        if (keys.isEmpty()) return;
        try {
            for (UUID id : keys) active.put(id, batch.get(id));
            ok = renew(active, start, until);
        } catch (Exception ex) {
            warning.accept("Lease renewal failed " + keys, ex);
            ok = Set.of();
        }
        for (UUID id : keys) {
            lease = batch.get(id);
            if (ok.contains(id) && valid(lease) && safe(until)) lease.until = until;
            else leases.remove(id, lease);
        }
    }

    // 分批合并访问写回，期间新增的访问留给下轮
    private void flushTouches(long now) throws Exception {
        Map<String, Long> batch = new HashMap<>();

        for (var entry : touches.entrySet()) {
            if (entry.getValue() > now) continue;
            batch.put(entry.getKey(), entry.getValue());
            if (batch.size() == Const.BATCH) {
                touch(batch.keySet(), now);
                batch.forEach(touches::remove);
                batch.clear();
            }
        }
        if (!batch.isEmpty()) {
            touch(batch.keySet(), now);
            batch.forEach(touches::remove);
        }
    }

    // 低优先级任务独立执行，避免占用续租工作线程
    private synchronized void maintain(long now) {
        if (db.days() <= 0 || maintaining || now < nextTouch && now < nextCleanup) return;
        maintaining = true;
        initialize().thenCompose(ignored -> async(maintenance, () -> {
            try {
                if (now >= nextTouch) {
                    flushTouches(now);
                    nextTouch = now + TimeUnit.HOURS.toMillis(1);
                }
                if (now >= nextCleanup) {
                    // 给异步访问写回预留宽限期
                    nextCleanup = now + (cleanup(now - TimeUnit.DAYS.toMillis(db.days()) - Const.GRACE)
                        ? TimeUnit.MINUTES.toMillis(1) : TimeUnit.HOURS.toMillis(12));
                }
            } catch (Exception ex) {
                throw new CompletionException(ex);
            }
            return null;
        })).whenComplete((ok, error) -> {
            if (error != null) warning.accept("Armor maintenance failed", error);
            synchronized (this) {
                maintaining = false;
                notifyAll();
            }
        });
    }

    // 禁止启动扫描
    public boolean supportsLazyArmorLoad() {
        return true;
    }

    // 不在内存建立全库索引
    public Map<String, SoilLayer> loadArmor() {
        return Map.of();
    }

    // 缺失记录和损坏记录分别处理
    public CompletableFuture<SoilLayer> loadArmorAsync(String id) {
        return queue(id, false, () -> async(workers, () -> {
            ArmorRow row = readArmor(id);
            SoilLayer layer;

            if (row == null) {
                versions.remove(id);
                resolved(id);
                return null;
            }
            versions.put(id, row.stamp());
            if (row.data() == null) {
                resolved(id);
                return null;
            }
            layer = DirtyShoeCodec.decodeArmorStore(row.data()).get(id);
            if (layer == null) throw new IOException("Invalid armor snapshot " + id);
            resolved(id);
            touchArmor(id);
            return layer;
        }));
    }

    // 只有成功读取权威状态后才允许再次交接
    private void resolved(String id) {
        for (Lease lease : leases.values()) lease.rejected.remove(id);
    }

    // 冲突通知由主线程消费
    public boolean isArmorUnavailable(String id) {
        return conflicts.contains(id);
    }

    // 合并同一护甲的连续访问
    public void touchArmor(String id) {
        if (db.days() > 0) touches.put(id, System.currentTimeMillis());
    }

    // 数据库写入必须绑定持锁玩家
    public List<String> markArmorDirty(String id, SoilLayer layer) {
        return List.of(id);
    }

    // 记录本次会话修改过的所有护甲，包括已脱下和删除的记录
    public List<String> markArmorDirty(UUID player, String id, SoilLayer layer) {
        Lease lease = player == null ? null : leases.get(player);

        if (!valid(lease) || lease.leaving || lease.rejected.contains(id) || conflicts.contains(id)) return List.of(id);
        lease.pieces.add(id);
        changes.put(id, new Change(lease, layer));
        return List.of();
    }

    // 失锁后立即清理旧代际，防止本服重登复用未落盘的旧图层
    public List<String> discardPlayerArmor(UUID player) {
        List<String> discarded = new ArrayList<>();
        Change change;

        for (var entry : changes.entrySet()) {
            change = entry.getValue();
            if (change.lease.player.equals(player) && !valid(change.lease)
                    && changes.remove(entry.getKey(), change)) discarded.add(entry.getKey());
        }
        if (!discarded.isEmpty()) warning.accept("Discarded armor without lease " + player + " " + discarded, null);
        return discarded;
    }

    // 仅释放无待写快照的版本号
    public void forgetArmor(String id) {
        if (!changes.containsKey(id)) versions.remove(id);
    }

    // 未完成的写入仍需保留本地缓存
    public boolean pendingArmorWrite(String id) {
        return changes.containsKey(id);
    }

    // 主线程重新绑定发生冲突的护甲
    public Collection<String> drainArmorConflicts() {
        Set<String> result = new HashSet<>(conflicts);

        conflicts.removeAll(result);
        return result;
    }

    // 同一主键串行推进版本，冲突时丢弃旧快照并重新读取
    private synchronized CompletableFuture<Boolean> savePiece(String id, Change change) {
        SoilLayer layer;

        if (change.write != null && !change.write.isCompletedExceptionally()) return change.write;
        layer = change.layer == null ? null : DirtyShoeCodec.copyLayer(change.layer);
        change.write = queue(id, true, () -> async(commits, () -> {
            long now = System.currentTimeMillis();
            ArmorVersion version = versions.get(id);
            ArmorVersion next;
            byte[] data = layer == null ? null : DirtyShoeCodec.encodeArmorStore(Map.of(id, layer));

            if (version == null) version = ArmorVersion.create();
            next = version.next();
            if (!valid(change.lease) || change.lease.rejected.contains(id) || conflicts.contains(id)
                    || !writeArmor(id, version, data, now, change.lease) || !valid(change.lease)) {
                change.lease.rejected.add(id);
                conflicts.add(id);
                changes.remove(id, change);
                warning.accept("Rejected stale armor " + id + " version " + version, null);
                return false;
            }
            // 新建从初始版本开始，后续写入随数据库同步递增
            versions.put(id, next);
            changes.remove(id, change);
            return true;
        }));
        return change.write;
    }

    // 绑定本次离场的穿戴标识，失败重试时重新检查未写入的变更
    void prepareExit(UUID player, String[] ids) {
        Lease lease = leases.get(player);

        if (lease == null) return;
        for (String id : ids) {
            if (id == null) continue;
            lease.pieces.add(id);
        }
    }

    // 离场写入只需等待该玩家携带的变更，避免其他玩家阻塞切服
    private CompletableFuture<Boolean> saveEquipped(Lease lease) {
        Map<String, CompletableFuture<Boolean>> writes = new HashMap<>();
        Change change;

        if (lease == null) return CompletableFuture.completedFuture(false);
        lease.leaving = true;
        for (String id : lease.pieces) {
            change = changes.get(id);
            if (change == null || change.lease != lease) continue;
            // 仅收敛离场结果，保留原写入异常供下次保存重试
            writes.put(id, savePiece(id, change).handle((ok, error) -> {
                if (error != null) warning.accept("Unsaved equipped armor " + id, error);
                return error == null && Boolean.TRUE.equals(ok);
            }));
        }
        return saved(writes.values()).thenApply(ok -> ok && lease.rejected.isEmpty());
    }

    // 等待整批完成后检查每件护甲的提交结果
    private static CompletableFuture<Boolean> saved(Collection<CompletableFuture<Boolean>> writes) {
        return CompletableFuture.allOf(writes.toArray(CompletableFuture[]::new))
                .thenApply(ignored -> writes.stream().allMatch(CompletableFuture::join));
    }

    // 各件护甲独立写入，全部完成后确认本批修订
    public CompletableFuture<Boolean> saveDirtyArmorAsync() {
        List<CompletableFuture<Boolean>> writes = changes.entrySet().stream()
            .map(entry -> savePiece(entry.getKey(), entry.getValue())).toList();

        return saved(writes);
    }

    // 关服时补写剩余护甲
    public boolean saveDirtyArmor() {
        try {
            return saveDirtyArmorAsync().get(remaining(), TimeUnit.NANOSECONDS);
        } catch (Exception ex) {
            warning.accept("Unsaved armor " + changes.keySet(), ex);
            return false;
        }
    }

    // 停服所有阶段共享同一等待预算
    void beginShutdown() {
        if (shutdownDeadline == 0) shutdownDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(Const.FLUSH_SECONDS);
        waiting.values().forEach(signal -> signal.complete(null));
    }

    // 普通刷盘单独限时
    private long remaining() {
        // 使用单调时钟防止系统时间调整延长等待
        return shutdownDeadline == 0 ? TimeUnit.SECONDS.toNanos(Const.FLUSH_SECONDS) : Math.max(0, shutdownDeadline - System.nanoTime());
    }

    // 等待初始化、在途任务以及完成回调排入的收尾任务
    public synchronized void flushPending() {
        // 根据剩余等待时间确定本次刷盘的截止时刻
        long deadline = System.nanoTime() + remaining();
        long left;

        try {
            while (pending != 0 || maintaining || ready != null && !ready.isDone()) {
                // 每次唤醒后重算剩余预算
                left = deadline - System.nanoTime();
                if (left <= 0) throw new TimeoutException("Storage flush");
                TimeUnit.NANOSECONDS.timedWait(this, Math.min(left, TimeUnit.MILLISECONDS.toNanos(Const.MAX)));
            }
        } catch (InterruptedException | TimeoutException ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            warning.accept("Unfinished storage requests " + tails.keySet() + " armor " + changes.keySet(), ex);
            throw new CompletionException(ex);
        }
    }

    // 超时后中断未完成工作并明确报告
    private void stop(ThreadPoolExecutor executor) {
        executor.shutdown();
        try {
            if (executor.awaitTermination(remaining(), TimeUnit.NANOSECONDS)) return;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        cancelQueued(executor.shutdownNow());
    }

    // 显式完成被移出队列的任务
    private void cancelQueued(List<Runnable> tasks) {
        for (Runnable task : tasks) {
            if (task instanceof FutureTask<?> future) future.cancel(false);
        }
        warning.accept("Storage executor timeout " + tasks.size(), null);
    }

    // 强制停止后等待驱动请求退出再释放连接
    private void disconnectAfterTermination() {
        for (var executor : List.of(workers, commits, maintenance)) {
            while (!executor.isTerminated()) {
                try {
                    executor.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS);
                } catch (InterruptedException ignored) {
                    // 驱动仍在使用连接时必须继续等待
                }
            }
        }
        disconnect();
    }

    // 在限时收尾后停止各工作队列
    public void close() {
        beginShutdown();
        try {
            flushPending();
            if (!changes.isEmpty()) saveDirtyArmor();
            for (UUID id : List.copyOf(leases.keySet())) releasePlayerLockAsync(id);
            flushPending();
            if (!changes.isEmpty()) warning.accept("Unsaved armor " + changes.keySet(), null);
            if (!leases.isEmpty()) warning.accept("Unreleased players " + leases.keySet(), null);
        } finally {
            timer.shutdownNow();
            waiting.values().forEach(signal -> signal.cancel(false));
            stop(timer);
            stop(maintenance);
            stop(workers);
            stop(commits);
            if (bus != null) bus.close();
            if (workers.isTerminated() && commits.isTerminated() && maintenance.isTerminated()) disconnect();
            else new Thread(this::disconnectAfterTermination, "DirtyShoe-Drain").start();
        }
    }
}
