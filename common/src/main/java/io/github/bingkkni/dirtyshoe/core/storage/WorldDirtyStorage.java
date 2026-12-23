package io.github.bingkkni.dirtyshoe.core.storage;

import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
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
        public static final String ARMOR_FILE = "armor.dat"; // 世界级护甲脏污字典文件名
        public static final String FILE_EXT = ".dat"; // 数据文件扩展名

        private Const() {}
    }

    private final Path root;
    private final BiConsumer<String, Throwable> warning;

    // 绑定世界根目录与异常警告日志回调
    public WorldDirtyStorage(Path overworldRoot, BiConsumer<String, Throwable> warning) {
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
            warning.accept("Cannot load " + file, ex);
            return DirtyShoeCodec.PlayerPersistenceData.empty();
        }
    }

    // 同步原子保存单个玩家存档，返回是否写入成功
    public boolean savePlayer(UUID uuid, DirtyShoeCodec.PlayerPersistenceData data) {
        Path file = playerPath(uuid);

        try {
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

    // 加载世界护甲脏污字典，缺失或损坏时返回空字典
    public Map<String, SoilLayer> loadArmor() {
        byte[] bytes;
        Path file = armorPath();

        try {
            bytes = readBounded(file);
            return bytes == null ? new LinkedHashMap<>() : DirtyShoeCodec.decodeArmorStore(bytes);
        } catch (IOException | RuntimeException ex) {
            warning.accept("Cannot load " + file, ex);
            return new LinkedHashMap<>();
        }
    }

    // 同步原子保存世界护甲脏污字典
    public boolean saveArmor(Map<String, SoilLayer> armor) {
        Path file = armorPath();

        try {
            AtomicFiles.writeAtomic(file, DirtyShoeCodec.encodeArmorStore(armor));
            return true;
        } catch (IOException | RuntimeException ex) {
            warning.accept("Cannot save " + file, ex);
            return false;
        }
    }

    // 在调用线程编码当前护甲字典后异步原子落盘
    public CompletableFuture<Boolean> saveArmorAsync(Map<String, SoilLayer> armor) {
        byte[] encoded;
        Path file = armorPath();

        try {
            encoded = DirtyShoeCodec.encodeArmorStore(armor);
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
}
