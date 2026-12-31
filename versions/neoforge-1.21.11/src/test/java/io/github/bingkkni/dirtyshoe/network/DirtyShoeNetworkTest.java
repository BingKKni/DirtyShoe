package io.github.bingkkni.dirtyshoe.network;

import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.DecoderException;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.PacketListener;
import net.minecraft.network.PacketProcessor;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientCommonPacketListener;
import net.minecraft.network.protocol.common.ServerCommonPacketListener;
import net.minecraft.server.network.ServerPlayerConnection;
import net.neoforged.neoforge.client.network.registration.ClientNetworkRegistry;
import net.neoforged.neoforge.network.connection.ConnectionType;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.ChannelAttributes;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

// 验证 NeoForge 1.21.11 的双向注册、分侧处理器及共用编解码器
final class DirtyShoeNetworkTest {
    // 仅替换游戏监听器和网络通道，消息路由及线程调度使用实际依赖
    private static final class TestConnection extends Connection implements AutoCloseable {
        private int playerReads;
        private final EmbeddedChannel channel = new EmbeddedChannel();
        private final PacketProcessor processor = new PacketProcessor(Thread.currentThread());
        private PacketListener listener;

        // 由真实注册表为内存连接创建协商结果
        private TestConnection(PacketFlow flow) {
            super(flow);
            NetworkRegistry.configureMockConnection(this);
        }

        // 提供承载协商信息的内存通道
        @Override
        public EmbeddedChannel channel() {
            return channel;
        }

        // 返回当前游戏阶段监听器
        @Override
        public PacketListener getPacketListener() {
            return listener;
        }

        // 实际服务端上下文通过 ServerPlayerConnection 获取玩家
        private <T extends PacketListener> T bind(Class<T> type) {
            Class<?>[] types = type == ServerCommonPacketListener.class
                ? new Class<?>[] { type, ServerPlayerConnection.class } : new Class<?>[] { type };

            listener = (PacketListener) Proxy.newProxyInstance(type.getClassLoader(), types, (proxy, method, args) -> switch (method.getName()) {
                case "getConnection" -> this;
                case "getPacketProcessor" -> processor;
                case "protocol" -> ConnectionProtocol.PLAY;
                case "getPlayer" -> {
                    playerReads++;
                    yield null;
                }
                default -> throw new AssertionError(method);
            });
            return type.cast(listener);
        }

        // 释放测试线程处理器与内存通道
        @Override
        public void close() {
            processor.close();
            channel.finishAndReleaseAll();
        }
    }

    // 使用真实注册事件，重复注册同一标识会在这里直接失败
    @BeforeAll
    static void register() {
        DirtyShoeNetwork.register(new RegisterPayloadHandlersEvent());
        for (PacketFlow flow : PacketFlow.values()) {
            assertNotNull(NetworkRegistry.getCodec(DirtyShoePayload.TYPE.id(), ConnectionProtocol.PLAY, flow));
            assertTrue(NetworkRegistry.getCommonPlayChannels(flow).contains(DirtyShoePayload.TYPE.id()));
        }
    }

    // 通过真实的独立注册表验证上行取玩家、下行转发原始连接、反方向与旧会话被拒绝
    @Test
    void dispatchThroughBothRegistries() throws IOException {
        byte[] expectedHello;
        byte[] expectedPolicy;
        DirtyShoePayload client = new DirtyShoePayload(DirtyShoeProtocol.encode(
            new DirtyShoeProtocol.ClientHello(DirtyShoeProtocol.Const.PROTOCOL_VERSION, null)));
        DirtyShoePayload features = new DirtyShoePayload(DirtyShoeProtocol.encode(
            new DirtyShoeProtocol.ClientFeatures(DirtyShoeProtocol.Feature.BLOOD_COMMANDS)));
        DirtyShoePayload server = new DirtyShoePayload(DirtyShoeProtocol.encode(
            new DirtyShoeProtocol.ServerHello(DirtyShoeProtocol.Const.PROTOCOL_VERSION)));
        DirtyShoePayload policy = new DirtyShoePayload(DirtyShoeProtocol.encode(
            new DirtyShoeProtocol.ClientFeaturePolicy(DirtyShoeProtocol.Feature.BLOOD_COMMANDS, 1)));
        ServerCommonPacketListener sender;
        ClientCommonPacketListener receiver;
        AtomicReference<Connection> received = new AtomicReference<>();
        AtomicReference<byte[]> receivedBytes = new AtomicReference<>();

        expectedHello = server.data().clone();
        expectedPolicy = policy.data().clone();
        try (var upstream = new TestConnection(PacketFlow.SERVERBOUND); var downstream = new TestConnection(PacketFlow.CLIENTBOUND)) {
            sender = upstream.bind(ServerCommonPacketListener.class);
            receiver = downstream.bind(ClientCommonPacketListener.class);
            assertEquals(Integer.toString(DirtyShoeProtocol.Const.PROTOCOL_VERSION), ChannelAttributes.getPayloadSetup(upstream).getChannel(ConnectionProtocol.PLAY, DirtyShoePayload.TYPE.id()).chosenVersion());
            ClientPacketDispatch.register((connection, bytes) -> {
                assertTrue(received.compareAndSet(null, connection));
                assertTrue(receivedBytes.compareAndSet(null, bytes));
            });
            NetworkRegistry.handleModdedPayload(sender, server.toVanillaServerbound());
            NetworkRegistry.handleModdedPayload(sender, policy.toVanillaServerbound());
            ClientNetworkRegistry.handleModdedPayload(receiver, client.toVanillaClientbound());
            ClientNetworkRegistry.handleModdedPayload(receiver, features.toVanillaClientbound());
            assertEquals(0, upstream.playerReads);
            assertNull(received.get());
            assertNull(receivedBytes.get());
            NetworkRegistry.handleModdedPayload(sender, client.toVanillaServerbound());
            NetworkRegistry.handleModdedPayload(sender, features.toVanillaServerbound());
            assertEquals(2, upstream.playerReads);
            ClientNetworkRegistry.handleModdedPayload(receiver, server.toVanillaClientbound());
            assertSame(downstream, received.getAndSet(null));
            assertArrayEquals(expectedHello, receivedBytes.getAndSet(null));
            ClientNetworkRegistry.handleModdedPayload(receiver, policy.toVanillaClientbound());
            assertSame(downstream, received.getAndSet(null));
            assertArrayEquals(expectedPolicy, receivedBytes.getAndSet(null));
            downstream.listener = null;
            ClientNetworkRegistry.handleModdedPayload(receiver, server.toVanillaClientbound());
            assertNull(received.get());
            assertNull(receivedBytes.get());
        } finally {
            ClientPacketDispatch.register((connection, bytes) -> {});
        }
    }

    // 从注册表取出实际编解码器，确认超限帧在复制前被拒绝
    @Test
    void registeredCodecBoundsBothDirections() {
        RegistryFriendlyByteBuf buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), null, ConnectionType.NEOFORGE);
        var codec = NetworkRegistry.getCodec(DirtyShoePayload.TYPE.id(), ConnectionProtocol.PLAY, PacketFlow.SERVERBOUND);

        assertNotNull(codec);
        try {
            buffer.writeByte(DirtyShoeProtocol.Opcode.CLIENT_HELLO);
            assertThrows(DecoderException.class, () -> codec.decode(buffer));
            buffer.writeZero(DirtyShoeProtocol.Const.MAX_C2S_BYTES - 1);
            assertThrows(DecoderException.class, () -> codec.decode(buffer));
            assertEquals(0, buffer.readerIndex());
            buffer.setByte(0, DirtyShoeProtocol.Opcode.REMOTE_VISUAL);
            buffer.writeZero(DirtyShoeCodec.Const.MAX_ENCODED_BYTES + 1 - buffer.readableBytes());
            assertThrows(DecoderException.class, () -> codec.decode(buffer));
            assertEquals(0, buffer.readerIndex());
        } finally {
            buffer.release();
        }
    }
}
