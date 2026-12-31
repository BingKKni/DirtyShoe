package io.github.bingkkni.dirtyshoe.network;

import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol.Opcode;
import io.github.bingkkni.dirtyshoe.server.DirtyShoeServer;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import net.minecraft.network.Connection;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;

// NeoForge 双向通道共用同一编解码器，实际方向只能由收包上下文确认
final class NeoForgePayloadHandler {
    // 双向裸帧的固定头部长度
    private static final class Const {
        private static final int HEADER_BYTES = 2; // 操作码与压缩标志

        private Const() {}
    }

    static final StreamCodec<RegistryFriendlyByteBuf, DirtyShoePayload> CODEC = StreamCodec.of(
        NeoForgePayloadHandler::encode, NeoForgePayloadHandler::decode
    ); // 双向通道的有界裸帧编解码器

    private NeoForgePayloadHandler() {}

    // 操作码仅用于选择编解码容量，不能作为消息的实际来源
    private static PacketFlow flow(int opcode) {
        return switch (opcode) {
            case Opcode.CLIENT_HELLO, Opcode.SKIN_UPDATE, Opcode.CLIENT_FEATURES -> PacketFlow.SERVERBOUND;
            case Opcode.SERVER_HELLO, Opcode.SELF_STATE, Opcode.REMOTE_VISUAL, Opcode.REMOTE_CLEAR,
                Opcode.CLIENT_FEATURE_POLICY -> PacketFlow.CLIENTBOUND;
            default -> null;
        };
    }

    // 在分配数组之前选定该类消息的容量限制
    private static StreamCodec<RegistryFriendlyByteBuf, DirtyShoePayload> codec(PacketFlow flow) {
        return flow == PacketFlow.SERVERBOUND ? DirtyShoePayload.C2S_CODEC : DirtyShoePayload.S2C_CODEC;
    }

    // 检查帧头后复用相应方向的裸字节读取上限
    private static DirtyShoePayload decode(RegistryFriendlyByteBuf buffer) {
        int index = buffer.readerIndex();
        PacketFlow flow;

        if (buffer.readableBytes() < Const.HEADER_BYTES || buffer.getUnsignedByte(index + 1) > DirtyShoeProtocol.Const.COMPRESS_ON) {
            throw new DecoderException("Invalid DirtyShoe frame header");
        }
        flow = flow(buffer.getUnsignedByte(index));
        if (flow == null) throw new DecoderException("Invalid DirtyShoe opcode");
        return codec(flow).decode(buffer);
    }

    // 落到对应方向的编码上限，不为双向通道附加长度或方向字节
    private static void encode(RegistryFriendlyByteBuf buffer, DirtyShoePayload payload) {
        byte[] data = payload.data();
        PacketFlow flow;

        if (data == null || data.length < Const.HEADER_BYTES || Byte.toUnsignedInt(data[1]) > DirtyShoeProtocol.Const.COMPRESS_ON) {
            throw new EncoderException("Invalid DirtyShoe frame header");
        }
        flow = flow(Byte.toUnsignedInt(data[0]));
        if (flow == null) throw new EncoderException("Invalid DirtyShoe opcode");
        codec(flow).encode(buffer, payload);
    }

    // 本地连接可能不经过编解码器，入队前仍按实际方向校验帧头和长度
    private static boolean valid(byte[] data, PacketFlow flow) {
        if (data == null || data.length < Const.HEADER_BYTES || Byte.toUnsignedInt(data[1]) > DirtyShoeProtocol.Const.COMPRESS_ON) return false;
        if (flow(Byte.toUnsignedInt(data[0])) != flow) return false;
        return flow == PacketFlow.SERVERBOUND
            ? data.length < DirtyShoeProtocol.Const.MAX_C2S_BYTES
            : data.length <= DirtyShoeCodec.Const.MAX_ENCODED_BYTES;
    }

    // 仅在服务端主线程访问发送者实体，交由核心校验完整上行协议
    static void handleServerbound(DirtyShoePayload payload, IPayloadContext context) {
        Connection connection;

        if (context.flow() != PacketFlow.SERVERBOUND || !valid(payload.data(), PacketFlow.SERVERBOUND)) return;
        connection = context.connection();
        context.enqueueWork(() -> {
            DirtyShoeServer adapter;

            // 同一连接重新进入游戏阶段时，丢弃上一个监听器排队的消息
            if (connection.getPacketListener() != context.listener()) return;
            if (!(context.player() instanceof ServerPlayer player)) return;
            adapter = DirtyShoeServer.get(player.level().getServer());
            if (adapter != null) adapter.onPayload(player, payload.data());
        });
    }

    // 捕获收包连接，交由客户端主线程检查会话并解码下行协议
    static void handleClientbound(DirtyShoePayload payload, IPayloadContext context) {
        Connection connection;

        if (context.flow() != PacketFlow.CLIENTBOUND || !valid(payload.data(), PacketFlow.CLIENTBOUND)) return;
        connection = context.connection();
        context.enqueueWork(() -> {
            if (connection.getPacketListener() == context.listener()) ClientPacketDispatch.receive(connection, payload.data());
        });
    }
}
