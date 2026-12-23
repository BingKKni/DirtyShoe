package io.github.bingkkni.dirtyshoe.network;

import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import net.minecraft.network.FriendlyByteBuf;

// Forge 1.20.1 SimpleChannel 承载 DirtyShoe 原始协议字节的数据包
public record SyncPacket(byte[] data) {
    // 按字节上限从网络缓冲区解码原始协议字节
    public static SyncPacket decode(FriendlyByteBuf buf) {
        return new SyncPacket(buf.readByteArray(DirtyShoeCodec.Const.MAX_ENCODED_BYTES));
    }

    // 将原始协议字节写入网络缓冲区
    public static void encode(SyncPacket packet, FriendlyByteBuf buf) {
        buf.writeByteArray(packet.data());
    }
}
