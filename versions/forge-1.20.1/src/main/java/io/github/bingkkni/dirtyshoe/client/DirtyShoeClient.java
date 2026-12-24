package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.network.ClientPacketDispatch;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.Connection;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.GameShuttingDownEvent;
import net.minecraftforge.event.TagsUpdatedEvent;
import net.minecraftforge.event.TickEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// Forge 1.20.1 客户端运行时生命周期控制器，协调模拟引擎、断线目标界面恢复与网络连接复用
public final class DirtyShoeClient {
    public static final Logger LOG = LoggerFactory.getLogger("DirtyShoe");
    private static DirtyShoeEngine engine;
    private static GroundRules rules;
    private static Connection sessionConnection;
    private static Screen pendingPostDisconnectScreen;
    private static boolean completingDisconnect;

    private DirtyShoeClient() {}

    // 获取当前活跃的客户端物理模拟引擎实例
    public static DirtyShoeEngine engine() {
        return engine;
    }

    // 断线前立刻触发状态同步或本地落盘
    public static void beforeDisconnect() {
        if (engine != null) engine.session.beforeDisconnect();
    }

    // 尝试将原版断线动作暂挂到断线确认屏障以等待服务端回执
    public static boolean deferDisconnect(Runnable close) {
        return engine != null && engine.session.deferDisconnect(close);
    }

    // 判断当前是否正处于等待断线确认的屏障期间
    public static boolean isDisconnectPending() {
        return engine != null && engine.session.disconnectPending();
    }

    // 判断当前是否正在重放已确认的断线收尾流程
    public static boolean isDisconnectCompleting() {
        return completingDisconnect;
    }

    // 暂存断线等待期间被拦截的目标界面（例如主菜单或多人服务器列表），待真正断线完成后恢复
    public static void setPendingPostDisconnectScreen(Screen screen) {
        pendingPostDisconnectScreen = screen;
    }

    // 执行断线收尾动作并在清场完成后切回被暂存的目标界面
    public static void runDisconnectCompletion(Minecraft client, Runnable action) {
        Screen target;

        completingDisconnect = true;
        try {
            action.run();
            if (pendingPostDisconnectScreen != null) {
                target = pendingPostDisconnectScreen;
                pendingPostDisconnectScreen = null;
                client.setScreen(target);
            }
        } finally {
            completingDisconnect = false;
        }
    }

    // 死亡重生后在渲染主线程清空皮肤脏污与气候状态，保留穿戴外护甲记录
    public static void onRespawnAfterDeath() {
        Minecraft client = Minecraft.getInstance();

        if (!client.isSameThread()) {
            client.execute(DirtyShoeClient::onRespawnAfterDeath);
            return;
        }
        if (engine != null) {
            engine.soil.clearSkinOnly();
            engine.climate.clear();
            engine.teleport();
        }
    }

    // 懒加载创建客户端模拟引擎实例
    private static DirtyShoeEngine ensureEngine() {
        if (engine == null) engine = new DirtyShoeEngine(rules);
        return engine;
    }

    // 在渲染主线程安全销毁当前模拟引擎、动态贴图及地面倍率缓存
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

    // 仅当底层网络连接确实断开时才清理会话，兼容代理服同连接重入
    private static void disconnected(Connection connection) {
        if (connection == sessionConnection && !connection.isConnected()) {
            reset("network disconnected");
            sessionConnection = null;
        }
    }

    // 加载地表配置、挂接收包分发并向 Forge 事件总线注册客户端命令、网络、标签与 tick 监听
    public static void init() {
        rules = GroundRules.load();
        ClientPacketDispatch.register(data -> {
            Connection connection;
            var handler = Minecraft.getInstance().getConnection();
            if (handler == null) return;
            connection = handler.getConnection();
            if (sessionConnection != connection) {
                pendingPostDisconnectScreen = null;
                reset("new payload connection");
                sessionConnection = connection;
            }
            ensureEngine().session.receive(data);
        });
        MinecraftForge.EVENT_BUS.addListener((GameShuttingDownEvent event) -> {
            pendingPostDisconnectScreen = null;
            reset("client stopping");
        });
        MinecraftForge.EVENT_BUS.addListener((TagsUpdatedEvent event) -> {
            if (rules != null) rules.clearCache();
        });
        MinecraftForge.EVENT_BUS.addListener((RegisterClientCommandsEvent event) -> event.getDispatcher().register(DirtyCommands.buildCommandTree()));
        MinecraftForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingIn event) -> {
            Connection connection = event.getConnection();
            if (sessionConnection != connection) {
                pendingPostDisconnectScreen = null;
                reset("new network connection");
                sessionConnection = connection;
            } else if (engine != null) {
                LOG.info("Preserving DirtyShoe state across PLAY re-entry on the same connection");
                engine.teleport();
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
            if (engine != null) {
                if (engine.session.disconnectPending() && client.getSingleplayerServer() != null) client.setScreen(null);
                engine.session.tickDisconnect();
            }
            if (sessionConnection != null) disconnected(sessionConnection);
            else if (engine != null && client.getConnection() == null) reset("no active session");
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
