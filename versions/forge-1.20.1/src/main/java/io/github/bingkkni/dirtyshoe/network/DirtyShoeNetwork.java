package io.github.bingkkni.dirtyshoe.network;

import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.server.DirtyShoeServer;
import net.minecraft.network.Connection;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;

// Forge 1.20.1 双向 SimpleChannel 网络注册器（允许连接无本模组的原版/插件服，由服务端握手强制校验）
public final class DirtyShoeNetwork {
    // 频道协议版本与消息序号常量
    public static final class Const {
        public static final String PROTOCOL_VERSION = "1"; // Forge 通道协商版本号
        public static final int MESSAGE_ID = 0; // SyncPacket 在频道内的消息序号

        private Const() {}
    }

    // 服务端放行原版客户端握手（交由核心超时踢出逻辑给出双语提示），客户端允许加入无此模组的原版/插件服
    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
        new ResourceLocation(DirtyShoeProtocol.Const.CHANNEL_NAMESPACE, DirtyShoeProtocol.Const.CHANNEL_PATH),
        () -> Const.PROTOCOL_VERSION,
        s -> true,
        s -> Const.PROTOCOL_VERSION.equals(s)
            || NetworkRegistry.ABSENT.equals(s)
            || NetworkRegistry.ACCEPTVANILLA.equals(s)
    );

    private DirtyShoeNetwork() {}

    // 注册双向 SyncPacket 编解码与主线程入队分发回调
    public static void init() {
        CHANNEL.registerMessage(Const.MESSAGE_ID, SyncPacket.class, SyncPacket::encode, SyncPacket::decode, (packet, supplier) -> {
            NetworkEvent.Context context = supplier.get();
            context.enqueueWork(() -> {
                if (context.getDirection() == NetworkDirection.PLAY_TO_SERVER) {
                    ServerPlayer player = context.getSender();
                    DirtyShoeServer adapter;
                    if (player == null) return;
                    adapter = DirtyShoeServer.get(player.server);
                    if (adapter != null) adapter.onPayload(player, packet.data());
                } else if (context.getDirection() == NetworkDirection.PLAY_TO_CLIENT) {
                    ClientPacketDispatch.receive(packet.data());
                }
            });
            context.setPacketHandled(true);
        });
    }

    // 检查对端网络连接是否已协商并存在 DirtyShoe 通道
    public static boolean available(Connection connection) {
        return connection != null && CHANNEL.isRemotePresent(connection);
    }

    // 向指定玩家发送编码后的协议字节包
    public static void sendToPlayer(ServerPlayer player, byte[] data) {
        CHANNEL.sendTo(new SyncPacket(data), player.connection.connection, NetworkDirection.PLAY_TO_CLIENT);
    }
}
