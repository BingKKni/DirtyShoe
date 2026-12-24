package io.github.bingkkni.dirtyshoe.network;

import java.util.function.Consumer;

// 客户端收包解耦分发器：仅由物理客户端注册实际回调，确保公共网络注册代码在专用服务端安全加载
public final class ClientPacketDispatch {
    private static Consumer<byte[]> receiver = data -> {};

    private ClientPacketDispatch() {}

    // 由客户端初始化阶段注入真正的协议包处理回调
    public static void register(Consumer<byte[]> callback) {
        receiver = callback;
    }

    // 将网络层收到的 S2C 字节负载转发给已注册的客户端处理器
    public static void receive(byte[] data) {
        receiver.accept(data);
    }
}
