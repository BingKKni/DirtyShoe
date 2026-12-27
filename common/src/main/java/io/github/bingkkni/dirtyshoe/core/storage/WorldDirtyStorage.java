package io.github.bingkkni.dirtyshoe.core.storage;

import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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
import java.util.stream.Stream;

// 世界级持久化存储，按实际存在分片加载、支持护甲 LRU 淘汰及有序异步批量落盘
public final class WorldDirtyStorage {
    // 世界存档子目录、分片命名与护甲容量常量
    public static final class Const {
        public static final String DIR_NAME = "dirtyshoe"; // 世界目录下模组存档根文件夹名
        public static final String PLAYERS_DIR = "players"; // 玩家数据子目录名
        public static final String ARMOR_DIR = "armor"; // 护甲分片目录
        public static final int SHARD_COUNT = 256; // 稳定哈希分桶数量
        public static final int MAX_ACTIVE_ARMOR_ENTRIES = 16384; // 全局保留的最近活跃护甲上限
        public static final String ARMOR_FILE = "armor.dat"; // 旧版单一护甲脏污字典文件名
        public static final String FILE_EXT = ".dat"; // 数据文件扩展名
        private static final Pattern SHARD_NAME = Pattern.compile("^shard_([0-9a-f]{2})\\.dat$"); // 合法分片文件名匹配模式

        private Const() {}
    }

    // 主线程序列化后等待后台线程落盘的单分片快照
    private record PendingShard(int index, Path file, byte[] bytes) {}

    private final Set<Path> damaged = new HashSet<>();
    private final Set<Integer> dirtyShards = new HashSet<>();
    private final Map<Integer, Map<String, SoilLayer>> shards = new LinkedHashMap<>();
    private final LinkedHashMap<String, Integer> armorAccess = new LinkedHashMap<>(16, 0.75f, true);
    private final ConcurrentLinkedQueue<Integer> failedShards = new ConcurrentLinkedQueue<>();
    private final Path overworldRoot;
    private final Path root;
    private final BiConsumer<String, Throwable> warning;
    private int maxGlobalArmorEntries = Const.MAX_ACTIVE_ARMOR_ENTRIES;
    private int maxShardArmorEntries = DirtyShoeCodec.Const.MAX_ARMOR_ENTRIES;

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

    // 读取不超过编码体积上限的存档文件，防止异常巨型文件耗尽内存
    static byte[] readBounded(Path path) throws IOException {
        if (Files.exists(path) && Files.size(path) > DirtyShoeCodec.Const.MAX_ENCODED_BYTES) {
            throw new IOException("Storage file exceeds limit");
        }
        return AtomicFiles.readIfExists(path);
    }

    // 加载指定玩家存档；缺失或损坏时记录警告并返回全干净状态
    public DirtyShoeCodec.PlayerPersistenceData loadPlayer(UUID uuid) {
        byte[] bytes;
        Path file = playerPath(uuid);

        try {
            bytes = readBounded(file);
            return bytes == null ? DirtyShoeCodec.PlayerPersistenceData.empty() : DirtyShoeCodec.decodePlayerData(bytes);
        } catch (IOException | RuntimeException ex) {
            if (!Files.notExists(file)) damaged.add(file);
            warning.accept("Cannot load " + file, ex);
            return DirtyShoeCodec.PlayerPersistenceData.empty();
        }
    }

    // 同步原子保存单个玩家存档（先等待此前异步任务完成以防旧快照覆盖）
    public boolean savePlayer(UUID uuid, DirtyShoeCodec.PlayerPersistenceData data) {
        Path file = playerPath(uuid);

        flushPending();
        try {
            if (damaged.contains(file)) return false;
            AtomicFiles.writeAtomic(file, DirtyShoeCodec.encodePlayerData(data));
            return true;
        } catch (IOException | RuntimeException ex) {
            warning.accept("Cannot save " + file, ex);
            return false;
        }
    }

    // 在调用线程完成序列化后提交后台单线程执行器有序异步落盘
    public CompletableFuture<Boolean> savePlayerAsync(UUID uuid, DirtyShoeCodec.PlayerPersistenceData data) {
        byte[] encoded;
        Path file = playerPath(uuid);

        try {
            if (damaged.contains(file)) return CompletableFuture.completedFuture(false);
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
        AtomicFiles.runIoAsync(() -> Boolean.TRUE).join();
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

    // 读取单个护甲字典文件，解码失败时锁定禁止覆盖
    private Map<String, SoilLayer> readArmor(Path file, int index) {
        byte[] bytes;
        Map<String, SoilLayer> data;

        try {
            bytes = readBounded(file);
            if (bytes == null) return null;
            data = DirtyShoeCodec.decodeArmorStore(bytes);
            for (String id : data.keySet()) {
                if (id.isBlank() || (index >= 0 && shard(id) != index)) throw new IOException("Invalid armor shard");
            }
            return data;
        } catch (IOException | RuntimeException ex) {
            damaged.add(file);
            warning.accept("Cannot load " + file, ex);
            return new LinkedHashMap<>();
        }
    }

    // 仅枚举实际存在的分片文件读取，并保留旧版单一字典的兼容覆盖语义
    public Map<String, SoilLayer> loadArmor() {
        int index;
        Path armorDir = root.resolve(Const.ARMOR_DIR);
        Map<String, SoilLayer> legacy = readArmor(armorPath(), -1);
        Map<String, SoilLayer> current;
        Map<String, SoilLayer> result = new LinkedHashMap<>();
        Matcher matcher;

        shards.clear();
        dirtyShards.clear();
        failedShards.clear();
        armorAccess.clear();
        if (legacy != null) {
            for (var entry : legacy.entrySet()) markArmorDirty(entry.getKey(), entry.getValue());
        }
        if (Files.isDirectory(armorDir)) {
            try (Stream<Path> files = Files.list(armorDir)) {
                for (Path file : files.toList()) {
                    matcher = Const.SHARD_NAME.matcher(file.getFileName().toString());
                    if (!matcher.matches()) continue;
                    // 从两位十六进制文件名解析对应桶号
                    index = Integer.parseInt(matcher.group(1), 16);
                    current = readArmor(file, index);
                    if (current == null) continue;
                    replaceBucket(index, current);
                    dirtyShards.remove(index);
                }
            } catch (IOException | RuntimeException ex) {
                warning.accept("Cannot list " + armorDir, ex);
            }
        }
        evictExcess(null);
        for (var bucket : shards.values()) result.putAll(bucket);
        return result;
    }

    // 用分片文件内容替换对应桶并同步更新活跃访问索引
    private void replaceBucket(int index, Map<String, SoilLayer> current) {
        Map<String, SoilLayer> previous = shards.put(index, current);

        if (previous != null) {
            for (String id : previous.keySet()) armorAccess.remove(id);
        }
        for (String id : current.keySet()) armorAccess.put(id, index);
    }

    // 刷新护甲活跃时间戳以避免正在穿戴的护甲被 LRU 误淘汰
    public void touchArmor(String id) {
        if (id != null && armorAccess.containsKey(id)) {
            armorAccess.get(id);
        }
    }

    // 更新受影响分片并按容量上限淘汰最久未活跃护甲，返回本次被淘汰的 ID 列表
    public List<String> markArmorDirty(String id, SoilLayer layer) {
        int index = shard(id);
        Map<String, SoilLayer> bucket = shards.computeIfAbsent(index, ignored -> new LinkedHashMap<>());
        List<String> evicted = new ArrayList<>();

        if (layer == null || layer.isEmpty()) {
            bucket.remove(id);
            armorAccess.remove(id);
        } else {
            bucket.put(id, layer);
            armorAccess.put(id, index);
        }
        dirtyShards.add(index);
        evictExcess(evicted);
        return evicted;
    }

    // 先控制单分片不超过编码硬上限，再控制全局活跃总数不超过容量上限
    private void evictExcess(List<String> evicted) {
        int bucketIndex;
        String oldest;
        Iterator<Map.Entry<String, Integer>> it;
        Map<String, SoilLayer> bucket;
        Map.Entry<String, Integer> entry;

        for (var shardEntry : shards.entrySet()) {
            bucketIndex = shardEntry.getKey();
            bucket = shardEntry.getValue();
            if (bucket.size() <= maxShardArmorEntries) continue;
            it = armorAccess.entrySet().iterator();
            while (bucket.size() > maxShardArmorEntries && it.hasNext()) {
                entry = it.next();
                if (entry.getValue() != bucketIndex) continue;
                oldest = entry.getKey();
                it.remove();
                bucket.remove(oldest);
                dirtyShards.add(bucketIndex);
                if (evicted != null) evicted.add(oldest);
            }
        }
        if (armorAccess.size() <= maxGlobalArmorEntries) return;
        it = armorAccess.entrySet().iterator();
        while (armorAccess.size() > maxGlobalArmorEntries && it.hasNext()) {
            entry = it.next();
            oldest = entry.getKey();
            bucketIndex = entry.getValue();
            it.remove();
            bucket = shards.get(bucketIndex);
            if (bucket != null) {
                bucket.remove(oldest);
                dirtyShards.add(bucketIndex);
            }
            if (evicted != null) evicted.add(oldest);
        }
    }

    // 同步提交各脏分片（先等待此前异步写入完成），仅清除成功写入的标记
    public boolean saveDirtyArmor() {
        Path file;

        flushPending();
        for (int index : List.copyOf(dirtyShards)) {
            file = shardPath(index);
            if (damaged.contains(file) || (damaged.contains(armorPath()) && Files.notExists(file))) continue;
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
        Path file;
        List<PendingShard> batch = new ArrayList<>();

        drainFailedShards();
        if (dirtyShards.isEmpty()) return CompletableFuture.completedFuture(true);
        for (int index : List.copyOf(dirtyShards)) {
            file = shardPath(index);
            if (damaged.contains(file) || (damaged.contains(armorPath()) && Files.notExists(file))) continue;
            try {
                batch.add(new PendingShard(index, file, DirtyShoeCodec.encodeArmorStore(shards.get(index))));
                dirtyShards.remove(index);
            } catch (IOException | RuntimeException ex) {
                warning.accept("Cannot encode " + file, ex);
            }
        }
        if (batch.isEmpty()) return CompletableFuture.completedFuture(dirtyShards.isEmpty());
        return AtomicFiles.runIoAsync(() -> {
            boolean allOk = true;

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
        return saveDirtyArmor() && !damaged.contains(armorPath())
            && damaged.stream().noneMatch(file -> file.startsWith(root.resolve(Const.ARMOR_DIR)));
    }

    // 异步完整导出使用独立索引与深拷贝，后台线程不访问主线程的分片集合
    public CompletableFuture<Boolean> saveArmorAsync(Map<String, SoilLayer> armor) {
        Map<String, SoilLayer> copy = new LinkedHashMap<>();

        for (var entry : armor.entrySet()) {
            if (entry.getValue() != null) copy.put(entry.getKey(), DirtyShoeCodec.copyLayer(entry.getValue()));
        }
        return AtomicFiles.runIoAsync(() -> new WorldDirtyStorage(overworldRoot, warning).saveArmor(copy));
    }
}
