package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.DirtyShoeCodec;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** Only vanilla types on the common/server class path. */
public record DirtyShoePayload(byte[] data) implements CustomPacketPayload {
    public static final Type<DirtyShoePayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("dirtyshoe", "sync"));
    public static final StreamCodec<RegistryFriendlyByteBuf, DirtyShoePayload> CODEC = new StreamCodec<>() {
        @Override public DirtyShoePayload decode(RegistryFriendlyByteBuf buf) {
            return new DirtyShoePayload(buf.readByteArray(DirtyShoeCodec.MAX_ENCODED_BYTES));
        }
        @Override public void encode(RegistryFriendlyByteBuf buf, DirtyShoePayload payload) {
            buf.writeByteArray(payload.data());
        }
    };
    @Override public Type<DirtyShoePayload> type() { return TYPE; }
}
