package io.github.bingkkni.dirtyshoe.bukkit;

import java.net.URI;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPubSub;

// 通知丢失仅影响退避时间，禁止通过消息查询在线状态或传输存档
final class UnlockBus implements AutoCloseable {
    // 通知队列和连接等待边界
    static final class Const {
        static final int CAPACITY = 512; // 等待发送的通知上限
        static final int RETRY_MS = 5000; // 重连间隔
        static final int JOIN_MS = 5000; // 单线程关闭等待上限
        static final String PREFIX = "unlock:"; // 通知协议前缀
        static final int LENGTH = 36; // 标准标识长度

        private Const() {}
    }

    private final Settings.Redis redis;
    private final Thread subscriber;
    private final Thread sender;
    private final BiConsumer<String, Throwable> warning;
    private final ArrayBlockingQueue<UUID> outgoing = new ArrayBlockingQueue<>(Const.CAPACITY);
    private volatile boolean closed;
    private volatile Jedis reader;
    private volatile Jedis writer;

    // 独立订阅线程避免占用数据库连接池
    UnlockBus(Settings.Redis redis, Consumer<UUID> wake, BiConsumer<String, Throwable> warning) {
        this.redis = redis;
        this.warning = warning;
        sender = new Thread(this::send, "DirtyShoe-Redis-Sender");
        sender.setDaemon(true);
        sender.start();
        subscriber = new Thread(() -> listen(wake, warning), "DirtyShoe-Redis");
        subscriber.setDaemon(true);
        subscriber.start();
    }

    // 仅接受规范的解锁通知
    static void receive(String message, Consumer<UUID> wake) {
        UUID id;

        if (!message.startsWith(Const.PREFIX) || message.length() != Const.PREFIX.length() + Const.LENGTH) return;
        try {
            id = UUID.fromString(message.substring(Const.PREFIX.length()));
            if (message.equals(Const.PREFIX + id)) wake.accept(id);
        } catch (IllegalArgumentException ignored) {
            // 忽略损坏的外部通知
        }
    }

    // 断线后自动重连，业务仍由数据库裁决
    private void listen(Consumer<UUID> wake, BiConsumer<String, Throwable> warning) {
        boolean reported = false;

        while (!closed) {
            try (var jedis = new Jedis(URI.create(redis.uri()))) {
                reader = jedis;
                if (closed) return;
                jedis.subscribe(new JedisPubSub() {
                    // 收到消息只唤醒本地等待者
                    public void onMessage(String channel, String message) {
                        receive(message, wake);
                    }
                }, redis.channel());
            } catch (RuntimeException ex) {
                if (closed) return;
                if (!reported) warning.accept("Redis unavailable, polling leases", ex);
                reported = true;
                try {
                    Thread.sleep(Const.RETRY_MS);
                } catch (InterruptedException stop) {
                    return;
                }
            }
        }
    }

    // 通知丢失由正常租约轮询补偿
    void publish(UUID id) {
        if (!closed) outgoing.offer(id);
    }

    // 写连接只由发送线程创建，退出时独立释放
    private void send() {
        UUID id;

        try {
            while (!closed) {
                id = outgoing.take();
                if (closed) break;
                try {
                    if (writer == null) writer = new Jedis(URI.create(redis.uri()));
                    if (!closed) writer.publish(redis.channel(), Const.PREFIX + id);
                } catch (RuntimeException ex) {
                    closeConnection(writer);
                    writer = null;
                }
            }
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
        } finally {
            closeConnection(writer);
            writer = null;
        }
    }

    // 断开套接字以唤醒阻塞读写
    private void closeConnection(Jedis connection) {
        if (connection == null) return;
        try {
            connection.close();
        } catch (RuntimeException ex) {
            warning.accept("Redis close failed", ex);
        }
    }

    // 限时确认线程已退出
    private void await(Thread thread) {
        try {
            thread.join(Const.JOIN_MS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        if (thread.isAlive()) warning.accept("Redis shutdown timeout " + thread.getName(), null);
    }

    // 关闭不依赖队列是否可接受任务
    public void close() {
        closed = true;
        outgoing.clear();
        subscriber.interrupt();
        sender.interrupt();
        closeConnection(reader);
        closeConnection(writer);
        await(sender);
        await(subscriber);
    }
}
