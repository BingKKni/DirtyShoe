package io.github.bingkkni.dirtyshoe.network;

import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.DecoderException;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.PacketListener;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientCommonPacketListener;
import net.minecraft.network.protocol.common.ServerCommonPacketListener;
import net.minecraft.server.network.ServerPlayerConnection;
import net.minecraft.util.thread.ReentrantBlockableEventLoop;
import net.neoforged.neoforge.network.connection.ConnectionType;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.ClientPayloadContext;
import net.neoforged.neoforge.network.handling.IPayloadHandler;
import net.neoforged.neoforge.network.registration.ChannelAttributes;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import net.neoforged.neoforge.network.registration.PayloadRegistration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

// 验证 NeoForge 1.21.1 单处理器在真实收包上下文中按方向分派
final class DirtyShoeNetworkTest {
    // 为原版游戏监听器提供当前线程上的工作队列
    private static final class TestLoop extends ReentrantBlockableEventLoop<Runnable> {
        // 使用独立的测试队列名
        private TestLoop() {
            super("DirtyShoeNetworkTest");
        }

        // 任务无需额外包装
        @Override
        protected Runnable wrapRunnable(Runnable task) {
            return task;
        }

        // 放行队列中的测试任务
        @Override
        protected boolean shouldRun(Runnable task) {
            return true;
        }

        // 测试线程即游戏主线程
        @Override
        protected Thread getRunningThread() {
            return Thread.currentThread();
        }
    }

    // 通过内存通道和监听器代理驱动 NeoForge 自己的上下文与注册表
    private static final class TestConnection extends Connection implements AutoCloseable {
        private int playerReads;
        private final EmbeddedChannel channel = new EmbeddedChannel();
        private final TestLoop loop = new TestLoop();
        private final PacketListener listener;

        // 服务端监听器额外实现实际收包上下文所需的玩家连接接口
        private TestConnection(PacketFlow flow) {
            super(flow);
            Class<?>[] types = flow == PacketFlow.SERVERBOUND
                ? new Class<?>[] { ServerCommonPacketListener.class, ServerPlayerConnection.class }
                : new Class<?>[] { ClientCommonPacketListener.class };

            listener = (PacketListener) Proxy.newProxyInstance(getClass().getClassLoader(), types, (proxy, method, args) -> switch (method.getName()) {
                case "getConnection" -> this;
                case "getMainThreadEventLoop" -> loop;
                case "protocol" -> ConnectionProtocol.PLAY;
                case "getPlayer" -> {
                    playerReads++;
                    yield null;
                }
                default -> throw new AssertionError(method);
            });
            NetworkRegistry.configureMockConnection(this);
        }

        // 提供承载协商结果的内存通道
        @Override
        public EmbeddedChannel channel() {
            return channel;
        }

        // 返回当前方向的游戏监听器
        @Override
        public PacketListener getPacketListener() {
            return listener;
        }

        // 释放内存通道资源
        @Override
        public void close() {
            channel.finishAndReleaseAll();
        }
    }

    // 使用真实注册事件，分别获取双向 PLAY 编解码器
    @BeforeAll
    static void register() {
        DirtyShoeNetwork.register(new RegisterPayloadHandlersEvent());
        for (PacketFlow flow : PacketFlow.values()) {
            assertNotNull(NetworkRegistry.getCodec(DirtyShoePayload.TYPE.id(), ConnectionProtocol.PLAY, flow));
            assertTrue(NetworkRegistry.getCommonPlayChannels(flow).contains(DirtyShoePayload.TYPE.id()));
        }
    }

    // 此版本的原版下行包静态依赖完整游戏注册表，直接读取已注册回调并传入真实下行上下文
    @SuppressWarnings("unchecked")
    private static IPayloadHandler<DirtyShoePayload> registeredHandler() throws ReflectiveOperationException {
        Field field = NetworkRegistry.class.getDeclaredField("PAYLOAD_REGISTRATIONS");
        Map<?, ?> registrations;
        Map<?, ?> play;
        PayloadRegistration<?> registration;

        field.setAccessible(true);
        registrations = (Map<?, ?>) field.get(null);
        play = (Map<?, ?>) registrations.get(ConnectionProtocol.PLAY);
        registration = (PayloadRegistration<?>) play.get(DirtyShoePayload.TYPE.id());
        assertSame(DirtyShoePayload.TYPE, registration.type());
        assertTrue(registration.optional());
        return (IPayloadHandler<DirtyShoePayload>) registration.handler();
    }

    // 交换两个处理器或遗漏方向判断时，实际的玩家访问与下行回调次数均会异常
    @Test
    void routeByActualPacketFlow() throws IOException, ReflectiveOperationException {
        byte[] oversized = new byte[DirtyShoeProtocol.Const.MAX_C2S_BYTES];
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
        ClientPayloadContext receiver;
        IPayloadHandler<DirtyShoePayload> handler = registeredHandler();
        AtomicReference<Connection> received = new AtomicReference<>();
        AtomicReference<byte[]> receivedBytes = new AtomicReference<>();

        expectedHello = server.data().clone();
        expectedPolicy = policy.data().clone();
        try (var upstream = new TestConnection(PacketFlow.SERVERBOUND); var downstream = new TestConnection(PacketFlow.CLIENTBOUND)) {
            sender = (ServerCommonPacketListener) upstream.listener;
            receiver = new ClientPayloadContext((ClientCommonPacketListener) downstream.listener, DirtyShoePayload.TYPE.id());
            assertEquals(Integer.toString(DirtyShoeProtocol.Const.PROTOCOL_VERSION), ChannelAttributes.getPayloadSetup(upstream).getChannel(ConnectionProtocol.PLAY, DirtyShoePayload.TYPE.id()).chosenVersion());
            ClientPacketDispatch.register((connection, bytes) -> {
                assertTrue(received.compareAndSet(null, connection));
                assertTrue(receivedBytes.compareAndSet(null, bytes));
            });
            oversized[0] = DirtyShoeProtocol.Opcode.CLIENT_HELLO;
            NetworkRegistry.handleModdedPayload(sender, new DirtyShoePayload(oversized).toVanillaServerbound());
            NetworkRegistry.handleModdedPayload(sender, server.toVanillaServerbound());
            NetworkRegistry.handleModdedPayload(sender, policy.toVanillaServerbound());
            handler.handle(client, receiver);
            handler.handle(features, receiver);
            assertNull(received.get());
            assertNull(receivedBytes.get());
            assertEquals(0, upstream.playerReads);
            NetworkRegistry.handleModdedPayload(sender, client.toVanillaServerbound());
            NetworkRegistry.handleModdedPayload(sender, features.toVanillaServerbound());
            assertEquals(2, upstream.playerReads);
            handler.handle(server, receiver);
            assertSame(downstream, received.getAndSet(null));
            assertArrayEquals(expectedHello, receivedBytes.getAndSet(null));
            handler.handle(policy, receiver);
            assertSame(downstream, received.get());
            assertArrayEquals(expectedPolicy, receivedBytes.get());
        } finally {
            ClientPacketDispatch.register((connection, bytes) -> {});
        }
    }

    // 上行边界不能放宽，合法下行包不应被上行长度截断
    @Test
    void registeredCodecRespectsDirectionBounds() {
        int limit = DirtyShoeProtocol.Const.MAX_C2S_BYTES;
        RegistryFriendlyByteBuf buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), null, ConnectionType.NEOFORGE);
        var codec = NetworkRegistry.getCodec(DirtyShoePayload.TYPE.id(), ConnectionProtocol.PLAY, PacketFlow.SERVERBOUND);

        assertNotNull(codec);
        try {
            buffer.writeByte(DirtyShoeProtocol.Opcode.CLIENT_HELLO);
            buffer.writeZero(limit - 1);
            assertThrows(DecoderException.class, () -> codec.decode(buffer));
            assertEquals(0, buffer.readerIndex());
            buffer.setByte(0, DirtyShoeProtocol.Opcode.REMOTE_VISUAL);
            assertEquals(limit, assertInstanceOf(DirtyShoePayload.class, codec.decode(buffer)).data().length);
        } finally {
            buffer.release();
        }
    }
}
