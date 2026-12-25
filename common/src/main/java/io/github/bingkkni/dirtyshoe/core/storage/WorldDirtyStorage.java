package io.github.bingkkni.dirtyshoe.core.storage;

import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.logging.Level;
import java.util.logging.Logger;

// 世界级持久化存储；读盘失败降级为干净状态，写盘失败交由服务端核心保留脏标记等待重试
public final class WorldDirtyStorage {
    // 世界存档子目录与文件名常量
    public static final class Const {
        public static final String DIR_NAME = "dirtyshoe"; // 世界目录下模组存档根文件夹名
        public static final String PLAYERS_DIR = "players"; // 玩家数据子目录名
        public static final String ARMOR_DIR = "armor"; // 护甲分片目录
        public static final int SHARD_COUNT = 256; // 稳定哈希分桶数量
        public static final String ARMOR_FILE = "armor.dat"; // 世界级护甲脏污字典文件名
        public static final String FILE_EXT = ".dat"; // 数据文件扩展名

        private Const() {}
    }

    private final Set<Path> damaged = new HashSet<>();
    private final Set<Integer> dirtyShards = new HashSet<>();
    private final Map<Integer, Map<String, SoilLayer>> shards = new LinkedHashMap<>();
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

    // 计算指定玩家的存档文件路径
    public Path playerPath(UUID uuid) {
        return root.resolve(Const.PLAYERS_DIR).resolve(uuid + Const.FILE_EXT);
    }

    // 获取世界级护甲脏污字典文件路径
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

    // 同步原子保存单个玩家存档，返回是否写入成功
    public boolean savePlayer(UUID uuid, DirtyShoeCodec.PlayerPersistenceData data) {
        Path file = playerPath(uuid);

        try {
            if (damaged.contains(file)) return false;
            AtomicFiles.writeAtomic(file, DirtyShoeCodec.encodePlayerData(data));
            return true;
        } catch (IOException | RuntimeException ex) {
            warning.accept("Cannot save " + file, ex);
            return false;
        }
    }

    // 在调用线程完成序列化后异步原子写盘，兼顾线程安全与非阻塞磁盘写入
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

    // 按装备标识稳定分桶，文件名不包含任何外部输入
    private static int shard(String id) {
        int hash = id.hashCode();

        // 混合高低位后取非负桶号
        return Math.floorMod(hash ^ (hash >>> 16), Const.SHARD_COUNT);
    }

    // 定位世界内的护甲分片
    private Path shardPath(int index) {
        return root.resolve(Const.ARMOR_DIR).resolve(String.format(Locale.ROOT, "shard_%02x.dat", index));
    }

    // 仅缺失文件允许回退旧字典，解码失败的文件禁止覆盖
    private Map<String, SoilLayer> readArmor(Path file, int index) {
        byte[] bytes;
        Map<String, SoilLayer> data;

        try {
            bytes = readBounded(file);
            if (bytes == null) return null;
            data = DirtyShoeCodec.decodeArmorStore(bytes);
            for (String id : data.keySet()) {
                if (id.isBlank() || index >= 0 && shard(id) != index) throw new IOException("Invalid armor shard");
            }
            return data;
        } catch (IOException | RuntimeException ex) {
            damaged.add(file);
            warning.accept("Cannot load " + file, ex);
            return new LinkedHashMap<>();
        }
    }

    // 已写入的分片整体覆盖旧文件中对应桶，空分片也能阻止洗净装备复活
    public Map<String, SoilLayer> loadArmor() {
        Map<String, SoilLayer> legacy = readArmor(armorPath(), -1);
        Map<String, SoilLayer> current;
        Map<String, SoilLayer> result = new LinkedHashMap<>();

        shards.clear();
        dirtyShards.clear();
        if (legacy != null) {
            for (var entry : legacy.entrySet()) markArmorDirty(entry.getKey(), entry.getValue());
        }
        if (Files.notExists(root.resolve(Const.ARMOR_DIR))) return legacy == null ? result : legacy;
        for (int i = 0; i < Const.SHARD_COUNT; i++) {
            current = readArmor(shardPath(i), i);
            if (current != null) {
                shards.put(i, current);
                dirtyShards.remove(i);
            }
        }
        for (var bucket : shards.values()) result.putAll(bucket);
        return result;
    }

    // 在主线程更新受影响分片的索引，污渍层由服务端替换而非原地并发改写
    public void markArmorDirty(String id, SoilLayer layer) {
        int index = shard(id);
        Map<String, SoilLayer> bucket = shards.computeIfAbsent(index, ignored -> new LinkedHashMap<>());

        if (layer == null || layer.isEmpty()) bucket.remove(id);
        else bucket.put(id, layer);
        dirtyShards.add(index);
    }

    // 独立提交各脏分片，仅清除成功写入的标记
    public boolean saveDirtyArmor() {
        Path file;

        for (int index : List.copyOf(dirtyShards)) {
            file = shardPath(index);
            if (damaged.contains(file) || damaged.contains(armorPath()) && Files.notExists(file)) continue;
            try {
                AtomicFiles.writeAtomic(file, DirtyShoeCodec.encodeArmorStore(shards.get(index)));
                dirtyShards.remove(index);
            } catch (IOException | RuntimeException ex) {
                warning.accept("Cannot save " + file, ex);
            }
        }
        return dirtyShards.isEmpty();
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
