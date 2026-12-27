package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.session.ClientSessionState;
import java.io.IOException;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.Connection;
import org.slf4j.Logger;

// 一次 PLAY 对应一个引擎，重配置时同一底层连接可能先后使用不同的监听器
public final class PlaySessions {
    private final Supplier<DirtyShoeEngine> factory;
    private final Logger log;
    private final ClientSessionState.Handshakes<ClientPacketListener> handshakes = new ClientSessionState.Handshakes<>();
    private ClientPacketListener active;
    private DirtyShoeEngine engine;

    // 仅在加入世界时通过版本适配器创建引擎
    public PlaySessions(Supplier<DirtyShoeEngine> factory, Logger log) {
        this.factory = factory;
        this.log = log;
    }

    // 返回当前 PLAY 引擎，尚未加入时为空
    public DirtyShoeEngine engine() {
        return engine;
    }

    // 在主线程处理原连接的下行消息，不允许延迟包替换当前引擎
    public void receive(Connection connection, byte[] data) {
        Minecraft client = Minecraft.getInstance();
        DirtyShoeProtocol.Message message;

        if (!connection.isConnected() || !(connection.getPacketListener() instanceof ClientPacketListener handler)) return;
        if (!client.isSameThread()) {
            client.execute(() -> {
                if (connection.getPacketListener() == handler) receive(connection, data);
            });
            return;
        }
        // 异版连接只等下一次加入，不再尝试解析对端的帧布局
        if (handler == active && engine.session.protocolMismatch) return;
        try {
            message = DirtyShoeProtocol.decodeServer(data);
            if (handler == active) engine.session.receive(message);
            else handshakes.remember(handler, message);
        } catch (IOException | RuntimeException ex) {
            log.warn("Invalid DirtyShoe server message", ex);
        }
    }

    // 只有 JOIN 可以切换会话；先同步保存旧进度，再按本次 PLAY 的早到握手协商
    public void join(Connection connection) {
        Minecraft client = Minecraft.getInstance();

        if (!connection.isConnected() || !(connection.getPacketListener() instanceof ClientPacketListener handler)) return;
        if (!client.isSameThread()) {
            client.execute(() -> {
                if (connection.getPacketListener() == handler) join(connection);
            });
            return;
        }
        if (client.getConnection() != handler) return;
        reset("new PLAY session");
        engine = factory.get();
        active = handler;
        // 先确认底层通道能否传输裸帧，避免早到握手使异版通道进入同步模式
        engine.session.checkTransport(connection);
        handshakes.join(handler, engine.session);
    }

    // 退出 PLAY 但仍处于代理重配置时保留旧进度，底层断开后才释放资源
    public void disconnected(Connection connection) {
        Minecraft client = Minecraft.getInstance();

        if (!client.isSameThread()) {
            client.execute(() -> disconnected(connection));
            return;
        }
        if (active != null && (connection == null || active.getConnection() == connection)
                && !active.getConnection().isConnected()) reset("network disconnected");
    }

    // 只驱动已加入且仍处于同一 PLAY 的玩家，重配置间隙不读旧实体和装备
    public void tick(Minecraft client) {
        if (active == null) return;
        if (!active.getConnection().isConnected()) {
            reset("network disconnected");
            return;
        }
        if (active == client.getConnection() && active.getConnection().getPacketListener() == active
                && client.player != null && client.level != null) {
            engine.tick(client);
            if (!client.isPaused() && !engine.session.protocolMismatch) {
                engine.particles.tick(client, engine.climate.wetParticleLevel(), engine.textures::removePlayer);
            }
        }
    }

    // 死亡重生仅重置单边进度，权威表现以服务端快照为准
    public void respawn() {
        Minecraft client = Minecraft.getInstance();

        if (!client.isSameThread()) {
            client.execute(this::respawn);
            return;
        }
        if (engine == null || client.getConnection() != active || engine.session.isServerHandled()) return;
        engine.soil.clearSkinOnly();
        engine.climate.clear();
        engine.teleport();
    }

    // 在渲染主线程关闭旧引擎，关闭时同步落盘并释放贴图
    public void reset(String reason) {
        Minecraft client = Minecraft.getInstance();

        if (!client.isSameThread()) {
            client.execute(() -> reset(reason));
            return;
        }
        if (engine == null) return;
        log.info("Clearing DirtyShoe state: {}", reason);
        engine.close();
        engine = null;
        active = null;
    }
}
