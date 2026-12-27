package io.github.bingkkni.dirtyshoe.core.storage;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

// 原子文件读写、异步磁盘 I/O 执行器、摘要哈希与服务器地址归一化工具
public final class AtomicFiles {
    // 默认端口、临时文件命名与 I/O 线程常量
    public static final class Const {
        public static final String DEFAULT_PORT = ":25565"; // 未显式指定端口时的默认端口后缀
        public static final String TEMP_PREFIX = ".dirtyshoe-"; // 原子写盘临时文件名前缀
        public static final String TEMP_SUFFIX = ".tmp"; // 原子写盘临时文件名后缀
        public static final String IO_THREAD_NAME = "DirtyShoe-IO"; // 后台异步写盘守护线程名

        static final int CLOSE_SECONDS = 30; // 插件卸载等待上限

        private Const() {}
    }

    private static volatile Thread ioThread;
    private static volatile long shutdownDeadline;
    private static CompletableFuture<Void> barrier = CompletableFuture.completedFuture(null);
    private static final HexFormat HEX = HexFormat.of(); // 小写十六进制编码器
    private static final ThreadLocal<MessageDigest> SHA256 = ThreadLocal.withInitial(() -> { // 各线程独立的摘要实例
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new AssertionError(ex);
        }
    });
    private static ExecutorService executor = createExecutor();

    private AtomicFiles() {}

    // 队列保留调用方的结果句柄，强停时可取消尚未执行的任务
    private record IoTask<T>(Supplier<T> action, CompletableFuture<T> result) implements Runnable {
        // 异常交给调用方处理，避免中断后续文件任务
        public void run() {
            if (result.isDone()) return;
            try {
                result.complete(action.get());
            } catch (Throwable error) {
                result.completeExceptionally(error);
            }
        }
    }

    // 单线程保证同一文件按提交顺序写入
    private static ExecutorService createExecutor() {
        return Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, Const.IO_THREAD_NAME);

            thread.setDaemon(true);
            ioThread = thread;
            return thread;
        });
    }

    // 插件重启时只重建已经退出的执行器，保持文件写入顺序
    public static synchronized void start() {
        if (!executor.isShutdown()) return;
        if (!executor.isTerminated()) throw new IllegalStateException("File worker still draining");
        executor = createExecutor();
        ioThread = null;
        barrier = CompletableFuture.completedFuture(null);
        shutdownDeadline = 0;
    }

    // 按序调度读写任务
    public static synchronized <T> CompletableFuture<T> runIoAsync(Supplier<T> task) {
        CompletableFuture<T> result = new CompletableFuture<>();

        start();
        executor.execute(new IoTask<>(Objects.requireNonNull(task), result));
        barrier = null;
        return result;
    }

    // 按线程身份判断重入，避免同名外部线程绕过等待
    static boolean isIoThread() {
        return Thread.currentThread() == ioThread;
    }

    // 等待此前任务及其同步完成回调，连续同步保存时复用同一屏障
    static void flushPending() {
        CompletableFuture<Void> pending;

        // 执行器内已按序执行完前序任务，不能等待排在自己后面的屏障
        if (isIoThread()) return;
        synchronized (AtomicFiles.class) {
            start();
            if (barrier == null) barrier = runIoAsync(() -> null);
            pending = barrier;
        }
        // 等待期间允许完成回调提交新任务
        if (shutdownDeadline == 0) {
            pending.join();
            return;
        }
        try {
            pending.get(remaining(), TimeUnit.NANOSECONDS);
        } catch (InterruptedException | ExecutionException | TimeoutException ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new CompletionException(ex);
        }
    }

    // 停服刷盘和回收线程共享同一预算
    public static void beginShutdown() {
        shutdownDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(Const.CLOSE_SECONDS);
    }

    // 用单调时钟计算当前剩余等待时间
    private static long remaining() {
        return Math.max(0, shutdownDeadline - System.nanoTime());
    }

    // 仅插件类加载器卸载时关闭本实例的顺序写盘线程
    public static void shutdown() {
        shutdown(remaining());
    }

    // 超时后取消所有排出的写盘任务和刷盘屏障
    static void shutdown(long timeoutNanos) {
        ExecutorService closing;
        List<Runnable> pending;

        synchronized (AtomicFiles.class) {
            closing = executor;
            closing.shutdown();
        }
        try {
            if (closing.awaitTermination(timeoutNanos, TimeUnit.NANOSECONDS)) return;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        pending = closing.shutdownNow();
        for (Runnable task : pending) {
            if (task instanceof IoTask<?> io) io.result().cancel(false);
        }
        throw new IllegalStateException("Pending file writes " + pending.size());
    }

    // 异步执行原子写盘操作
    public static CompletableFuture<Void> writeAtomicAsync(Path target, byte[] data) {
        return runIoAsync(() -> {
            try {
                writeAtomic(target, data);
                return null;
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        });
    }

    // 异步读取目标文件字节，文件不存在返回 null
    public static CompletableFuture<byte[]> readIfExistsAsync(Path target) {
        return runIoAsync(() -> {
            try {
                return readIfExists(target);
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        });
    }

    // 先写同目录临时文件再原子替换目标文件，防止异常中断导致存档半写损坏
    public static void writeAtomic(Path target, byte[] data) throws IOException {
        Path absolute = target.toAbsolutePath();
        Path parent = absolute.getParent();
        Path temp;

        Files.createDirectories(parent);
        temp = Files.createTempFile(parent, Const.TEMP_PREFIX, Const.TEMP_SUFFIX);
        try {
            Files.write(temp, data);
            try {
                Files.move(temp, absolute, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                // 部分文件系统不支持原子移动，回退普通替换移动
                Files.move(temp, absolute, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            // 任何退出路径都清理临时文件，防止残留临时文件
            Files.deleteIfExists(temp);
        }
    }

    // 读取目标文件全部字节，文件不存在直接返回 null
    public static byte[] readIfExists(Path target) throws IOException {
        try {
            return Files.readAllBytes(target);
        } catch (NoSuchFileException ex) {
            return null;
        }
    }

    // 计算字符串的小写十六进制 SHA-256 摘要
    public static String sha256Hex(String input) {
        MessageDigest digest = SHA256.get();

        digest.reset();
        return HEX.formatHex(digest.digest(input.getBytes(StandardCharsets.UTF_8)));
    }

    // 将网络连接地址格式化为标准主机与端口组合（IPv6 自动补方括号）
    public static String formatSocketAddress(SocketAddress address) {
        String host;

        if (address instanceof InetSocketAddress inet) {
            host = inet.getHostString();
            if (host.startsWith("[") && host.endsWith("]")) return host + ":" + inet.getPort();
            return (host.indexOf(':') < 0 ? host : "[" + host + "]") + ":" + inet.getPort();
        }
        return String.valueOf(address);
    }

    // 归一化服务器地址键（统一小写、去首尾斜杠、补默认端口并剥离解析 IP），保证同服命中同一本地目录
    public static String normalizeServerKey(String rawAddress) {
        int slash;
        int colon;
        int close;
        int firstColon;
        int lastColon;
        String key;
        String hostPart;
        String addrAndPort;
        String portSuffix;
        String host;

        if (rawAddress == null) return Const.DEFAULT_PORT;
        key = rawAddress.trim().toLowerCase(Locale.ROOT);
        while (key.endsWith("/")) key = key.substring(0, key.length() - 1);
        while (key.startsWith("/")) key = key.substring(1);
        // InetSocketAddress 字符串形式可能包含斜杠后附带的已解析 IP，剥离中间 IP 同时保留显式端口
        slash = key.indexOf('/');
        if (slash > 0) {
            hostPart = key.substring(0, slash);
            addrAndPort = key.substring(slash + 1);
            portSuffix = "";
            if (addrAndPort.startsWith("[")) {
                close = addrAndPort.indexOf(']');
                if (close >= 0 && close + 1 < addrAndPort.length() && addrAndPort.charAt(close + 1) == ':') {
                    portSuffix = addrAndPort.substring(close + 1);
                }
            } else {
                firstColon = addrAndPort.indexOf(':');
                lastColon = addrAndPort.lastIndexOf(':');
                if (firstColon >= 0 && firstColon == lastColon) portSuffix = addrAndPort.substring(lastColon);
            }
            while (hostPart.endsWith(".")) hostPart = hostPart.substring(0, hostPart.length() - 1);
            key = (hostPart.indexOf(':') >= 0 && !hostPart.startsWith("[") ? "[" + hostPart + "]" : hostPart) + portSuffix;
        }
        if (key.startsWith("[")) {
            close = key.indexOf(']');
            if (close >= 0 && close == key.length() - 1) key += Const.DEFAULT_PORT;
        } else {
            colon = key.indexOf(':');
            if (colon < 0) {
                while (key.endsWith(".")) key = key.substring(0, key.length() - 1);
                key += Const.DEFAULT_PORT;
            } else if (colon != key.lastIndexOf(':')) {
                // 裸 IPv6 地址统一包裹方括号并补全默认端口
                key = "[" + key + "]" + Const.DEFAULT_PORT;
            } else {
                host = key.substring(0, colon);
                while (host.endsWith(".")) host = host.substring(0, host.length() - 1);
                key = host + key.substring(colon);
            }
        }
        return key;
    }
}
