package io.github.bingkkni.dirtyshoe.network;

import io.github.bingkkni.dirtyshoe.server.DirtyShoeServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

// NeoForge 1.21.11 分方向网络通道注册器（声明 optional 以兼容纯净服务端与客户端）
public final class DirtyShoeNetwork {
    // 网络协议注册版本号常量
    public static final class Const {
        public static final String REGISTRAR_VERSION = "2"; // NeoForge PayloadRegistrar 协议版本号

        private Const() {}
    }

    private DirtyShoeNetwork() {}

    // 分别注册下行与上行 PLAY 自定义包处理器与有界裸字节编解码器
    public static void register(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar(Const.REGISTRAR_VERSION).optional();

        registrar.playToClient(
            DirtyShoePayload.TYPE,
            DirtyShoePayload.S2C_CODEC,
            (payload, context) -> context.enqueueWork(() -> ClientPacketDispatch.receive(payload.data()))
        );
        registrar.playToServer(
            DirtyShoePayload.TYPE,
            DirtyShoePayload.C2S_CODEC,
            (payload, context) -> context.enqueueWork(() -> {
                if (context.player() instanceof ServerPlayer player) {
                    DirtyShoeServer adapter = DirtyShoeServer.get(player.level().getServer());
                    if (adapter != null) adapter.onPayload(player, payload.data());
                }
            })
        );
    }
}
