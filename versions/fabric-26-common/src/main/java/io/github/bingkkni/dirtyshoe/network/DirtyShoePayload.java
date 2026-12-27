package io.github.bingkkni.dirtyshoe.network;

import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

// 承载 DirtyShoe 线协议裸字节流的自定义网络包，无外层长度头以兼容全版本互通
public record DirtyShoePayload(byte[] data) implements CustomPacketPayload {
    public static final Type<DirtyShoePayload> TYPE = new Type<>( // 自定义网络包通道标识
        Identifier.fromNamespaceAndPath(DirtyShoeProtocol.Const.CHANNEL_NAMESPACE, DirtyShoeProtocol.Const.CHANNEL_PATH)
    );
    public static final StreamCodec<RegistryFriendlyByteBuf, DirtyShoePayload> C2S_CODEC = createCodec(
        2, DirtyShoeProtocol.Const.MAX_C2S_BYTES, true
    ); // 客户端上行裸字节流编解码器
    public static final StreamCodec<RegistryFriendlyByteBuf, DirtyShoePayload> S2C_CODEC = createCodec(
        0, DirtyShoeCodec.Const.MAX_ENCODED_BYTES, false
    ); // 服务端下行裸字节流编解码器
    public static final StreamCodec<RegistryFriendlyByteBuf, DirtyShoePayload> CODEC = S2C_CODEC; // 兼容通用调用的默认编解码器

    // 构造带上下界校验的裸字节 StreamCodec，避免多余的 VarInt 长度前缀
    private static StreamCodec<RegistryFriendlyByteBuf, DirtyShoePayload> createCodec(int minBytes, int maxBytes, boolean exclusiveMax) {
        return new StreamCodec<>() {
            // 直接读取缓冲区全部剩余裸字节并校验协议帧长度边界
            @Override
            public DirtyShoePayload decode(RegistryFriendlyByteBuf buf) {
                int length = buf.readableBytes();
                byte[] data;

                if (length < minBytes || (exclusiveMax ? length >= maxBytes : length > maxBytes)) {
                    throw new DecoderException("Invalid DirtyShoe payload length: " + length);
                }
                data = new byte[length];
                buf.readBytes(data);
                return new DirtyShoePayload(data);
            }

            // 校验字节长度边界后直接写出裸字节流
            @Override
            public void encode(RegistryFriendlyByteBuf buf, DirtyShoePayload payload) {
                byte[] data = payload.data();
                int length = data == null ? -1 : data.length;

                if (length < minBytes || (exclusiveMax ? length >= maxBytes : length > maxBytes)) {
                    throw new EncoderException("Invalid DirtyShoe payload length: " + length);
                }
                buf.writeBytes(data);
            }
        };
    }

    // 返回此网络包绑定的通道类型标识
    @Override
    public Type<DirtyShoePayload> type() {
        return TYPE;
    }
}
