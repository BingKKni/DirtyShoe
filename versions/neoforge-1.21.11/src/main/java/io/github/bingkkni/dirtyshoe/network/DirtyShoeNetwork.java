package io.github.bingkkni.dirtyshoe.network;

import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.HandlerThread;

// NeoForge 1.21.11 可选双向通道，由注册表按方向绑定处理器
public final class DirtyShoeNetwork {
    // 传输格式协商常量
    public static final class Const {
        public static final String REGISTRAR_VERSION = "2"; // 裸帧格式与旧版带长度前缀的字节数组不兼容

        private Const() {}
    }

    private DirtyShoeNetwork() {}

    // 同一 PLAY 标识仅能注册一次，此版本按服务端、客户端顺序接收回调
    public static void register(RegisterPayloadHandlersEvent event) {
        event.registrar(Const.REGISTRAR_VERSION).optional().executesOn(HandlerThread.NETWORK).playBidirectional(
            DirtyShoePayload.TYPE,
            NeoForgePayloadHandler.CODEC,
            NeoForgePayloadHandler::handleServerbound,
            NeoForgePayloadHandler::handleClientbound
        );
    }
}
