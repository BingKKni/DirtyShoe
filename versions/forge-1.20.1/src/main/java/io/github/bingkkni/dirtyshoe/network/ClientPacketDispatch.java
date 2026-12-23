package io.github.bingkkni.dirtyshoe.network;

import java.util.function.Consumer;

// 客户端收包解耦分发器：仅由物理客户端注册实际回调，确保公共网络类可在专用服务端安全加载
public final class ClientPacketDispatch {
    private static Consumer<byte[]> receiver = data -> {};

    private ClientPacketDispatch() {}

    // 由客户端初始化时注册真正的 S2C 协议包处理器
    public static void register(Consumer<byte[]> callback) {
        receiver = callback;
    }

    // 转发网络层收到的 S2C 协议字节给客户端处理器
    public static void receive(byte[] data) {
        receiver.accept(data);
    }
}
