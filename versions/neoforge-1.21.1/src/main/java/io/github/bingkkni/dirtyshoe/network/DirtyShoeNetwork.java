package io.github.bingkkni.dirtyshoe.network;

import io.github.bingkkni.dirtyshoe.server.DirtyShoeServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

// NeoForge 1.21.1 双向网络通道注册器（声明 optional 以允许客户端连接无本模组的服务器）
public final class DirtyShoeNetwork {
    // 网络协议注册版本号常量
    public static final class Const {
        public static final String REGISTRAR_VERSION = "1"; // NeoForge PayloadRegistrar 协议版本号

        private Const() {}
    }

    private DirtyShoeNetwork() {}

    // 注册可选的 PLAY 阶段双向自定义包处理器，收包后切回对应游戏主线程执行
    public static void register(RegisterPayloadHandlersEvent event) {
        event.registrar(Const.REGISTRAR_VERSION).optional().playBidirectional(
            DirtyShoePayload.TYPE,
            DirtyShoePayload.CODEC,
            (payload, context) -> context.enqueueWork(() -> {
                if (context.flow().isClientbound()) {
                    ClientPacketDispatch.receive(payload.data());
                } else if (context.player() instanceof ServerPlayer player) {
                    DirtyShoeServer adapter = DirtyShoeServer.get(player.getServer());
                    if (adapter != null) adapter.onPayload(player, payload.data());
                }
            })
        );
    }
}
