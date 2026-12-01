package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.DirtyShoeCodec;
import net.minecraft.network.FriendlyByteBuf;

public record SyncPacket(byte[] data) {
    public static SyncPacket decode(FriendlyByteBuf buf) { return new SyncPacket(buf.readByteArray(DirtyShoeCodec.MAX_ENCODED_BYTES)); }
    public static void encode(SyncPacket packet, FriendlyByteBuf buf) { buf.writeByteArray(packet.data()); }
}
