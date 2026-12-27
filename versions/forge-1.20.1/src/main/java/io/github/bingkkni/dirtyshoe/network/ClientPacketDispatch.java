package io.github.bingkkni.dirtyshoe.network;

import java.util.function.BiConsumer;
import net.minecraft.network.Connection;

// 由物理客户端注入收包回调，公共网络层只保留原始连接与协议字节
public final class ClientPacketDispatch {
    private static BiConsumer<Connection, byte[]> receiver = (connection, data) -> {};

    private ClientPacketDispatch() {}

    // 由客户端初始化阶段注册下行处理器
    public static void register(BiConsumer<Connection, byte[]> callback) {
        receiver = callback;
    }

    // 转交收包时的连接，避免延迟任务误用新会话
    public static void receive(Connection connection, byte[] data) {
        receiver.accept(connection, data);
    }
}
