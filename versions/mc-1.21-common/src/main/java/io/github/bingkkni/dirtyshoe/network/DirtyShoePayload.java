package io.github.bingkkni.dirtyshoe.network;

import io.github.bingkkni.dirtyshoe.GameAccess;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

// 承载 DirtyShoe 裸字节协议帧的自定义网络包，与 1.20.1 及 26.x 线格式逐字节一致
public record DirtyShoePayload(byte[] data) implements CustomPacketPayload {
    public static final Type<DirtyShoePayload> TYPE = new Type<>( // 自定义网络包通道标识
        GameAccess.id(DirtyShoeProtocol.Const.CHANNEL_NAMESPACE, DirtyShoeProtocol.Const.CHANNEL_PATH)
    );
    public static final StreamCodec<RegistryFriendlyByteBuf, DirtyShoePayload> C2S_CODEC = new StreamCodec<>() { // 客户端上行有界裸字节编解码器
        // 读取裸字节并严格限制上行包大小，防止畸形大包引发内存放大
        @Override
        public DirtyShoePayload decode(RegistryFriendlyByteBuf buf) {
            int size = buf.readableBytes();
            byte[] data;

            if (size < 2 || size >= DirtyShoeProtocol.Const.MAX_C2S_BYTES) {
                throw new DecoderException("Invalid DirtyShoe C2S payload size");
            }
            data = new byte[size];
            buf.readBytes(data);
            return new DirtyShoePayload(data);
        }

        // 直接写出上行裸字节，不附加额外长度前缀
        @Override
        public void encode(RegistryFriendlyByteBuf buf, DirtyShoePayload payload) {
            byte[] data = payload.data();

            if (data.length < 2 || data.length >= DirtyShoeProtocol.Const.MAX_C2S_BYTES) {
                throw new EncoderException("Invalid DirtyShoe C2S payload size");
            }
            buf.writeBytes(data);
        }
    };
    public static final StreamCodec<RegistryFriendlyByteBuf, DirtyShoePayload> S2C_CODEC = new StreamCodec<>() { // 服务端下行有界裸字节编解码器
        // 读取下行裸字节并校验编码容量上限
        @Override
        public DirtyShoePayload decode(RegistryFriendlyByteBuf buf) {
            int size = buf.readableBytes();
            byte[] data;

            if (size < 0 || size > DirtyShoeCodec.Const.MAX_ENCODED_BYTES) {
                throw new DecoderException("Invalid DirtyShoe S2C payload size");
            }
            data = new byte[size];
            buf.readBytes(data);
            return new DirtyShoePayload(data);
        }

        // 直接写出下行裸字节，不附加额外长度前缀
        @Override
        public void encode(RegistryFriendlyByteBuf buf, DirtyShoePayload payload) {
            byte[] data = payload.data();

            if (data.length > DirtyShoeCodec.Const.MAX_ENCODED_BYTES) {
                throw new EncoderException("Invalid DirtyShoe S2C payload size");
            }
            buf.writeBytes(data);
        }
    };
    public static final StreamCodec<RegistryFriendlyByteBuf, DirtyShoePayload> CODEC = S2C_CODEC; // 兼容共享测试的默认编解码器别名

    // 返回此网络包绑定的通道类型标识
    @Override
    public Type<DirtyShoePayload> type() {
        return TYPE;
    }
}
