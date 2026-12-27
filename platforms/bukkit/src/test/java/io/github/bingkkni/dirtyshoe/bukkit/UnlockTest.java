package io.github.bingkkni.dirtyshoe.bukkit;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

// 使用本机回环连接检查真实通知客户端的订阅、发布与过滤
class UnlockTest {
    // 接收驱动握手，拒绝任何非通知业务请求
    private static String[] command(Socket socket, String expected) throws IOException {
        int count;
        String[] fields;
        BufferedReader input = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        PrintWriter output = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.UTF_8);

        socket.setSoTimeout(5000);
        while (true) {
            count = Integer.parseInt(input.readLine().substring(1));
            fields = new String[count];
            for (int i = 0; i < count; i++) {
                input.readLine();
                fields[i] = input.readLine();
            }
            if (!fields[0].equalsIgnoreCase("CLIENT")) break;
            output.print("+OK\r\n");
            output.flush();
        }
        assertEquals(expected, fields[0].toUpperCase());
        assertEquals("events", fields[1]);
        return fields;
    }

    // 发送订阅应答或通知
    private static void reply(Socket socket, String frame) throws IOException {
        socket.getOutputStream().write(frame.getBytes(StandardCharsets.UTF_8));
        socket.getOutputStream().flush();
    }

    // 验证发布只携带目标标识且断开后不会阻塞业务
    @Test
    @Timeout(15)
    void notification() throws Exception {
        UUID id = UUID.randomUUID();
        String message;
        CompletableFuture<UUID> signal = new CompletableFuture<>();

        UnlockBus.receive("query:" + id, signal::complete);
        UnlockBus.receive("unlock:invalid", signal::complete);
        assertFalse(signal.isDone());
        try (var endpoint = new ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"));
             var bus = new UnlockBus(new Settings.Redis(true, "redis://127.0.0.1:" + endpoint.getLocalPort(), "events"),
                 signal::complete, (text, error) -> {})) {
            endpoint.setSoTimeout(5000);
            try (var subscriber = endpoint.accept()) {
                command(subscriber, "SUBSCRIBE");
                reply(subscriber, "*3\r\n$9\r\nsubscribe\r\n$6\r\nevents\r\n:1\r\n");
                bus.publish(id);
                try (var publisher = endpoint.accept()) {
                    message = command(publisher, "PUBLISH")[2];
                    assertEquals("unlock:" + id, message);
                    reply(publisher, ":1\r\n");
                }
                reply(subscriber, "*3\r\n$7\r\nmessage\r\n$6\r\nevents\r\n$" + message.length() + "\r\n" + message + "\r\n");
                assertEquals(id, signal.get(5, TimeUnit.SECONDS));
            }
        }
    }
    // 强制断开阻塞套接字时系统可能返回连接重置或文件尾
    private static void assertClosed(Socket socket) throws IOException {
        try {
            assertEquals(-1, socket.getInputStream().read());
        } catch (SocketException reset) {
            // 连接被对端重置，超时仍由调用方判为失败
        }
    }

    // 阻塞发布应答并塞满队列，关闭仍须断开读写套接字并回收线程
    @Test
    @Timeout(15)
    void saturatedClose() throws Exception {
        UUID id = UUID.randomUUID();

        try (var endpoint = new ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"));
             var bus = new UnlockBus(new Settings.Redis(true, "redis://127.0.0.1:" + endpoint.getLocalPort(), "events"),
                 ignored -> {}, (text, error) -> {})) {
            endpoint.setSoTimeout(5000);
            try (var subscriber = endpoint.accept()) {
                command(subscriber, "SUBSCRIBE");
                bus.publish(id);
                try (var publisher = endpoint.accept()) {
                    command(publisher, "PUBLISH");
                    for (int i = 0; i <= UnlockBus.Const.CAPACITY; i++) bus.publish(id);
                    bus.close();
                    assertClosed(publisher);
                    assertClosed(subscriber);
                    assertFalse(Thread.getAllStackTraces().keySet().stream().anyMatch(thread -> thread.getName().startsWith("DirtyShoe-Redis")));
                }
            }
        }
    }
}
