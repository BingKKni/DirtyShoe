package io.github.bingkkni.dirtyshoe.core.storage;

import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BiConsumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// 世界级持久化存储，按实际存在分片加载、支持护甲 LRU 淘汰及有序异步批量落盘
public final class WorldDirtyStorage implements DirtyStorage {
    // 世界存档子目录、分片命名与护甲容量常量
    public static final class Const {
        public static final int SHARD_COUNT = 256; // 稳定哈希分桶数量
        public static final int MAX_ACTIVE_ARMOR_ENTRIES = 16384; // 全局保留的最近活跃护甲上限
        public static final String DIR_NAME = "dirtyshoe"; // 世界目录下模组存档根文件夹名
        public static final String PLAYERS_DIR = "players"; // 玩家数据子目录名
        public static final String ARMOR_DIR = "armor"; // 护甲分片目录
        public static final String ARMOR_FILE = "armor.dat"; // 旧版单一护甲脏污字典文件名
        public static final String FILE_EXT = ".dat"; // 数据文件扩展名
        private static final Pattern SHARD_NAME = Pattern.compile("^shard_([0-9a-f]{2})\\.dat$"); // 合法分片文件名匹配模式

        private Const() {}
    }

    // 主线程序列化后等待后台线程落盘的单分片快照
    private record PendingShard(int index, Path file, byte[] bytes) {}

    private int maxGlobalArmorEntries = Const.MAX_ACTIVE_ARMOR_ENTRIES;
    private int maxShardArmorEntries = DirtyShoeCodec.Const.MAX_ARMOR_ENTRIES;
    private boolean armorLoaded;
    private boolean trimAllShards;
    private final Set<Path> damagedPlayers = new HashSet<>();
    private final Set<Integer> dirtyShards = new HashSet<>();
    private final BitSet unavailableShards = new BitSet(Const.SHARD_COUNT);
    private final Map<Integer, Map<String, SoilLayer>> shards = new LinkedHashMap<>();
    private final LinkedHashMap<String, Integer> armorAccess = new LinkedHashMap<>(16, 0.75f, true);
    private final ConcurrentLinkedQueue<Integer> failedShards = new ConcurrentLinkedQueue<>();
    private final Path overworldRoot;
    private final Path root;
    private final BiConsumer<String, Throwable> warning;

    // 绑定世界根目录与异常警告日志回调
    public WorldDirtyStorage(Path overworldRoot, BiConsumer<String, Throwable> warning) {
        this.overworldRoot = overworldRoot;
        this.root = overworldRoot.resolve(Const.DIR_NAME);
        this.warning = warning;
    }

    // 默认标准日志警告输出器
    public static void warn(String message, Throwable error) {
        Logger.getLogger("DirtyShoe").log(Level.WARNING, message, error);
    }

    // 调整护甲全局与单分片容量上限（单分片不超过编码器硬上限）
    public void setArmorCapacity(int globalLimit, int shardLimit) {
        if (globalLimit < 1 || shardLimit < 1 || shardLimit > DirtyShoeCodec.Const.MAX_ARMOR_ENTRIES) {
            throw new IllegalArgumentException("Invalid armor capacity limits");
        }
        if (shardLimit < maxShardArmorEntries && !shards.isEmpty()) trimAllShards = true;
        maxGlobalArmorEntries = globalLimit;
        maxShardArmorEntries = shardLimit;
    }

    // 计算指定玩家的存档文件路径
    public Path playerPath(UUID uuid) {
        return root.resolve(Const.PLAYERS_DIR).resolve(uuid + Const.FILE_EXT);
    }

    // 获取旧版世界级护甲脏污字典文件路径
    public Path armorPath() {
        return root.resolve(Const.ARMOR_FILE);
    }

    // 按实际读取量限制容量，避免文件在检查大小后增长导致无界分配
    static byte[] readBounded(Path path) throws IOException {
        byte[] bytes;

        try (var input = Files.newInputStream(path)) {
            // 多读一个字节以区分刚好达到上限与超限
            bytes = input.readNBytes(DirtyShoeCodec.Const.MAX_ENCODED_BYTES + 1);
            if (bytes.length > DirtyShoeCodec.Const.MAX_ENCODED_BYTES) throw new IOException("Storage file exceeds limit");
            return bytes;
        } catch (NoSuchFileException ex) {
            if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) return null;
            throw ex;
        }
    }

    // 载入个人覆写并按世界配置解析生效值，新玩家跟随配置
    public DirtyShoeCodec.PlayerPersistenceData loadPlayer(UUID uuid, boolean defaultArmorCheck) {
        byte[] bytes;
        Path file = playerPath(uuid);
        DirtyShoeCodec.PlayerPersistenceData loaded;
        SoilState state;

        try {
            bytes = readBounded(file);
            loaded = bytes == null ? null : DirtyShoeCodec.decodePlayerData(bytes);
            damagedPlayers.remove(file);
            if (loaded != null) return loaded.resolveArmorCheck(defaultArmorCheck);
        } catch (IOException | RuntimeException ex) {
            damagedPlayers.add(file);
            warning.accept("Cannot load " + file, ex);
        }
        state = new SoilState(0L);
        state.armorCheck = defaultArmorCheck;
        return DirtyShoeCodec.PlayerPersistenceData.capture(state, new Climate());
    }

    // 同步原子保存单个玩家存档（先等待此前异步任务完成以防旧快照覆盖）
    public boolean savePlayer(UUID uuid, DirtyShoeCodec.PlayerPersistenceData data) {
        Path file = playerPath(uuid);

        if (damagedPlayers.contains(file)) return false;
        AtomicFiles.flushPending();
        try {
            AtomicFiles.writeAtomic(file, DirtyShoeCodec.encodePlayerData(data));
            return true;
        } catch (IOException | RuntimeException ex) {
            warning.accept("Cannot save " + file, ex);
            return false;
        }
    }

    // 在调用线程完成序列化后提交后台单线程执行器有序异步落盘
    public CompletableFuture<Boolean> savePlayerAsync(UUID uuid, DirtyShoeCodec.PlayerPersistenceData data, boolean releaseLock) {
        byte[] encoded;
        Path file = playerPath(uuid);

        if (damagedPlayers.contains(file)) return CompletableFuture.completedFuture(false);
        try {
            encoded = DirtyShoeCodec.encodePlayerData(data);
        } catch (IOException | RuntimeException ex) {
            warning.accept("Cannot encode " + file, ex);
            return CompletableFuture.completedFuture(false);
        }
        return AtomicFiles.runIoAsync(() -> {
            try {
                AtomicFiles.writeAtomic(file, encoded);
                return true;
            } catch (IOException | RuntimeException ex) {
                warning.accept("Cannot save " + file, ex);
                return false;
            }
        });
    }

    // 等待所有已提交至单线程 I/O 执行器的异步写入任务执行完毕
    public void flushPending() {
        AtomicFiles.flushPending();
        drainFailedShards();
    }

    // 将后台异步写盘失败的分片编号回填至脏集合以便后续重试
    private void drainFailedShards() {
        Integer index;

        while ((index = failedShards.poll()) != null) {
            dirtyShards.add(index);
        }
    }

    // 按装备标识稳定分桶，文件名不包含任何外部输入
    private static int shard(String id) {
        int hash = id.hashCode();

        // 混合高低位后取非负桶号
        return Math.floorMod(hash ^ (hash >>> 16), Const.SHARD_COUNT);
    }

    // 定位世界内的护甲分片文件路径
    private Path shardPath(int index) {
        return root.resolve(Const.ARMOR_DIR).resolve(String.format(Locale.ROOT, "shard_%02x.dat", index));
    }

    // 已列出的分片即使随后消失也不能当作空桶，避免旧档覆盖新数据
    private Map<String, SoilLayer> readArmor(Path file, int index) throws IOException {
        byte[] bytes = readBounded(file);
        Map<String, SoilLayer> data;

        if (bytes == null) {
            if (index < 0) return Map.of();
            throw new NoSuchFileException(file.toString());
        }
        data = DirtyShoeCodec.decodeArmorStore(bytes);
        for (String id : data.keySet()) {
            if (id.isBlank() || (index >= 0 && shard(id) != index)) throw new IOException("Invalid armor shard");
        }
        return data;
    }

    // 仅确认目录不存在时允许新建分片，枚举失败则锁定所有未验证的桶
    private Map<Integer, Path> listShards() {
        Path armorDir = root.resolve(Const.ARMOR_DIR);
        Map<Integer, Path> files = new LinkedHashMap<>();
        Matcher matcher;

        try (var entries = Files.newDirectoryStream(armorDir)) {
            for (Path file : entries) {
                matcher = Const.SHARD_NAME.matcher(file.getFileName().toString());
                if (!matcher.matches()) continue;
                // 从两位十六进制文件名解析对应桶号
                files.put(Integer.parseInt(matcher.group(1), 16), file);
            }
        } catch (IOException | RuntimeException ex) {
            if (!(ex instanceof NoSuchFileException && Files.notExists(armorDir, LinkOption.NOFOLLOW_LINKS))) {
                unavailableShards.set(0, Const.SHARD_COUNT);
                warning.accept("Cannot list " + armorDir, ex);
            }
        }
        return files;
    }

    // 先排除已有分片的旧档记录，再逐桶校验，只有完整读取的分片可以解除保护
    public Map<String, SoilLayer> loadArmor() {
        int index;
        Map<Integer, Path> files;
        Map<String, SoilLayer> current;
        Map<String, SoilLayer> result = new LinkedHashMap<>();

        AtomicFiles.flushPending();
        shards.clear();
        dirtyShards.clear();
        failedShards.clear();
        armorAccess.clear();
        unavailableShards.clear();
        trimAllShards = false;
        files = listShards();
        try {
            for (var entry : readArmor(armorPath(), -1).entrySet()) {
                index = shard(entry.getKey());
                if (files.containsKey(index) || unavailableShards.get(index)) continue;
                bucket(index).put(entry.getKey(), entry.getValue());
                armorAccess.put(entry.getKey(), index);
                dirtyShards.add(index);
            }
        } catch (IOException | RuntimeException ex) {
            unavailableShards.set(0, Const.SHARD_COUNT);
            warning.accept("Cannot load " + armorPath(), ex);
        }
        for (int migrated : shards.keySet()) trimShard(migrated, null);
        trimGlobal(null);
        for (var entry : files.entrySet()) {
            index = entry.getKey();
            try {
                current = readArmor(entry.getValue(), index);
                unavailableShards.clear(index);
                bucket(index).putAll(current);
                for (String id : current.keySet()) armorAccess.put(id, index);
                trimShard(index, null);
                trimGlobal(null);
            } catch (IOException | RuntimeException ex) {
                unavailableShards.set(index);
                warning.accept("Cannot load " + entry.getValue(), ex);
            }
        }
        armorLoaded = true;
        for (var bucket : shards.values()) result.putAll(bucket);
        return result;
    }

    // 存档来源无法验证时不能将缺失记录视为已洗净，也不能移除物品标签
    public boolean isArmorUnavailable(String id) {
        if (id == null) return false;
        if (!armorLoaded) loadArmor();
        return unavailableShards.get(shard(id));
    }

    // 分片内也维护访问顺序，淘汰时可直接取桶首而无需扫描全局索引
    private Map<String, SoilLayer> bucket(int index) {
        return shards.computeIfAbsent(index, ignored -> new LinkedHashMap<>(16, 0.75f, true));
    }

    // 同步刷新全局和分片内的活跃顺序
    public void touchArmor(String id) {
        Integer index = armorAccess.get(id);

        if (index != null) shards.get(index).get(id);
    }

    // 更新受影响分片并按容量上限淘汰最久未活跃护甲，返回本次被淘汰的 ID 列表
    public List<String> markArmorDirty(String id, SoilLayer layer) {
        int index = shard(id);
        Map<String, SoilLayer> bucket;
        List<String> evicted;

        if (!armorLoaded) loadArmor();
        dirtyShards.add(index);
        if (unavailableShards.get(index)) return List.of();
        bucket = bucket(index);
        if (layer == null || layer.isEmpty()) {
            bucket.remove(id);
            armorAccess.remove(id);
        } else {
            bucket.put(id, layer);
            armorAccess.put(id, index);
        }
        if (!trimAllShards && bucket.size() <= maxShardArmorEntries && armorAccess.size() <= maxGlobalArmorEntries) return List.of();
        evicted = new ArrayList<>();
        if (trimAllShards) {
            for (int changed : shards.keySet()) trimShard(changed, evicted);
            trimAllShards = false;
        } else {
            trimShard(index, evicted);
        }
        trimGlobal(evicted);
        return evicted;
    }

    // 先裁剪超限分片，避免全局淘汰误删其他分片中仍可保留的条目
    private void trimShard(int index, List<String> evicted) {
        String oldest;
        Iterator<String> local;
        Map<String, SoilLayer> bucket = shards.get(index);

        if (bucket.size() <= maxShardArmorEntries) return;
        local = bucket.keySet().iterator();
        while (bucket.size() > maxShardArmorEntries) {
            oldest = local.next();
            local.remove();
            armorAccess.remove(oldest);
            dirtyShards.add(index);
            if (evicted != null) evicted.add(oldest);
        }
    }

    // 从全局访问队首淘汰最久未访问的护甲，同步标记受影响的分片
    private void trimGlobal(List<String> evicted) {
        Iterator<Map.Entry<String, Integer>> global;
        Map.Entry<String, Integer> entry;

        if (armorAccess.size() <= maxGlobalArmorEntries) return;
        global = armorAccess.entrySet().iterator();
        while (armorAccess.size() > maxGlobalArmorEntries) {
            entry = global.next();
            global.remove();
            shards.get(entry.getValue()).remove(entry.getKey());
            dirtyShards.add(entry.getValue());
            if (evicted != null) evicted.add(entry.getKey());
        }
    }

    // 同步提交各脏分片（先等待此前异步写入完成），仅清除成功写入的标记
    public boolean saveDirtyArmor() {
        Path file;

        flushPending();
        for (int index : List.copyOf(dirtyShards)) {
            if (unavailableShards.get(index)) continue;
            file = shardPath(index);
            try {
                AtomicFiles.writeAtomic(file, DirtyShoeCodec.encodeArmorStore(shards.get(index)));
                dirtyShards.remove(index);
            } catch (IOException | RuntimeException ex) {
                warning.accept("Cannot save " + file, ex);
            }
        }
        return dirtyShards.isEmpty();
    }

    // 主线程序列化全部脏分片快照后提交后台单线程执行器批量落盘
    public CompletableFuture<Boolean> saveDirtyArmorAsync() {
        boolean allEncoded;
        Path file;
        List<PendingShard> batch = new ArrayList<>();

        drainFailedShards();
        if (dirtyShards.isEmpty()) return CompletableFuture.completedFuture(true);
        for (int index : List.copyOf(dirtyShards)) {
            if (unavailableShards.get(index)) continue;
            file = shardPath(index);
            try {
                batch.add(new PendingShard(index, file, DirtyShoeCodec.encodeArmorStore(shards.get(index))));
                dirtyShards.remove(index);
            } catch (IOException | RuntimeException ex) {
                warning.accept("Cannot encode " + file, ex);
            }
        }
        // 快照中遗漏受保护或编码失败的桶时，即使其余分片全部写入也不能报告成功
        allEncoded = dirtyShards.isEmpty();
        if (batch.isEmpty()) return CompletableFuture.completedFuture(allEncoded);
        return AtomicFiles.runIoAsync(() -> {
            boolean allOk = allEncoded;

            for (PendingShard shard : batch) {
                try {
                    AtomicFiles.writeAtomic(shard.file(), shard.bytes());
                } catch (IOException | RuntimeException ex) {
                    failedShards.add(shard.index());
                    warning.accept("Cannot save " + shard.file(), ex);
                    allOk = false;
                }
            }
            return allOk;
        });
    }

    // 完整导入时对照磁盘快照，只将内容变化的装备加入写入集合
    public boolean saveArmor(Map<String, SoilLayer> armor) {
        Map<String, SoilLayer> previous = loadArmor();

        for (String id : previous.keySet()) {
            if (!armor.containsKey(id)) markArmorDirty(id, null);
        }
        for (var entry : armor.entrySet()) {
            if (!DirtyShoeCodec.sameLayer(previous.get(entry.getKey()), entry.getValue(), false)) {
                markArmorDirty(entry.getKey(), entry.getValue());
            }
        }
        return saveDirtyArmor() && unavailableShards.isEmpty();
    }

    // 异步完整导出使用独立索引与深拷贝，后台线程不访问主线程的分片集合
    public CompletableFuture<Boolean> saveArmorAsync(Map<String, SoilLayer> armor) {
        Map<String, SoilLayer> copy = new LinkedHashMap<>();
        WorldDirtyStorage target = new WorldDirtyStorage(overworldRoot, warning);

        target.setArmorCapacity(maxGlobalArmorEntries, maxShardArmorEntries);
        for (var entry : armor.entrySet()) {
            if (entry.getValue() != null) copy.put(entry.getKey(), DirtyShoeCodec.copyLayer(entry.getValue()));
        }
        return AtomicFiles.runIoAsync(() -> target.saveArmor(copy));
    }
}
