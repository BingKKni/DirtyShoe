package io.github.bingkkni.dirtyshoe.core.storage;

import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;

// 客户端本地服务器缓存存储，用于连接未安装模组的插件服或原版服时按服隔离保存进度
public final class ClientLocalStorage {
    // 客户端本地缓存目录与扩展名常量
    public static final class Const {
        public static final String DIR_NAME = "dirtyshoe"; // 游戏目录下模组根文件夹名
        public static final String SERVERS_DIR = "servers"; // 按服务器地址隔离的子目录名
        public static final String FILE_EXT = ".dat"; // 缓存文件扩展名

        private Const() {}
    }

    private final Path root;
    private final BiConsumer<String, Throwable> warning;
    private final Set<Path> damaged = new HashSet<>();
    private volatile CompletableFuture<Boolean> pendingSave = CompletableFuture.completedFuture(true);

    // 绑定游戏目录与异常警告回调
    public ClientLocalStorage(Path gameDir, BiConsumer<String, Throwable> warning) {
        this.root = gameDir.resolve(Const.DIR_NAME).resolve(Const.SERVERS_DIR);
        this.warning = warning;
    }

    // 按归一化服务器地址摘要与玩家 UUID 生成隔离的本地缓存文件路径
    public Path path(String serverAddress, UUID playerUuid) {
        return root.resolve(AtomicFiles.sha256Hex(AtomicFiles.normalizeServerKey(serverAddress))).resolve(playerUuid + Const.FILE_EXT);
    }

    // 加载指定服务器与玩家的本地缓存，缺失或损坏返回 null
    public DirtyShoeCodec.ClientServerPersistenceData load(String serverAddress, UUID uuid, boolean armorCheck) {
        byte[] data;
        Path file = path(serverAddress, uuid);
        DirtyShoeCodec.ClientServerPersistenceData loaded;

        flushPending();
        try {
            data = WorldDirtyStorage.readBounded(file);
            loaded = data == null ? null : DirtyShoeCodec.decodeClientServerData(data);
            // 仅在重读成功或确认文件已移除后恢复该玩家在此服务器的写入
            damaged.remove(file);
            return loaded == null ? null : new DirtyShoeCodec.ClientServerPersistenceData(
                loaded.player().resolveArmorCheck(armorCheck), loaded.boots(), loaded.leggings());
        } catch (IOException | RuntimeException ex) {
            damaged.add(file);
            warning.accept("Cannot load " + file, ex);
            return null;
        }
    }

    // 同步保存本地缓存（退服前先等待挂起异步任务结束，防止旧数据回写覆盖新状态）
    public boolean save(String serverAddress, UUID uuid, DirtyShoeCodec.ClientServerPersistenceData data) {
        Path file = path(serverAddress, uuid);

        if (damaged.contains(file)) return false;
        flushPending();
        try {
            AtomicFiles.writeAtomic(file, DirtyShoeCodec.encodeClientServerData(data));
            return true;
        } catch (IOException | RuntimeException ex) {
            warning.accept("Cannot save " + file, ex);
            return false;
        }
    }

    // 周期性自动保存入口：调用线程先序列化字节，再提交后台 I/O 线程原子写盘
    public CompletableFuture<Boolean> saveAsync(String serverAddress, UUID uuid, DirtyShoeCodec.ClientServerPersistenceData data) {
        byte[] encoded;
        Path file = path(serverAddress, uuid);
        CompletableFuture<Boolean> future;

        if (damaged.contains(file)) return CompletableFuture.completedFuture(false);
        try {
            encoded = DirtyShoeCodec.encodeClientServerData(data);
        } catch (IOException | RuntimeException ex) {
            warning.accept("Cannot encode " + file, ex);
            return CompletableFuture.completedFuture(false);
        }
        future = AtomicFiles.runIoAsync(() -> {
            try {
                AtomicFiles.writeAtomic(file, encoded);
                return true;
            } catch (IOException | RuntimeException ex) {
                warning.accept("Cannot save " + file, ex);
                return false;
            }
        });
        pendingSave = future;
        return future;
    }

    // 等待上一次挂起的异步保存完成，避免退服同步写盘与后台写盘竞争
    public void flushPending() {
        if (!AtomicFiles.isIoThread()) pendingSave.join();
    }
}
