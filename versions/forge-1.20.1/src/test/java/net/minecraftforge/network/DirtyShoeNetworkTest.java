package net.minecraftforge.network;

import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.network.ClientPacketDispatch;
import io.github.bingkkni.dirtyshoe.network.DirtyShoeNetwork;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.PacketListener;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ServerPlayer;
import org.apache.commons.lang3.tuple.Pair;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

// 借用 Forge 网络包的包级入口，直接测试真实频道注册、事件选择与投递
final class DirtyShoeNetworkTest {
    // 可切换监听器的游戏连接，不需要启动客户端或服务器
    private static final class TestConnection extends Connection {
        private PacketListener listener = (PacketListener) Proxy.newProxyInstance(
            PacketListener.class.getClassLoader(), new Class<?>[] { PacketListener.class },
            (proxy, method, args) -> { throw new AssertionError(method); }
        );

        // 按实际接收方向构造原版连接
        private TestConnection(NetworkDirection direction) {
            super(direction == NetworkDirection.PLAY_TO_SERVER ? PacketFlow.SERVERBOUND : PacketFlow.CLIENTBOUND);
        }

        // 返回测试控制的当前游戏监听器
        @Override
        public PacketListener getPacketListener() {
            return listener;
        }
    }

    // 只拦截主线程调度与取玩家操作，其余均使用 Forge 自己的上下文
    private static final class TestContext extends NetworkEvent.Context {
        private int senderReads;
        private Runnable pending;

        // 以真实方向构造收包上下文
        private TestContext(NetworkDirection direction) {
            super(new TestConnection(direction), direction, 0);
        }

        // 暂存任务，以便在释放原版缓冲或更换监听器后执行
        @Override
        public CompletableFuture<Void> enqueueWork(Runnable task) {
            assertNull(pending);
            pending = task;
            return CompletableFuture.completedFuture(null);
        }

        // 记录是否进入服务端玩家处理分支，不构造世界和玩家实体
        @Override
        public ServerPlayer getSender() {
            senderReads++;
            return null;
        }
    }

    // 独立测试没有 ModLauncher 注入的无参构造，先用真实事件预热监听器表
    @BeforeAll
    static void register() {
        ICustomPacket<?> packet;

        new NetworkEvent(() -> null).getListenerList();
        new NetworkEvent.GatherLoginPayloadsEvent(List.of(), false).getListenerList();
        for (NetworkDirection direction : new NetworkDirection[] { NetworkDirection.PLAY_TO_SERVER, NetworkDirection.PLAY_TO_CLIENT }) {
            packet = direction.buildPacket(Pair.of(new FriendlyByteBuf(Unpooled.EMPTY_BUFFER), 0), DirtyShoeNetwork.Const.CHANNEL_ID);
            direction.getEvent(packet, () -> null).getListenerList();
        }
        DirtyShoeNetwork.init();
        assertEquals(Integer.toString(DirtyShoeProtocol.Const.PROTOCOL_VERSION), NetworkRegistry.findTarget(DirtyShoeNetwork.Const.CHANNEL_ID).orElseThrow().getNetworkProtocolVersion());
    }

    // 由 Forge 根据包类型选择事件，并通过实际注册的事件总线发送
    private static TestContext dispatch(NetworkDirection direction, byte[] bytes) {
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.wrappedBuffer(bytes));
        ICustomPacket<?> packet = direction.buildPacket(Pair.of(buffer, 0), DirtyShoeNetwork.Const.CHANNEL_ID);
        TestContext context = new TestContext(direction);
        NetworkEvent event = packet.getDirection().getEvent(packet, () -> context);

        try {
            NetworkRegistry.findTarget(packet.getName()).orElseThrow().dispatchEvent(event);
            assertTrue(context.getPacketHandled());
            return context;
        } finally {
            buffer.release();
        }
    }

    // 上行必须走服务端玩家路径，下行必须携带原始连接且缓冲释放后仍能正常读取
    @Test
    void playEventsFollowSenderAndKeepConnection() throws IOException {
        byte[] hello = DirtyShoeProtocol.encode(new DirtyShoeProtocol.ServerHello(DirtyShoeProtocol.Const.PROTOCOL_VERSION));
        AtomicReference<Connection> connection = new AtomicReference<>();
        TestContext upstream;
        TestContext downstream;

        ClientPacketDispatch.register((source, data) -> {
            assertArrayEquals(hello, data);
            assertTrue(connection.compareAndSet(null, source));
        });
        try {
            upstream = dispatch(NetworkDirection.PLAY_TO_SERVER, DirtyShoeProtocol.encode(
                new DirtyShoeProtocol.ClientHello(DirtyShoeProtocol.Const.PROTOCOL_VERSION, null)));
            assertNotNull(upstream.pending);
            upstream.pending.run();
            assertEquals(1, upstream.senderReads);
            assertNull(connection.get());
            downstream = dispatch(NetworkDirection.PLAY_TO_CLIENT, hello);
            assertNotNull(downstream.pending);
            downstream.pending.run();
            assertEquals(0, downstream.senderReads);
            assertSame(downstream.getNetworkManager(), connection.get());
            connection.set(null);
            downstream = dispatch(NetworkDirection.PLAY_TO_CLIENT, hello);
            ((TestConnection) downstream.getNetworkManager()).listener = null;
            downstream.pending.run();
            assertNull(connection.get());
        } finally {
            ClientPacketDispatch.register((source, data) -> {});
        }
    }

    // 旧版通道能通过登录协商，但不允许向 SimpleChannel 发送裸帧
    @Test
    void legacyRegistrationDoesNotPermitRawFrames() throws IOException {
        Connection connection = new Connection(PacketFlow.CLIENTBOUND);
        EmbeddedChannel channel = new EmbeddedChannel(connection);
        NetworkInstance target = NetworkRegistry.findTarget(DirtyShoeNetwork.Const.CHANNEL_ID).orElseThrow();

        try {
            assertTrue(target.tryClientVersionOnServer("1"));
            assertTrue(target.tryServerVersionOnClient("1"));
            NetworkHooks.appendConnectionData(connection, Map.of(), Map.of(DirtyShoeNetwork.Const.CHANNEL_ID, "1"));
            assertTrue(DirtyShoeNetwork.CHANNEL.isRemotePresent(connection));
            assertFalse(DirtyShoeNetwork.available(connection));
            assertEquals(1, DirtyShoeNetwork.mismatchedTransport(connection).orElseThrow());
            assertFalse(DirtyShoeNetwork.sendToServer(connection, DirtyShoeProtocol.encode(
                new DirtyShoeProtocol.ClientHello(DirtyShoeProtocol.Const.PROTOCOL_VERSION, null))));
            channel.attr(NetworkConstants.FML_CONNECTION_DATA).set(new ConnectionData(
                Map.of(), Map.of(DirtyShoeNetwork.Const.CHANNEL_ID, DirtyShoeNetwork.Const.PROTOCOL_VERSION)));
            assertTrue(DirtyShoeNetwork.available(connection));
            assertTrue(DirtyShoeNetwork.mismatchedTransport(connection).isEmpty());
        } finally {
            channel.pipeline().remove(connection);
            channel.finishAndReleaseAll();
        }
    }

    // 通道表缺失或版本未知时不推断协议新旧，也不能放开已有的裸帧兼容性检查
    @Test
    void onlyExplicitPositiveTransportVersionsReportMismatch() {
        Connection connection = new Connection(PacketFlow.CLIENTBOUND);
        EmbeddedChannel channel = new EmbeddedChannel(connection);

        try {
            assertEquals(DirtyShoeProtocol.Const.PROTOCOL_VERSION, Integer.parseInt(DirtyShoeNetwork.Const.PROTOCOL_VERSION));
            assertTrue(DirtyShoeNetwork.mismatchedTransport(connection).isEmpty());
            assertTrue(DirtyShoeNetwork.compatible(connection));
            NetworkHooks.appendConnectionData(connection, Map.of("dirtyshoe", Pair.of("DirtyShoe", "999")), Map.of());
            assertTrue(DirtyShoeNetwork.mismatchedTransport(connection).isEmpty());
            assertTrue(DirtyShoeNetwork.compatible(connection));
            for (String version : List.of("", "ABSENT", "0", "-1", "+1", "3.0", "2147483648", "3&version=other")) {
                channel.attr(NetworkConstants.FML_CONNECTION_DATA).set(new ConnectionData(
                    Map.of(), Map.of(DirtyShoeNetwork.Const.CHANNEL_ID, version)));
                assertTrue(DirtyShoeNetwork.mismatchedTransport(connection).isEmpty(), version);
                assertFalse(DirtyShoeNetwork.compatible(connection), version);
            }
            channel.attr(NetworkConstants.FML_CONNECTION_DATA).set(new ConnectionData(
                Map.of(), Map.of(DirtyShoeNetwork.Const.CHANNEL_ID, Integer.toString(Integer.MAX_VALUE))));
            assertEquals(Integer.MAX_VALUE, DirtyShoeNetwork.mismatchedTransport(connection).orElseThrow());
            assertFalse(DirtyShoeNetwork.available(connection));
        } finally {
            channel.pipeline().remove(connection);
            channel.finishAndReleaseAll();
        }
    }

    // 反向帧、坏标志及超限上行包均不能排到主线程
    @Test
    void invalidFramesNeverReachMainThread() {
        byte[] allowed = new byte[DirtyShoeProtocol.Const.MAX_C2S_BYTES - 1];
        byte[] boundary = new byte[DirtyShoeProtocol.Const.MAX_C2S_BYTES];
        byte[] oversized = new byte[DirtyShoeNetwork.Const.MAX_S2C_VANILLA_BYTES + 1];

        allowed[0] = DirtyShoeProtocol.Opcode.SKIN_UPDATE;
        boundary[0] = DirtyShoeProtocol.Opcode.CLIENT_HELLO;
        oversized[0] = DirtyShoeProtocol.Opcode.REMOTE_VISUAL;
        assertNotNull(dispatch(NetworkDirection.PLAY_TO_SERVER, allowed).pending);
        assertNull(dispatch(NetworkDirection.PLAY_TO_SERVER, boundary).pending);
        assertThrows(IllegalArgumentException.class, () -> DirtyShoeNetwork.sendToPlayer(null, oversized));
        assertThrows(IllegalArgumentException.class, () -> DirtyShoeNetwork.sendToPlayer(null, allowed));
        assertNull(dispatch(NetworkDirection.PLAY_TO_SERVER, new byte[] { DirtyShoeProtocol.Opcode.SERVER_HELLO, 0 }).pending);
        assertNull(dispatch(NetworkDirection.PLAY_TO_SERVER, new byte[] { DirtyShoeProtocol.Opcode.CLIENT_FEATURE_POLICY, 0 }).pending);
        assertNull(dispatch(NetworkDirection.PLAY_TO_CLIENT, new byte[] { DirtyShoeProtocol.Opcode.CLIENT_HELLO, 0 }).pending);
        assertNull(dispatch(NetworkDirection.PLAY_TO_CLIENT, new byte[] { DirtyShoeProtocol.Opcode.CLIENT_FEATURES, 0 }).pending);
        assertNotNull(dispatch(NetworkDirection.PLAY_TO_SERVER, new byte[] { DirtyShoeProtocol.Opcode.CLIENT_FEATURES, 0 }).pending);
        assertNotNull(dispatch(NetworkDirection.PLAY_TO_CLIENT, new byte[] { DirtyShoeProtocol.Opcode.CLIENT_FEATURE_POLICY, 0 }).pending);
        assertNull(dispatch(NetworkDirection.PLAY_TO_CLIENT, new byte[] { DirtyShoeProtocol.Opcode.SERVER_HELLO, -1 }).pending);
        assertNull(dispatch(NetworkDirection.PLAY_TO_SERVER, new byte[1]).pending);
        assertNull(dispatch(NetworkDirection.PLAY_TO_CLIENT, new byte[1]).pending);
        boundary[0] = DirtyShoeProtocol.Opcode.REMOTE_VISUAL;
        assertNotNull(dispatch(NetworkDirection.PLAY_TO_CLIENT, boundary).pending);
    }
}
