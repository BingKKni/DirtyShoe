package io.github.bingkkni.dirtyshoe.network;

import com.google.common.primitives.Ints;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol.Opcode;
import io.github.bingkkni.dirtyshoe.server.DirtyShoeServer;
import io.netty.buffer.Unpooled;
import java.util.OptionalInt;
import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.PacketListener;
import net.minecraft.network.protocol.game.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.game.ServerboundCustomPayloadPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.ConnectionData;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkHooks;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.event.EventNetworkChannel;

// Forge 1.20.1 裸字节网络层，按发送方事件类型区分上下行
public final class DirtyShoeNetwork {
    // 频道标识、协商版本与原版负载上限常量
    public static final class Const {
        public static final String PROTOCOL_VERSION = "2"; // 裸帧传输版本，不兼容旧 SimpleChannel 的序号与长度前缀
        public static final int MIN_FRAME_BYTES = 2; // 协议帧头最少字节数
        public static final int MAX_S2C_VANILLA_BYTES = 1048576; // 1.20.1 原版下行自定义负载上限
        private static final int MAX_S2C_BYTES = Math.min(MAX_S2C_VANILLA_BYTES, DirtyShoeCodec.Const.MAX_ENCODED_BYTES); // 下行同时遵守原版与协议限制
        public static final ResourceLocation CHANNEL_ID = new ResourceLocation(
            DirtyShoeProtocol.Const.CHANNEL_NAMESPACE,
            DirtyShoeProtocol.Const.CHANNEL_PATH
        ); // 跨版本统一的自定义负载频道标识

        private Const() {}
    }

    public static final EventNetworkChannel CHANNEL = NetworkRegistry.newEventChannel(
        Const.CHANNEL_ID,
        () -> Const.PROTOCOL_VERSION,
        s -> true,
        s -> true
    ); // 允许缺少通道或版本不符的玩家连接，仅向兼容端发送裸帧

    private DirtyShoeNetwork() {}

    // Forge 的事件按发送方命名，登录事件也继承对应类型，需额外检查游戏阶段
    public static void init() {
        CHANNEL.addListener(DirtyShoeNetwork::handleServerbound);
        CHANNEL.addListener(DirtyShoeNetwork::handleClientbound);
    }

    // 仅允许握手、皮肤遮罩和扩展能力声明上行，消息体由核心在主线程严格解码
    private static void handleServerbound(NetworkEvent.ClientCustomPayloadEvent event) {
        byte[] data;
        NetworkEvent.Context context = event.getSource().get();
        Connection connection = context.getNetworkManager();
        PacketListener listener = connection.getPacketListener();

        if (context.getDirection() != NetworkDirection.PLAY_TO_SERVER) return;
        context.setPacketHandled(true);
        data = readFrame(event.getPayload(), true);
        if (data == null || listener == null) return;
        context.enqueueWork(() -> {
            ServerPlayer sender;
            DirtyShoeServer adapter;

            // 切换游戏会话时可能复用同一连接，旧任务不能落到新监听器的玩家上
            if (connection.getPacketListener() != listener) return;
            sender = context.getSender();
            if (sender == null) return;
            adapter = DirtyShoeServer.get(sender.server);
            if (adapter != null) adapter.onPayload(sender, data);
        });
    }

    // 下行事件带有收包连接，延迟回调不能从当前客户端重新获取连接
    private static void handleClientbound(NetworkEvent.ServerCustomPayloadEvent event) {
        byte[] data;
        NetworkEvent.Context context = event.getSource().get();
        Connection connection = context.getNetworkManager();
        PacketListener listener = connection.getPacketListener();
        FriendlyByteBuf payload = event.getPayload();

        if (context.getDirection() != NetworkDirection.PLAY_TO_CLIENT) return;
        context.setPacketHandled(true);
        if (payload == null) return;
        try {
            data = readFrame(payload, false);
        } finally {
            // Forge 下行事件持有 getData() 的独立副本，上行则由原版包负责释放
            payload.release();
        }
        if (data == null || listener == null) return;
        context.enqueueWork(() -> {
            if (connection.getPacketListener() == listener) ClientPacketDispatch.receive(connection, data);
        });
    }

    // 上下行收发共用同一份操作码、压缩标志与容量约束
    private static boolean validFrame(int size, int opcode, int flag, boolean serverbound) {
        if (flag > DirtyShoeProtocol.Const.COMPRESS_ON) return false;
        return switch (opcode) {
            case Opcode.CLIENT_HELLO, Opcode.SKIN_UPDATE, Opcode.CLIENT_FEATURES ->
                serverbound && size < DirtyShoeProtocol.Const.MAX_C2S_BYTES;
            case Opcode.SERVER_HELLO, Opcode.SELF_STATE, Opcode.REMOTE_VISUAL, Opcode.REMOTE_CLEAR,
                Opcode.CLIENT_FEATURE_POLICY -> !serverbound && size <= Const.MAX_S2C_BYTES;
            default -> false;
        };
    }

    // 在网络线程检查方向与帧头，拷贝后不再跨线程访问缓冲区
    private static byte[] readFrame(FriendlyByteBuf payload, boolean serverbound) {
        int size;
        int index;
        byte[] data;

        if (payload == null || payload.readableBytes() < Const.MIN_FRAME_BYTES) return null;
        size = payload.readableBytes();
        index = payload.readerIndex();
        if (!validFrame(size, payload.getUnsignedByte(index), payload.getUnsignedByte(index + 1), serverbound)) return null;
        data = new byte[size];
        payload.readBytes(data);
        return data;
    }

    // 只读取同步通道的传输号，模组发布版本不参与协议判断
    private static String remoteTransport(Connection connection) {
        ConnectionData remote = NetworkHooks.getConnectionData(connection);

        return remote == null ? null : remote.getChannels().get(Const.CHANNEL_ID);
    }

    // 仅明确的正整数传输号可判断新旧，未知标识仍受原始字符串发包检查约束
    public static OptionalInt mismatchedTransport(Connection connection) {
        String version = remoteTransport(connection);
        Integer protocol = version == null ? null : Ints.tryParse(version);

        if (protocol == null || protocol <= 0 || protocol == Integer.parseInt(Const.PROTOCOL_VERSION)) return OptionalInt.empty();
        return OptionalInt.of(protocol);
    }

    // 代理可能没有 Forge 协商数据，仅阻止向明确声明其他传输版本的对端发送裸帧
    public static boolean compatible(Connection connection) {
        String version = remoteTransport(connection);

        return version == null || Const.PROTOCOL_VERSION.equals(version);
    }

    // 检查对端连接是否已声明兼容的同步通道
    public static boolean available(Connection connection) {
        return connection != null && connection.isConnected() && CHANNEL.isRemotePresent(connection) && compatible(connection);
    }

    // 服务端向目标玩家发送无前置序号的裸字节自定义负载包
    public static void sendToPlayer(ServerPlayer player, byte[] data) {
        if (data == null || data.length < Const.MIN_FRAME_BYTES
                || !validFrame(data.length, Byte.toUnsignedInt(data[0]), Byte.toUnsignedInt(data[1]), false)) {
            throw new IllegalArgumentException("Invalid DirtyShoe S2C frame");
        }
        player.connection.send(new ClientboundCustomPayloadPacket(
            Const.CHANNEL_ID,
            new FriendlyByteBuf(Unpooled.wrappedBuffer(data))
        ));
    }

    // 客户端向服务端发送无前置序号的裸字节自定义负载包
    public static boolean sendToServer(Connection connection, byte[] data) {
        if (connection == null || !connection.isConnected()
                || data == null || data.length < Const.MIN_FRAME_BYTES
                || !validFrame(data.length, Byte.toUnsignedInt(data[0]), Byte.toUnsignedInt(data[1]), true)
                || !compatible(connection)) {
            return false;
        }
        connection.send(new ServerboundCustomPayloadPacket(
            Const.CHANNEL_ID,
            new FriendlyByteBuf(Unpooled.wrappedBuffer(data))
        ));
        return true;
    }
}
