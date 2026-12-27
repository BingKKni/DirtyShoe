package io.github.bingkkni.dirtyshoe.network;

import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.server.DirtyShoeServer;
import io.netty.buffer.Unpooled;
import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.game.ServerboundCustomPayloadPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.event.EventNetworkChannel;

// Forge 1.20.1 裸字节 EventNetworkChannel 网络层，与现代版本及代理通道保持字节级兼容
public final class DirtyShoeNetwork {
    // 频道标识、协商版本与原版负载上限常量
    public static final class Const {
        public static final String PROTOCOL_VERSION = "2"; // Forge 通道协商版本标记
        public static final int MIN_FRAME_BYTES = 2; // 协议帧头最少字节数
        public static final int MAX_S2C_VANILLA_BYTES = 1048576; // 1.20.1 原版下行自定义负载上限
        public static final ResourceLocation CHANNEL_ID = new ResourceLocation(
            DirtyShoeProtocol.Const.CHANNEL_NAMESPACE,
            DirtyShoeProtocol.Const.CHANNEL_PATH
        ); // 跨版本统一的自定义负载频道标识

        private Const() {}
    }

    // 双方握手均放行，由 DirtyShoe v2 握手消息完成软版本协商
    public static final EventNetworkChannel CHANNEL = NetworkRegistry.newEventChannel(
        Const.CHANNEL_ID,
        () -> Const.PROTOCOL_VERSION,
        s -> true,
        s -> true
    );

    private DirtyShoeNetwork() {}

    // 注册服务端与客户端裸字节监听回调并在 IO 线程完成有界拷贝后投递主线程
    public static void init() {
        CHANNEL.addListener((NetworkEvent.ServerCustomPayloadEvent event) -> {
            int readable;
            byte[] bytes;
            NetworkEvent.Context ctx = event.getSource().get();
            FriendlyByteBuf payload = event.getPayload();
            ServerPlayer sender = ctx.getSender();

            if (sender != null && payload != null) {
                readable = payload.readableBytes();
                if (readable >= Const.MIN_FRAME_BYTES && readable < DirtyShoeProtocol.Const.MAX_C2S_BYTES) {
                    // 在网络线程即时拷出字节数组，避免主线程访问已释放缓冲
                    bytes = new byte[readable];
                    payload.readBytes(bytes);
                    ctx.enqueueWork(() -> {
                        DirtyShoeServer adapter = DirtyShoeServer.get(sender.server);

                        if (adapter != null) adapter.onPayload(sender, bytes);
                    });
                }
            }
            ctx.setPacketHandled(true);
        });
        CHANNEL.addListener((NetworkEvent.ClientCustomPayloadEvent event) -> {
            int readable;
            byte[] bytes;
            NetworkEvent.Context ctx = event.getSource().get();
            FriendlyByteBuf payload = event.getPayload();

            if (payload != null) {
                readable = payload.readableBytes();
                if (readable >= Const.MIN_FRAME_BYTES && readable <= DirtyShoeCodec.Const.MAX_ENCODED_BYTES) {
                    // 在网络线程即时拷出字节数组，防止原版收包结束后释放底层缓冲
                    bytes = new byte[readable];
                    payload.readBytes(bytes);
                    ctx.enqueueWork(() -> ClientPacketDispatch.receive(bytes));
                }
            }
            ctx.setPacketHandled(true);
        });
    }

    // 检查对端连接在 Forge 通道表中是否已声明本频道
    public static boolean available(Connection connection) {
        return connection != null && connection.isConnected() && CHANNEL.isRemotePresent(connection);
    }

    // 服务端向目标玩家发送无前置序号的裸字节自定义负载包
    public static void sendToPlayer(ServerPlayer player, byte[] data) {
        if (data == null || data.length < Const.MIN_FRAME_BYTES || data.length > Const.MAX_S2C_VANILLA_BYTES) {
            throw new IllegalArgumentException("Invalid DirtyShoe S2C payload size");
        }
        player.connection.send(new ClientboundCustomPayloadPacket(
            Const.CHANNEL_ID,
            new FriendlyByteBuf(Unpooled.wrappedBuffer(data))
        ));
    }

    // 客户端向服务端发送无前置序号的裸字节自定义负载包（不引用客户端类以保持服务端隔离）
    public static boolean sendToServer(Connection connection, byte[] data) {
        if (connection == null || !connection.isConnected()
                || data == null || data.length < Const.MIN_FRAME_BYTES
                || data.length >= DirtyShoeProtocol.Const.MAX_C2S_BYTES) {
            return false;
        }
        connection.send(new ServerboundCustomPayloadPacket(
            Const.CHANNEL_ID,
            new FriendlyByteBuf(Unpooled.wrappedBuffer(data))
        ));
        return true;
    }
}
