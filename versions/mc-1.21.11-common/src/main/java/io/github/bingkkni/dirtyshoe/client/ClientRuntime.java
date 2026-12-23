package io.github.bingkkni.dirtyshoe.client;

import net.minecraft.client.Minecraft;
import net.minecraft.network.Connection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// 1.21.11 共享客户端运行时生命周期管理器，统一维护模拟引擎、网络连接会话与断线重置
public final class ClientRuntime {
    public static final Logger LOG = LoggerFactory.getLogger("DirtyShoe");
    private static ClientPlatform platform;
    private static DirtyShoeEngine engine;
    private static GroundRules rules;
    private static Connection sessionConnection;

    private ClientRuntime() {}

    // 绑定平台实现并加载地表沾灰配置规则
    public static void init(ClientPlatform clientPlatform) {
        platform = clientPlatform;
        rules = GroundRules.load(clientPlatform.configDir());
    }

    // 获取当前绑定的客户端平台实现
    public static ClientPlatform platform() {
        return platform;
    }

    // 获取当前活跃的物理模拟引擎实例，未进世界时返回 null
    public static DirtyShoeEngine engine() {
        return engine;
    }

    // 断线前立刻同步冲刷未发出的状态数据
    public static void beforeDisconnect() {
        if (engine != null) engine.session.beforeDisconnect();
    }

    // 尝试将原版断线流程挂载到断线确认屏障以等待服务端回执
    public static boolean deferDisconnect(Runnable close) {
        return engine != null && engine.session.deferDisconnect(close);
    }

    // 死亡重生后在渲染主线程清空皮肤脏污与气候状态，保留穿戴外护甲记录
    public static void onRespawnAfterDeath() {
        Minecraft client = Minecraft.getInstance();

        if (!client.isSameThread()) {
            client.execute(ClientRuntime::onRespawnAfterDeath);
            return;
        }
        if (engine != null) {
            engine.soil.clearSkinOnly();
            engine.climate.clear();
            engine.teleport();
        }
    }

    // 懒加载创建客户端模拟引擎
    private static DirtyShoeEngine ensureEngine() {
        if (engine == null) engine = new DirtyShoeEngine(rules, platform);
        return engine;
    }

    // 在客户端主线程安全销毁当前模拟引擎与动态贴图资源
    public static void reset(String reason) {
        Minecraft client = Minecraft.getInstance();

        if (!client.isSameThread()) {
            client.execute(() -> reset(reason));
            return;
        }
        if (engine != null) {
            LOG.info("Clearing DirtyShoe state: {}", reason);
            engine.close();
            engine = null;
        }
    }

    // 收到服务端协议包时按底层连接切换或复用会话并交由会话层解码处理
    public static void onPayloadReceived(byte[] data) {
        Connection connection;
        var handler = Minecraft.getInstance().getConnection();

        if (handler == null) return;
        connection = handler.getConnection();
        if (sessionConnection != connection) {
            reset("new payload connection");
            sessionConnection = connection;
        }
        ensureEngine().session.receive(data);
    }

    // 进入 PLAY 阶段时按底层 Connection 身份判断：新连接则重置，代理服同连接重入则保留状态
    public static void onJoin(Connection connection) {
        if (rules != null) rules.invalidateCache();
        if (sessionConnection != connection) {
            reset("new network connection");
            sessionConnection = connection;
        } else if (engine != null) {
            LOG.info("Preserving DirtyShoe state across PLAY re-entry on the same connection");
            engine.teleport();
        }
    }

    // 仅当底层网络连接真正断开时才清理会话，避免代理服重配置期间退出 PLAY 阶段被误清
    public static void onDisconnect(Connection connection) {
        if (connection == sessionConnection && !connection.isConnected()) {
            reset("network disconnected");
            sessionConnection = null;
        }
    }

    // 配置阶段断开时检查当前绑定的网络连接是否已关闭
    public static void onDisconnectedSession() {
        if (sessionConnection != null) onDisconnect(sessionConnection);
    }

    // 每客户端 tick 推进断线屏障、检测连接存活并驱动物理引擎步进
    public static void onClientTick(Minecraft client) {
        if (engine != null) {
            // 单人暂停界面下关闭暂停屏，让集成服务端恢复 tick 以处理最终同步
            if (engine.session.disconnectPending() && client.getSingleplayerServer() != null) client.setScreen(null);
            engine.session.tickDisconnect();
        }
        if (sessionConnection != null) onDisconnect(sessionConnection);
        else if (engine != null && client.getConnection() == null) reset("no active session");
        // 代理重配置间隙可能短时残留旧玩家引用，必须确认连接仍处于活跃状态
        if (client.getConnection() == null
                || !client.getConnection().getConnection().isConnected()
                || client.player == null
                || client.level == null) {
            return;
        }
        ensureEngine().tick(client);
    }
}
