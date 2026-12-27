package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.network.ClientPacketDispatch;
import net.minecraft.client.Minecraft;
import net.minecraft.network.Connection;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.GameShuttingDownEvent;
import net.minecraftforge.event.TagsUpdatedEvent;
import net.minecraftforge.event.TickEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// Forge 1.20.1 客户端生命周期控制器，协调网络会话切换、单边存储与命令动态让位
public final class DirtyShoeClient {
    public static final Logger LOG = LoggerFactory.getLogger("DirtyShoe"); // 客户端日志记录器
    private static DirtyShoeEngine engine;
    private static GroundRules rules;
    private static Connection sessionConnection;
    private static boolean inPlay;

    private DirtyShoeClient() {}

    // 获取当前活跃的客户端物理模拟引擎实例
    public static DirtyShoeEngine engine() {
        return engine;
    }

    // 判断当前是否应启用客户端单边 /dirtyshoe 命令（集成服与服务端已接管环境让位给服务端指令树）
    public static boolean shouldUseClientCommands() {
        Minecraft client = Minecraft.getInstance();

        if (client == null || client.getSingleplayerServer() != null) return false;
        return engine == null || !engine.session.isServerHandled();
    }

    // 死亡重生后仅在单边本地模式下清空皮肤脏污与气候，双端模式由服务端权威快照驱动
    public static void onRespawnAfterDeath() {
        Minecraft client = Minecraft.getInstance();

        if (!client.isSameThread()) {
            client.execute(DirtyShoeClient::onRespawnAfterDeath);
            return;
        }
        if (engine == null) return;
        if (!engine.session.isServerHandled()) {
            engine.soil.clearSkinOnly();
            engine.climate.clear();
        }
        engine.teleport();
    }

    // 懒加载创建客户端引擎实例
    private static DirtyShoeEngine ensureEngine() {
        if (engine == null) engine = new DirtyShoeEngine(rules);
        return engine;
    }

    // 在客户端主线程安全销毁当前引擎、动态贴图及地面倍率缓存
    public static void reset(String reason) {
        Minecraft client = Minecraft.getInstance();

        if (!client.isSameThread()) {
            client.execute(() -> reset(reason));
            return;
        }
        if (rules != null) rules.clearCache();
        if (engine != null) {
            LOG.info("Clearing DirtyShoe state: {}", reason);
            engine.close();
            engine = null;
        }
    }

    // 仅当底层网络连接确实断开时清理会话并重置 PLAY 状态
    private static void disconnected(Connection connection) {
        if (connection == sessionConnection && !connection.isConnected()) {
            reset("network disconnected");
            sessionConnection = null;
            inPlay = false;
        }
    }

    // 加载地表规则、挂接收包分发并向 Forge 事件总线注册客户端事件监听
    public static void init() {
        rules = GroundRules.load();
        ClientPacketDispatch.register(data -> {
            Connection connection;
            var handler = Minecraft.getInstance().getConnection();

            if (handler == null) return;
            connection = handler.getConnection();
            if (sessionConnection != connection) {
                reset("new payload connection");
                sessionConnection = connection;
                inPlay = false;
            }
            ensureEngine().session.receive(data);
        });
        MinecraftForge.EVENT_BUS.addListener((GameShuttingDownEvent event) -> {
            reset("client stopping");
            sessionConnection = null;
            inPlay = false;
        });
        MinecraftForge.EVENT_BUS.addListener((TagsUpdatedEvent event) -> {
            if (rules != null) rules.clearCache();
        });
        MinecraftForge.EVENT_BUS.addListener((RegisterClientCommandsEvent event) ->
            event.getDispatcher().register(DirtyCommands.buildCommandTree()));
        MinecraftForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingIn event) -> {
            Connection connection = event.getConnection();

            if (sessionConnection != connection) {
                reset("new network connection");
                sessionConnection = connection;
                inPlay = true;
                ensureEngine().session.onConnectionReady();
            } else if (inPlay) {
                // 同连接二次进入 PLAY（代理切子服）时彻底重置旧子服状态并重新握手
                LOG.info("Resetting DirtyShoe session across PLAY re-entry on the same connection");
                ensureEngine().session.onPlayReentry();
            } else {
                // 首包早于 LoggingIn 到达时保留已建立的握手状态
                inPlay = true;
            }
        });
        MinecraftForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut event) -> {
            if (event.getConnection() != null) disconnected(event.getConnection());
            else if (sessionConnection != null) disconnected(sessionConnection);
        });
        MinecraftForge.EVENT_BUS.addListener((TickEvent.ClientTickEvent event) -> {
            Minecraft client;

            if (event.phase != TickEvent.Phase.END) return;
            client = Minecraft.getInstance();
            if (sessionConnection != null) disconnected(sessionConnection);
            else if (engine != null && client.getConnection() == null) {
                reset("no active session");
                inPlay = false;
            }
            if (client.getConnection() == null
                    || !client.getConnection().getConnection().isConnected()
                    || client.player == null
                    || client.level == null) {
                return;
            }
            ensureEngine().tick(client);
        });
        LOG.info("物理灰尘 / DirtyShoe 1.0.2 initialized for Forge 1.20.1");
    }
}
