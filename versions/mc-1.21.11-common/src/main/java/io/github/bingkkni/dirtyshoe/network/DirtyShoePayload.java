package io.github.bingkkni.dirtyshoe.network;

import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

// 承载 DirtyShoe 线协议原始字节流的自定义网络包，仅依赖原版公共网络类型以保证服务端安全
public record DirtyShoePayload(byte[] data) implements CustomPacketPayload {
    public static final Type<DirtyShoePayload> TYPE = new Type<>( // 自定义网络包通道标识
        Identifier.fromNamespaceAndPath(DirtyShoeProtocol.Const.CHANNEL_NAMESPACE, DirtyShoeProtocol.Const.CHANNEL_PATH)
    );
    public static final StreamCodec<RegistryFriendlyByteBuf, DirtyShoePayload> CODEC = new StreamCodec<>() { // 网络字节流编解码器
        // 从网络缓冲区按上限读取字节数组并封装为 DirtyShoePayload
        @Override
        public DirtyShoePayload decode(RegistryFriendlyByteBuf buf) {
            return new DirtyShoePayload(buf.readByteArray(DirtyShoeCodec.Const.MAX_ENCODED_BYTES));
        }

        // 将字节数组写入网络缓冲区
        @Override
        public void encode(RegistryFriendlyByteBuf buf, DirtyShoePayload payload) {
            buf.writeByteArray(payload.data());
        }
    };

    // 返回此网络包绑定的通道类型标识
    @Override
    public Type<DirtyShoePayload> type() {
        return TYPE;
    }
}
